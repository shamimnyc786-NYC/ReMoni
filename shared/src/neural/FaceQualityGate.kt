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

    fun assess(m: FaceQualityMetrics): FaceQualityVerdict {
        if (m.faceWidthPx < MIN_FACE_PX || m.faceHeightPx < MIN_FACE_PX) {
            return FaceQualityVerdict(false, 0f, "face too small")
        }
        val frameArea = (m.frameWidthPx * m.frameHeightPx).coerceAtLeast(1).toFloat()
        val faceArea = (m.faceWidthPx * m.faceHeightPx).toFloat()
        if (faceArea / frameArea < MIN_FACE_AREA_FRACTION) {
            return FaceQualityVerdict(false, 0f, "face too small in frame")
        }
        if (abs(m.pitchDeg) > MAX_PITCH_DEG || abs(m.yawDeg) > MAX_YAW_DEG) {
            return FaceQualityVerdict(false, 0f, "pose too extreme")
        }
        if (!m.blurVariance.isFinite() || m.blurVariance < MIN_BLUR_VARIANCE) {
            return FaceQualityVerdict(false, 0f, "face blurred")
        }
        val sizeScore = ((minOf(m.faceWidthPx, m.faceHeightPx) - MIN_FACE_PX).toFloat() / 112f)
            .coerceIn(0f, 1f)
        val poseScore = 1f - maxOf(
            abs(m.pitchDeg) / MAX_PITCH_DEG,
            abs(m.yawDeg) / MAX_YAW_DEG,
        ).coerceIn(0f, 1f)
        val sharpScore = (m.blurVariance / (m.blurVariance + 200f)).coerceIn(0f, 1f)
        val quality = (0.34f * sizeScore + 0.33f * poseScore + 0.33f * sharpScore)
            .coerceIn(0f, 1f)
        return FaceQualityVerdict(true, quality, "ok")
    }
}
