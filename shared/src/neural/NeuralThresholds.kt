/**
 * Centralized neural threshold configuration - zero hardcoded magic numbers.
 * All neural threshold files should reference this config instead of inline constants.
 */
package com.shamim.remotemonitor.neural

object NeuralThresholds {
    /**
     * Default similarity threshold for face/voice recognition matching.
     * Used by [SpeakerIdentifier], [FaceRecognitionPipeline], and [VoiceObservationTracker].
     */
    const val DEFAULT_SIMILARITY_THRESHOLD: Float = 0.75f

    /**
     * Agglomerative diarizer join threshold - cosine similarity required
     * for two utterance embeddings to be joined into the same speaker cluster.
     * Used by [AgglomerativeDiarizer].
     */
    const val DIARIZER_JOIN_THRESHOLD: Float = 0.65f

    /**
     * Maximum number of speakers the diarizer will track simultaneously.
     * Used by [AgglomerativeDiarizer].
     */
    const val MAX_SPEAKERS: Int = 6

    /**
     * Face quality gate thresholds - conservative values designed to reject
     * low-quality face crops before embedding extraction. A rejected frame only
     * delays recognition to the next analyzed frame.
     *
     * Extracted from [FaceQualityGate] object constants.
     */
    object FaceQualityGateThresholds {
        /** Minimum face width/height in pixels for quality assessment */
        const val MIN_FACE_PX = 64
        /** Minimum face area as a fraction of total frame area */
        const val MIN_FACE_AREA_FRACTION = 0.004f
        /** Maximum pitch angle in degrees before rejecting */
        const val MAX_PITCH_DEG = 25f
        /** Maximum yaw angle in degrees before rejecting */
        const val MAX_YAW_DEG = 30f
        /** Minimum blur variance score for a sharp focus */
        const val MIN_BLUR_VARIANCE = 40f
    }

    /**
     * Face quality scoring weights used in [FaceQualityGate.assess].
     * These weights determine the contribution of each dimension (size, pose, sharpness)
     * to the final quality score.
     */
    object FaceQualityScoringWeights {
        /** Weight for size component of quality score */
        const val SIZE_WEIGHT = 0.34f
        /** Weight for pose component of quality score */
        const val POSE_WEIGHT = 0.33f
        /** Weight for sharpness component of quality score */
        const val SHARP_WEIGHT = 0.33f
    }

    /**
     * Latency tracking configuration for neural pipeline telemetry.
     * Tracks capture-to-send, transport RTT, and viewer render lag without
     * blocking threads - uses atomic counters and non-blocking updates.
     */
    object NeuralLatencyConfig {
        /** Maximum rolling window size for latency samples (in milliseconds) */
        const val ROLLING_WINDOW_MS = 5000L
        /** Default sample count for RTT percentile calculations */
        const val RTT_SAMPLE_COUNT = 32
    }
}