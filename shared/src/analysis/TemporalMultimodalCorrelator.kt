package com.shamim.remotemonitor.analysis

import com.shamim.remotemonitor.protocol.MotionSceneSummary
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Low-latency temporal correlator that matches recent non-verbal vocalizations, audio spikes,
 * and speech activity to active motion tracks within a sliding time window.
 */
class TemporalMultimodalCorrelator(
    val correlationWindowMs: Long = 3500L,
    val maxCorrelationHistory: Int = 15,
) {
    private val lock = Any()

    private var activeSummary: MotionSceneSummary? = null
    private var currentMotionTracks: List<MultimodalMotionTrack> = emptyList()

    private var currentAudioState: MultimodalAudioState = MultimodalAudioState()
    private var currentLayerVisibility: HudLayerVisibility = HudLayerVisibility()
    private val recentVocalizations = ArrayDeque<NonVerbalVocalizationEvent>(20)
    private val correlationHistory = ArrayDeque<MultimodalCorrelationCue>(maxCorrelationHistory)

    private var activeCorrelationCue: MultimodalCorrelationCue? = null
    private var nextCueIdCounter: Long = 1L

    fun reset() {
        synchronized(lock) {
            activeSummary = null
            currentMotionTracks = emptyList()
            currentAudioState = MultimodalAudioState()
            currentLayerVisibility = HudLayerVisibility()
            recentVocalizations.clear()
            correlationHistory.clear()
            activeCorrelationCue = null
        }
    }

    fun updateLayerVisibility(
        visibility: HudLayerVisibility,
        nowMs: Long = System.currentTimeMillis(),
    ): UnifiedHudState {
        synchronized(lock) {
            currentLayerVisibility = visibility
            return buildSnapshotLocked(nowMs)
        }
    }

    fun updateMotion(
        summary: MotionSceneSummary?,
        nowMs: Long = System.currentTimeMillis(),
    ): UnifiedHudState {
        synchronized(lock) {
            activeSummary = summary
            currentMotionTracks = summary?.regions.orEmpty().map { region ->
                MultimodalMotionTrack.fromTrackedRegion(region, summary, nowMs)
            }
            evaluateCorrelation(nowMs)
            return buildSnapshotLocked(nowMs)
        }
    }

    fun updateAudio(
        levelDb: Float = AudioDsp.SILENCE_DB,
        speechBandDbfs: Float = levelDb,
        vadActive: Boolean = false,
        vadProbability: Float = 0f,
        sourceType: AudioSourceType? = null,
        activeSpeaker: String? = null,
        speakerHint: String = activeSpeaker.orEmpty(),
        captionSnippet: String? = null,
        vocalization: NonVerbalVocalizationEvent? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): UnifiedHudState {
        synchronized(lock) {
            var newVocal = vocalization

            // Check if caption snippet contains a non-verbal vocalization tag (e.g. [laughter], [cough], [crying])
            if ((newVocal == null) && !captionSnippet.isNullOrBlank()) {
                NonVerbalVocalizationCategory.parseFromText(captionSnippet)?.let { parsedCat ->
                    newVocal = NonVerbalVocalizationEvent(
                        id = "voc_${nowMs}_${nextCueIdCounter++}",
                        category = parsedCat,
                        label = parsedCat.displayLabel,
                        confidence = 0.90f,
                        timestampMs = nowMs,
                        associatedSpeaker = activeSpeaker,
                        snippet = captionSnippet.take(80),
                    )
                }
            }

            newVocal?.let { pushVocalizationLocked(it) }

            currentAudioState = MultimodalAudioState(
                levelDb = levelDb,
                speechBandDbfs = speechBandDbfs,
                vadActive = vadActive,
                vadProbability = vadProbability,
                vadPeakProb = vadProbability,
                sourceType = sourceType,
                activeSpeaker = activeSpeaker,
                speakerHint = speakerHint,
                latestVocalization = newVocal ?: currentAudioState.latestVocalization,
                recentVocalizations = recentVocalizations.toList(),
                latestCaptionSnippet = captionSnippet ?: currentAudioState.latestCaptionSnippet,
                timestampMs = nowMs,
            )

            evaluateCorrelation(nowMs)
            return buildSnapshotLocked(nowMs)
        }
    }

    fun addVocalization(
        event: NonVerbalVocalizationEvent,
        nowMs: Long = event.timestampMs,
    ): UnifiedHudState {
        synchronized(lock) {
            pushVocalizationLocked(event)
            currentAudioState = currentAudioState.copy(
                latestVocalization = event,
                recentVocalizations = recentVocalizations.toList(),
                timestampMs = nowMs,
            )
            evaluateCorrelation(nowMs)
            return buildSnapshotLocked(nowMs)
        }
    }

    private fun pushVocalizationLocked(event: NonVerbalVocalizationEvent) {
        recentVocalizations.addLast(event)
        while (recentVocalizations.size > 20) {
            recentVocalizations.removeFirst()
        }
    }

    private fun evaluateCorrelation(nowMs: Long) {
        // Prune expired vocalizations
        val expireCutoff = nowMs - 15_000L
        while ((recentVocalizations.isNotEmpty()) && (recentVocalizations.first().timestampMs < expireCutoff)) {
            recentVocalizations.removeFirst()
        }

        // Find candidate vocalizations within correlation window
        val windowCutoff = nowMs - correlationWindowMs
        var recentVocal: NonVerbalVocalizationEvent? = null
        for (i in recentVocalizations.indices.reversed()) {
            val v = recentVocalizations[i]
            if (v.timestampMs >= windowCutoff) {
                recentVocal = v
                break
            }
        }

        // Find candidate motion tracks (prefer moving human/taught tracks or primary moving track)
        val movingTracks = ArrayList<MultimodalMotionTrack>()
        for (i in currentMotionTracks.indices) {
            val tr = currentMotionTracks[i]
            if ((tr.movementState == MovementState.MOVING) || (tr.speedNorm > 0.02f)) {
                movingTracks.add(tr)
            }
        }
        val targetTrack = movingTracks.firstOrNull { it.isHuman }
            ?: movingTracks.firstOrNull()
            ?: currentMotionTracks.firstOrNull { it.isHuman }
            ?: currentMotionTracks.firstOrNull()

        val audioSpike = (currentAudioState.levelDb >= AudioDsp.AMBIENT_ALERT_DB) || currentAudioState.vadActive

        if ((recentVocal != null) && (targetTrack != null)) {
            val deltaMs = abs(recentVocal.timestampMs - targetTrack.timestampMs)
            if (deltaMs <= correlationWindowMs) {
                val summary = "${recentVocal.category.iconEmoji} ${recentVocal.label} + Movement (${targetTrack.label.ifBlank { "Subject #${targetTrack.trackId}" }})"
                val cue = MultimodalCorrelationCue(
                    id = "cue_${nowMs}_${targetTrack.trackId}",
                    timestampMs = nowMs,
                    motionTrackId = targetTrack.trackId,
                    subjectLabel = targetTrack.label.ifBlank { "Subject #${targetTrack.trackId}" },
                    vocalizationCategory = recentVocal.category,
                    vocalizationLabel = recentVocal.label,
                    correlationSummary = summary,
                    confidence = ((targetTrack.confidence + recentVocal.confidence) / 2f).coerceIn(0.6f, 0.98f),
                    isUrgent = recentVocal.category.isUrgent,
                )
                if (activeCorrelationCue?.correlationSummary != cue.correlationSummary) {
                    activeCorrelationCue = cue
                    pushCorrelationHistoryLocked(cue)
                }
            }
        } else if (audioSpike && (targetTrack != null) && (targetTrack.movementState == MovementState.MOVING)) {
            val summary = "⚡ Audio Spike (${currentAudioState.levelDb.roundToInt()} dB) + Movement (${targetTrack.label.ifBlank { "Subject #${targetTrack.trackId}" }})"
            val cue = MultimodalCorrelationCue(
                id = "cue_spike_$nowMs",
                timestampMs = nowMs,
                motionTrackId = targetTrack.trackId,
                subjectLabel = targetTrack.label.ifBlank { "Subject #${targetTrack.trackId}" },
                vocalizationCategory = NonVerbalVocalizationCategory.ACOUSTIC_TAG,
                vocalizationLabel = "Audio Spike",
                correlationSummary = summary,
                confidence = 0.75f,
                isUrgent = currentAudioState.levelDb >= -18f,
            )
            if (activeCorrelationCue?.correlationSummary != cue.correlationSummary) {
                activeCorrelationCue = cue
                pushCorrelationHistoryLocked(cue)
            }
        }

        // Expire active correlation cue if stale
        val activeCue = activeCorrelationCue
        if ((activeCue != null) && ((nowMs - activeCue.timestampMs) > correlationWindowMs)) {
            activeCorrelationCue = null
        }
    }

    private fun pushCorrelationHistoryLocked(cue: MultimodalCorrelationCue) {
        correlationHistory.addLast(cue)
        while (correlationHistory.size > maxCorrelationHistory) {
            correlationHistory.removeFirst()
        }
    }

    fun buildUnifiedSnapshot(
        isPaused: Boolean = false,
        layerVisibility: HudLayerVisibility = currentLayerVisibility,
        nowMs: Long = System.currentTimeMillis(),
    ): UnifiedHudState {
        synchronized(lock) {
            evaluateCorrelation(nowMs)
            return buildSnapshotLocked(nowMs, isPaused, layerVisibility)
        }
    }

    private fun buildSnapshotLocked(
        nowMs: Long,
        isPaused: Boolean = false,
        layerVisibility: HudLayerVisibility = currentLayerVisibility,
    ): UnifiedHudState {
        return UnifiedHudState(
            motionTracks = currentMotionTracks,
            activeSummary = activeSummary,
            audioState = currentAudioState,
            recentCorrelationEvents = correlationHistory.toList().reversed(),
            activeCorrelation = activeCorrelationCue,
            hudLayerVisibility = layerVisibility,
            isPaused = isPaused,
            lastUpdatedMs = nowMs,
        )
    }
}
