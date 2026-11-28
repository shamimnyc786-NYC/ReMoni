package com.shamim.remotemonitor.neural

import ai.onnxruntime.NodeInfo
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context

/**
 * ArcFace-class face embeddings via ORT Mobile. Input is 112×112 RGB NCHW
 * normalized to `(x-127.5)/128`; the output dim is read from model metadata.
 * Null-safe: [createIfAvailable] returns null when weights are absent and
 * callers use the DCT fallback instead.
 */
class OrtFaceBackend private constructor(
    private val session: OrtSession,
    private val inputName: String,
    override val embeddingDim: Int,
) : FaceEmbeddingExtractor {
    override val backend: EmbeddingBackend = EmbeddingBackend.NEURAL_ORT

    override fun extractEmbedding(
        pixels: IntArray,
        width: Int,
        height: Int,
        face: FaceBoxPx,
    ): FloatArray? {
        val box = face.coerceIn(width, height) ?: return null
        val rgb = FaceImageStats.cropResizeRgb112(pixels, width, height, box) ?: return null
        val input = FloatArray(3 * 112 * 112)
        for (i in 0 until 112 * 112) {
            for (c in 0 until 3) {
                input[c * 112 * 112 + i] = (rgb[i * 3 + c] - 127.5f) / 128f
            }
        }
        val out = OrtSessionManager.runFloatModel(
            session = session,
            inputName = inputName,
            inputData = input,
            inputShape = longArrayOf(1, 3, 112, 112),
        ) ?: return null
        val vec = out.firstOrNull() ?: return null
        if (vec.size != embeddingDim) return null
        return l2normalizedOrNull(vec)
    }

    companion object {
        fun createIfAvailable(context: Context): OrtFaceBackend? {
            val path = NeuralModelStore.faceModelPath(context) ?: return null
            val session = OrtSessionManager.loadModel(path) ?: return null
            return runCatching {
                val inputName = session.inputNames.first()
                val dim = embeddingDimFrom(session) ?: return null
                OrtFaceBackend(session, inputName, dim)
            }.getOrNull()
        }

        private fun embeddingDimFrom(session: OrtSession): Int? {
            val node: NodeInfo = session.outputInfo.values.firstOrNull() ?: return null
            val shape = (node.info as? TensorInfo)?.shape ?: return null
            if (shape.size != 2 || shape[1] <= 0) return null
            return shape[1].toInt()
        }

        private fun l2normalizedOrNull(vec: FloatArray): FloatArray? {
            var sum = 0.0
            for (v in vec) sum += (v * v).toDouble()
            if (sum <= 0.0) return null
            val inv = (1.0 / kotlin.math.sqrt(sum)).toFloat()
            if (!inv.isFinite()) return null
            return FloatArray(vec.size) { vec[it] * inv }
        }
    }
}
