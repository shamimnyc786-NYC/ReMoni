package com.shamim.remotemonitor.neural

import com.shamim.remotemonitor.analysis.SpeakerIdentifier
import com.shamim.remotemonitor.family.BiometricModality
import com.shamim.remotemonitor.family.FamilyInteractionRepository
import com.shamim.remotemonitor.family.RecognitionSource

/**
 * Host-side face pipeline: quality gate → embed → repo match → FACE presence
 * session. Returns observations (matched or not) for wire broadcast. The
 * embeddings stay host-local; only match results cross the wire. Never throws.
 */
class FaceRecognitionPipeline(
    private val repo: FamilyInteractionRepository,
    private val extractor: FaceEmbeddingExtractor,
) {
    suspend fun processFrame(frame: FaceAnalysisFrame): List<FamilyFaceObservation> {
        if (frame.faces.isEmpty()) return emptyList()
        if (frame.width <= 0 || frame.height <= 0) return emptyList()
        if (frame.pixels.size != frame.width * frame.height) return emptyList()
        val out = ArrayList<FamilyFaceObservation>(frame.faces.size)
        for (face in frame.faces) {
            val obs = runCatching { processFace(frame, face) }.getOrNull() ?: continue
            out.add(obs)
            if (obs.memberId != null) {
                runCatching {
                    repo.openSession(
                        memberId = obs.memberId,
                        recognitionSource = RecognitionSource.FACE,
                        confidence = obs.similarity,
                        nowMs = frame.timestampMs,
                    )
                }
            }
        }
        return out
    }

    private suspend fun processFace(
        frame: FaceAnalysisFrame,
        face: AnalyzedFace,
    ): FamilyFaceObservation? {
        val box = face.box.coerceIn(frame.width, frame.height) ?: return null
        val gray = FaceImageStats.cropGrayscale(frame.pixels, frame.width, frame.height, box)
            ?: return null
        val blur = FaceImageStats.laplacianVariance(gray, box.width, box.height)
        val verdict = FaceQualityGate.assess(
            FaceQualityMetrics(
                faceWidthPx = box.width,
                faceHeightPx = box.height,
                frameWidthPx = frame.width,
                frameHeightPx = frame.height,
                pitchDeg = face.pitchDeg,
                yawDeg = face.yawDeg,
                blurVariance = blur,
            ),
        )
        if (!verdict.accepted) return null
        val emb = extractor.extractEmbedding(frame.pixels, frame.width, frame.height, box)
            ?: return null

        var memberId: String? = null
        var similarity = 0f
        val best = runCatching {
            repo.matchTopK(BiometricModality.FACE_ARCFACE, emb, 1)
        }.getOrNull()?.firstOrNull()
        if (best != null) {
            similarity = best.similarity
            if (similarity >= SpeakerIdentifier.DEFAULT_SIMILARITY_THRESHOLD) {
                memberId = best.memberId
            }
        }
        val fw = frame.width.toFloat()
        val fh = frame.height.toFloat()
        return FamilyFaceObservation(
            trackId = face.trackingId,
            memberId = memberId,
            similarity = similarity,
            qualityScore = verdict.qualityScore,
            boxLeft = box.left / fw,
            boxTop = box.top / fh,
            boxRight = (box.left + box.width) / fw,
            boxBottom = (box.top + box.height) / fh,
            timestampMs = frame.timestampMs,
            embedding = emb,
            backend = extractor.backend,
        )
    }
}
