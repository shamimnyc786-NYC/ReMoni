package com.example.remotemonitor.viewer

import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Build
import android.util.Log
import androidx.core.graphics.createBitmap
import com.example.remotemonitor.protocol.H264AccessUnit
import com.example.remotemonitor.protocol.WireCodec

/**
 * Hardware-accelerated H.264 (`video/avc`) decoder for Galaxy S22 Ultra (`:viewerApp`).
 *
 * Decodes [H264AccessUnit] frames received over `FrameType.CAMERA_H264` using Android's
 * hardware `MediaCodec` (`COLOR_FormatYUV420Flexible`) and converts each decoded YUV_420_888
 * frame into an `ARGB_8888` [Bitmap] so the viewer's existing Compose pinch-to-zoom, 90° rotation,
 * fullscreen HUD, ML Kit motion overlay, and JPEG snapshot pipelines work seamlessly.
 */
class H264HardwareDecoder {
    private var codec: MediaCodec? = null
    private var configuredWidth: Int = 0
    private var configuredHeight: Int = 0
    private var awaitingKeyFrame: Boolean = true
    private var lastCsd: ByteArray? = null
    private var reusableArgb: IntArray = IntArray(0)
    private val bufferInfo = MediaCodec.BufferInfo()

    @Synchronized
    fun decodePacket(payload: ByteArray): Bitmap? {
        val unit = WireCodec.decodeH264AccessUnit(payload) ?: return null
        if (unit.data.isEmpty()) return null

        val targetW = unit.width.coerceIn(16, 4096)
        val targetH = unit.height.coerceIn(16, 4096)

        if (unit.isCodecConfig) {
            lastCsd = unit.data.copyOf()
        }

        val needsReconfigure = (codec == null) ||
            (targetW != configuredWidth) ||
            (targetH != configuredHeight)
        if (needsReconfigure) {
            if (!configure(targetW, targetH)) {
                return null
            }
            // If we already cached CSD for a stream that just resized or restarted, submit it
            // only if the incoming unit itself isn't already a codec config packet.
            val cached = lastCsd
            if (cached != null && !unit.isCodecConfig && !unit.isKeyFrame) {
                queueInput(cached, 0L, MediaCodec.BUFFER_FLAG_CODEC_CONFIG)
            }
        }

        if (awaitingKeyFrame && !unit.isCodecConfig && !unit.isKeyFrame) {
            return null
        }

        val flags = when {
            unit.isCodecConfig -> MediaCodec.BUFFER_FLAG_CODEC_CONFIG
            unit.isKeyFrame -> MediaCodec.BUFFER_FLAG_KEY_FRAME
            else -> 0
        }

        return try {
            if (!queueInput(unit.data, unit.ptsUs.coerceAtLeast(0L), flags)) {
                return null
            }
            if (unit.isKeyFrame) {
                awaitingKeyFrame = false
            }
            drainLatestBitmap()
        } catch (t: Throwable) {
            Log.w(TAG, "H.264 decode error (${targetW}x${targetH}); resetting decoder: ${t.message}")
            releaseInternal()
            null
        }
    }

    @Synchronized
    fun reset() {
        awaitingKeyFrame = true
        val active = codec ?: return
        runCatching { active.flush() }.onFailure {
            Log.w(TAG, "H.264 flush failed; releasing decoder: ${it.message}")
            releaseInternal()
        }
    }

    @Synchronized
    fun release() {
        releaseInternal()
        lastCsd = null
        reusableArgb = IntArray(0)
    }

    private fun configure(width: Int, height: Int): Boolean {
        releaseInternal()
        return try {
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                setInteger(
                    MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible,
                )
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, (width * height).coerceAtLeast(256 * 1024))
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                }
            }
            val decoder = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            decoder.configure(format, null, null, 0)
            decoder.start()
            codec = decoder
            configuredWidth = width
            configuredHeight = height
            awaitingKeyFrame = true
            Log.i(TAG, "H.264 HW decoder ready: ${width}x${height}")
            true
        } catch (t: Throwable) {
            Log.w(TAG, "H.264 HW decoder init failed (${width}x${height}): ${t.message}")
            releaseInternal()
            false
        }
    }

    private fun queueInput(data: ByteArray, ptsUs: Long, flags: Int): Boolean {
        val active = codec ?: return false
        val inIndex = active.dequeueInputBuffer(INPUT_TIMEOUT_US)
        if (inIndex < 0) return false
        val inputBuf = active.getInputBuffer(inIndex) ?: return false
        inputBuf.clear()
        if (data.size > inputBuf.capacity()) {
            Log.w(TAG, "H.264 packet (${data.size}B) exceeds decoder input capacity (${inputBuf.capacity()}B)")
            active.queueInputBuffer(inIndex, 0, 0, ptsUs, 0)
            return false
        }
        inputBuf.put(data)
        active.queueInputBuffer(inIndex, 0, data.size, ptsUs, flags)
        return true
    }

    private fun drainLatestBitmap(): Bitmap? {
        val active = codec ?: return null
        var latestBitmap: Bitmap? = null
        for (attempt in 0 until 8) {
            val timeoutUs = if (attempt == 0) FIRST_OUTPUT_TIMEOUT_US else 0L
            val outIndex = active.dequeueOutputBuffer(bufferInfo, timeoutUs)
            when {
                outIndex >= 0 -> {
                    val hasFrame = (bufferInfo.size > 0) &&
                        ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0)
                    var outputImage: Image? = null
                    try {
                        if (hasFrame) {
                            outputImage = active.getOutputImage(outIndex)
                            if (outputImage != null) {
                                latestBitmap = yuvImageToBitmap(outputImage) ?: latestBitmap
                            }
                        }
                    } finally {
                        runCatching { outputImage?.close() }
                        active.releaseOutputBuffer(outIndex, false)
                    }
                }
                outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    Log.d(TAG, "H.264 decoder output format changed: ${active.outputFormat}")
                }
                outIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (latestBitmap != null || attempt >= 1) break
                }
                else -> break
            }
        }
        return latestBitmap
    }

    private fun yuvImageToBitmap(image: Image): Bitmap? {
        if (image.format != ImageFormat.YUV_420_888 &&
            image.format != ImageFormat.NV21 &&
            image.format != ImageFormat.YV12
        ) {
            return null
        }
        val crop = image.cropRect
        val width = crop.width().coerceAtLeast(1)
        val height = crop.height().coerceAtLeast(1)
        if (width * height > 8_000_000) return null

        val planes = image.planes
        if (planes.size < 3) return null

        val yPlane = planes[0]
        val uPlane = planes[1]
        val vPlane = planes[2]

        val yBuf = yPlane.buffer
        val uBuf = uPlane.buffer
        val vBuf = vPlane.buffer

        val yRowStride = yPlane.rowStride
        val yPixelStride = yPlane.pixelStride
        val uRowStride = uPlane.rowStride
        val uPixelStride = uPlane.pixelStride
        val vRowStride = vPlane.rowStride
        val vPixelStride = vPlane.pixelStride

        val pixelCount = width * height
        if (reusableArgb.size < pixelCount) {
            reusableArgb = IntArray(pixelCount)
        }
        val argb = reusableArgb

        val cropLeft = crop.left
        val cropTop = crop.top
        val yLimit = yBuf.limit()
        val uLimit = uBuf.limit()
        val vLimit = vBuf.limit()

        var outPos = 0
        for (row in 0 until height) {
            val srcY = cropTop + row
            val yRowOffset = srcY * yRowStride
            val uvRow = srcY shr 1
            val uRowOffset = uvRow * uRowStride
            val vRowOffset = uvRow * vRowStride
            for (col in 0 until width) {
                val srcX = cropLeft + col
                val yIdx = yRowOffset + srcX * yPixelStride
                val uvCol = srcX shr 1
                val uIdx = uRowOffset + uvCol * uPixelStride
                val vIdx = vRowOffset + uvCol * vPixelStride

                val yVal = if (yIdx in 0 until yLimit) (yBuf.get(yIdx).toInt() and 0xFF) else 0
                val uVal = if (uIdx in 0 until uLimit) (uBuf.get(uIdx).toInt() and 0xFF) - 128 else 0
                val vVal = if (vIdx in 0 until vLimit) (vBuf.get(vIdx).toInt() and 0xFF) - 128 else 0

                val c = (yVal - 16).coerceAtLeast(0)
                val r = ((298 * c + 409 * vVal + 128) shr 8).coerceIn(0, 255)
                val g = ((298 * c - 100 * uVal - 208 * vVal + 128) shr 8).coerceIn(0, 255)
                val b = ((298 * c + 516 * uVal + 128) shr 8).coerceIn(0, 255)

                argb[outPos++] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }

        val bitmap = createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.setPixels(argb, 0, width, 0, 0, width, height)
        return bitmap
    }

    private fun releaseInternal() {
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        codec = null
        configuredWidth = 0
        configuredHeight = 0
        awaitingKeyFrame = true
    }

    companion object {
        private const val TAG = "H264HwDecoder"
        private const val INPUT_TIMEOUT_US = 8_000L
        private const val FIRST_OUTPUT_TIMEOUT_US = 12_000L
    }
}
