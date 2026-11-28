package com.shamim.remotemonitor.neural

import com.shamim.remotemonitor.analysis.AudioSourceType

/** Which backend produced an embedding. */
enum class EmbeddingBackend {
    HEURISTIC,
    NEURAL_ORT,
}

/** Pixel-space face box. */
data class FaceBoxPx(
    val left: Int,
    val top: Int,
    val width: Int,
    val height: Int,
)

/** One ML Kit face converted to plain data (no Android/ML Kit types leak into shared). */
data class AnalyzedFace(
    val trackingId: Int,
    val box: FaceBoxPx,
    val yawDeg: Float,
    val pitchDeg: Float,
    /** ML Kit smiling probability, or -1 when classification is unavailable. */
    val smileProb: Float,
    /** Head roll (Euler Z) in degrees — large |rollDeg| (>=35°) indicates a sideways/laying-down face. */
    val rollDeg: Float = 0f,
)

/**
 * One analyzed frame handed from the host vision analyzer to face recognition.
 * [pixels] is an ARGB_8888 row-major copy, safe to use off-thread.
 */
data class FaceAnalysisFrame(
    val faces: List<AnalyzedFace>,
    val pixels: IntArray,
    val width: Int,
    val height: Int,
    /** Wall clock, comparable with viewer voice timestamps inside the 5 s window. */
    val timestampMs: Long,
)

data class FaceQualityMetrics(
    val faceWidthPx: Int,
    val faceHeightPx: Int,
    val frameWidthPx: Int,
    val frameHeightPx: Int,
    val pitchDeg: Float,
    val yawDeg: Float,
    /** Laplacian variance over the gray face crop. */
    val blurVariance: Float,
)

data class FaceQualityVerdict(
    val accepted: Boolean,
    /** 0..1 composite quality (size, pose, sharpness). */
    val qualityScore: Float,
    val reason: String,
)

/** Named (or unnamed) voice utterance ready for fusion and logging. */
data class VoiceObservation(
    /** Repo match at >= 0.75 similarity, else null. */
    val memberId: String?,
    /** Diarizer cluster label, always present. */
    val clusterLabel: String,
    /** Best repo match similarity (0 when unmatched). */
    val similarity: Float,
    val sourceType: AudioSourceType,
    val sourceConfidence: Float,
    val vadPeakProb: Float,
    val startMs: Long,
    val endMs: Long,
    /** L2-normalized embedding in the backend's native dim. */
    val embedding: FloatArray,
    val backend: EmbeddingBackend,
)

/**
 * Named (or unnamed) face sighting. The embedding stays host-local and is
 * never sent over the wire; only the match result is broadcast.
 */
data class FamilyFaceObservation(
    val trackId: Int,
    val memberId: String?,
    val similarity: Float,
    val qualityScore: Float,
    /** Normalized 0..1 box. */
    val boxLeft: Float,
    val boxTop: Float,
    val boxRight: Float,
    val boxBottom: Float,
    val timestampMs: Long,
    val embedding: FloatArray,
    val backend: EmbeddingBackend,
)

/** One diarized speaker turn. */
data class DiarizedTurn(
    val turnId: String,
    /** Global neural speaker label, e.g. "NEURAL_S1". */
    val speakerLabel: String,
    val startMs: Long,
    val endMs: Long,
    val embedding: FloatArray,
)
