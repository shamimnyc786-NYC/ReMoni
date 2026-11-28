package com.shamim.remotemonitor.neural

import android.content.Context
import com.shamim.remotemonitor.storage.AtomicFileOps
import java.io.File
import java.security.MessageDigest
import java.util.Locale

/**
 * Resolves optional ORT model packs under app `filesDir/ml` (never bundled).
 *
 * When a `<model>.sha256` sidecar is present next to `<model>.onnx`, verifies the SHA-256
 * digest before loading and quarantines corrupted/truncated model binaries into
 * `filesDir/ml/failed_healed/` so the runtime cleanly falls back to heuristic embeddings
 * rather than crashing native ORT initialization.
 */
object NeuralModelStore {
    const val SPEAKER_MODEL_FILE = "speaker_emb.onnx"
    const val FACE_MODEL_FILE = "face_arcface.onnx"
    private const val MIN_VALID_MODEL_BYTES = 1024L

    fun modelDir(context: Context): File =
        File(context.applicationContext.filesDir, "ml")

    fun speakerModelPath(context: Context): String? =
        resolveVerifiedModelPath(context, SPEAKER_MODEL_FILE)

    fun faceModelPath(context: Context): String? =
        resolveVerifiedModelPath(context, FACE_MODEL_FILE)

    private fun resolveVerifiedModelPath(context: Context, fileName: String): String? {
        val dir = modelDir(context)
        val modelFile = File(dir, fileName)
        if (!modelFile.isFile) return null
        if (modelFile.length() <= MIN_VALID_MODEL_BYTES) {
            AtomicFileOps.quarantine(
                baseDir = dir,
                artifactPrefix = "corrupt_model_${modelFile.nameWithoutExtension}",
                reason = "Truncated ONNX model file (${modelFile.length()} bytes <= $MIN_VALID_MODEL_BYTES)",
                diagnosticDetail = "file=${modelFile.name}, bytes=${modelFile.length()}",
                source = modelFile,
            )
            return null
        }
        val shaFile = File(dir, "$fileName.sha256")
        if (shaFile.isFile) {
            val expectedSha = runCatching {
                shaFile.readText(Charsets.UTF_8)
                    .trim()
                    .split(Regex("\\s+"))
                    .firstOrNull()
                    ?.lowercase(Locale.US)
                    .orEmpty()
            }.getOrDefault("")
            if (expectedSha.length == 64 && expectedSha.all { it in '0'..'9' || it in 'a'..'f' }) {
                val actualSha = runCatching { computeSha256(modelFile) }.getOrNull()
                if (actualSha == null || !actualSha.equals(expectedSha, ignoreCase = true)) {
                    AtomicFileOps.quarantine(
                        baseDir = dir,
                        artifactPrefix = "sha256_mismatch_${modelFile.nameWithoutExtension}",
                        reason = "ONNX model SHA-256 mismatch for $fileName",
                        diagnosticDetail = "expected=$expectedSha, actual=${actualSha ?: "io_error"}",
                        source = modelFile,
                    )
                    return null
                }
            }
        }
        return modelFile.absolutePath
    }

    private fun computeSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(16 * 1024)
        file.inputStream().use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
