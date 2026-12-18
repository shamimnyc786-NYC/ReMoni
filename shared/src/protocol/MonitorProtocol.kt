package com.shamim.remotemonitor.protocol

import kotlin.math.roundToInt

object MonitorProtocol {
    const val DEFAULT_PORT: Int = 8765
    const val NSD_SERVICE_TYPE: String = "_remotemonitor._tcp."
    const val MAX_FRAME_BYTES: Int = 4 * 1024 * 1024
    const val AUDIO_SAMPLE_RATE: Int = 16_000
    const val FORENSIC_CHUNK_BYTES: Int = 36 * 1024 // 36 KB chunks (within 32-48 KB)
}

enum class FrameType(val code: Byte) {
    MESSAGE(1),
    CAMERA_JPEG(2),
    SCREEN_JPEG(3),
    HEARTBEAT(4),
    AUDIO_PCM(5),
    FORENSIC_CHUNK(6),
    CAMERA_H264(7),
    SECURE_ENVELOPE(8),
    ;

    companion object {
        fun fromCode(code: Byte): FrameType? = entries.firstOrNull { it.code == code }
    }
}

enum class VideoCodecMode(val label: String) {
    H264("H.264 HW"),
    JPEG("JPEG"),
    ;

    companion object {
        fun fromNameOrDefault(name: String): VideoCodecMode =
            entries.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) } ?: H264
    }
}

enum class VideoCodec(val mimeType: String) {
    AVC("video/avc"),
    HEVC("video/hevc"),
    ;

    companion object {
        fun fromMimeType(mime: String): VideoCodec =
            entries.firstOrNull { it.mimeType.equals(mime.trim(), ignoreCase = true) } ?: AVC
    }
}

/**
 * Encoded access unit supporting both H.264 (AVC) and H.265 (HEVC) transmitted
 * over [FrameType.CAMERA_H264] for high-efficiency low-latency streaming.
 */
data class EncodedAccessUnit(
    val codec: VideoCodec,
    val width: Int,
    val height: Int,
    val flags: Int,
    val ptsUs: Long,
    val data: ByteArray,
) {
    val isKeyFrame: Boolean get() = (flags and H264AccessUnit.FLAG_KEY_FRAME) != 0
    val isCodecConfig: Boolean get() = (flags and H264AccessUnit.FLAG_CODEC_CONFIG) != 0
    val isHevc: Boolean get() = (flags and H264AccessUnit.FLAG_CODEC_HEVC) != 0 || codec == VideoCodec.HEVC

    override fun equals(other: Any?): Boolean {
        return this === other || ((other is EncodedAccessUnit) &&
                (codec == other.codec) &&
                (width == other.width) &&
                (height == other.height) &&
                (flags == other.flags) &&
                (ptsUs == other.ptsUs) &&
                data.contentEquals(other.data))
    }

    override fun hashCode(): Int {
        var result = codec.hashCode()
        result = 31 * result + width
        result = 31 * result + height
        result = 31 * result + flags
        result = 31 * result + ptsUs.hashCode()
        result = 31 * result + data.contentHashCode()
        return result
    }
}

/**
 * Hardware-encoded H.264 Annex-B access unit (SPS/PPS config or IDR/P-frame) transmitted
 * over [FrameType.CAMERA_H264] for ~60–70% lower bandwidth and battery draw vs MJPEG.
 */
data class H264AccessUnit(
    val width: Int,
    val height: Int,
    val flags: Int,
    val ptsUs: Long,
    val data: ByteArray,
) {
    val isKeyFrame: Boolean get() = (flags and FLAG_KEY_FRAME) != 0
    val isCodecConfig: Boolean get() = (flags and FLAG_CODEC_CONFIG) != 0
    val isHevc: Boolean get() = (flags and FLAG_CODEC_HEVC) != 0

    override fun equals(other: Any?): Boolean {
        return this === other || ((other is H264AccessUnit) &&
                (width == other.width) &&
                (height == other.height) &&
                (flags == other.flags) &&
                (ptsUs == other.ptsUs) &&
                data.contentEquals(other.data))
    }

    override fun hashCode(): Int {
        var result = width
        result = 31 * result + height
        result = 31 * result + flags
        result = 31 * result + ptsUs.hashCode()
        result = 31 * result + data.contentHashCode()
        return result
    }

    companion object {
        const val FLAG_KEY_FRAME: Int = 1
        const val FLAG_CODEC_CONFIG: Int = 2
        const val FLAG_CODEC_HEVC: Int = 4
    }
}

/**
 * Metadata describing a sealed 60-second lossless forensic WAV segment on the Host phone.
 */
data class ForensicSegmentInfo(
    val segmentId: String,
    val startUtcMs: Long,
    val endUtcMs: Long,
    val sha256: String,
    val sizeBytes: Long,
    val audioSampleRate: Int,
    val cameraId: String,
    val fps: Float,
)

/**
 * Binary chunk frame payload sent over [FrameType.FORENSIC_CHUNK] for resumable
 * phone-to-phone forensic segment transfers without starving live media streams.
 */
data class ForensicChunkFrame(
    val segmentId: String,
    val offsetBytes: Long,
    val totalBytes: Long,
    val data: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        return this === other || (other is ForensicChunkFrame) &&
                (segmentId == other.segmentId) &&
                (offsetBytes == other.offsetBytes) &&
                (totalBytes == other.totalBytes) &&
                data.contentEquals(other.data)
    }

    override fun hashCode(): Int {
        var result = segmentId.hashCode()
        result = 31 * result + offsetBytes.hashCode()
        result = 31 * result + totalBytes.hashCode()
        result = 31 * result + data.contentHashCode()
        return result
    }
}

object ForensicSyncProtocol {
    private val SEGMENT_ID_REGEX = Regex("^[A-Za-z0-9][A-Za-z0-9_.-]{0,95}$")
    private val SHA256_REGEX = Regex("^[A-Fa-f0-9]{64}$")

    fun isValidSegmentId(segmentId: String): Boolean {
        val trimmed = segmentId.trim()
        return trimmed.isNotEmpty() &&
            trimmed == segmentId &&
            !trimmed.contains("..") &&
            !trimmed.contains('/') &&
            !trimmed.contains('\\') &&
            SEGMENT_ID_REGEX.matches(trimmed)
    }

    fun isValidSha256(sha256: String): Boolean = SHA256_REGEX.matches(sha256.trim())

    fun encodeFetchPayload(segmentId: String, offsetBytes: Long): String =
        "${segmentId.trim()}|${offsetBytes.coerceAtLeast(0L)}"

    fun decodeFetchPayload(payload: String): Pair<String, Long>? {
        val parts = payload.trim().split("|")
        if (parts.isEmpty()) return null
        val segmentId = parts[0].trim()
        if (!isValidSegmentId(segmentId)) return null
        // Offset defaults to 0 only when absent; a present-but-malformed offset is rejected.
        val rawOffset = parts.getOrNull(1)?.trim()
        val offset = if (rawOffset.isNullOrEmpty()) 0L else rawOffset.toLongOrNull() ?: return null
        if (offset < 0L) return null
        return segmentId to offset
    }

    fun encodeAckPayload(segmentId: String, sha256: String, deleteAfterVerify: Boolean): String =
        "${segmentId.trim()}|${sha256.trim().lowercase()}|$deleteAfterVerify"

    fun decodeAckPayload(payload: String): Triple<String, String, Boolean>? {
        val parts = payload.trim().split("|")
        if (parts.size < 2) return null
        val segmentId = parts[0].trim()
        val sha256 = parts[1].trim().lowercase()
        if (!isValidSegmentId(segmentId) || !isValidSha256(sha256)) return null
        val deleteAfter = parts.getOrNull(2)?.trim()?.equals("true", ignoreCase = true) == true
        return Triple(segmentId, sha256, deleteAfter)
    }
}

enum class CameraLens(val label: String) {
    BACK("Back"),
    ULTRA_WIDE("Wide"),
    FRONT("Front"),
    ;

    fun toggled(): CameraLens = when (this) {
        BACK -> ULTRA_WIDE
        ULTRA_WIDE -> FRONT
        FRONT -> BACK
    }

    companion object {
        fun fromNameOrDefault(name: String): CameraLens =
            entries.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) } ?: BACK
    }
}

enum class CameraBrightnessMode(val label: String, val evFraction: Float) {
    NORMAL("Normal", 0f),
    AUTO("Auto Boost", 0.42f),
    BRIGHT("Bright+", 0.68f),
    NIGHT("Night Max", 0.92f),
    ;

    companion object {
        fun fromNameOrDefault(name: String): CameraBrightnessMode =
            entries.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) } ?: AUTO
    }
}

/**
 * Describes a concrete Camera2 public or physical lens exposed by the Host phone.
 */
data class CameraSourceInfo(
    val key: String,
    val label: String,
    val isBack: Boolean,
    val equivalentMm: Float = 0f,
    val minZoom: Float = 1f,
    val maxZoom: Float = 1f,
) {
    companion object {
        fun encodeList(items: List<CameraSourceInfo>): String =
            items.joinToString("\n") { (key, label, isBack, equivalentMm, minZoom, maxZoom) ->
                val safeKey = key.replace("|", "_").replace("\n", "")
                val safeLabel = label.replace("|", " ").replace("\n", " ")
                listOf(
                    safeKey,
                    safeLabel,
                    if (isBack) "1" else "0",
                    equivalentMm.toString(),
                    minZoom.toString(),
                    maxZoom.toString(),
                ).joinToString("|")
            }

        fun decodeList(encoded: String): List<CameraSourceInfo> {
            if (encoded.isBlank()) return emptyList()
            return encoded.lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .mapNotNull { line ->
                    val parts = line.split("|")
                    if (parts.size < 3) return@mapNotNull null
                    CameraSourceInfo(
                        key = parts[0],
                        label = parts[1],
                        isBack = parts[2] == "1",
                        equivalentMm = parts.getOrNull(3)?.toFloatOrNull() ?: 0f,
                        minZoom = parts.getOrNull(4)?.toFloatOrNull() ?: 1f,
                        maxZoom = parts.getOrNull(5)?.toFloatOrNull() ?: 1f,
                    )
                }
                .toList()
        }
    }
}

/**
 * A single live tracked region (fused CV motion track + ML face/object detection) in normalized
 * display coordinates (`0f..1f`).
 */
data class TrackedRegion(
    val id: Int,
    val kind: String, // "face", "person", "object", "motion"
    val label: String,
    val confidence: Float,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val vx: Float = 0f,
    val vy: Float = 0f,
    val areaPercent: Float = 0f,
    val dwellSec: Float = 0f,
    val speedLabel: String = "",
    val directionLabel: String = "",
    val labelSource: String = "LOCAL",
    val attributes: List<String> = emptyList(),
)

/**
 * Compact structured snapshot of live motion kinematics, spatial 3x3 heatmap, scene brightness,
 * semantic ML labels, and tracked bounding boxes sent inside [WireMessage.TelemetrySnapshot].
 */
data class MotionSceneSummary(
    val activitySummary: String = "",
    val lightingCondition: String = "",
    val sceneBrightnessPercent: Int = 0,
    val illuminationShift: Float = 0f,
    val direction: String = "",
    val speed: String = "",
    val activeZone: String = "",
    val activeTrackCount: Int = 0,
    val boutDurationSec: Float = 0f,
    val peakScore: Float = 0f,
    val zoneHeat: List<Int> = List(9) { 0 },
    val sceneLabels: List<String> = emptyList(),
    val newSceneLabels: List<String> = emptyList(),
    val regions: List<TrackedRegion> = emptyList(),
    val faceCount: Int = regions.count { it.kind.equals("face", ignoreCase = true) },
) {
    fun encode(): String {
        fun clean(text: String): String = text
            .replace("\n", " ")
            .replace("\r", " ")
            .replace("|", "/")
            .replace(";", ",")
            .trim()

        val heatStr = (0 until 9).joinToString(",") { i ->
            (zoneHeat.getOrNull(i) ?: 0).coerceIn(0, 100).toString()
        }
        val labelsStr = sceneLabels.asSequence().take(8).joinToString(",") { clean(it).replace(",", " ") }
        val newLabelsStr = newSceneLabels.asSequence().take(6).joinToString(",") { clean(it).replace(",", " ") }
        val header = listOf(
            "H",
            clean(activitySummary),
            clean(lightingCondition),
            sceneBrightnessPercent.coerceIn(0, 100).toString(),
            round1(illuminationShift).toString(),
            clean(direction),
            clean(speed),
            clean(activeZone),
            activeTrackCount.coerceAtLeast(0).toString(),
            round1(boutDurationSec).toString(),
            round1(peakScore).toString(),
            heatStr,
            labelsStr,
            newLabelsStr,
        ).joinToString("|")

        val lines = mutableListOf(header)
        regions.take(6).forEach { r ->
            lines += listOf(
                "R",
                r.id.toString(),
                clean(r.kind),
                clean(r.label),
                round2(r.confidence).toString(),
                round3(r.left).toString(),
                round3(r.top).toString(),
                round3(r.right).toString(),
                round3(r.bottom).toString(),
                round3(r.vx).toString(),
                round3(r.vy).toString(),
                round1(r.areaPercent).toString(),
                round1(r.dwellSec).toString(),
                clean(r.speedLabel),
                clean(r.directionLabel),
                clean(r.labelSource),
                r.attributes.take(8).joinToString(",") { clean(it).replace(",", " ") },
            ).joinToString("|")
        }
        return lines.joinToString("\n")
    }

    companion object {
        private fun round1(v: Float): Float = (v * 10f).roundToInt() / 10f
        private fun round2(v: Float): Float = (v * 100f).roundToInt() / 100f
        private fun round3(v: Float): Float = (v * 1000f).roundToInt() / 1000f

        fun decode(encoded: String): MotionSceneSummary? {
            if (encoded.isBlank()) return null
            val lines = encoded.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
            val headerLine = lines.firstOrNull { it.startsWith("H|") } ?: return null
            val h = headerLine.split("|")
            if (h.size < 12) return null

            val heatParts = h.getOrNull(11).orEmpty().split(",").mapNotNull { it.toIntOrNull() }
            val heat = List(9) { idx -> heatParts.getOrNull(idx)?.coerceIn(0, 100) ?: 0 }
            val labels = h.getOrNull(12).orEmpty()
                .split(",")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            val newLabels = h.getOrNull(13).orEmpty()
                .split(",")
                .map { it.trim() }
                .filter { it.isNotEmpty() }

            val regions = lines.asSequence()
                .filter { it.startsWith("R|") }
                .mapNotNull { line ->
                    val p = line.split("|")
                    if (p.size < 9) return@mapNotNull null
                    TrackedRegion(
                        id = p[1].toIntOrNull() ?: 0,
                        kind = p[2].ifBlank { "motion" },
                        label = p[3].ifBlank { "Motion" },
                        confidence = p[4].toFloatOrNull()?.coerceIn(0f, 1f) ?: 0f,
                        left = p[5].toFloatOrNull()?.coerceIn(0f, 1f) ?: 0f,
                        top = p[6].toFloatOrNull()?.coerceIn(0f, 1f) ?: 0f,
                        right = p[7].toFloatOrNull()?.coerceIn(0f, 1f) ?: 0f,
                        bottom = p[8].toFloatOrNull()?.coerceIn(0f, 1f) ?: 0f,
                        vx = p.getOrNull(9)?.toFloatOrNull() ?: 0f,
                        vy = p.getOrNull(10)?.toFloatOrNull() ?: 0f,
                        areaPercent = p.getOrNull(11)?.toFloatOrNull() ?: 0f,
                        dwellSec = p.getOrNull(12)?.toFloatOrNull() ?: 0f,
                        speedLabel = p.getOrNull(13).orEmpty(),
                        directionLabel = p.getOrNull(14).orEmpty(),
                        labelSource = p.getOrNull(15)?.takeIf {
                            it in setOf(
                                "LOCAL",
                                "LEARNED_CACHE",
                                "CLOUD_LIVE",
                                "USER_TAUGHT"
                            )
                        } ?: "LOCAL",
                        attributes = p.getOrNull(16).orEmpty().split(",").filter(String::isNotBlank)
                            .take(8),
                    )
                }
                .toList()

            return MotionSceneSummary(
                activitySummary = h.getOrNull(1).orEmpty(),
                lightingCondition = h.getOrNull(2).orEmpty(),
                sceneBrightnessPercent = h.getOrNull(3)?.toIntOrNull()?.coerceIn(0, 100) ?: 0,
                illuminationShift = h.getOrNull(4)?.toFloatOrNull() ?: 0f,
                direction = h.getOrNull(5).orEmpty(),
                speed = h.getOrNull(6).orEmpty(),
                activeZone = h.getOrNull(7).orEmpty(),
                activeTrackCount = (h.getOrNull(8)?.toIntOrNull() ?: 0).coerceAtLeast(0),
                boutDurationSec = h.getOrNull(9)?.toFloatOrNull() ?: 0f,
                peakScore = h.getOrNull(10)?.toFloatOrNull() ?: 0f,
                zoneHeat = heat,
                sceneLabels = labels,
                newSceneLabels = newLabels,
                regions = regions,
            )
        }
    }
}

enum class StreamQuality(
    val label: String,
    val cameraMaxWidth: Int,
    val screenMaxWidth: Int,
    val jpegQuality: Int,
    val cameraIntervalMs: Long,
    val screenIntervalMs: Long,
) {
    LOW(
        label = "Low",
        cameraMaxWidth = 720,
        screenMaxWidth = 540,
        jpegQuality = 72,
        cameraIntervalMs = 55L,
        screenIntervalMs = 220L,
    ),
    MEDIUM(
        label = "Med",
        cameraMaxWidth = 1280,
        screenMaxWidth = 720,
        jpegQuality = 75,
        cameraIntervalMs = 42L,
        screenIntervalMs = 150L,
    ),
    HIGH(
        label = "High",
        cameraMaxWidth = 1920,
        screenMaxWidth = 960,
        jpegQuality = 82,
        cameraIntervalMs = 33L,
        screenIntervalMs = 100L,
    ),
    ;

    companion object {
        fun fromNameOrDefault(name: String): StreamQuality =
            entries.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) } ?: MEDIUM
    }
}

enum class CommandAction(val label: String) {
    PING("Ping"),
    VIBRATE("Vibrate"),
    RING("Ring Alert"),
    TOGGLE_FLASHLIGHT("Toggle Flashlight"),
    SHOW_NOTIFICATION("Send Notification"),
    START_CAMERA("Start Camera"),
    STOP_CAMERA("Stop Camera"),
    SWITCH_CAMERA("Switch Camera"),
    STOP_SCREEN("Stop Screen Share"),
    SET_STREAM_QUALITY("Stream Quality"),
    SPEAK_TEXT("Speak Text"),
    WAKE_SCREEN("Wake Screen"),
    REQUEST_SCREEN_SHARE("Request Screen Share"),
    START_AUDIO("Start Ambient Mic"),
    STOP_AUDIO("Stop Ambient Mic"),
    VOLUME_UP("Volume +"),
    VOLUME_DOWN("Volume -"),
    TOGGLE_MOTION("Toggle Motion"),
    SET_CAMERA_LENS("Select Camera Lens"),
    SET_CAMERA_ZOOM("Camera Zoom"),
    REQUEST_APP_LIST("Request App List"),
    UNINSTALL_APP("Uninstall App"),
    LAUNCH_APP("Launch App"),
    SET_CAMERA_BRIGHTNESS("Camera Brightness"),
    SET_MOTION_SENSITIVITY("Motion Sensitivity"),
    LIST_FORENSIC_SEGMENTS("List Forensic Archive"),
    FETCH_FORENSIC_SEGMENT("Fetch Forensic Segment"),
    ACK_FORENSIC_SEGMENT("Ack Forensic Segment"),
    SET_VIDEO_CODEC("Video Codec"),
    ENROLL_FACE_FROM_HOST("Enroll Face on Host"),
    SET_RETENTION_TTL_DAYS("Set Retention TTL"),
    UPDATE_LINK_METRICS("Update Link Metrics"),
    REQUEST_DIAGNOSTICS("Request Diagnostics"),
    REQUEST_KEYFRAME("Request Keyframe"),
    SET_FACE_RECOGNITION_CONFIG("Set Face Recognition Config"),
    ;

    companion object {
        fun fromNameOrNull(name: String): CommandAction? =
            entries.firstOrNull { it.name == name }
    }
}

enum class MonitorEventType(val label: String) {
    MOTION("Motion"),
    SOUND("Sound"),
    SPEECH("Speech"),
    BOOKMARK("Mark"),
    STATUS("Status"),
    ;

    companion object {
        fun fromNameOrDefault(name: String): MonitorEventType =
            entries.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) } ?: STATUS
    }
}

sealed interface WireMessage {
    data class TelemetrySnapshot(
        val deviceName: String,
        val manufacturer: String,
        val model: String,
        val androidVersion: String,
        val sdkInt: Int,
        val batteryPercent: Int,
        val isCharging: Boolean,
        val batteryTempC: Float,
        val ramUsedMb: Long,
        val ramTotalMb: Long,
        val storageUsedGb: Float,
        val storageTotalGb: Float,
        val networkType: String,
        val ipAddress: String,
        val cameraStreaming: Boolean,
        val cameraLens: CameraLens,
        val screenStreaming: Boolean,
        val flashlightOn: Boolean,
        val timestampMs: Long,
        val streamQuality: StreamQuality = StreamQuality.MEDIUM,
        val uptimeMinutes: Long = 0L,
        val screenOn: Boolean = true,
        val allAddresses: String = "",
        val audioStreaming: Boolean = false,
        val audioLevelDb: Float = -96f,
        val audioActive: Boolean = false,
        val motionTrackingEnabled: Boolean = false,
        val motionDetected: Boolean = false,
        val motionScore: Float = 0f,
        val activeCameraKey: String = "",
        val activeCameraLabel: String = "",
        val cameraZoomRatio: Float = 1f,
        val availableCamerasEncoded: String = "",
        val cameraBrightnessMode: CameraBrightnessMode = CameraBrightnessMode.AUTO,
        val sceneBrightnessPercent: Int = 0,
        val motionSensitivity: Int = 60,
        val motionSummaryEncoded: String = "",
        val videoCodecMode: VideoCodecMode = VideoCodecMode.H264,
    ) : WireMessage

    data class RemoteCommand(
        val id: String,
        val action: CommandAction,
        val message: String = "",
    ) : WireMessage

    data class CommandAck(
        val commandId: String,
        val action: CommandAction,
        val success: Boolean,
        val detail: String,
        val timestampMs: Long,
    ) : WireMessage

    data class HostStatusEvent(
        val message: String,
        val timestampMs: Long,
    ) : WireMessage

    data class MonitorEvent(
        val type: MonitorEventType,
        val title: String,
        val detail: String,
        val motionScore: Float = 0f,
        val audioLevelDb: Float = -96f,
        val location: String = "",
        val timestampMs: Long = 0L,
    ) : WireMessage

    data class AuthChallenge(
        val nonce: String,
    ) : WireMessage

    data class AuthResponse(
        val hmacHex: String,
    ) : WireMessage

    data class AuthResult(
        val authenticated: Boolean,
        val detail: String = "",
    ) : WireMessage

    data class AppListSnapshot(
        val apps: List<AppInfo>,
    ) : WireMessage

    data class ForensicSegmentListSnapshot(
        val segments: List<ForensicSegmentInfo>,
    ) : WireMessage

    /**
     * Host face recognition report. Carries the match result only — embeddings
     * never cross the wire. [memberId] is empty when the face matched nothing.
     */
    data class FaceObservationReport(
        val trackId: Int,
        val memberId: String,
        val displayName: String,
        val similarity: Float,
        val qualityScore: Float,
        val boxLeft: Float,
        val boxTop: Float,
        val boxRight: Float,
        val boxBottom: Float,
        val timestampMs: Long,
    ) : WireMessage

    /**
     * Face recognition configuration pushed from Viewer to Host.
     * Controls the similarity threshold for matching enrolled faces.
     * All fields are validated/coerced on parse (fromJson) and serialized
     * with safe bounds enforced.
     */
    data class FaceRecognitionConfig(
        val similarityThreshold: Float = 0.75f,
        val minFaceSizePx: Int = 64,
        val maxPitchDeg: Float = 25f,
        val maxYawDeg: Float = 30f,
        val minBlurVariance: Float = 40f,
    ) : WireMessage {
        // HARDened: Validate on construction
        init {
            require(similarityThreshold.coerceIn(0.5f, 0.95f) == similarityThreshold) { "similarityThreshold must be in [0.5, 0.95]" }
            require(minFaceSizePx.coerceIn(32, 256) == minFaceSizePx) { "minFaceSizePx must be in [32, 256]" }
            require(maxPitchDeg.coerceIn(10f, 60f) == maxPitchDeg && maxPitchDeg.isFinite()) { "maxPitchDeg must be finite in [10, 60]" }
            require(maxYawDeg.coerceIn(10f, 60f) == maxYawDeg && maxYawDeg.isFinite()) { "maxYawDeg must be finite in [10, 60]" }
            require(minBlurVariance.coerceIn(20f, 500f) == minBlurVariance && minBlurVariance.isFinite()) { "minBlurVariance must be finite in [20, 500]" }
        }

        fun toJson(): String {
            // HARDened: Ensure JSON output uses validated/coerced values
            val sim = similarityThreshold.coerceIn(0.5f, 0.95f)
            val minFace = minFaceSizePx.coerceIn(32, 256)
            val pitch = maxPitchDeg.coerceIn(10f, 60f).takeIf { it.isFinite() } ?: 25f
            val yaw = maxYawDeg.coerceIn(10f, 60f).takeIf { it.isFinite() } ?: 30f
            val blur = minBlurVariance.coerceIn(20f, 500f).takeIf { it.isFinite() } ?: 40f
            return "{\"similarityThreshold\":$sim,\"minFaceSizePx\":$minFace,\"maxPitchDeg\":$pitch,\"maxYawDeg\":$yaw,\"minBlurVariance\":$blur}"
        }

        companion object {
            fun fromJson(json: String): FaceRecognitionConfig {
                @Suppress("UNCHECKED_CAST")
                val map = runCatching {
                    com.shamim.remotemonitor.analysis.SimpleJsonParser(json).parseValue() as? Map<String, Any?>
                }.getOrNull() ?: return FaceRecognitionConfig()
                fun Any?.asFloat(default: Float): Float = (this as? Number)?.toFloat() ?: default
                fun Any?.asInt(default: Int): Int = (this as? Number)?.toInt() ?: default

                // HARDened: Validate and coerce all values to safe ranges
                val rawSim = map["similarityThreshold"].asFloat(0.75f)
                val rawMinFace = map["minFaceSizePx"].asInt(64)
                val rawPitch = map["maxPitchDeg"].asFloat(25f)
                val rawYaw = map["maxYawDeg"].asFloat(30f)
                val rawBlur = map["minBlurVariance"].asFloat(40f)

                return FaceRecognitionConfig(
                    similarityThreshold = rawSim.coerceIn(0.5f, 0.95f),
                    minFaceSizePx = rawMinFace.coerceIn(32, 256),
                    maxPitchDeg = rawPitch.coerceIn(10f, 60f),
                    maxYawDeg = rawYaw.coerceIn(10f, 60f),
                    minBlurVariance = rawBlur.coerceIn(20f, 500f),
                )
            }
        }
    }

    /**
     * Delta sync handshake: asks the peer for rows newer than [watermarksJson]
     * (`{table: maxUpdatedMs}`). JSON keeps the frame table-generic.
     */
    data class SyncRequest(
        val nodeId: String,
        val watermarksJson: String,
    ) : WireMessage

    /** Delta sync batch: [rowsJson] is a JSON array of versioned rows. */
    data class SyncBatch(
        val nodeId: String,
        val rowsJson: String,
    ) : WireMessage

    /** On-demand compact diagnostic snapshot (JSON payload + role + timestamp). */
    data class DiagnosticReport(
        val role: String,
        val snapshotJson: String,
        val timestampMs: Long,
    ) : WireMessage

    data class TeachHudObject(
        val trackId: Int,
        val label: String,
        val category: String = "",
        val attributes: List<String> = emptyList(),
    ) : WireMessage

    data class ForgetHudObject(val trackId: Int, val label: String = "") : WireMessage

    data class UpdateVisionProxyConfig(
        val baseUrl: String,
        val model: String = "",
        val enabled: Boolean = true,
    ) : WireMessage

    data class HostHealthTelemetry(
        val deviceModel: String? = null,
        val batteryPercent: Int? = null,
        val isCharging: Boolean? = null,
        val chargeSource: String? = null,
        val batteryTempC: Float? = null,
        val thermalStatus: String? = null,
        val thermalHeadroom: Float? = null,
        val hostServiceUptimeSec: Long? = null,
        val deviceBootUptimeSec: Long? = null,
        val motionState: String? = null,
        val accelPeakG: Float? = null,
        val proximityNear: Boolean? = null,
        val proximityCm: Float? = null,
        val timestampMs: Long = System.currentTimeMillis(),
    ) : WireMessage
}

data class AppInfo(
    val name: String,
    val packageName: String,
    val versionName: String,
    val isSystemApp: Boolean,
)

data class DiscoveredHost(
    val serviceName: String,
    val hostAddress: String,
    val port: Int,
)

data class ActivityLogEntry(
    val timestampMs: Long,
    val title: String,
    val detail: String,
    val isError: Boolean = false,
)
