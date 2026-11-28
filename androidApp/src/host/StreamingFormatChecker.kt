package com.shamim.remotemonitor.host

import android.graphics.ImageFormat
import android.graphics.PixelFormat
import android.media.Image
import com.google.mlkit.vision.common.InputImage
import java.nio.ByteBuffer

/**
 * High-performance zero-copy format checker and direct Luma/YUV extractor for ML & Motion pipelines.
 * Eliminates intermediate Bitmap allocations and GC churn before ML Kit / MotionAnalyzer processing.
 */
object StreamingFormatChecker {

    fun isSupportedYuvFormat(format: Int): Boolean {
        return format == ImageFormat.YUV_420_888 ||
            format == ImageFormat.NV21 ||
            format == ImageFormat.YV12 ||
            format == PixelFormat.RGBA_8888
    }

    /**
     * Creates a zero-copy ML Kit InputImage wrapping the given android.media.Image natively.
     */
    fun wrapInputImage(image: Image, rotationDegrees: Int = 0): InputImage {
        return InputImage.fromMediaImage(image, rotationDegrees)
    }

    /**
     * Directly samples a [gridWidth] x [gridHeight] Luma (Y) grid from [image] into preallocated [outLuma]
     * without creating any intermediate Bitmap objects.
     */
    fun extractLumaGridDirect(
        image: Image,
        gridWidth: Int = 64,
        gridHeight: Int = 48,
        outLuma: ByteArray
    ): Boolean {
        require(outLuma.size >= gridWidth * gridHeight) { "outLuma buffer size too small" }
        val width = image.width
        val height = image.height
        if (width <= 0 || height <= 0) return false

        val planes = image.planes
        if (planes.isEmpty()) return false

        val format = image.format
        val plane0 = planes[0]
        val buffer = plane0.buffer ?: return false

        return if (format == ImageFormat.YUV_420_888 || format == ImageFormat.NV21 || format == ImageFormat.YV12) {
            extractYuvLumaGrid(buffer, width, height, plane0.pixelStride.coerceAtLeast(1), plane0.rowStride, gridWidth, gridHeight, outLuma)
        } else {
            // RGBA_8888 or direct RGBA buffer
            extractRgbaLumaGrid(buffer, width, height, plane0.pixelStride.coerceAtLeast(4), plane0.rowStride, gridWidth, gridHeight, outLuma)
        }
    }

    /**
     * Samples Luma (Y) directly from Y plane buffer of YUV_420_888 / NV21 images.
     */
    fun extractYuvLumaGrid(
        yBuffer: ByteBuffer,
        width: Int,
        height: Int,
        pixelStride: Int,
        rowStride: Int,
        gridWidth: Int,
        gridHeight: Int,
        outLuma: ByteArray
    ): Boolean {
        val bufLimit = yBuffer.limit()
        var outIdx = 0
        val stepX = width.toFloat() / gridWidth
        val stepY = height.toFloat() / gridHeight

        for (gy in 0 until gridHeight) {
            val srcY = (gy * stepY).toInt().coerceIn(0, height - 1)
            val rowStart = srcY * rowStride
            for (gx in 0 until gridWidth) {
                val srcX = (gx * stepX).toInt().coerceIn(0, width - 1)
                val offset = rowStart + (srcX * pixelStride)
                val yVal = if (offset in 0 until bufLimit) {
                    yBuffer.get(offset).toInt() and 0xFF
                } else 0
                outLuma[outIdx++] = yVal.toByte()
            }
        }
        return true
    }

    /**
     * Computes Luma (Y = 0.299R + 0.587G + 0.114B) directly from RGBA_8888 plane buffer.
     */
    fun extractRgbaLumaGrid(
        rgbaBuffer: ByteBuffer,
        width: Int,
        height: Int,
        pixelStride: Int,
        rowStride: Int,
        gridWidth: Int,
        gridHeight: Int,
        outLuma: ByteArray
    ): Boolean {
        val bufLimit = rgbaBuffer.limit()
        var outIdx = 0
        val stepX = width.toFloat() / gridWidth
        val stepY = height.toFloat() / gridHeight

        for (gy in 0 until gridHeight) {
            val srcY = (gy * stepY).toInt().coerceIn(0, height - 1)
            val rowStart = srcY * rowStride
            for (gx in 0 until gridWidth) {
                val srcX = (gx * stepX).toInt().coerceIn(0, width - 1)
                val offset = rowStart + (srcX * pixelStride)
                val yLuma = if (offset + 2 < bufLimit) {
                    val r = rgbaBuffer.get(offset).toInt() and 0xFF
                    val g = rgbaBuffer.get(offset + 1).toInt() and 0xFF
                    val b = rgbaBuffer.get(offset + 2).toInt() and 0xFF
                    ((r * 77) + (g * 150) + (b * 29)) ushr 8
                } else 0
                outLuma[outIdx++] = yLuma.toByte()
            }
        }
        return true
    }
}
