package com.example.remotemonitor.host

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import androidx.core.graphics.createBitmap
import com.example.remotemonitor.protocol.StreamQuality
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlin.math.roundToInt

class ScreenCaptureManager(
    context: Context,
    private val onFrame: (ByteArray) -> Unit,
    private val onStopped: (String) -> Unit,
) {
    private val appContext = context.applicationContext
    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var handlerThread: HandlerThread? = null
    private var lastFrameElapsedMs = 0L
    private var packedRowBuffer: ByteArray? = null
    private var consecutiveOomErrors = 0

    @Volatile
    private var streamQuality: StreamQuality = StreamQuality.MEDIUM

    @Volatile
    var isCapturing: Boolean = false
        private set

    fun setQuality(quality: StreamQuality) {
        streamQuality = quality
    }

    fun start(resultCode: Int, data: Intent): Boolean {
        stop(notify = false)
        val manager = appContext.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
            ?: return false
        val projection = runCatching { manager.getMediaProjection(resultCode, data) }.getOrNull()
            ?: return false

        val metrics = appContext.resources.displayMetrics
        val srcWidth = metrics.widthPixels.coerceAtLeast(360)
        val srcHeight = metrics.heightPixels.coerceAtLeast(640)
        val maxWidth = streamQuality.screenMaxWidth
        val scale = (maxWidth.toFloat() / srcWidth.toFloat()).coerceAtMost(1f)
        val captureWidth = ((srcWidth * scale).roundToInt() and 0xFFFE).coerceAtLeast(240)
        val captureHeight = ((srcHeight * scale).roundToInt() and 0xFFFE).coerceAtLeast(240)

        val thread = HandlerThread("RemoteMonitorScreenCapture").apply { start() }
        val handler = Handler(thread.looper)

        val callback = object : MediaProjection.Callback() {
            override fun onStop() {
                stop(notify = true, reason = "Screen share stopped by system")
            }
        }
        // Mandatory on Android 14+ before createVirtualDisplay().
        projection.registerCallback(callback, handler)

        val reader = ImageReader.newInstance(captureWidth, captureHeight, PixelFormat.RGBA_8888, 2)
        reader.setOnImageAvailableListener({ imgReader ->
            val image = runCatching { imgReader.acquireLatestImage() }.getOrNull()
                ?: return@setOnImageAvailableListener
            var frameBitmap: Bitmap? = null
            try {
                val quality = streamQuality
                val now = SystemClock.elapsedRealtime()
                if (now - lastFrameElapsedMs < quality.screenIntervalMs) return@setOnImageAvailableListener
                lastFrameElapsedMs = now

                val plane = image.planes.firstOrNull() ?: return@setOnImageAvailableListener
                val buffer = plane.buffer
                val pixelStride = plane.pixelStride
                val rowStride = plane.rowStride
                if (pixelStride <= 0 || rowStride <= 0) return@setOnImageAvailableListener

                val imgW = image.width.coerceAtLeast(1)
                val imgH = image.height.coerceAtLeast(1)
                val rowBytes = imgW * pixelStride
                val requiredBytes = (imgH - 1) * rowStride + rowBytes
                if (rowStride < rowBytes || buffer.remaining() < requiredBytes) {
                    return@setOnImageAvailableListener
                }

                frameBitmap = if (rowStride == rowBytes) {
                    createBitmap(imgW, imgH).apply { copyPixelsFromBuffer(buffer) }
                } else {
                    val packedSize = rowBytes * imgH
                    val reusable = packedRowBuffer?.takeIf { it.size == packedSize }
                        ?: ByteArray(packedSize).also { packedRowBuffer = it }
                    val packed = packRgbaRows(
                        buffer = buffer,
                        width = imgW,
                        height = imgH,
                        pixelStride = pixelStride,
                        rowStride = rowStride,
                        destination = reusable,
                    ) ?: return@setOnImageAvailableListener
                    createBitmap(imgW, imgH).apply {
                        copyPixelsFromBuffer(ByteBuffer.wrap(packed))
                    }
                }

                val out = ByteArrayOutputStream(36 * 1024)
                frameBitmap.compress(Bitmap.CompressFormat.JPEG, quality.jpegQuality, out)
                onFrame(out.toByteArray())
                consecutiveOomErrors = 0
            } catch (oom: OutOfMemoryError) {
                consecutiveOomErrors++
                Log.w(TAG, "Screen capture OOM ($consecutiveOomErrors): ${oom.message}")
                if (consecutiveOomErrors >= MAX_CONSECUTIVE_OOM) {
                    // Cannot auto-restart: MediaProjection needs fresh user consent, so
                    // stop with a reason instead of wedging the capture loop.
                    stop(notify = true, reason = "Screen share stopped (low memory)")
                }
            } catch (_: Exception) {
                // Ignore transient capture errors on orientation change.
            } finally {
                runCatching { frameBitmap?.recycle() }
                runCatching { image.close() }
            }
        }, handler)

        val display = runCatching {
            projection.createVirtualDisplay(
                "RemoteMonitorScreen",
                captureWidth,
                captureHeight,
                metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                handler,
            )
        }.getOrNull()

        if (display == null) {
            runCatching { reader.close() }
            runCatching { projection.stop() }
            runCatching { thread.quitSafely() }
            return false
        }

        mediaProjection = projection
        imageReader = reader
        virtualDisplay = display
        handlerThread = thread
        isCapturing = true
        return true
    }

    fun stop(notify: Boolean = true, reason: String = "Screen share stopped") {
        val wasCapturing = isCapturing
        isCapturing = false
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { imageReader?.close() }
        imageReader = null
        runCatching { mediaProjection?.stop() }
        mediaProjection = null
        runCatching { handlerThread?.quitSafely() }
        handlerThread = null
        packedRowBuffer = null
        if (notify && wasCapturing) {
            onStopped(reason)
        }
    }

    internal companion object {
        private const val TAG = "RemoteMonitorHost"
        private const val MAX_CONSECUTIVE_OOM = 3
        /**
         * Copies an RGBA_8888 [ImageReader] plane with arbitrary GPU [rowStride] padding into a
         * tightly packed `width * height * pixelStride` byte array. Handles buffers that omit
         * trailing padding after the final row (`(height - 1) * rowStride + width * pixelStride`).
         */
        internal fun packRgbaRows(
            buffer: ByteBuffer,
            width: Int,
            height: Int,
            pixelStride: Int,
            rowStride: Int,
            destination: ByteArray? = null,
        ): ByteArray? {
            if (width <= 0 || height <= 0 || pixelStride <= 0) return null
            val rowBytes = width * pixelStride
            if (rowStride < rowBytes) return null
            val requiredBytes = (height - 1) * rowStride + rowBytes
            if (buffer.remaining() < requiredBytes) return null

            val totalBytes = rowBytes * height
            val out = if (destination != null && destination.size == totalBytes) {
                destination
            } else {
                ByteArray(totalBytes)
            }
            val basePos = buffer.position()
            for (row in 0 until height) {
                buffer.position(basePos + row * rowStride)
                buffer.get(out, row * rowBytes, rowBytes)
            }
            buffer.position(basePos)
            return out
        }
    }
}
