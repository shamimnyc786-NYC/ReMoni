package com.shamim.remotemonitor.neural

import kotlin.math.abs

/**
 * Rejects low-quality face crops before embedding extraction: too small,
 * too profile-turned, or too blurred. Thresholds are conservative on purpose —
 * a rejected frame only delays recognition to the next analyzed frame.
 */
object FaceQualityGate {
    const val MIN_FACE_PX = 64
    const val MIN_FACE_AREA_FRACTION = 0.004f
    const val MAX_PITCH_DEG = 25f
    const val MAX_YAW_DEG = 30f
    const val MIN_BLUR_VARIANCE = 40f

    /** Current thresholds that can be updated via config from viewer. */
    @Volatile var currentMinFaceSizePx: Int = MIN_FACE_PX
        set(value) { field = value.coerceIn(16, 512) }
    @Volatile var currentMaxPitchDeg: Float = MAX_PITCH_DEG
        set(value) { field = if (value.isFinite()) value.coerceIn(5f, 85f) else MAX_PITCH_DEG }
    @Volatile var currentMaxYawDeg: Float = MAX_YAW_DEG
        set(value) { field = if (value.isFinite()) value.coerceIn(5f, 85f) else MAX_YAW_DEG }
    @Volatile var currentMinBlurVariance: Float = MIN_BLUR_VARIANCE
        set(value) { field = if (value.isFinite()) value.coerceIn(1f, 1000f) else MIN_BLUR_VARIANCE }

    /** Update thresholds from FaceRecognitionConfig (values already validated/coerced). */
    fun updateThresholds(
        minFaceSizePx: Int = currentMinFaceSizePx,
        maxPitchDeg: Float = currentMaxPitchDeg,
        maxYawDeg: Float = currentMaxYawDeg,
        minBlurVariance: Float = currentMinBlurVariance,
    ) {
        // HARDened: Double-gate validation - ensure values stay within safe bounds
        currentMinFaceSizePx = minFaceSizePx.coerceIn(16, 512)
        currentMaxPitchDeg = maxPitchDeg.coerceIn(5f, 85f).takeIf { it.isFinite() } ?: MAX_PITCH_DEG
        currentMaxYawDeg = maxYawDeg.coerceIn(5f, 85f).takeIf { it.isFinite() } ?: MAX_YAW_DEG
        currentMinBlurVariance = minBlurVariance.coerceIn(1f, 1000f).takeIf { it.isFinite() } ?: MIN_BLUR_VARIANCE
    }

    fun assess(m: FaceQualityMetrics): FaceQualityVerdict {
        if (m.frameWidthPx <= 0 || m.frameHeightPx <= 0) {
            return FaceQualityVerdict(false, 0f, "invalid frame dimensions")
        }
        val minPx = currentMinFaceSizePx
        if (m.faceWidthPx < minPx || m.faceHeightPx < minPx) {
            return FaceQualityVerdict(false, 0f, "face too small")
        }
        val frameArea = (m.frameWidthPx * m.frameHeightPx).coerceAtLeast(1).toFloat()
        val faceArea = (m.faceWidthPx * m.faceHeightPx).coerceAtLeast(0).toFloat()
        if (faceArea / frameArea < MIN_FACE_AREA_FRACTION) {
            return FaceQualityVerdict(false, 0f, "face too small in frame")
        }
        val pitch = if (m.pitchDeg.isFinite()) m.pitchDeg else 999f
        val yaw = if (m.yawDeg.isFinite()) m.yawDeg else 999f
        if (abs(pitch) > currentMaxPitchDeg || abs(yaw) > currentMaxYawDeg) {
            return FaceQualityVerdict(false, 0f, "pose too extreme")
        }
        if (!m.blurVariance.isFinite() || m.blurVariance < currentMinBlurVariance) {
            return FaceQualityVerdict(false, 0f, "face blurred")
        }
        val sizeScore = ((minOf(m.faceWidthPx, m.faceHeightPx) - minPx).toFloat() / 112f)
            .coerceIn(0f, 1f)
        val poseScore = 1f - maxOf(
            abs(pitch) / currentMaxPitchDeg,
            abs(yaw) / currentMaxYawDeg,
        ).coerceIn(0f, 1f)
        val sharpScore = (m.blurVariance / (m.blurVariance + 200f)).coerceIn(0f, 1f)
        val quality = (0.34f * sizeScore + 0.33f * poseScore + 0.33f * sharpScore)
            .coerceIn(0f, 1f)
        return FaceQualityVerdict(true, quality, "ok")
    }
}
