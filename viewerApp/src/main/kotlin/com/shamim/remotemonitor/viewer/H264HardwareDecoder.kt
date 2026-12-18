package com.shamim.remotemonitor.viewer

import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.util.Log
import androidx.core.graphics.createBitmap
import com.shamim.remotemonitor.protocol.H264AccessUnit
import com.shamim.remotemonitor.protocol.WireCodec
import java.util.Locale

/**
 * Hardware-accelerated H.264 (`video/avc`) decoder for `:viewerApp` with automatic software
 * (`c2.android.avc.decoder` / `OMX.google.h264.decoder`) fallback when the platform hardware
 * decoder fails (such as `c2.goldfish.h264.decoder` SELinux `memfd` denials on Android 17 x86_64
 * emulators).
 *
 * Decodes [H264AccessUnit] frames received over `FrameType.CAMERA_H264` using Android's
 * `MediaCodec` (`COLOR_FormatYUV420Flexible`) and converts each decoded YUV_420_888
 * frame into an `ARGB_8888` [Bitmap] so the viewer's existing Compose pinch-to-zoom, 90° rotation,
 * fullscreen HUD, ML Kit motion overlay, and JPEG snapshot pipelines work seamlessly.
 */
data class HardwareVideoDecoderDiagnostics(
    val configuredMimeType: String,
    val configuredWidth: Int,
    val configuredHeight: Int,
    val preferSoftwareCodec: Boolean,
    val awaitingKeyFrame: Boolean,
    val totalPacketsDecoded: Long,
    val totalFramesDropped: Long,
    val totalDecodeErrors: Long,
    val softwareFallbackCount: Int,
    val consecutiveSoftResets: Int = 0,
) {
    fun compactSummary(): String =
        "decoder=$configuredMimeType ${configuredWidth}x$configuredHeight sw=$preferSoftwareCodec " +
                "decoded=$totalPacketsDecoded dropped=$totalFramesDropped err=$totalDecodeErrors softResets=$consecutiveSoftResets"
}

class H264HardwareDecoder(
    private val onKeyFrameNeeded: () -> Unit = {},
) {
    private var codec: MediaCodec? = null
    private var configuredMimeType: String = ""
    private var configuredWidth: Int = 0
    private var configuredHeight: Int = 0
    private var awaitingKeyFrame: Boolean = true
    private var loggedFirstFrame: Boolean = false
    private var lastCsd: ByteArray? = null
    private var lastCsdMimeType: String = ""
    private var lastCsdWidth: Int = 0
    private var lastCsdHeight: Int = 0
    private var reusableArgb: IntArray = IntArray(0)
    private var reusableY: ByteArray = ByteArray(0)
    private var reusableU: ByteArray = ByteArray(0)
    private var reusableV: ByteArray = ByteArray(0)
    private val bufferInfo = MediaCodec.BufferInfo()
    private var preferSoftwareCodec: Boolean = isRunningOnEmulator()

    private var totalPacketsDecoded: Long = 0L
    private var totalFramesDropped: Long = 0L
    private var totalDecodeErrors: Long = 0L
    private var softwareFallbackCount: Int = 0
    private var consecutiveSoftResets: Int = 0

    @Synchronized
    fun activeCodecLabel(): String {
        val isHevc = configuredMimeType.equals(MediaFormat.MIMETYPE_VIDEO_HEVC, ignoreCase = true)
        val codecPrefix = if (isHevc) "HEVC" else "H.264"
        val modeSuffix = if (preferSoftwareCodec) "SW" else "HW"
        return "$codecPrefix $modeSuffix"
    }

    @Synchronized
    fun getDiagnostics(): HardwareVideoDecoderDiagnostics = HardwareVideoDecoderDiagnostics(
        configuredMimeType = configuredMimeType,
        configuredWidth = configuredWidth,
        configuredHeight = configuredHeight,
        preferSoftwareCodec = preferSoftwareCodec,
        awaitingKeyFrame = awaitingKeyFrame,
        totalPacketsDecoded = totalPacketsDecoded,
        totalFramesDropped = totalFramesDropped,
        totalDecodeErrors = totalDecodeErrors,
        softwareFallbackCount = softwareFallbackCount,
        consecutiveSoftResets = consecutiveSoftResets,
    )

    @Synchronized
    fun decodePacket(payload: ByteArray): Bitmap? {
        val unit = WireCodec.decodeH264AccessUnit(payload) ?: return null
        if (unit.data.isEmpty()) return null

        val mimeType = if (unit.isHevc) {
            MediaFormat.MIMETYPE_VIDEO_HEVC
        } else {
            MediaFormat.MIMETYPE_VIDEO_AVC
        }
        val targetW = unit.width.coerceIn(16, 4096)
        val targetH = unit.height.coerceIn(16, 4096)

        if (unit.isCodecConfig) {
            lastCsd = unit.data.copyOf()
            lastCsdMimeType = mimeType
            lastCsdWidth = targetW
            lastCsdHeight = targetH
        } else if ((lastCsd != null) && ((lastCsdMimeType != mimeType) || (lastCsdWidth != targetW) || (lastCsdHeight != targetH))) {
            // Do not replay SPS/PPS/VPS captured for a different codec or resolution.
            lastCsd = null
            lastCsdMimeType = ""
            lastCsdWidth = 0
            lastCsdHeight = 0
        }

        val needsReconfigure = (codec == null) ||
            (mimeType != configuredMimeType) ||
            (targetW != configuredWidth) ||
            (targetH != configuredHeight)
        if (needsReconfigure) {
            if (!configure(mimeType, targetW, targetH)) {
                return null
            }
            // Only replay cached CSD when it matches the active codec & dimensions and the current
            // access unit isn't already a codec config packet.
            val cached = lastCsd
            if ((cached != null) &&
                (lastCsdMimeType == mimeType) &&
                (lastCsdWidth == targetW) &&
                (lastCsdHeight == targetH) &&
                (!unit.isCodecConfig)
            ) {
                runCatching { queueInput(cached, 0L, MediaCodec.BUFFER_FLAG_CODEC_CONFIG) }
            }
        }

        if (awaitingKeyFrame && !unit.isCodecConfig && !unit.isKeyFrame) {
            totalFramesDropped++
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
            val bmp = drainLatestBitmap()
            if (bmp != null) {
                totalPacketsDecoded++
                consecutiveSoftResets = 0
            } else {
                totalFramesDropped++
            }
            bmp
        } catch (t: Throwable) {
            totalDecodeErrors++
            val wasHardware = !preferSoftwareCodec
            val action = DecoderFailurePolicy.classify(t, consecutiveSoftResets)
            Log.w(
                TAG,
                "Video decode error ($mimeType ${targetW}x$targetH, sw=$preferSoftwareCodec, action=$action, softResets=$consecutiveSoftResets); resetting decoder: ${t.message}",
            )
            releaseInternal()
            awaitingKeyFrame = true
            if (wasHardware && action == DecoderFailurePolicy.Action.SOFT_RESET) {
                consecutiveSoftResets++
                runCatching { onKeyFrameNeeded() }
                return null
            }
            if (wasHardware) {
                preferSoftwareCodec = true
                softwareFallbackCount++
                consecutiveSoftResets = 0
                Log.i(TAG, "Switching to software $mimeType decoder fallback after repeated/fatal hardware codec error")
                if ((unit.isCodecConfig || unit.isKeyFrame) && configure(mimeType, targetW, targetH)) {
                    return runCatching {
                        val cached = lastCsd
                        if ((cached != null) &&
                            (lastCsdMimeType == mimeType) &&
                            (lastCsdWidth == targetW) &&
                            (lastCsdHeight == targetH) &&
                            (!unit.isCodecConfig)
                        ) {
                            queueInput(cached, 0L, MediaCodec.BUFFER_FLAG_CODEC_CONFIG)
                        }
                        if (queueInput(unit.data, unit.ptsUs.coerceAtLeast(0L), flags)) {
                            if (unit.isKeyFrame) {
                                awaitingKeyFrame = false
                            }
                            drainLatestBitmap()
                        } else {
                            null
                        }
                    }.onFailure { retryErr ->
                        Log.w(TAG, "Software $mimeType fallback retry failed: ${retryErr.message}")
                        releaseInternal()
                    }.getOrNull()
                }
            }
            runCatching { onKeyFrameNeeded() }
            null
        }
    }

    @Synchronized
    fun reset() {
        awaitingKeyFrame = true
        val active = codec ?: return
        runCatching { active.flush() }.onFailure {
            Log.w(TAG, "Video decoder flush failed; releasing decoder: ${it.message}")
            releaseInternal()
        }
    }

    @Synchronized
    fun release() {
        releaseInternal()
        lastCsd = null
        lastCsdMimeType = ""
        lastCsdWidth = 0
        lastCsdHeight = 0
        reusableArgb = IntArray(0)
        reusableY = ByteArray(0)
        reusableU = ByteArray(0)
        reusableV = ByteArray(0)
    }

    private fun configure(mimeType: String, width: Int, height: Int): Boolean {
        releaseInternal()
        val tryOrder = if (preferSoftwareCodec) listOf(true, false) else listOf(false, true)
        for (useSoftware in tryOrder) {
            try {
                val format = MediaFormat.createVideoFormat(mimeType, width, height).apply {
                    setInteger(
                        MediaFormat.KEY_COLOR_FORMAT,
                        MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible,
                    )
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, (width * height).coerceAtLeast(256 * 1024))
                    if ((!useSoftware) && (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)) {
                        setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                        setInteger(MediaFormat.KEY_LATENCY, 0)
                    }
                }
                val decoder = createDecoder(mimeType, useSoftware)
                decoder.configure(format, null, null, 0)
                decoder.start()
                codec = decoder
                configuredMimeType = mimeType
                configuredWidth = width
                configuredHeight = height
                awaitingKeyFrame = true
                if (useSoftware) {
                    preferSoftwareCodec = true
                }
                Log.i(TAG, "Video decoder ready ($mimeType via ${decoder.name}, sw=$useSoftware): ${width}x$height")
                return true
            } catch (t: Throwable) {
                Log.w(TAG, "Video decoder init failed ($mimeType ${width}x$height, sw=$useSoftware): ${t.message}")
                releaseInternal()
            }
        }
        return false
    }

    private fun createDecoder(mimeType: String, useSoftware: Boolean): MediaCodec {
        val name = if (useSoftware) findSoftwareDecoderName(mimeType) else findLowLatencyHardwareDecoderName(mimeType)
        return if (name != null) {
            MediaCodec.createByCodecName(name)
        } else {
            MediaCodec.createDecoderByType(mimeType)
        }
    }

    private fun findLowLatencyHardwareDecoderName(mimeType: String): String? {
        val infos = runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
        }.getOrNull().orEmpty()

        var bestName: String? = null
        var bestScore = Int.MIN_VALUE
        for (info in infos) {
            if (info.isEncoder) continue
            if (!info.supportedTypes.any { it.equals(mimeType, ignoreCase = true) }) continue
            val lower = info.name.lowercase(Locale.US)
            if (lower.endsWith(".secure") || lower.contains(".secure.")) continue
            val isSw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                info.isSoftwareOnly
            } else {
                lower.startsWith("c2.android.") || lower.startsWith("omx.google.") || lower.contains(".sw.")
            }
            if (isSw) continue

            val caps = runCatching { info.getCapabilitiesForType(mimeType) }.getOrNull() ?: continue
            val lowLatencyFeat = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) && caps.isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency)
            val lowLatencyName = (lower.contains("low_latency")) || (lower.contains("lowlatency"))
            val hwAccel = (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) || info.isHardwareAccelerated

            var score = 0
            if (lowLatencyFeat) score += 100
            if (lowLatencyName) score += 50
            if (hwAccel) score += 40
            if (lower.startsWith("c2.qti.") || lower.startsWith("c2.exynos.") || lower.startsWith("c2.sec.")) {
                score += 20
            }
            if (score > bestScore) {
                bestScore = score
                bestName = info.name
            }
        }
        return bestName
    }

    private fun findSoftwareDecoderName(mimeType: String): String? {
        val preferredNames = if (mimeType.equals(MediaFormat.MIMETYPE_VIDEO_HEVC, ignoreCase = true)) {
            listOf("c2.android.hevc.decoder", "OMX.google.hevc.decoder")
        } else {
            listOf("c2.android.avc.decoder", "OMX.google.h264.decoder")
        }
        val infos = runCatching {
            MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos
        }.getOrNull().orEmpty()

        preferredNames.firstNotNullOfOrNull { target ->
            infos.firstOrNull { info ->
                !info.isEncoder && info.name.equals(target, ignoreCase = true)
            }?.name
        }?.let { return it }

        return infos.firstOrNull { info ->
            if (info.isEncoder) return@firstOrNull false
            val supportsMime = info.supportedTypes.any { it.equals(mimeType, ignoreCase = true) }
            if (!supportsMime) return@firstOrNull false
            val lower = info.name.lowercase(Locale.US)
            val isSw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                info.isSoftwareOnly
            } else {
                lower.startsWith("c2.android.") || lower.startsWith("omx.google.")
            }
            isSw && !lower.contains("goldfish") && !lower.contains("ranchu")
        }?.name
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
        var allowBlockingWait = true
        for (attempt in 0 until 8) {
            val timeoutUs = if (allowBlockingWait) FIRST_OUTPUT_TIMEOUT_US else 0L
            allowBlockingWait = false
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
                                val decoded = yuvImageToBitmap(outputImage)
                                if (decoded != null) {
                                    if (!loggedFirstFrame) {
                                        loggedFirstFrame = true
                                        Log.i(
                                            TAG,
                                            "First $configuredMimeType frame decoded: ${decoded.width}x${decoded.height} (sw=$preferSoftwareCodec)",
                                        )
                                    }
                                    latestBitmap = decoded
                                }
                            }
                        }
                    } finally {
                        runCatching { outputImage?.close() }
                        active.releaseOutputBuffer(outIndex, false)
                    }
                }
                outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    Log.i(TAG, "Video decoder ($configuredMimeType) output format changed: ${active.outputFormat}")
                    // Immediately after format change the first decoded frame is still being
                    // produced by the codec; allow one more blocking dequeue before breaking.
                    allowBlockingWait = true
                }
                outIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if ((latestBitmap != null) || (attempt >= 1)) break
                }
                else -> break
            }
        }
        return latestBitmap
    }

    private fun yuvImageToBitmap(image: Image): Bitmap? {
        if ((image.format != ImageFormat.YUV_420_888) &&
            (image.format != ImageFormat.NV21) &&
            (image.format != ImageFormat.YV12)
        ) {
            return null
        }
        val crop = image.cropRect
        val width = crop.width().coerceAtLeast(1)
        val height = crop.height().coerceAtLeast(1)
        if ((width.toLong() * height.toLong()) > 8_000_000L) return null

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
        if (yLimit <= 0 || uLimit <= 0 || vLimit <= 0) return null

        // Bulk-copy direct NIO planes once per frame to avoid ~2.7M JNI ByteBuffer.get(idx) calls on 720p.
        if (reusableY.size < yLimit) reusableY = ByteArray(yLimit)
        if (reusableU.size < uLimit) reusableU = ByteArray(uLimit)
        if (reusableV.size < vLimit) reusableV = ByteArray(vLimit)
        val yArr = reusableY
        val uArr = reusableU
        val vArr = reusableV
        yBuf.duplicate().apply { position(0); get(yArr, 0, yLimit) }
        uBuf.duplicate().apply { position(0); get(uArr, 0, uLimit) }
        vBuf.duplicate().apply { position(0); get(vArr, 0, vLimit) }

        var outPos = 0
        for (row in 0 until height) {
            val srcY = cropTop + row
            val yRowOffset = srcY * yRowStride
            val uvRow = srcY shr 1
            val uRowOffset = uvRow * uRowStride
            val vRowOffset = uvRow * vRowStride
            for (col in 0 until width) {
                val srcX = cropLeft + col
                val yIdx = yRowOffset + (srcX * yPixelStride)
                val uvCol = srcX shr 1
                val uIdx = uRowOffset + (uvCol * uPixelStride)
                val vIdx = vRowOffset + (uvCol * vPixelStride)

                val yVal = if (yIdx >= 0 && yIdx < yLimit) (yArr[yIdx].toInt() and 0xFF) else 0
                val uVal = if (uIdx >= 0 && uIdx < uLimit) (uArr[uIdx].toInt() and 0xFF) - 128 else 0
                val vVal = if (vIdx >= 0 && vIdx < vLimit) (vArr[vIdx].toInt() and 0xFF) - 128 else 0

                val c = (yVal - 16).coerceAtLeast(0)
                val c298 = 298 * c + 128
                val r = ((c298 + 409 * vVal) shr 8).coerceIn(0, 255)
                val g = ((c298 - 100 * uVal - 208 * vVal) shr 8).coerceIn(0, 255)
                val b = ((c298 + 516 * uVal) shr 8).coerceIn(0, 255)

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
        configuredMimeType = ""
        configuredWidth = 0
        configuredHeight = 0
        awaitingKeyFrame = true
        loggedFirstFrame = false
    }

    companion object {
        private const val TAG = "H264HwDecoder"
        private const val INPUT_TIMEOUT_US = 8_000L
        private const val FIRST_OUTPUT_TIMEOUT_US = 12_000L

        private fun isRunningOnEmulator(): Boolean {
            val hw = Build.HARDWARE.orEmpty().lowercase(Locale.US)
            val model = Build.MODEL.orEmpty().lowercase(Locale.US)
            val product = Build.PRODUCT.orEmpty().lowercase(Locale.US)
            val fingerprint = Build.FINGERPRINT.orEmpty().lowercase(Locale.US)
            return hw.contains("ranchu") ||
                hw.contains("goldfish") ||
                model.contains("sdk_gphone") ||
                model.contains("emulator") ||
                product.contains("sdk_gphone") ||
                product.contains("emulator") ||
                fingerprint.startsWith("generic") ||
                fingerprint.contains("emulator")
        }
    }
}
