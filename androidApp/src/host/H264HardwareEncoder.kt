package com.shamim.remotemonitor.host

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.Surface
import com.shamim.remotemonitor.protocol.EncodedAccessUnit
import com.shamim.remotemonitor.protocol.H264AccessUnit
import com.shamim.remotemonitor.protocol.StreamQuality
import com.shamim.remotemonitor.protocol.VideoCodec

data class HardwareVideoEncoderDiagnostics(
    val configuredWidth: Int,
    val configuredHeight: Int,
    val configuredBitrateBps: Int,
    val activeCodec: VideoCodec,
    val hardwareUnavailable: Boolean,
    val totalPacketsEmitted: Long,
    val configPacketsEmitted: Long,
    val keyFramesEmitted: Long,
    val deltaFramesEmitted: Long,
    val consecutiveFailures: Int,
    val consecutiveEmptyDrains: Int,
    val totalErrors: Long,
    val lastError: String,
) {
    @Suppress("unused")
    fun compactSummary(): String =
        "encoder=${activeCodec.name} ${if (hardwareUnavailable) "UNAVAILABLE" else "${configuredWidth}x$configuredHeight@${configuredBitrateBps / 1000}k"} " +
            "pkts=$totalPacketsEmitted(cfg=$configPacketsEmitted,key=$keyFramesEmitted,p=$deltaFramesEmitted) " +
            "err=$totalErrors${if (lastError.isNotBlank()) " lastErr=$lastError" else ""}"
}

class HardwareVideoEncoder(
    private val onEncodedPacket: (EncodedAccessUnit) -> Unit,
    private val onEncoderError: (String) -> Unit = {},
    private val preferHevc: Boolean = true,
) {
    @Volatile
    private var codec: MediaCodec? = null
    private var surface: Surface? = null
    private var configuredWidth: Int = 0
    private var configuredHeight: Int = 0
    private var configuredBitrate: Int = 0
    @Volatile
    private var activeCodec: VideoCodec = VideoCodec.AVC
    @Volatile
    private var cachedCsd: ByteArray? = null
    private var hardwareUnavailable: Boolean = false
    private var hardwareRetryAfterElapsedMs: Long = 0L
    private var consecutiveFailures: Int = 0
    private var consecutiveEmptyDrains: Int = 0
    private var totalPacketsEmitted: Long = 0L
    private var configPacketsEmitted: Long = 0L
    private var keyFramesEmitted: Long = 0L
    private var deltaFramesEmitted: Long = 0L
    private var totalErrors: Long = 0L
    private var lastError: String = ""
    @Volatile
    private var loggedFirstEncodedPacket: Boolean = false
    private val bufferInfo = MediaCodec.BufferInfo()
    private val drawPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    @Volatile
    private var pendingKeyFrameRequest: Boolean = false
    @Volatile
    private var surfaceDrainActive: Boolean = false
    private var surfaceDrainThread: Thread? = null

    @Suppress("unused")
    val inputSurface: Surface?
        get() = surface

    private fun checkHardwareAvailableOrRecoverLocked(): Boolean {
        if (!hardwareUnavailable) return true
        val nowElapsed = android.os.SystemClock.elapsedRealtime()
        if (nowElapsed < hardwareRetryAfterElapsedMs) return false
        hardwareUnavailable = false
        consecutiveFailures = 0
        consecutiveEmptyDrains = 0
        Log.i(TAG, "HardwareVideoEncoder cooldown elapsed; attempting automatic hardware codec recovery")
        return true
    }

    @Synchronized
    fun prepareSurfaceInput(width: Int, height: Int, bitrate: Int, fps: Int): Surface? {
        if (!checkHardwareAvailableOrRecoverLocked()) return null
        val targetW = (width and -2).coerceIn(16, 1920)
        val targetH = (height and -2).coerceIn(16, 1920)
        val targetBitrate = bitrate.coerceIn(90_000, 6_000_000)
        val targetFps = fps.coerceIn(2, 30)

        val needReconfigure = (codec == null) ||
            (surface == null) ||
            (targetW != configuredWidth) ||
            (targetH != configuredHeight)

        if (needReconfigure) {
            if (!configure(targetW, targetH, targetBitrate, targetFps)) {
                noteHardwareFailure("prepareSurfaceInput", targetW, targetH, null)
                return null
            }
        } else {
            updateBitrate(targetBitrate)
        }
        val active = codec ?: return null
        ensureSurfaceDrainThreadLocked(active, targetW, targetH)
        return surface
    }

    private fun ensureSurfaceDrainThreadLocked(activeCodecRef: MediaCodec, width: Int, height: Int) {
        if ((surfaceDrainActive) && (surfaceDrainThread?.isAlive == true)) return
        stopSurfaceDrainThreadLocked()
        surfaceDrainActive = true
        val t = Thread(
            {
                val localInfo = MediaCodec.BufferInfo()
                Log.i(TAG, "HardwareVideoEncoder surface drain loop started (${activeCodec.name} ${width}x$height)")
                while (surfaceDrainActive && (codec === activeCodecRef)) {
                    try {
                        if (pendingKeyFrameRequest) {
                            pendingKeyFrameRequest = false
                            runCatching {
                                val params = Bundle().apply {
                                    putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
                                }
                                activeCodecRef.setParameters(params)
                            }
                        }
                        val emitted = drainOutputWithInfo(
                            activeCodecRef = activeCodecRef,
                            width = width,
                            height = height,
                            expectingKeyOrInitial = !loggedFirstEncodedPacket,
                            info = localInfo,
                        )
                        if (emitted > 0) {
                            consecutiveFailures = 0
                        }
                    } catch (e: Throwable) {
                        if (!surfaceDrainActive || (codec !== activeCodecRef)) break
                        consecutiveFailures++
                        totalErrors++
                        lastError = e.message ?: "surface-drain-error"
                        Log.w(TAG, "HardwareVideoEncoder surface drain error: $lastError")
                        if (consecutiveFailures >= 5) {
                            noteHardwareFailure("surface-drain", width, height, e)
                            break
                        }
                    }
                }
                Log.i(TAG, "HardwareVideoEncoder surface drain loop exited")
            },
            "HwVideoEncDrain",
        ).apply {
            isDaemon = true
            start()
        }
        surfaceDrainThread = t
    }

    private fun stopSurfaceDrainThreadLocked() {
        surfaceDrainActive = false
        val t = surfaceDrainThread
        surfaceDrainThread = null
        if ((t != null) && (t !== Thread.currentThread()) && t.isAlive) {
            runCatching { t.join(300L) }
        }
    }

    @Synchronized
    fun getDiagnostics(): HardwareVideoEncoderDiagnostics = HardwareVideoEncoderDiagnostics(
        configuredWidth = configuredWidth,
        configuredHeight = configuredHeight,
        configuredBitrateBps = configuredBitrate,
        activeCodec = activeCodec,
        hardwareUnavailable = hardwareUnavailable,
        totalPacketsEmitted = totalPacketsEmitted,
        configPacketsEmitted = configPacketsEmitted,
        keyFramesEmitted = keyFramesEmitted,
        deltaFramesEmitted = deltaFramesEmitted,
        consecutiveFailures = consecutiveFailures,
        consecutiveEmptyDrains = consecutiveEmptyDrains,
        totalErrors = totalErrors,
        lastError = lastError,
    )

    /**
     * Lock-free IDR request: safe to call from the encoder output thread / HostServer overflow
     * path without contending on this encoder's monitor.
     */
    fun requestSyncFrame() {
        val active = codec
        if (active == null) {
            pendingKeyFrameRequest = true
            return
        }
        val issued = runCatching {
            val params = Bundle().apply {
                putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
            }
            active.setParameters(params)
        }.onFailure { e ->
            Log.w(TAG, "HardwareVideoEncoder requestSyncFrame failed: ${e.message}")
        }.isSuccess
        if (!issued) pendingKeyFrameRequest = true
    }

    fun requestKeyFrame() {
        requestSyncFrame()
    }

    @Synchronized
    fun updateBitrate(bitrateBps: Int) {
        val target = bitrateBps.coerceIn(90_000, 12_000_000)
        if (kotlin.math.abs(target - configuredBitrate) < 25_000) return
        val active = codec ?: return
        runCatching {
            val params = Bundle().apply {
                putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, target)
            }
            active.setParameters(params)
            configuredBitrate = target
            Log.i(TAG, "HardwareVideoEncoder live bitrate update: ${target / 1000} kbps")
        }.onFailure { e ->
            Log.w(TAG, "HardwareVideoEncoder bitrate update to ${target / 1000}kbps failed: ${e.message}")
        }
    }

    @Synchronized
    fun encodeBitmap(
        bitmap: Bitmap,
        quality: StreamQuality,
        bitrateOverrideBps: Int? = null,
        fpsOverride: Int? = null,
    ): Boolean {
        if (!checkHardwareAvailableOrRecoverLocked()) return false
        stopSurfaceDrainThreadLocked()

        val targetW = (bitmap.width and -2).coerceIn(16, 1920)
        val targetH = (bitmap.height and -2).coerceIn(16, 1920)
        val bitrate = (bitrateOverrideBps ?: bitrateForQuality(quality)).coerceIn(90_000, 12_000_000)
        val fps = (fpsOverride ?: fpsForQuality(quality)).coerceIn(2, 30)

        val needReconfigure = (codec == null) ||
            (surface == null) ||
            (targetW != configuredWidth) ||
            (targetH != configuredHeight)

        if (needReconfigure) {
            if (!configure(targetW, targetH, bitrate, fps)) {
                noteHardwareFailure("configure", targetW, targetH, null)
                return false
            }
        } else {
            updateBitrate(bitrate)
        }

        val activeCodecRef = codec ?: return false
        val activeSurface = surface ?: return false
        val expectingKeyOrInitial = pendingKeyFrameRequest || !loggedFirstEncodedPacket

        if (pendingKeyFrameRequest) {
            pendingKeyFrameRequest = false
            runCatching {
                val params = Bundle().apply {
                    putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
                }
                activeCodecRef.setParameters(params)
            }
        }

        try {
            val canvas = activeSurface.lockHardwareCanvas()
            try {
                canvas.drawColor(Color.BLACK)
                canvas.drawBitmap(bitmap, null, Rect(0, 0, targetW, targetH), drawPaint)
            } finally {
                activeSurface.unlockCanvasAndPost(canvas)
            }

            val emitted = drainOutput(activeCodecRef, targetW, targetH, expectingKeyOrInitial)
            if (emitted > 0) {
                consecutiveFailures = 0
                consecutiveEmptyDrains = 0
            } else {
                consecutiveEmptyDrains++
                if (consecutiveEmptyDrains > 30) {
                    Log.w(TAG, "HardwareVideoEncoder produced 0 output buffers for 30 consecutive frames")
                }
            }
            return true
        } catch (t: Throwable) {
            consecutiveFailures++
            totalErrors++
            lastError = t.message ?: "unknown"
            Log.w(TAG, "HardwareVideoEncoder encode error: $lastError")
            if (consecutiveFailures >= 5) {
                noteHardwareFailure("encode-exception", targetW, targetH, t)
            }
            return false
        }
    }

    private fun configure(width: Int, height: Int, bitrate: Int, fps: Int): Boolean {
        releaseInternal()
        val codecsToTry = if (preferHevc) listOf(VideoCodec.HEVC, VideoCodec.AVC) else listOf(VideoCodec.AVC, VideoCodec.HEVC)

        for (codecType in codecsToTry) {
            val mime = codecType.mimeType
            val selectedHw = com.shamim.remotemonitor.codec.HardwareCodecSelector.selectLowLatencyEncoder(mime)
            val codecName = selectedHw?.codecName ?: selectFallbackSurfaceEncoderName(mime) ?: continue
            val attemptFullFeatures = listOf(true, false)
            for (useOptionalFeatures in attemptFullFeatures) {
                try {
                    val format = MediaFormat.createVideoFormat(mime, width, height).apply {
                        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                        setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                        setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                        setInteger(MediaFormat.KEY_CAPTURE_RATE, fps)
                        setInteger(MediaFormat.KEY_OPERATING_RATE, fps)
                        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, KEY_FRAME_INTERVAL_SEC)
                        if (useOptionalFeatures && (selectedHw?.supportsCbr != false)) {
                            setInteger(
                                MediaFormat.KEY_BITRATE_MODE,
                                MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR,
                            )
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                            setInteger(MediaFormat.KEY_PRIORITY, 0)
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                            setInteger(MediaFormat.KEY_LATENCY, 0)
                        }
                        if (useOptionalFeatures) {
                            selectedHw?.preferredProfile?.let { profile ->
                                setInteger(MediaFormat.KEY_PROFILE, profile)
                            }
                            if ((Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) && (selectedHw?.supportsIntraRefresh == true)) {
                                setInteger(MediaFormat.KEY_INTRA_REFRESH_PERIOD, 30)
                            }
                        }
                    }

                    val created = MediaCodec.createByCodecName(codecName)
                    created.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    val inputSurf = created.createInputSurface()
                    created.start()

                    codec = created
                    surface = inputSurf
                    configuredWidth = width
                    configuredHeight = height
                    configuredBitrate = bitrate
                    activeCodec = codecType
                    cachedCsd = null
                    Log.i(
                        TAG,
                        "HardwareVideoEncoder ready ($codecName, hw=${selectedHw != null}, opt=$useOptionalFeatures): " +
                            "${width}x$height @ ${bitrate / 1000}kbps, codec=${codecType.name}",
                    )
                    return true
                } catch (t: Throwable) {
                    Log.w(TAG, "HardwareVideoEncoder failed to configure ${codecType.name} ($codecName, opt=$useOptionalFeatures): ${t.message}")
                    releaseInternal()
                }
            }
        }
        return false
    }

    private fun selectFallbackSurfaceEncoderName(mime: String): String? {
        val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        for (info in list.codecInfos) {
            if (!info.isEncoder) continue
            if (!info.supportedTypes.any { it.equals(mime, ignoreCase = true) }) continue
            val caps = runCatching { info.getCapabilitiesForType(mime) }.getOrNull() ?: continue
            if (caps.colorFormats.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)) {
                return info.name
            }
        }
        return null
    }

    private fun drainOutput(
        activeCodecRef: MediaCodec,
        width: Int,
        height: Int,
        expectingKeyOrInitial: Boolean,
    ): Int = drainOutputWithInfo(
        activeCodecRef = activeCodecRef,
        width = width,
        height = height,
        expectingKeyOrInitial = expectingKeyOrInitial,
        info = bufferInfo,
    )

    @Suppress("UNUSED_VARIABLE", "unused")
    private fun drainOutputWithInfo(
        activeCodecRef: MediaCodec,
        width: Int,
        height: Int,
        expectingKeyOrInitial: Boolean,
        info: MediaCodec.BufferInfo,
    ): Int {
        var emittedCount = 0
        var timeoutUs = if (expectingKeyOrInitial) INITIAL_DEQUEUE_TIMEOUT_US else STEADY_DEQUEUE_TIMEOUT_US
        val codecFlag = if (activeCodec == VideoCodec.HEVC) H264AccessUnit.FLAG_CODEC_HEVC else 0
        for (drainStep in 0 until MAX_DRAIN_ITERATIONS) {
            val outIndex = activeCodecRef.dequeueOutputBuffer(info, timeoutUs)
            timeoutUs = 0L
            when {
                outIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> break
                outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val fmt = activeCodecRef.outputFormat
                    extractCsdFromFormat(fmt)?.let { csd ->
                        cachedCsd = csd
                        configPacketsEmitted++
                        emitPacket(
                            width = width,
                            height = height,
                            flags = H264AccessUnit.FLAG_CODEC_CONFIG or codecFlag,
                            ptsUs = 0L,
                            data = csd,
                        )
                        emittedCount++
                    }
                    timeoutUs = STEADY_DEQUEUE_TIMEOUT_US
                }
                outIndex >= 0 -> {
                    try {
                        val outBuf = activeCodecRef.getOutputBuffer(outIndex)
                        if ((outBuf != null) && (info.size > 0)) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            val chunk = ByteArray(info.size)
                            outBuf[chunk]

                            val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                            val isKey = (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
                            if (isConfig) {
                                cachedCsd = chunk
                                configPacketsEmitted++
                                emitPacket(
                                    width = width,
                                    height = height,
                                    flags = H264AccessUnit.FLAG_CODEC_CONFIG or codecFlag,
                                    ptsUs = info.presentationTimeUs,
                                    data = chunk,
                                )
                                emittedCount++
                                timeoutUs = STEADY_DEQUEUE_TIMEOUT_US
                            } else {
                                val payloadData = if (isKey) {
                                    val csd = cachedCsd
                                    if ((csd != null) && !startsWithBytes(chunk, csd)) {
                                        ByteArray(csd.size + chunk.size).apply {
                                            csd.copyInto(this, destinationOffset = 0)
                                            chunk.copyInto(this, destinationOffset = csd.size)
                                        }
                                    } else {
                                        chunk
                                    }
                                } else {
                                    chunk
                                }
                                val packetFlags = (if (isKey) H264AccessUnit.FLAG_KEY_FRAME else 0) or codecFlag
                                if (isKey) keyFramesEmitted++ else deltaFramesEmitted++
                                emitPacket(
                                    width = width,
                                    height = height,
                                    flags = packetFlags,
                                    ptsUs = info.presentationTimeUs,
                                    data = payloadData,
                                )
                                emittedCount++
                            }
                        }
                    } finally {
                        activeCodecRef.releaseOutputBuffer(outIndex, false)
                    }
                }
            }
        }
        return emittedCount
    }

    private fun extractCsdFromFormat(fmt: MediaFormat): ByteArray? {
        fun copyBuf(name: String): ByteArray? {
            val buf = fmt.getByteBuffer(name)?.duplicate() ?: return null
            if (buf.remaining() <= 0) return null
            return ByteArray(buf.remaining()).also { buf[it] }
        }
        return if (activeCodec == VideoCodec.HEVC) {
            copyBuf("csd-0")
        } else {
            val b0 = copyBuf("csd-0")
            val b1 = copyBuf("csd-1")
            if ((b0 != null) && (b1 != null)) {
                ByteArray(b0.size + b1.size).apply {
                    b0.copyInto(this, destinationOffset = 0)
                    b1.copyInto(this, destinationOffset = b0.size)
                }
            } else {
                b0
            }
        }
    }

    private fun emitPacket(width: Int, height: Int, flags: Int, ptsUs: Long, data: ByteArray) {
        if (data.isEmpty()) return
        totalPacketsEmitted++
        if (!loggedFirstEncodedPacket && ((flags and H264AccessUnit.FLAG_CODEC_CONFIG) == 0)) {
            loggedFirstEncodedPacket = true
            Log.i(TAG, "First encoded ${activeCodec.name} packet emitted: ${width}x$height, size=${data.size}B")
        }
        val unit = EncodedAccessUnit(
            codec = activeCodec,
            width = width,
            height = height,
            flags = flags,
            ptsUs = ptsUs,
            data = data,
        )
        onEncodedPacket(unit)
    }

    private fun startsWithBytes(chunk: ByteArray, prefix: ByteArray): Boolean {
        if (chunk.size < prefix.size) return false
        for (i in prefix.indices) {
            if (chunk[i] != prefix[i]) return false
        }
        return true
    }

    private fun noteHardwareFailure(phase: String, width: Int, height: Int, t: Throwable?) {
        hardwareUnavailable = true
        hardwareRetryAfterElapsedMs = android.os.SystemClock.elapsedRealtime() + HARDWARE_RECOVERY_COOLDOWN_MS
        totalErrors++
        val detail = t?.message ?: "unknown"
        lastError = "$phase: $detail"
        Log.w(
            TAG,
            "HardwareVideoEncoder failure during $phase for ${width}x$height (auto-recovery in ${HARDWARE_RECOVERY_COOLDOWN_MS / 1000}s): $detail",
            t,
        )
        onEncoderError(lastError)
        releaseInternal()
    }

    @Synchronized
    private fun releaseInternal() {
        stopSurfaceDrainThreadLocked()
        runCatching { surface?.release() }
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        codec = null
        surface = null
        configuredWidth = 0
        configuredHeight = 0
        cachedCsd = null
        loggedFirstEncodedPacket = false
    }

    @Synchronized
    fun release() {
        releaseInternal()
    }

    companion object {
        private const val TAG = "HardwareVideoEncoder"
        private const val INITIAL_DEQUEUE_TIMEOUT_US = 25_000L
        private const val STEADY_DEQUEUE_TIMEOUT_US = 12_000L
        private const val MAX_DRAIN_ITERATIONS = 8
        private const val HARDWARE_RECOVERY_COOLDOWN_MS = 15_000L
        const val KEY_FRAME_INTERVAL_SEC = 4

        fun bitrateForQuality(quality: StreamQuality): Int = when (quality) {
            StreamQuality.LOW -> 2_500_000
            StreamQuality.MEDIUM -> 5_000_000
            StreamQuality.HIGH -> 8_500_000
        }

        @Suppress("unused", "UNUSED_PARAMETER", "SameReturnValue")
        fun fpsForQuality(quality: StreamQuality): Int = 30
    }
}

typealias H264HardwareEncoder = HardwareVideoEncoder
