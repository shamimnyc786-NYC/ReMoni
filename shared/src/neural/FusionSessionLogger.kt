package com.shamim.remotemonitor.neural

import com.shamim.remotemonitor.analysis.AudioSourceType
import com.shamim.remotemonitor.family.BiometricModality
import com.shamim.remotemonitor.family.EdgeType
import com.shamim.remotemonitor.family.FamilyInteractionRepository
import com.shamim.remotemonitor.family.InteractionType
import com.shamim.remotemonitor.family.ParticipantRole
import com.shamim.remotemonitor.family.RecognitionSource

/**
 * Turns fusion events into repository writes: VOICE/FACE presence sessions,
 * AUDIO_VISUAL upgrades, safe voice-template adaptation on corroboration,
 * and CONVERSATION interactions with pairwise SPOKE_TO edges. Never throws.
 */
class FusionSessionLogger(
    private val repo: FamilyInteractionRepository,
    private val engine: IdentityFusionEngine = IdentityFusionEngine(),
) {
    private val stateLock = Any()
    private val lastVoiceByMember = HashMap<String, VoiceObservation>()
    private var lastInteractionId: String? = null
    private var lastInteractionEndedMs: Long = 0L

    suspend fun onVoiceObservation(obs: VoiceObservation): List<FusionEvent> {
        val memberId = obs.memberId
        if (memberId != null && obs.sourceType == AudioSourceType.LIVE_PERSON) {
            runCatching {
                repo.openSession(
                    memberId = memberId,
                    recognitionSource = RecognitionSource.VOICE,
                    confidence = obs.similarity,
                    nowMs = obs.endMs,
                )
            }
        }
        if (obs.memberId != null && obs.embedding.isNotEmpty()) {
            synchronized(stateLock) {
                lastVoiceByMember[obs.memberId] = obs
            }
        }
        val events = engine.observeVoice(obs)
        for (event in events) {
            when (event) {
                is FusionEvent.AudioVisualCorroborated -> onAudioVisual(event, obs)
                is FusionEvent.ConversationDetected -> onConversation(event)
            }
        }
        return events
    }

    suspend fun onFaceReport(memberId: String?, timestampMs: Long, similarity: Float): List<FusionEvent> {
        if (memberId != null) {
            runCatching {
                repo.openSession(
                    memberId = memberId,
                    recognitionSource = RecognitionSource.FACE,
                    confidence = similarity,
                    nowMs = timestampMs,
                )
            }
        }
        val events = engine.observeFace(memberId, timestampMs, similarity)
        for (event in events) {
            if (event is FusionEvent.AudioVisualCorroborated) {
                upgradeToAudioVisual(event)
                val cachedVoice = synchronized(stateLock) { lastVoiceByMember[event.memberId] }
                cachedVoice?.let { enrollCorroboratedVoice(it) }
            }
        }
        return events
    }

    /**
     * Persists a verified speech transcript into the Family DB so the Family tab's
     * FTS5 bilingual search indexes real spoken dialogue.
     */
    suspend fun recordSpokenTranscript(
        transcriptText: String,
        speakerMemberId: String? = null,
        roomId: String? = null,
        timestampMs: Long = System.currentTimeMillis(),
    ) {
        val clean = transcriptText.trim()
        if (clean.isEmpty() || clean.equals("[NO_SPEECH]", ignoreCase = true)) return
        runCatching {
            val recentId = synchronized(stateLock) {
                if (lastInteractionId != null && timestampMs - lastInteractionEndedMs <= TRANSCRIPT_ATTACH_WINDOW_MS) {
                    lastInteractionId
                } else {
                    null
                }
            }
            if (recentId != null) {
                val existing = repo.getInteraction(recentId)
                val combinedTranscript = if (existing != null && existing.transcriptText.isNotBlank()) {
                    "${existing.transcriptText}\n$clean"
                } else {
                    clean
                }
                repo.finishInteraction(
                    interactionId = recentId,
                    endedMs = timestampMs,
                    summaryText = combinedTranscript.take(120),
                    transcriptText = combinedTranscript,
                    nowMs = timestampMs,
                )
                synchronized(stateLock) { lastInteractionEndedMs = timestampMs }
            } else {
                val interaction = repo.startInteraction(
                    interactionType = InteractionType.CONVERSATION,
                    roomId = roomId,
                    nowMs = timestampMs,
                )
                if (!speakerMemberId.isNullOrBlank()) {
                    repo.addParticipant(
                        interactionId = interaction.interactionId,
                        memberId = speakerMemberId,
                        role = ParticipantRole.SPEAKER,
                        turnDelta = 1,
                    )
                }
                repo.finishInteraction(
                    interactionId = interaction.interactionId,
                    endedMs = timestampMs,
                    summaryText = clean.take(120),
                    transcriptText = clean,
                    nowMs = timestampMs,
                )
                synchronized(stateLock) {
                    lastInteractionId = interaction.interactionId
                    lastInteractionEndedMs = timestampMs
                }
            }
        }
    }

    fun isAudioVisualCorroborated(memberId: String, nowMs: Long): Boolean =
        engine.isRecentlyCorroborated(memberId, nowMs)

    fun reset() {
        synchronized(stateLock) {
            lastVoiceByMember.clear()
            lastInteractionId = null
            lastInteractionEndedMs = 0L
        }
        engine.reset()
    }

    private suspend fun onAudioVisual(
        event: FusionEvent.AudioVisualCorroborated,
        voiceObs: VoiceObservation,
    ) {
        upgradeToAudioVisual(event)
        enrollCorroboratedVoice(voiceObs)
    }

    /** Safe adaptation: enrolls a cross-modally corroborated voice embedding. */
    private suspend fun enrollCorroboratedVoice(voiceObs: VoiceObservation) {
        val memberId = voiceObs.memberId ?: return
        if (voiceObs.embedding.isEmpty()) return
        runCatching {
            repo.enrollTemplate(
                memberId = memberId,
                modality = BiometricModality.VOICE_SPEAKER,
                embedding = voiceObs.embedding,
                qualityScore = ((voiceObs.vadPeakProb + voiceObs.sourceConfidence) / 2f)
                    .coerceIn(0f, 1f),
                sourceType = voiceObs.sourceType,
                sourceConfidence = voiceObs.sourceConfidence,
                vadPeakProb = voiceObs.vadPeakProb,
                corroboratedAudioVisual = true,
                nowMs = voiceObs.endMs,
            )
        }
    }

    private suspend fun upgradeToAudioVisual(event: FusionEvent.AudioVisualCorroborated) {
        runCatching {
            val open = repo.openSessionFor(event.memberId)
            if (open != null && open.recognitionSource != RecognitionSource.AUDIO_VISUAL) {
                repo.closeSession(open.sessionId, event.faceTimestampMs)
            }
            repo.openSession(
                memberId = event.memberId,
                recognitionSource = RecognitionSource.AUDIO_VISUAL,
                confidence = maxOf(event.voiceSimilarity, event.faceSimilarity).coerceIn(0f, 1f),
                nowMs = event.faceTimestampMs,
            )
        }
    }

    private suspend fun onConversation(event: FusionEvent.ConversationDetected) {
        runCatching {
            val interaction = repo.startInteraction(
                interactionType = InteractionType.CONVERSATION,
                nowMs = event.windowStartMs,
            )
            val perMemberTurns = (event.turnCount / event.memberIds.size.coerceAtLeast(1)).coerceAtLeast(1)
            event.memberIds.forEach { memberId ->
                repo.addParticipant(
                    interactionId = interaction.interactionId,
                    memberId = memberId,
                    role = ParticipantRole.SPEAKER,
                    turnDelta = perMemberTurns,
                )
            }
            for (a in event.memberIds) {
                for (b in event.memberIds) {
                    if (a != b) {
                        repo.logEdge(
                            fromMemberId = a,
                            toMemberId = b,
                            interactionId = interaction.interactionId,
                            edgeType = EdgeType.SPOKE_TO,
                            weight = 1.0,
                            timestampMs = event.windowEndMs,
                        )
                    }
                }
            }
            repo.setInteractionCorroborated(interaction.interactionId, true)
            repo.finishInteraction(
                interactionId = interaction.interactionId,
                endedMs = event.windowEndMs,
                summaryText = "Conversation (${event.turnCount} turns)",
                transcriptText = "",
            )
            synchronized(stateLock) {
                lastInteractionId = interaction.interactionId
                lastInteractionEndedMs = event.windowEndMs
            }
        }
    }

    companion object {
        private const val TRANSCRIPT_ATTACH_WINDOW_MS = 20_000L
    }
}
