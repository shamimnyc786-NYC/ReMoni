package com.shamim.remotemonitor.codec

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.util.Log

data class SelectedDecoder(
    val codecName: String,
    val mimeType: String,
    val supportsLowLatency: Boolean,
    val supportsAdaptivePlayback: Boolean,
    val isHardwareAccelerated: Boolean,
)

data class SelectedEncoder(
    val codecName: String,
    val mimeType: String,
    val preferredProfile: Int?,
    val supportsIntraRefresh: Boolean,
    val supportsCbr: Boolean,
    val isHardwareAccelerated: Boolean,
)

/**
 * Deterministic MediaCodec selector for RemoteMonitor Phase 1.
 *
 * - Viewer (Galaxy S22 Ultra): ranks non-secure hardware decoders advertising
 *   FEATURE_LowLatency (e.g. c2.qti.hevc.decoder.low_latency) strictly first.
 * - Host (Galaxy A56): ranks hardware HEVC / AVC High Profile encoders advertising
 *   FEATURE_IntraRefresh and CBR support first, excluding all software codecs.
 */
object HardwareCodecSelector {
    private const val TAG = "HardwareCodecSelector"

    fun selectLowLatencyDecoder(mimeType: String): SelectedDecoder? {
        val codecList = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        val candidates = mutableListOf<Pair<Int, SelectedDecoder>>()

        for (info in codecList.codecInfos) {
            if (info.isEncoder) continue
            if (!supportsMime(info, mimeType)) continue

            val lowerName = info.name.lowercase()
            // Never pick DRM secure decoders for live unencrypted surface rendering
            if (lowerName.endsWith(".secure") || lowerName.contains(".secure.")) continue
            if (isSoftwareCodec(info, lowerName)) continue

            val caps = runCatching { info.getCapabilitiesForType(mimeType) }.getOrNull() ?: continue
            val lowLatencyFeature = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && caps.isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency)
            val lowLatencyNameHint = lowerName.contains("low_latency") || lowerName.contains("lowlatency")
            val adaptive = caps.isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_AdaptivePlayback)
            val hwAccel = isHardwareAccelerated(info, lowerName)

            var score = 0
            if (lowLatencyFeature) score += 100
            if (lowLatencyNameHint) score += 50
            if (hwAccel) score += 40
            if (adaptive) score += 10
            if (lowerName.startsWith("c2.qti.") || lowerName.startsWith("c2.exynos.") || lowerName.startsWith("c2.sec.") || lowerName.startsWith("omx.exynos.")) {
                score += 20
            }

            candidates += score to SelectedDecoder(
                codecName = info.name,
                mimeType = mimeType,
                supportsLowLatency = lowLatencyFeature || lowLatencyNameHint,
                supportsAdaptivePlayback = adaptive,
                isHardwareAccelerated = hwAccel,
            )
        }

        val winner = candidates.maxByOrNull { it.first }?.second
        if (winner == null) {
            Log.w(TAG, "No hardware decoder found for mime=$mimeType")
        }
        Log.i(
            TAG,
            "Decoder selection mime=$mimeType winner=${winner?.codecName ?: "NONE"} " +
                "lowLatency=${winner?.supportsLowLatency} hw=${winner?.isHardwareAccelerated} " +
                "candidates=${candidates.map { "${it.second.codecName}(${it.first})" }}",
        )
        return winner
    }

    fun selectLowLatencyEncoder(
        mimeType: String,
    ): SelectedEncoder? {
        val codecList = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        val candidates = mutableListOf<Pair<Int, SelectedEncoder>>()

        for (info in codecList.codecInfos) {
            if (!info.isEncoder) continue
            if (!supportsMime(info, mimeType)) continue

            val lowerName = info.name.lowercase()
            if (isSoftwareCodec(info, lowerName)) continue

            val caps = runCatching { info.getCapabilitiesForType(mimeType) }.getOrNull() ?: continue
            if (!caps.colorFormats.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)) continue

            val supportsIntraRefresh =
                caps.isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_IntraRefresh)
            val supportsCbr = caps.encoderCapabilities
                ?.isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR) == true
            val hwAccel = isHardwareAccelerated(info, lowerName)
            val preferredProfile = pickBestProfile(mimeType, caps)

            var score = 0
            if (hwAccel) score += 100
            if (supportsIntraRefresh) score += 50
            if (preferredProfile != null) score += 30
            if (supportsCbr) score += 15
            if (lowerName.startsWith("c2.exynos.") || lowerName.startsWith("omx.exynos.")) {
                score += 40
            } else if (lowerName.startsWith("c2.sec.") || lowerName.startsWith("c2.qti.")) {
                score += 20
            }

            candidates += score to SelectedEncoder(
                codecName = info.name,
                mimeType = mimeType,
                preferredProfile = preferredProfile,
                supportsIntraRefresh = supportsIntraRefresh,
                supportsCbr = supportsCbr,
                isHardwareAccelerated = hwAccel,
            )
        }

        val winner = candidates.maxByOrNull { it.first }?.second
        if (winner == null) {
            Log.w(TAG, "WARNING: No hardware encoder found for mime=$mimeType; VPU acceleration unavailable")
        } else if (!winner.isHardwareAccelerated) {
            Log.w(TAG, "WARNING: Software encoder fallback selected for mime=$mimeType: ${winner.codecName}")
        } else {
            Log.i(TAG, "Hardware encoder selected for mime=$mimeType: ${winner.codecName} (Exynos/HwAccel)")
        }
        Log.i(
            TAG,
            "Encoder selection mime=$mimeType winner=${winner?.codecName ?: "NONE"} " +
                "intraRefresh=${winner?.supportsIntraRefresh} profile=${winner?.preferredProfile} " +
                "cbr=${winner?.supportsCbr} candidates=${candidates.map { "${it.second.codecName}(${it.first})" }}",
        )
        return winner
    }

    fun hasHardwareHevcDecoder(): Boolean =
        selectLowLatencyDecoder(MediaFormat.MIMETYPE_VIDEO_HEVC) != null

    fun hasHardwareHevcEncoder(): Boolean =
        selectLowLatencyEncoder(MediaFormat.MIMETYPE_VIDEO_HEVC) != null

    private fun pickBestProfile(mimeType: String, caps: MediaCodecInfo.CodecCapabilities): Int? {
        val supported = caps.profileLevels.map { it.profile }.toSet()
        return when (mimeType) {
            MediaFormat.MIMETYPE_VIDEO_HEVC -> when {
                MediaCodecInfo.CodecProfileLevel.HEVCProfileMain in supported ->
                    MediaCodecInfo.CodecProfileLevel.HEVCProfileMain
                else -> null
            }
            MediaFormat.MIMETYPE_VIDEO_AVC -> when {
                MediaCodecInfo.CodecProfileLevel.AVCProfileHigh in supported ->
                    MediaCodecInfo.CodecProfileLevel.AVCProfileHigh
                MediaCodecInfo.CodecProfileLevel.AVCProfileMain in supported ->
                    MediaCodecInfo.CodecProfileLevel.AVCProfileMain
                MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline in supported ->
                    MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline
                else -> null
            }
            else -> null
        }
    }

    private fun supportsMime(info: MediaCodecInfo, mimeType: String): Boolean =
        info.supportedTypes.any { it.equals(mimeType, ignoreCase = true) }

    private fun isSoftwareCodec(info: MediaCodecInfo, lowerName: String): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (info.isSoftwareOnly) return true
        }
        return lowerName.startsWith("c2.android.") ||
            lowerName.startsWith("omx.google.") ||
            lowerName.startsWith("omx.ffmpeg.") ||
            lowerName.contains(".sw.")
    }

    private fun isHardwareAccelerated(info: MediaCodecInfo, lowerName: String): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return info.isHardwareAccelerated
        }
        return !isSoftwareCodec(info, lowerName)
    }
}
