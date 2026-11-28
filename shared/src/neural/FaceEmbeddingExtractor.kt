package com.shamim.remotemonitor.neural

/**
 * Face embedding extractor. The DCT-hash fallback keeps the enroll→match loop
 * functional without neural weights; the ORT backend (ArcFace-class models)
 * takes over when weights are present. Outputs are always L2-normalized.
 */
interface FaceEmbeddingExtractor {
    val embeddingDim: Int
    val backend: EmbeddingBackend

    /**
     * Embeds the face at [face] from ARGB_8888 [pixels]. Null when the box is
     * degenerate or the crop carries no signal.
     */
    fun extractEmbedding(
        pixels: IntArray,
        width: Int,
        height: Int,
        face: FaceBoxPx,
    ): FloatArray?
}

/**
 * Weak but deterministic 64-D fallback: mean-subtracted 32×32 grayscale DCT,
 * top-left 8×8 coefficients, L2-normalized. Near-duplicate crops score high,
 * different faces score low — enough for pipeline tests and graceful running
 * without models, not a substitute for ArcFace accuracy.
 */
class DctFaceEmbedding : FaceEmbeddingExtractor {
    override val embeddingDim: Int = DIM
    override val backend: EmbeddingBackend = EmbeddingBackend.HEURISTIC

    override fun extractEmbedding(
        pixels: IntArray,
        width: Int,
        height: Int,
        face: FaceBoxPx,
    ): FloatArray? {
        if (width <= 0 || height <= 0 || pixels.size != width * height) return null
        val box = face.coerceIn(width, height) ?: return null
        val gray = FaceImageStats.cropGrayscale(pixels, width, height, box) ?: return null
        val small = FaceImageStats.resizeBilinear(gray, box.width, box.height, DCT_N, DCT_N)

        var mean = 0.0
        for (v in small) mean += v
        mean /= small.size
        for (i in small.indices) small[i] = (small[i] - mean).toFloat()

        val dct = dct2(small, DCT_N)
        val emb = FloatArray(DIM) { i ->
            val y = i / KEEP
            val x = i % KEEP
            dct[y * DCT_N + x].toFloat()
        }
        var norm = 0.0
        for (v in emb) norm += (v * v).toDouble()
        if (norm <= 1e-12) return null
        val inv = (1.0 / kotlin.math.sqrt(norm)).toFloat()
        for (i in emb.indices) emb[i] = emb[i] * inv
        return emb
    }

    private fun dct2(input: FloatArray, n: Int): DoubleArray {
        // Separable DCT-II: rows then columns.
        val tmp = DoubleArray(n * n)
        for (y in 0 until n) {
            for (u in 0 until n) {
                val cu = if (u == 0) SQRT_1_N else SQRT_2_N
                var sum = 0.0
                for (x in 0 until n) {
                    sum += input[y * n + x] * kotlin.math.cos(Math.PI * (2 * x + 1) * u / (2 * n))
                }
                tmp[y * n + u] = cu * sum
            }
        }
        val out = DoubleArray(n * n)
        for (u in 0 until n) {
            for (v in 0 until n) {
                val cv = if (v == 0) SQRT_1_N else SQRT_2_N
                var sum = 0.0
                for (y in 0 until n) {
                    sum += tmp[y * n + u] * kotlin.math.cos(Math.PI * (2 * y + 1) * v / (2 * n))
                }
                out[v * n + u] = cv * sum
            }
        }
        return out
    }

    companion object {
        const val DIM = 64
        private const val DCT_N = 32
        private const val KEEP = 8
        private const val SQRT_1_N = 0.17677669529663687 // sqrt(1/32)
        private const val SQRT_2_N = 0.25 // sqrt(2/32)
    }
}
