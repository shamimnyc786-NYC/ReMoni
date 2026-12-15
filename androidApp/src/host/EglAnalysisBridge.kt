package com.shamim.remotemonitor.host

import android.graphics.Bitmap
import android.graphics.Rect
import android.media.Image
import androidx.core.graphics.createBitmap
import com.google.mlkit.vision.common.InputImage
import kotlin.math.roundToInt

data class NormalizedRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
)

/**
 * Bridges CameraEglPipeline's throttled RGBA_8888 ImageReader into SceneVisionAnalyzer
 * with zero-skew Exynos/Mali rowStride handling and exact coordinate projection for
 * Viewer's MotionHudCanvasOverlay.
 */
data class RgbaInputImageResult(val inputImage: InputImage, val bitmap: Bitmap)

class EglAnalysisBridge {
    private var cleanBitmap: Bitmap? = null
    private var tightlyPackedBuffer: java.nio.ByteBuffer? = null
    private var scratchRowArray: ByteArray? = null

    /**
     * Converts an RGBA_8888 Image from CameraEglPipeline into a tightly packed ARGB_8888 Bitmap
     * suitable for InputImage.fromBitmap(bitmap, 0). Caller MUST invoke releaseGate() in finally.
     */
    fun rgbaImageToInputImage(image: Image): RgbaInputImageResult {
        val width = image.width
        val height = image.height
        val plane = image.planes[0]
        val buffer = plane.buffer.apply { rewind() }
        val pixelStride = plane.pixelStride.coerceAtLeast(4)
        val rowStride = plane.rowStride
        val activeRowBytes = width * pixelStride
        val rowPaddingBytes = rowStride - activeRowBytes

        val target = obtainBitmap(cleanBitmap, width, height).also { cleanBitmap = it }
        if (rowPaddingBytes <= 0) {
            target.copyPixelsFromBuffer(buffer)
        } else {
            // Exynos/Mali GPU row alignment: copy each active row into a tightly packed buffer
            // without assuming the final row includes trailing padding bytes.
            val totalPackedBytes = activeRowBytes * height
            val packed = tightlyPackedBuffer
                ?.takeIf { it.capacity() >= totalPackedBytes }
                ?: java.nio.ByteBuffer.allocateDirect(totalPackedBytes).also { tightlyPackedBuffer = it }
            packed.clear()
            val rowScratch = scratchRowArray
                ?.takeIf { it.size >= activeRowBytes }
                ?: ByteArray(activeRowBytes).also { scratchRowArray = it }
            val bufLimit = buffer.limit()
            for (y in 0 until height) {
                val rowStart = y * rowStride
                val available = (bufLimit - rowStart).coerceIn(0, activeRowBytes)
                if (available > 0) {
                    buffer.position(rowStart)
                    buffer[rowScratch, 0, available]
                    if (available < activeRowBytes) {
                        rowScratch.fill(0, available, activeRowBytes)
                    }
                } else {
                    rowScratch.fill(0)
                }
                packed.put(rowScratch)
            }
            packed.flip()
            target.copyPixelsFromBuffer(packed)
        }

        // Rotation is 0 because CameraEglPipeline already applied orientation + mirror transforms
        return RgbaInputImageResult(InputImage.fromBitmap(target, 0), target)
    }

    fun release() {
        cleanBitmap?.recycle()
        cleanBitmap = null
        tightlyPackedBuffer = null
        scratchRowArray = null
    }

    private fun obtainBitmap(existing: Bitmap?, w: Int, h: Int): Bitmap {
        if ((existing != null) && !existing.isRecycled && (existing.width == w) && (existing.height == h)) {
            return existing
        }
        existing?.recycle()
        return createBitmap(w, h)
    }

    companion object {
        /**
         * Computes even-pixel analysis dimensions matching the encoder's aspect ratio
         * so CameraEglPipeline applies identical center-crop to both surfaces.
         */
data class AnalysisDimensions(val analysisW: Int, val analysisH: Int)

        fun computeMatchedAnalysisSize(
            encoderWidth: Int,
            encoderHeight: Int,
            maxWidth: Int = 480,
        ): AnalysisDimensions {
            val maxDim = maxWidth.coerceAtLeast(160)
            val encW = encoderWidth.coerceAtLeast(1)
            val encH = encoderHeight.coerceAtLeast(1)
            return if (encW >= encH) {
                val w = maxDim and -2
                val rawH = ((w.toFloat() * encH) / encW).roundToInt()
                val h = rawH.coerceIn(120, maxDim) and -2
                AnalysisDimensions(w, h)
            } else {
                val h = maxDim and -2
                val rawW = ((h.toFloat() * encW) / encH).roundToInt()
                val w = rawW.coerceIn(120, maxDim) and -2
                AnalysisDimensions(w, h)
            }
        }

        /**
         * Maps an ML Kit bounding box (in analysis pixel coordinates) into normalized [0f..1f]
         * coordinates of the encoded video frame, compensating for any aspect-ratio delta
         * between analysisWidth x analysisHeight and encoderWidth x encoderHeight.
         */
        fun mapAnalysisBoxToNormalized(
            box: Rect,
            analysisWidth: Int,
            analysisHeight: Int,
            encoderWidth: Int,
            encoderHeight: Int,
        ): NormalizedRect = mapAnalysisBoxToNormalized(
            left = box.left.toFloat(),
            top = box.top.toFloat(),
            right = box.right.toFloat(),
            bottom = box.bottom.toFloat(),
            analysisWidth = analysisWidth,
            analysisHeight = analysisHeight,
            encoderWidth = encoderWidth,
            encoderHeight = encoderHeight,
        )

        fun mapAnalysisBoxToNormalized(
            left: Float,
            top: Float,
            right: Float,
            bottom: Float,
            analysisWidth: Int,
            analysisHeight: Int,
            encoderWidth: Int,
            encoderHeight: Int,
        ): NormalizedRect {
            val aW = analysisWidth.coerceAtLeast(1).toFloat()
            val aH = analysisHeight.coerceAtLeast(1).toFloat()
            var nx1 = left / aW
            var ny1 = top / aH
            var nx2 = right / aW
            var ny2 = bottom / aH

            val analysisAspect = aW / aH
            val encoderAspect = encoderWidth.coerceAtLeast(1).toFloat() / encoderHeight.coerceAtLeast(1).toFloat()

            // When both surfaces center-crop the same camera stream with slightly different aspect ratios:
            if (kotlin.math.abs(analysisAspect - encoderAspect) > 0.01f) {
                if (analysisAspect < encoderAspect) {
                    // Analysis cropped horizontally narrower than encoder -> map inside encoder X span
                    val visibleFractionX = analysisAspect / encoderAspect
                    val padX = (1f - visibleFractionX) * 0.5f
                    nx1 = padX + (nx1 * visibleFractionX)
                    nx2 = padX + (nx2 * visibleFractionX)
                } else {
                    // Analysis cropped vertically shorter than encoder -> map inside encoder Y span
                    val visibleFractionY = encoderAspect / analysisAspect
                    val padY = (1f - visibleFractionY) * 0.5f
                    ny1 = padY + (ny1 * visibleFractionY)
                    ny2 = padY + (ny2 * visibleFractionY)
                }
            }

            return NormalizedRect(
                left = nx1.coerceIn(0f, 1f),
                top = ny1.coerceIn(0f, 1f),
                right = nx2.coerceIn(0f, 1f),
                bottom = ny2.coerceIn(0f, 1f),
            )
        }
    }
}
