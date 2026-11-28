package com.shamim.remotemonitor.neural

import ai.onnxruntime.NodeInfo
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context

/**
 * Wespeaker-class speaker embeddings via ORT Mobile. Input is 80-D log-mel
 * frames `[1, frames, 80]`; the output embedding dim is read from model
 * metadata so any compatible checkpoint works. Null-safe: [createIfAvailable]
 * returns null when weights are absent and callers use the heuristic instead.
 */
class OrtSpeakerBackend private constructor(
    private val session: OrtSession,
    private val inputName: String,
    override val embeddingDim: Int,
) : SpeakerEmbeddingExtractor {
    override val backend: EmbeddingBackend = EmbeddingBackend.NEURAL_ORT

    override fun extractEmbedding(samples: ShortArray, sampleRate: Int): FloatArray? {
        if (sampleRate <= 0 || samples.size < sampleRate / 2) return null
        val mel = MelFilterbank.computeLogMel(samples, sampleRate)
        if (mel.isEmpty()) return null
        val flat = FloatArray(mel.size * MelFilterbank.NUM_MELS)
        for (f in mel.indices) {
            mel[f].copyInto(flat, f * MelFilterbank.NUM_MELS)
        }
        val out = OrtSessionManager.runFloatModel(
            session = session,
            inputName = inputName,
            inputData = flat,
            inputShape = longArrayOf(1, mel.size.toLong(), MelFilterbank.NUM_MELS.toLong()),
        ) ?: return null
        val vec = out.firstOrNull() ?: return null
        if (vec.size != embeddingDim) return null
        return l2normalizedOrNull(vec)
    }

    companion object {
        fun createIfAvailable(context: Context): OrtSpeakerBackend? {
            val path = NeuralModelStore.speakerModelPath(context) ?: return null
            val session = OrtSessionManager.loadModel(path) ?: return null
            return runCatching {
                val inputName = session.inputNames.first()
                val dim = embeddingDimFrom(session) ?: return null
                OrtSpeakerBackend(session, inputName, dim)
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
