@file:Suppress("unused")

package com.shamim.remotemonitor.analysis

import androidx.compose.runtime.Immutable
import com.shamim.remotemonitor.protocol.MotionSceneSummary
import com.shamim.remotemonitor.protocol.TrackedRegion
import kotlin.math.hypot

/**
 * Kinematic movement state classification for a tracked subject or region.
 */
enum class MovementState(val label: String) {
    STATIONARY("Stationary"),
    MOVING("Moving"),
    ENTERING("Entering View"),
    EXITING("Exiting View"),
    ZONE_EVENT("Zone Transition"),
    ZONE_ALERT("Zone Alert"),
}

/**
 * Unified multimodal motion track combining CV motion, ML detections, kinematic state,
 * and user-taught label metadata.
 */
@Immutable
data class MultimodalMotionTrack(
    val trackId: Int,
    val kind: String, // "person", "face", "object", "motion"
    val label: String,
    val confidence: Float,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val vx: Float = 0f,
    val vy: Float = 0f,
    val speedNorm: Float = 0f,
    val speedLabel: String = "",
    val directionLabel: String = "",
    val movementState: MovementState = MovementState.STATIONARY,
    val activeZone: String = "",
    val dwellSec: Float = 0f,
    val areaPercent: Float = 0f,
    val labelSource: String = "LOCAL", // "LOCAL", "USER_TAUGHT", "CLOUD_LIVE", "LEARNED_CACHE"
    val attributes: List<String> = emptyList(),
    val timestampMs: Long = System.currentTimeMillis(),
) {
    val isHuman: Boolean
        get() = (kind.equals("person", ignoreCase = true)) ||
            (kind.equals("face", ignoreCase = true)) ||
            (label.contains("Person", ignoreCase = true)) ||
            (labelSource == "USER_TAUGHT")

    val centerX: Float
        get() = (left + right) / 2f

    val centerY: Float
        get() = (top + bottom) / 2f

    fun toTrackedRegion(): TrackedRegion = TrackedRegion(
        id = trackId,
        kind = kind,
        label = label,
        confidence = confidence,
        left = left,
        top = top,
        right = right,
        bottom = bottom,
        vx = vx,
        vy = vy,
        speedLabel = speedLabel,
        directionLabel = directionLabel,
        areaPercent = areaPercent,
        dwellSec = dwellSec,
        labelSource = labelSource,
        attributes = attributes,
    )

    companion object {
        fun fromTrackedRegion(
            region: TrackedRegion,
            summary: MotionSceneSummary? = null,
            nowMs: Long = System.currentTimeMillis(),
        ): MultimodalMotionTrack {
            val vx = if (region.vx.isFinite()) region.vx else 0f
            val vy = if (region.vy.isFinite()) region.vy else 0f
            val speedNorm = hypot(vx.toDouble(), vy.toDouble()).toFloat()
            val isMoving = speedNorm > 0.025f

            val area = if (region.areaPercent.isFinite()) region.areaPercent else 0f
            val dwell = if (region.dwellSec.isFinite()) region.dwellSec else 0f

            val isNearEdge = (region.left <= 0.05f) || (region.right >= 0.95f) || (region.top <= 0.05f) || (region.bottom >= 0.95f)
            val state = when {
                (dwell < 0.8f) && isNearEdge -> MovementState.ENTERING
                isMoving -> MovementState.MOVING
                dwell >= 2.5f -> MovementState.STATIONARY
                else -> MovementState.STATIONARY
            }

            return MultimodalMotionTrack(
                trackId = region.id,
                kind = region.kind,
                label = region.label,
                confidence = if (region.confidence.isFinite()) region.confidence.coerceIn(0f, 1f) else 0f,
                left = region.left.coerceIn(0f, 1f),
                top = region.top.coerceIn(0f, 1f),
                right = region.right.coerceIn(0f, 1f),
                bottom = region.bottom.coerceIn(0f, 1f),
                vx = vx,
                vy = vy,
                speedNorm = speedNorm,
                speedLabel = region.speedLabel,
                directionLabel = region.directionLabel,
                movementState = state,
                activeZone = summary?.activeZone.orEmpty(),
                dwellSec = dwell,
                areaPercent = area,
                labelSource = region.labelSource,
                attributes = region.attributes,
                timestampMs = nowMs,
            )
        }
    }
}

/**
 * Acoustic non-verbal vocalization categories.
 */
enum class NonVerbalVocalizationCategory(
    val displayLabel: String,
    val iconEmoji: String,
    val isUrgent: Boolean,
) {
    LAUGHTER("Laughter", "😂", false),
    SIGH("Sigh", "😮‍💨", false),
    GASP("Gasp", "😮", true),
    CRYING("Crying / Distress", "😭", true),
    COUGH("Coughing", "😷", false),
    GROAN("Groan", "😫", false),
    YAWNING("Yawning", "🥱", false),
    SHOUTING("Shout / Clamor", "🗣️", true),
    ACOUSTIC_TAG("Acoustic Tag", "🔔", false);

    companion object {
        private val TAG_REGEX = Regex("(?i)\\[(laughter|laugh|sigh|gasp|crying|cry|cough|coughing|groan|yawn|yawning|shout|shouting|screaming|clamor|barking|knock|applause)]")

        fun parseFromText(text: String): NonVerbalVocalizationCategory? {
            if (text.isBlank()) return null
            val match = TAG_REGEX.find(text)?.groupValues?.getOrNull(1)?.lowercase() ?: return null
            return when (match) {
                "laughter", "laugh" -> LAUGHTER
                "sigh" -> SIGH
                "gasp" -> GASP
                "crying", "cry" -> CRYING
                "cough", "coughing" -> COUGH
                "groan" -> GROAN
                "yawn", "yawning" -> YAWNING
                "shout", "shouting", "screaming", "clamor" -> SHOUTING
                else -> ACOUSTIC_TAG
            }
        }

        fun fromAcousticEventKind(kind: AcousticEventKind): NonVerbalVocalizationCategory {
            return when (kind) {
                AcousticEventKind.ALARM, AcousticEventKind.GLASS_IMPACT -> SHOUTING
                AcousticEventKind.KNOCK, AcousticEventKind.FOOTSTEPS -> ACOUSTIC_TAG
            }
        }
    }
}

/**
 * Discrete non-verbal vocalization event detected from acoustic classifiers or ASR sound cues.
 */
@Immutable
data class NonVerbalVocalizationEvent(
    val id: String = "",
    val category: NonVerbalVocalizationCategory,
    val label: String,
    val confidence: Float = 1.0f,
    val timestampMs: Long = System.currentTimeMillis(),
    val durationMs: Long = 0L,
    val associatedSpeaker: String? = null,
    val associatedTrackId: Int? = null,
    val snippet: String? = null,
)

/**
 * Active audio state for HUD fusion.
 */
@Immutable
data class MultimodalAudioState(
    val levelDb: Float = AudioDsp.SILENCE_DB,
    val speechBandDbfs: Float = levelDb,
    val vadActive: Boolean = false,
    val vadProbability: Float = 0f,
    val vadPeakProb: Float = vadProbability,
    val sourceType: AudioSourceType? = null,
    val activeSpeaker: String? = null,
    val speakerHint: String = activeSpeaker.orEmpty(),
    val latestVocalization: NonVerbalVocalizationEvent? = null,
    val recentVocalizations: List<NonVerbalVocalizationEvent> = emptyList(),
    val latestCaptionSnippet: String? = null,
    val timestampMs: Long = System.currentTimeMillis(),
)

/**
 * Co-occurrence / temporal correlation cue linking movement & audio/vocalization.
 */
@Immutable
data class MultimodalCorrelationCue(
    val id: String = "",
    val timestampMs: Long = System.currentTimeMillis(),
    val motionTrackId: Int? = null,
    val subjectLabel: String = "",
    val vocalizationCategory: NonVerbalVocalizationCategory? = null,
    val vocalizationLabel: String = "",
    val correlationSummary: String = "",
    val confidence: Float = 0.85f,
    val isUrgent: Boolean = false,
)

/**
 * Layer visibility toggles for the HUD viewport.
 */
@Immutable
data class HudLayerVisibility(
    val showMotion: Boolean = true,
    val showAudioVocalization: Boolean = true,
    val showCaptions: Boolean = true,
    val showTelemetryDetails: Boolean = true,
)

/**
 * Complete unified HUD UI state for ReMoni.
 */
@Immutable
data class UnifiedHudState(
    val motionTracks: List<MultimodalMotionTrack> = emptyList(),
    val activeSummary: MotionSceneSummary? = null,
    val audioState: MultimodalAudioState = MultimodalAudioState(),
    val recentCorrelationEvents: List<MultimodalCorrelationCue> = emptyList(),
    val activeCorrelation: MultimodalCorrelationCue? = null,
    val hudLayerVisibility: HudLayerVisibility = HudLayerVisibility(),
    val isPaused: Boolean = false,
    val lastUpdatedMs: Long = System.currentTimeMillis(),
)
