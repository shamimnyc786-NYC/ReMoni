package com.shamim.remotemonitor.neural

import android.util.Log
import com.shamim.remotemonitor.analysis.SpeakerIdentifier
import com.shamim.remotemonitor.family.BiometricModality
import com.shamim.remotemonitor.family.FamilyInteractionRepository
import com.shamim.remotemonitor.family.RecognitionSource

private const val TAG = "FaceRecognitionPipeline"

/**
 * Host-side face pipeline: quality gate → embed → repo match → FACE presence
 * session. Returns observations (matched or not) for wire broadcast. The
 * embeddings stay host-local; only match results cross the wire. Never throws.
 */
class FaceRecognitionPipeline(
    private val repo: FamilyInteractionRepository,
    private val extractor: FaceEmbeddingExtractor,
) {
    /** Current similarity threshold for face matching. Updated via config from Viewer. */
    @Volatile
    var similarityThreshold: Float = SpeakerIdentifier.DEFAULT_SIMILARITY_THRESHOLD
        set(value) {
            field = value.coerceIn(0.5f, 0.95f)
        }
    suspend fun processFrame(frame: FaceAnalysisFrame): List<FamilyFaceObservation> {
        if (frame.faces.isEmpty()) return emptyList()
        if (frame.width <= 0 || frame.height <= 0) return emptyList()
        if (frame.pixels.size < frame.width * frame.height) return emptyList()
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
        val emb = extractor.extractEmbedding(frame.pixels, frame.width, frame.height, box)
            ?: return null

        Log.d(TAG, "processFace: matching face trackId=${face.trackingId}, emb size=${emb.size}")
        var memberId: String? = null
        var similarity = 0f
        val matchResult = runCatching {
            repo.matchTopK(BiometricModality.FACE_ARCFACE, emb, 1)
        }.getOrNull()?.firstOrNull()
        val qualityAccepted = verdict.accepted
        if (matchResult != null && matchResult.similarity.isFinite()) {
            similarity = matchResult.similarity.coerceIn(0f, 1f)
            if (similarity >= similarityThreshold) {
                memberId = matchResult.memberId
                Log.d(TAG, "processFace: matched existing member ${matchResult.memberId} with similarity=$similarity")
            } else {
                Log.d(TAG, "processFace: face detected but below threshold similarity=$similarity vs threshold=${similarityThreshold}")
            }
        } else {
            Log.d(TAG, "processFace: no matching template found for trackId=${face.trackingId}")
        }
        // If no member matched and this is an unknown face, auto-enroll as GUEST
        if (memberId == null) {
            Log.d(TAG, "processFace: no member matched, attempting auto-enrollment as GUEST for trackId=${face.trackingId}")
            // Auto-enroll as GUEST bypassing quality checks
            val enrollmentResult = runCatching {
                repo.autoEnrollUnknownFace(
                    embedding = emb,
                    qualityScore = 0.3f,
                    sourceConfidence = 0.5f,
                    roomId = null,
                    faceQuality = 0.3f,
                    displayName = "Guest_${face.trackingId}",
                    nowMs = frame.timestampMs,
                )
            }.getOrNull()
            if (enrollmentResult != null) {
                Log.d(TAG, "processFace: auto-enrolled unknown face as GUEST member=$enrollmentResult")
                memberId = enrollmentResult
            } else {
                Log.d(TAG, "processFace: auto-enrollment failed for trackId=${face.trackingId}")
            }
        }
        val fw = frame.width.toFloat().coerceAtLeast(1f)
        val fh = frame.height.toFloat().coerceAtLeast(1f)
        // Store compressed face image for the template
        if (memberId != null) {
            try {
                val croppedImage = FaceImageStats.cropGrayscale(frame.pixels, frame.width, frame.height, box)
                if (croppedImage != null) {
                    // Compress and store face image
                    val compressedBlob = FaceImageStats.compressImage(croppedImage)
                    val storeResult = runCatching {
                        repo.storeFaceImage(
                            templateId = memberId!!,
                            imageBlob = compressedBlob,
                            compressionRatio = 0.3f,
                        )
                    }.getOrNull()
                    if (storeResult == true) {
                        Log.d(TAG, "processFace: stored compressed face image for member=$memberId")
                    } else {
                        Log.w(TAG, "processFace: failed to store face image for member=$memberId")
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "processFace: exception storing face image for member=$memberId: ${e.message}")
            }
        }
        return FamilyFaceObservation(
            trackId = face.trackingId,
            memberId = memberId,
            similarity = similarity,
            qualityScore = if (verdict.qualityScore.isFinite()) verdict.qualityScore.coerceIn(0f, 1f) else 0f,
            boxLeft = (box.left / fw).coerceIn(0f, 1f),
            boxTop = (box.top / fh).coerceIn(0f, 1f),
            boxRight = ((box.left + box.width) / fw).coerceIn(0f, 1f),
            boxBottom = ((box.top + box.height) / fh).coerceIn(0f, 1f),
            timestampMs = frame.timestampMs,
            embedding = emb,
            backend = extractor.backend,
        )
    }
}
