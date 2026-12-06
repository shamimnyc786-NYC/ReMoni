package com.shamim.remotemonitor.analysis

import kotlin.math.abs

/**
 * Low-power IMU observation sampled on the Host device to distinguish physical phone
 * handling / desk vibration from real scene movement.
 */
data class ImuObservation(
    val linearAccelMps2: Float = 0f,
    val accelVariance: Float = 0f,
    val isDeviceMoving: Boolean = false,
    val timestampMs: Long = 0L,
)

/**
 * Visual motion observation derived from camera luma diff + ML detections.
 */
data class VisualMotionObservation(
    val motionDetected: Boolean = false,
    val motionScore: Float = 0f,
    val changedZoneCount: Int = 0,
    val globalLumaDelta: Float = 0f,
    val personOrFaceDetected: Boolean = false,
    /** 9-bit mask of active 3x3 grid zones (bits 0..8). */
    val activeZonesBitmask: Int = 0,
    val timestampMs: Long = 0L,
)

/**
 * Audio activity & acoustic classification input for multi-sensor fusion.
 */
data class AudioPresenceObservation(
    val audioActive: Boolean = false,
    val audioLevelDb: Float = AudioDsp.SILENCE_DB,
    val speechActive: Boolean = false,
    val sourceType: AudioSourceType? = null,
    val edgeAcousticEvent: AcousticEventKind? = null,
    val timestampMs: Long = 0L,
)

/**
 * Reason why an apparent trigger was suppressed as a false positive.
 */
enum class FalseAlarmSuppressionReason(val label: String) {
    NONE("None"),
    DEVICE_BUMP("Device bump / camera shake"),
    LIGHTING_SHIFT("Global lighting shift"),
    CURTAIN_SWAY("Repetitive localized sway (curtain/fan)"),
    TV_MEDIA_ONLY("TV / media audio without live presence"),
    AMBIENT_NOISE("Unverified ambient fluctuation"),
}

/**
 * Output of [PresenceFusionEngine] corroborating IMU, visual zones, and audio/speech.
 */
data class PresenceAssessment(
    val presenceConfirmed: Boolean,
    val confidence: Float,
    val suppressionReason: FalseAlarmSuppressionReason,
    val corroboratedModalities: Set<String>,
    val summary: String,
)

/**
 * Multi-sensor presence fusion engine that corroborates Host IMU stability, visual
 * motion zone geometry / luma stability, and audio/speech source classification to
 * prevent false presence alerts from curtains, light flips, device bumps, or TV audio.
 */
class PresenceFusionEngine(
    private val staleWindowMs: Long = 5_000L,
    private val imuBumpThresholdMps2: Float = 1.65f,
    private val lightingShiftLumaDelta: Float = 18.0f,
) {
    init {
        require(staleWindowMs >= 0 && imuBumpThresholdMps2.isFinite() && imuBumpThresholdMps2 >= 0f &&
            lightingShiftLumaDelta.isFinite() && lightingShiftLumaDelta >= 0f)
    }
    private var latestImu: ImuObservation? = null
    private var latestAudio: AudioPresenceObservation? = null

    // Track recent visual frames to detect repetitive localized oscillation (curtains / fans).
    private data class ZoneHistoryEntry(val mask: Int, val score: Float, val timestampMs: Long)
    private val recentVisualHistory = ArrayDeque<ZoneHistoryEntry>(12)

    @Synchronized
    fun reset() {
        latestImu = null
        latestAudio = null
        recentVisualHistory.clear()
    }

    @Synchronized
    fun updateImu(observation: ImuObservation) {
        require(observation.linearAccelMps2.isFinite() && observation.accelVariance.isFinite()) { "Invalid IMU evidence" }
        if (latestImu?.let { observation.timestampMs >= it.timestampMs } != false) latestImu = observation
    }

    @Synchronized
    fun updateAudio(observation: AudioPresenceObservation) {
        require(observation.audioLevelDb.isFinite()) { "Invalid audio presence level" }
        if (latestAudio?.let { observation.timestampMs >= it.timestampMs } != false) latestAudio = observation
    }

    @Synchronized
    fun evaluate(
        visual: VisualMotionObservation,
        imuOverride: ImuObservation? = null,
        audioOverride: AudioPresenceObservation? = null,
        nowMs: Long = visual.timestampMs,
    ): PresenceAssessment {
        if (imuOverride != null) updateImu(imuOverride)
        if (audioOverride != null) updateAudio(audioOverride)

        val imu = latestImu?.takeIf { isFresh(it.timestampMs, nowMs) }
        val audio = latestAudio?.takeIf { isFresh(it.timestampMs, nowMs) }
        val v = visual.takeIf {
            isFresh(it.timestampMs, nowMs) && it.motionScore in 0f..100f &&
                it.globalLumaDelta.isFinite() && it.changedZoneCount in 0..9
        } ?: VisualMotionObservation(timestampMs = nowMs)

        if (v.motionDetected && recentVisualHistory.lastOrNull()?.timestampMs?.let { v.timestampMs > it } != false) {
            recentVisualHistory.addLast(
                ZoneHistoryEntry(
                    mask = v.activeZonesBitmask,
                    score = v.motionScore,
                    timestampMs = v.timestampMs,
                ),
            )
            while (recentVisualHistory.size > 10) {
                recentVisualHistory.removeFirst()
            }
        }
        while (recentVisualHistory.isNotEmpty() &&
            (recentVisualHistory.first().timestampMs > nowMs || nowMs - recentVisualHistory.first().timestampMs > 12_000L)) {
            recentVisualHistory.removeFirst()
        }

        val liveSpeech = audio != null &&
            (audio.speechActive || audio.audioActive) &&
            audio.sourceType == AudioSourceType.LIVE_PERSON
        val tvMediaOnly = audio != null &&
            audio.sourceType == AudioSourceType.TV_MEDIA &&
            !v.personOrFaceDetected
        val urgentKind = audio?.edgeAcousticEvent
        val urgentAcoustic = urgentKind != null
        val deviceBumped = imu != null &&
            (imu.isDeviceMoving || imu.linearAccelMps2 >= imuBumpThresholdMps2 || imu.accelVariance >= 0.85f)

        val modalities = LinkedHashSet<String>()
        if (v.personOrFaceDetected) modalities.add("VISION_HUMAN")
        if (v.motionDetected) modalities.add("VISION_MOTION")
        if (liveSpeech) modalities.add("AUDIO_LIVE_SPEECH")
        urgentKind?.let { modalities.add("AUDIO_EVENT_${it.name}") }
        if (imu != null && !deviceBumped) modalities.add("IMU_STABLE")

        // 1. Direct ML human/face visual detection is strong evidence, unless device is violently shaking
        //    with no audio support (still keep high confidence when face/person is detected cleanly).
        if (v.personOrFaceDetected) {
            val boost = (if (liveSpeech) 0.14f else 0f) + (if (urgentAcoustic) 0.08f else 0f)
            val conf = (0.82f + boost).coerceAtMost(0.99f)
            return PresenceAssessment(
                presenceConfirmed = true,
                confidence = conf,
                suppressionReason = FalseAlarmSuppressionReason.NONE,
                corroboratedModalities = modalities,
                summary = if (liveSpeech) {
                    "Presence confirmed (person/face + live speech)"
                } else {
                    "Presence confirmed (person/face detected)"
                },
            )
        }

        // 2. Device bump / table vibration suppression: IMU moved while only pixel-diff motion fired.
        if (deviceBumped && !liveSpeech && !urgentAcoustic) {
            return PresenceAssessment(
                presenceConfirmed = false,
                confidence = 0.12f,
                suppressionReason = FalseAlarmSuppressionReason.DEVICE_BUMP,
                corroboratedModalities = emptySet(),
                summary = "Suppressed visual motion due to Host IMU movement (${formatTenths(imu.linearAccelMps2)} m/s²)",
            )
        }

        // 3. Global lighting shift suppression: sudden whole-scene brightness jump across >=6 zones
        //    without person/face or corroborating live speech/acoustic event.
        if (
            v.motionDetected &&
            abs(v.globalLumaDelta) >= lightingShiftLumaDelta &&
            v.changedZoneCount >= 6 &&
            !liveSpeech &&
            !urgentAcoustic
        ) {
            return PresenceAssessment(
                presenceConfirmed = false,
                confidence = 0.15f,
                suppressionReason = FalseAlarmSuppressionReason.LIGHTING_SHIFT,
                corroboratedModalities = emptySet(),
                summary = "Suppressed global lighting shift (Δluma ${formatTenths(v.globalLumaDelta)})",
            )
        }

        // 4. TV / Media audio suppression when there is no visual presence.
        if (tvMediaOnly && (!v.motionDetected || v.motionScore < 18f)) {
            return PresenceAssessment(
                presenceConfirmed = false,
                confidence = 0.18f,
                suppressionReason = FalseAlarmSuppressionReason.TV_MEDIA_ONLY,
                corroboratedModalities = emptySet(),
                summary = "Suppressed TV/media audio without corroborating visual presence",
            )
        }

        // 5. Repetitive curtain/fan sway suppression: low/moderate motion stuck in the exact same
        //    1–2 zones across >=4 frames with no speech or acoustic event.
        if (v.motionDetected && !liveSpeech && !urgentAcoustic && isRepetitiveLocalizedSway(v)) {
            return PresenceAssessment(
                presenceConfirmed = false,
                confidence = 0.22f,
                suppressionReason = FalseAlarmSuppressionReason.CURTAIN_SWAY,
                corroboratedModalities = emptySet(),
                summary = "Suppressed repetitive localized sway (curtain/fan pattern)",
            )
        }

        // 6. Multi-modal corroborated presence (motion + live speech or acoustic event).
        if (v.motionDetected && (liveSpeech || urgentAcoustic)) {
            val conf = if (liveSpeech && urgentAcoustic) 0.94f else 0.86f
            return PresenceAssessment(
                presenceConfirmed = true,
                confidence = conf,
                suppressionReason = FalseAlarmSuppressionReason.NONE,
                corroboratedModalities = modalities,
                summary = "Presence confirmed (motion + ${if (liveSpeech) "live speech" else urgentKind?.label})",
            )
        }

        // 7. Live human speech alone (even off-camera) or urgent acoustic event (knock/footsteps/glass/alarm).
        if (liveSpeech) {
            return PresenceAssessment(
                presenceConfirmed = true,
                confidence = 0.78f,
                suppressionReason = FalseAlarmSuppressionReason.NONE,
                corroboratedModalities = modalities,
                summary = "Presence confirmed via live human speech",
            )
        }
        if (urgentAcoustic) {
            return PresenceAssessment(
                presenceConfirmed = true,
                confidence = 0.76f,
                suppressionReason = FalseAlarmSuppressionReason.NONE,
                corroboratedModalities = modalities,
                summary = "Activity detected (${urgentKind.label})",
            )
        }

        // 8. Visual-only non-oscillatory motion while IMU is stable (or unavailable).
        if (v.motionDetected && v.motionScore >= 12f) {
            val conf = (0.58f + (v.motionScore / 100f) * 0.25f).coerceIn(0.58f, 0.84f)
            return PresenceAssessment(
                presenceConfirmed = true,
                confidence = conf,
                suppressionReason = FalseAlarmSuppressionReason.NONE,
                corroboratedModalities = modalities,
                summary = "Visual motion detected (${v.motionScore.toInt()}%, IMU stable)",
            )
        }

        return PresenceAssessment(
            presenceConfirmed = false,
            confidence = 0.05f,
            suppressionReason = FalseAlarmSuppressionReason.AMBIENT_NOISE,
            corroboratedModalities = emptySet(),
            summary = "Scene calm",
        )
    }

    private fun isFresh(timestampMs: Long, nowMs: Long): Boolean =
        timestampMs <= nowMs && nowMs - timestampMs in 0..staleWindowMs

    private fun isRepetitiveLocalizedSway(current: VisualMotionObservation): Boolean {
        if (current.changedZoneCount !in 1..2) return false
        if (current.motionScore > 26f) return false
        if (recentVisualHistory.size < 4) return false

        val mask = current.activeZonesBitmask
        if (mask == 0) return false
        var sameZoneFrames = 0
        for (entry in recentVisualHistory) {
            val overlap = entry.mask and mask
            val union = entry.mask or mask
            if (overlap != 0 && bitCount(union) <= 2 && entry.score <= 26f) {
                sameZoneFrames++
            }
        }
        return sameZoneFrames >= 4
    }

    private fun bitCount(mask: Int): Int {
        var v = mask
        var c = 0
        while (v != 0) {
            v = v and (v - 1)
            c++
        }
        return c
    }

    private fun formatTenths(value: Float): String {
        val t = kotlin.math.round(value * 10f).toInt()
        val sign = if (t < 0) "-" else ""
        val a = abs(t)
        return "$sign${a / 10}.${a % 10}"
    }
}
