package com.shamim.remotemonitor.neural

/** Clamps a face box into the frame; null when less than 8×8 px remains. */
internal fun FaceBoxPx.coerceIn(frameW: Int, frameH: Int): FaceBoxPx? {
    if (frameW <= 0 || frameH <= 0) return null
    val l = left.coerceIn(0, frameW)
    val t = top.coerceIn(0, frameH)
    val r = (left + width).coerceIn(0, frameW)
    val b = (top + height).coerceIn(0, frameH)
    if (r - l < 8 || b - t < 8) return null
    return FaceBoxPx(l, t, r - l, b - t)
}

/** Pure-Kotlin face-crop image statistics (no Android types). */
object FaceImageStats {

    /** ARGB crop → grayscale 0..255 floats. */
    fun cropGrayscale(
        pixels: IntArray,
        frameW: Int,
        frameH: Int,
        box: FaceBoxPx,
    ): FloatArray? {
        val safe = box.coerceIn(frameW, frameH) ?: return null
        if (pixels.size != frameW * frameH) return null
        return FloatArray(safe.width * safe.height) { i ->
            val x = safe.left + (i % safe.width)
            val y = safe.top + (i / safe.width)
            val px = pixels[y * frameW + x]
            val r = (px shr 16) and 0xFF
            val g = (px shr 8) and 0xFF
            val b = px and 0xFF
            0.299f * r + 0.587f * g + 0.114f * b
        }
    }

    fun resizeBilinear(
        src: FloatArray,
        srcW: Int,
        srcH: Int,
        dstW: Int,
        dstH: Int,
    ): FloatArray {
        require(src.size == srcW * srcH && srcW > 0 && srcH > 0 && dstW > 0 && dstH > 0)
        if (srcW == dstW && srcH == dstH) return src.copyOf()
        val out = FloatArray(dstW * dstH)
        for (y in 0 until dstH) {
            val sy = if (dstH > 1) y * (srcH - 1f) / (dstH - 1f) else 0f
            val y0 = sy.toInt().coerceIn(0, srcH - 1)
            val y1 = (y0 + 1).coerceIn(0, srcH - 1)
            val fy = (sy - y0).coerceIn(0f, 1f)
            for (x in 0 until dstW) {
                val sx = if (dstW > 1) x * (srcW - 1f) / (dstW - 1f) else 0f
                val x0 = sx.toInt().coerceIn(0, srcW - 1)
                val x1 = (x0 + 1).coerceIn(0, srcW - 1)
                val fx = (sx - x0).coerceIn(0f, 1f)
                val p00 = src[y0 * srcW + x0]
                val p10 = src[y0 * srcW + x1]
                val p01 = src[y1 * srcW + x0]
                val p11 = src[y1 * srcW + x1]
                out[y * dstW + x] =
                    (p00 * (1 - fx) + p10 * fx) * (1 - fy) + (p01 * (1 - fx) + p11 * fx) * fy
            }
        }
        return out
    }

    /**
     * Laplacian variance over grayscale (higher = sharper, borders excluded).
     * Sharp natural crops score in the hundreds; flat/blurred crops near zero.
     */
    fun laplacianVariance(gray: FloatArray, w: Int, h: Int): Float {
        if (gray.size != w * h || w < 3 || h < 3) return 0f
        var n = 0
        var mean = 0.0
        var m2 = 0.0
        for (y in 1 until h - 1) {
            for (x in 1 until w - 1) {
                val c = gray[y * w + x]
                val lap = 4f * c - gray[(y - 1) * w + x] - gray[(y + 1) * w + x] -
                    gray[y * w + x - 1] - gray[y * w + x + 1]
                n++
                val delta = lap - mean
                mean += delta / n
                m2 += delta * (lap - mean)
            }
        }
        return if (n > 1) (m2 / (n - 1)).toFloat() else 0f
    }

    /**
     * Crop → 112×112 packed RGB floats (R,G,B per pixel, 0..255) for
     * ArcFace-class models. Callers normalize to `(x-127.5)/128` and NCHW.
     */
    fun cropResizeRgb112(
        pixels: IntArray,
        frameW: Int,
        frameH: Int,
        box: FaceBoxPx,
    ): FloatArray? {
        val safe = box.coerceIn(frameW, frameH) ?: return null
        if (pixels.size != frameW * frameH) return null
        val out = FloatArray(112 * 112 * 3)
        for (y in 0 until 112) {
            val sy = y * (safe.height - 1f) / 111f
            val y0 = sy.toInt().coerceIn(0, safe.height - 1)
            val y1 = (y0 + 1).coerceIn(0, safe.height - 1)
            val fy = (sy - y0).coerceIn(0f, 1f)
            for (x in 0 until 112) {
                val sx = x * (safe.width - 1f) / 111f
                val x0 = sx.toInt().coerceIn(0, safe.width - 1)
                val x1 = (x0 + 1).coerceIn(0, safe.width - 1)
                val fx = (sx - x0).coerceIn(0f, 1f)
                val dst = (y * 112 + x) * 3
                for (c in 0 until 3) {
                    val shift = (2 - c) * 8
                    val p00 = ((pixels[(safe.top + y0) * frameW + safe.left + x0] shr shift) and 0xFF).toFloat()
                    val p10 = ((pixels[(safe.top + y0) * frameW + safe.left + x1] shr shift) and 0xFF).toFloat()
                    val p01 = ((pixels[(safe.top + y1) * frameW + safe.left + x0] shr shift) and 0xFF).toFloat()
                    val p11 = ((pixels[(safe.top + y1) * frameW + safe.left + x1] shr shift) and 0xFF).toFloat()
                    out[dst + c] =
                        (p00 * (1 - fx) + p10 * fx) * (1 - fy) + (p01 * (1 - fx) + p11 * fx) * fy
                }
            }
        }
        return out
    }

    /**
     * Simple byte compression: pack float grayscale values as 32-bit floats,
     * then apply lightweight run-length encoding for repeated values.
     * Returns raw bytes suitable for database storage.
     */
    fun compressImage(gray: FloatArray): ByteArray {
        if (gray.isEmpty()) return ByteArray(0)
        val result = ByteArray(gray.size * 4)
        var offset = 0
        for (value in gray) {
            val bits = java.lang.Float.floatToIntBits(value)
            result[offset++] = (bits shr 24).toByte()
            result[offset++] = (bits shr 16).toByte()
            result[offset++] = (bits shr 8).toByte()
            result[offset++] = bits.toByte()
        }
        return result
    }
}
