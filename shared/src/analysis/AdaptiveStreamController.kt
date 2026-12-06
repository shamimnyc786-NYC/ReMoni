package com.shamim.remotemonitor.analysis

import com.shamim.remotemonitor.analysis.AdaptiveStreamController.Companion.THERMAL_ENTER_HEADROOM
import com.shamim.remotemonitor.protocol.StreamQuality
import kotlin.math.roundToInt

/**
 * Classifies the active transport path between Host and Viewer so the adaptive
 * stream controller can budget bitrate, FPS, and vision frequency appropriately.
 */
enum class TransportKind(
    val label: String,
    val bitrateScale: Float,
    val maxFpsCap: Int,
) {
    ETHERNET("Ethernet", 1.15f, 30),
    WIFI("Wi-Fi", 1.0f, 30),
    TAILSCALE_WIFI("Tailscale (Wi-Fi)", 0.90f, 30),
    TAILSCALE_CELLULAR("Tailscale (Cellular)", 0.50f, 18),
    CELLULAR("Cellular", 0.60f, 20),
    UNKNOWN("Unknown", 0.85f, 24),
    OFFLINE("Offline", 0.25f, 2),
    ;

    companion object {
        fun fromNetworkType(networkType: String, isTailscaleIp: Boolean = false): TransportKind {
            val lower = networkType.trim().lowercase()
            val hasVpn = isTailscaleIp || lower.contains("vpn") || lower.contains("tailscale")
            return when {
                (lower.isEmpty()) || (lower == "offline") || (lower == "none") -> OFFLINE
                lower.contains("ethernet") -> ETHERNET
                lower.contains("cell") || lower.contains("mobile") || lower.contains("lte") || lower.contains("5g") ->
                    if (hasVpn) TAILSCALE_CELLULAR else CELLULAR
                lower.contains("wi-fi") || lower.contains("wifi") ->
                    if (hasVpn) TAILSCALE_WIFI else WIFI
                hasVpn -> TAILSCALE_WIFI
                else -> UNKNOWN
            }
        }
    }
}

/**
 * Host thermal & power throttle tier protecting Galaxy A56 against overheating
 * or rapid battery drain while keeping audio and critical alerts prioritized.
 */
enum class ThermalTier(val label: String) {
    NOMINAL("Nominal"),
    WARM("Warm"),
    HOT("Hot"),
    CRITICAL("Critical"),
}

/**
 * Tailscale Low-Latency Adaptive Bitrate (ABR) Tiers for RemoteMonitor live streaming.
 *
 * Tiers:
 * - Direct P2P / Good (`rttMs < 150` & `tempC < 40`): 720p @ 20 fps, 1000 kbps
 * - International / Moderate (`rttMs 150..250` or `tempC 40..42`): 480p @ 18 fps, 650 kbps
 * - DERP Relay / Congested / Thermal Guard (`rttMs > 250` or DERP or `tempC >= 42`): 480p @ 12 fps, 380 kbps
 */
enum class AbrTier(
    val label: String,
    val width: Int,
    val height: Int,
    val fps: Int,
    val bitrateBps: Int,
) {
    GOOD_P2P("Direct P2P / Good", 1280, 720, 20, 1_000_000),
    MODERATE("International / Moderate", 1280, 720, 18, 650_000),
    CONGESTED_THERMAL("DERP / Thermal Guard", 1280, 720, 12, 380_000);

    companion object {
        fun select(rttMs: Long?, isDerp: Boolean, tempC: Float): AbrTier {
            val rtt = rttMs ?: 0L
            return when {
                (isDerp) || (rtt >= 520L) || (tempC >= 42f) -> CONGESTED_THERMAL
                (rtt in 180L..519L) || (tempC in 40f..42f) -> MODERATE
                else -> GOOD_P2P
            }
        }
    }
}

/**
 * Aggregated socket backpressure metrics observed by [HostServer].
 */
data class StreamBackpressureSnapshot(
    val droppedVideoFrames: Long = 0L,
    val droppedAudioChunks: Long = 0L,
    val stalledWrites: Long = 0L,
    val activeViewers: Int = 0,
    val pendingVideoFrames: Int = 0,
)

/**
 * All inputs evaluated by [AdaptiveStreamController] on each control tick.
 */
data class AdaptiveStreamInputs(
    val requestedQuality: StreamQuality,
    val rttMs: Long? = null,
    val backpressure: StreamBackpressureSnapshot = StreamBackpressureSnapshot(),
    val transport: TransportKind = TransportKind.WIFI,
    val batteryTempC: Float = 30f,
    val batteryPercent: Int = 100,
    val isCharging: Boolean = false,
    val nowMs: Long = 0L,
    /** `PowerManager.getThermalHeadroom()`; 1.0 == severe throttling. Null if unavailable. */
    val thermalHeadroom: Float? = null,
    /** `PowerManager` thermal status name (NONE/LIGHT/MODERATE/SEVERE/CRITICAL/EMERGENCY/SHUTDOWN). */
    val thermalStatus: String? = null,
)

/**
 * Concrete encoding, capture, and vision cadence targets emitted by [AdaptiveStreamController].
 */
data class AdaptiveStreamProfile(
    val effectiveQuality: StreamQuality,
    val cameraIntervalMs: Long,
    val cameraMaxWidth: Int,
    val jpegQuality: Int,
    val h264BitrateBps: Int,
    val h264Fps: Int,
    val visionIntervalMultiplier: Float,
    val skipHeavyVisionPasses: Boolean,
    val audioPriorityOnly: Boolean,
    val thermalTier: ThermalTier,
    val transport: TransportKind,
    val reason: String,
    /** False when OS thermal/SIOP pressure asks the host to skip non-essential local preview draws. */
    val previewEnabled: Boolean = true,
    /** OS thermal/SIOP load-shedding stage 0..4 (see [AdaptiveStreamController]). */
    val thermalStage: Int = 0,
) {
    fun compactSummary(): String =
        "${effectiveQuality.label} ${h264BitrateBps / 1000}kbps ${h264Fps}fps " +
            "(${cameraMaxWidth}px, JPEG $jpegQuality%, ${thermalTier.label}/${transport.label}: $reason)"
}

/**
 * Pure-Kotlin, allocation-light adaptive bitrate, FPS, resolution, and Host thermal/battery
 * throttle controller.
 *
 * Key properties:
 * - Scales down immediately on RTT spikes, frame drop backpressure, cellular/Tailscale links,
 *   rising battery temperature, or low battery.
 * - Uses hysteresis on both thermal thresholds (1.5°C band) and network recovery
 *   ([recoveryHoldMs]) so H.264/JPEG pipelines do not oscillate or thrash encoders.
 * - Always keeps ambient audio + critical motion/keyword alerting active; under severe thermal
 *   or low-battery stress, reduces heavy ML vision passes first and drops to low-FPS video.
 */
class AdaptiveStreamController(
    private val recoveryHoldMs: Long = 10_000L,
    private val resolutionRecoveryHoldMs: Long = (recoveryHoldMs * 3L).coerceAtLeast(30_000L),
    private val warmTempC: Float = 39.0f,
    private val hotTempC: Float = 42.0f,
    private val criticalTempC: Float = 45.0f,
    private val thermalHysteresisC: Float = 2.5f,
    private val lowBatteryPercent: Int = 20,
    private val criticalBatteryPercent: Int = 10,
    private val thermalRecoveryHoldMs: Long = 15_000L,
) {
    init {
        require(recoveryHoldMs >= 0 && resolutionRecoveryHoldMs >= 0 && thermalRecoveryHoldMs >= 0)
        require(warmTempC.isFinite() && hotTempC.isFinite() && criticalTempC.isFinite() &&
            warmTempC < hotTempC && hotTempC < criticalTempC) { "Thermal thresholds must increase" }
        require(thermalHysteresisC.isFinite() && thermalHysteresisC >= 0f)
        require(criticalBatteryPercent in 0..100 && lowBatteryPercent in criticalBatteryPercent..100)
    }
    private var thermalTier: ThermalTier = ThermalTier.NOMINAL
    private var thermalStage: Int = 0
    private var lastThermalPressureMs: Long = Long.MIN_VALUE / 4
    private var lastDroppedVideoFrames: Long = 0L
    private var lastStalledWrites: Long = 0L
    private var congestionLevel: Int = 0 // 0 = clear, 1 = mild, 2 = moderate, 3 = severe
    private var lastDegradeMs: Long = Long.MIN_VALUE / 4
    private var smoothedRttMs: Float? = null
    private var lastRequestedQuality: StreamQuality? = null
    private var activeMaxWidth: Int = 0
    private var lastResolutionHoldMs: Long = Long.MIN_VALUE / 4
    private var lastProfile: AdaptiveStreamProfile = defaultProfile(StreamQuality.MEDIUM)

    @Synchronized
    fun currentProfile(): AdaptiveStreamProfile = lastProfile

    @Synchronized
    fun reset(quality: StreamQuality = StreamQuality.MEDIUM) {
        thermalTier = ThermalTier.NOMINAL
        thermalStage = 0
        lastThermalPressureMs = Long.MIN_VALUE / 4
        lastDroppedVideoFrames = 0L
        lastStalledWrites = 0L
        congestionLevel = 0
        lastDegradeMs = Long.MIN_VALUE / 4
        smoothedRttMs = null
        lastRequestedQuality = null
        activeMaxWidth = 0
        lastResolutionHoldMs = Long.MIN_VALUE / 4
        lastProfile = defaultProfile(quality)
    }

    @Synchronized
    fun evaluate(inputs: AdaptiveStreamInputs): AdaptiveStreamProfile {
        val reasons = ArrayList<String>(4)

        // 1. Update smoothed RTT (EWMA, faster attack on spikes than recovery).
        val rtt = inputs.rttMs?.takeIf { it >= 0L }
        if (rtt != null) {
            val prev = smoothedRttMs
            smoothedRttMs = if (prev == null) {
                rtt.toFloat()
            } else {
                val alpha = if (rtt > prev) 0.45f else 0.22f
                prev + alpha * (rtt - prev)
            }
        }
        val effectiveRtt = smoothedRttMs

        // 2. Compute frame-drop / write-stall deltas since last tick.
        val dropDelta = (inputs.backpressure.droppedVideoFrames - lastDroppedVideoFrames).coerceAtLeast(0L)
        val stallDelta = (inputs.backpressure.stalledWrites - lastStalledWrites).coerceAtLeast(0L)
        lastDroppedVideoFrames = inputs.backpressure.droppedVideoFrames.coerceAtLeast(0L)
        lastStalledWrites = inputs.backpressure.stalledWrites.coerceAtLeast(0L)

        val instantCongestion = computeInstantCongestion(
            currentLevel = congestionLevel,
            rttMs = effectiveRtt,
            dropDelta = dropDelta,
            stallDelta = stallDelta,
            pendingFrames = inputs.backpressure.pendingVideoFrames,
        )
        if (instantCongestion > congestionLevel) {
            congestionLevel = instantCongestion
            lastDegradeMs = inputs.nowMs
        } else if (instantCongestion < congestionLevel) {
            if (inputs.nowMs - lastDegradeMs >= recoveryHoldMs) {
                congestionLevel = (congestionLevel - 1).coerceAtLeast(instantCongestion)
                lastDegradeMs = inputs.nowMs
            }
        } else if (instantCongestion > 0) {
            // Sustain hold timer while congestion remains active.
            lastDegradeMs = inputs.nowMs
        }

        // 3. Update Host thermal tier with hysteresis to prevent rapid flapping.
        thermalTier = updateThermalTier(thermalTier, inputs.batteryTempC)

        // 3b. OS thermal/SIOP stage: step up instantly, step down one stage per hold window.
        val rawStage =
            classifyThermalStage(inputs.thermalHeadroom, inputs.thermalStatus, thermalStage)
        if (rawStage > thermalStage) {
            thermalStage = rawStage
            lastThermalPressureMs = inputs.nowMs
        } else if (rawStage < thermalStage) {
            if (inputs.nowMs - lastThermalPressureMs >= thermalRecoveryHoldMs) {
                thermalStage -= 1
                lastThermalPressureMs = inputs.nowMs
            }
        } else if (thermalStage > 0) {
            lastThermalPressureMs = inputs.nowMs
        }

        // 4. Evaluate battery policy (only throttles when not charging).
        val lowBattery = !inputs.isCharging && inputs.batteryPercent in 0..lowBatteryPercent
        val criticalBattery = !inputs.isCharging && inputs.batteryPercent in 0..criticalBatteryPercent

        // 5. Start from user-requested baseline quality parameters.
        var bitrateBps = baseBitrateFor(inputs.requestedQuality)
        var targetFps = baseFpsFor(inputs.requestedQuality)
        var maxWidth = inputs.requestedQuality.cameraMaxWidth
        var jpegQuality = inputs.requestedQuality.jpegQuality
        var visionMultiplier = 1.0f
        var skipHeavyVision = false
        var audioPriorityOnly = false

        // 6. Apply transport scaling and Tailscale ABR tiers.
        val isTailscale = inputs.transport == TransportKind.TAILSCALE_WIFI || inputs.transport == TransportKind.TAILSCALE_CELLULAR
        if (isTailscale) {
            val isDerp = (inputs.rttMs ?: 0L) >= 720L || congestionLevel >= 3
            val tier = AbrTier.select(inputs.rttMs, isDerp, inputs.batteryTempC)
            bitrateBps = bitrateBps.coerceAtMost(tier.bitrateBps)
            targetFps = targetFps.coerceAtMost(tier.fps).coerceAtMost(inputs.transport.maxFpsCap)
            maxWidth = maxWidth.coerceAtMost(tier.width)
            if (inputs.transport == TransportKind.TAILSCALE_CELLULAR) {
                maxWidth = maxWidth.coerceAtMost(StreamQuality.LOW.cameraMaxWidth)
                jpegQuality = jpegQuality.coerceAtMost(58)
            }
            reasons.add(inputs.transport.label)
            reasons.add(tier.label)
        } else if (inputs.transport != TransportKind.WIFI && inputs.transport != TransportKind.ETHERNET) {
            bitrateBps = (bitrateBps * inputs.transport.bitrateScale).roundToInt()
            targetFps = targetFps.coerceAtMost(inputs.transport.maxFpsCap)
            when (inputs.transport) {
                TransportKind.CELLULAR -> {
                    maxWidth = maxWidth.coerceAtMost(StreamQuality.LOW.cameraMaxWidth)
                    bitrateBps = bitrateBps.coerceAtMost(1_500_000)
                    jpegQuality = jpegQuality.coerceAtMost(58)
                    reasons.add(inputs.transport.label)
                }

                TransportKind.OFFLINE -> {
                    reasons.add("Offline")
                }

                else -> {}
            }
        }

        // 7. Apply network RTT / backpressure congestion step-downs.
        //    L1 & L2 adapt bitrate and FPS in-place (keeping <=1280px MEDIUM width intact) so HEVC/H.264
        //    hardware encoders/decoders do not tear down and recreate MediaCodec on transient jitter.
        when (congestionLevel) {
            1 -> {
                bitrateBps = (bitrateBps * 0.78f).roundToInt()
                targetFps = minOf(targetFps, (targetFps * 0.80f).roundToInt().coerceAtLeast(15))
                jpegQuality = (jpegQuality - 8).coerceAtLeast(42)
                reasons.add("RTT/Backpressure L1")
            }
            2 -> {
                bitrateBps = (bitrateBps * 0.52f).roundToInt()
                targetFps = targetFps.coerceAtMost(15)
                maxWidth = maxWidth.coerceAtMost(StreamQuality.MEDIUM.cameraMaxWidth)
                jpegQuality = jpegQuality.coerceAtMost(48)
                visionMultiplier = maxOf(visionMultiplier, 1.5f)
                reasons.add("RTT/Backpressure L2")
            }
            3 -> {
                bitrateBps = (bitrateBps * 0.25f).roundToInt().coerceAtMost(550_000)
                targetFps = targetFps.coerceAtMost(6)
                maxWidth = maxWidth.coerceAtMost(640)
                jpegQuality = jpegQuality.coerceAtMost(40)
                visionMultiplier = maxOf(visionMultiplier, 2.2f)
                skipHeavyVision = true
                reasons.add("Severe Congestion")
            }
        }

        // 8. Apply Host thermal throttling.
        when (thermalTier) {
            ThermalTier.NOMINAL -> Unit
            ThermalTier.WARM -> {
                targetFps = targetFps.coerceAtMost(18)
                bitrateBps = (bitrateBps * 0.80f).roundToInt()
                visionMultiplier = maxOf(visionMultiplier, 1.6f)
                reasons.add("Thermal Warm")
            }
            ThermalTier.HOT -> {
                targetFps = targetFps.coerceAtMost(10)
                bitrateBps = (bitrateBps * 0.50f).roundToInt()
                maxWidth = maxWidth.coerceAtMost(720)
                jpegQuality = jpegQuality.coerceAtMost(46)
                visionMultiplier = maxOf(visionMultiplier, 2.5f)
                skipHeavyVision = true
                reasons.add("Thermal Hot")
            }
            ThermalTier.CRITICAL -> {
                targetFps = targetFps.coerceAtMost(2)
                bitrateBps = bitrateBps.coerceAtMost(150_000)
                maxWidth = maxWidth.coerceAtMost(480)
                jpegQuality = jpegQuality.coerceAtMost(38)
                visionMultiplier = maxOf(visionMultiplier, 4.0f)
                skipHeavyVision = true
                audioPriorityOnly = true
                reasons.add("Thermal Critical")
            }
        }

        // 8b. OS thermal / Samsung SIOP staging (headroom + PowerManager status), strict priority:
        //     S1 sheds ML + local preview only; S2..S4 then step video bitrate/FPS down in-place
        //     (no MediaCodec re-create) instead of letting the Exynos encoder oscillate or drop frames.
        if (thermalStage >= 1) {
            visionMultiplier = maxOf(visionMultiplier, 2.0f + 0.5f * (thermalStage - 1))
            skipHeavyVision = true
            reasons.add("SIOP S$thermalStage: ML+preview shed")
        }
        when (thermalStage) {
            2 -> {
                bitrateBps = (bitrateBps * 0.75f).roundToInt()
                targetFps = targetFps.coerceAtMost(20)
            }

            3 -> {
                bitrateBps = (bitrateBps * 0.50f).roundToInt()
                targetFps = targetFps.coerceAtMost(15)
            }

            4 -> {
                bitrateBps = (bitrateBps * 0.35f).roundToInt()
                targetFps = targetFps.coerceAtMost(10)
            }
        }

        // 9. Apply Host battery preservation policy.
        if (criticalBattery) {
            targetFps = targetFps.coerceAtMost(2)
            bitrateBps = bitrateBps.coerceAtMost(150_000)
            maxWidth = maxWidth.coerceAtMost(480)
            jpegQuality = jpegQuality.coerceAtMost(38)
            visionMultiplier = maxOf(visionMultiplier, 3.5f)
            skipHeavyVision = true
            audioPriorityOnly = true
            reasons.add("Battery ${inputs.batteryPercent}%")
        } else if (lowBattery) {
            targetFps = targetFps.coerceAtMost(10)
            bitrateBps = (bitrateBps * 0.65f).roundToInt()
            maxWidth = maxWidth.coerceAtMost(720)
            jpegQuality = jpegQuality.coerceAtMost(48)
            visionMultiplier = maxOf(visionMultiplier, 2.0f)
            skipHeavyVision = true
            reasons.add("Low Battery ${inputs.batteryPercent}%")
        }

        // Clamp final bounds safely and apply resolution upgrade hold to prevent MediaCodec thrash.
        val finalFps = targetFps.coerceAtMost(inputs.transport.maxFpsCap).coerceIn(MIN_FPS, MAX_FPS)
        val finalBitrate = bitrateBps.coerceIn(MIN_H264_BITRATE_BPS, MAX_H264_BITRATE_BPS)
        val rawWidth = maxWidth.coerceIn(MIN_CAMERA_WIDTH, MAX_CAMERA_WIDTH)
        val finalWidth = stabilizeCameraWidth(
            requestedQuality = inputs.requestedQuality,
            rawWidth = rawWidth,
            nowMs = inputs.nowMs,
        )
        val finalJpegQuality = jpegQuality.coerceIn(32, 85)
        val cameraIntervalMs = ((1000L + finalFps - 1) / finalFps).coerceIn(33L, 1_500L)

        val effectiveQuality = when {
            finalBitrate <= 1_500_000 || finalWidth <= StreamQuality.LOW.cameraMaxWidth -> StreamQuality.LOW
            finalBitrate <= 2_500_000 || finalWidth <= StreamQuality.MEDIUM.cameraMaxWidth -> StreamQuality.MEDIUM
            else -> StreamQuality.HIGH
        }

        val profile = AdaptiveStreamProfile(
            effectiveQuality = effectiveQuality,
            cameraIntervalMs = cameraIntervalMs,
            cameraMaxWidth = finalWidth,
            jpegQuality = finalJpegQuality,
            h264BitrateBps = finalBitrate,
            h264Fps = finalFps,
            visionIntervalMultiplier = visionMultiplier,
            skipHeavyVisionPasses = skipHeavyVision,
            audioPriorityOnly = audioPriorityOnly,
            thermalTier = thermalTier,
            transport = inputs.transport,
            reason = if (reasons.isEmpty()) "Nominal" else reasons.joinToString(" + "),
            previewEnabled = thermalStage == 0,
            thermalStage = thermalStage,
        )
        lastProfile = profile
        return profile
    }

    private fun stabilizeCameraWidth(
        requestedQuality: StreamQuality,
        rawWidth: Int,
        nowMs: Long,
    ): Int {
        val qualityChanged =
            lastRequestedQuality != null && lastRequestedQuality != requestedQuality
        lastRequestedQuality = requestedQuality
        if (activeMaxWidth <= 0 || qualityChanged) {
            activeMaxWidth = rawWidth
            lastResolutionHoldMs = nowMs
            return activeMaxWidth
        }
        if (rawWidth < activeMaxWidth) {
            // Downscale immediately when severe congestion, thermal, or battery demands it.
            activeMaxWidth = rawWidth
            lastResolutionHoldMs = nowMs
        } else if (rawWidth == activeMaxWidth) {
            if (rawWidth < requestedQuality.cameraMaxWidth) {
                lastResolutionHoldMs = nowMs
            }
        } else {
            // Hold lower resolution until conditions remain clear for resolutionRecoveryHoldMs.
            if (nowMs - lastResolutionHoldMs >= resolutionRecoveryHoldMs) {
                activeMaxWidth = rawWidth
                lastResolutionHoldMs = nowMs
            }
        }
        return activeMaxWidth
    }

    private fun computeInstantCongestion(
        currentLevel: Int,
        rttMs: Float?,
        dropDelta: Long,
        stallDelta: Long,
        pendingFrames: Int,
    ): Int {
        var level = 0
        if (rttMs != null) {
            // Apply asymmetric enter/exit hysteresis bands so intercontinental Tailscale RTT
            // jitter (~300–450ms) does not oscillate between congestion levels.
            val l3Threshold = if (currentLevel >= 3) 720f else 900f
            val l2Threshold = if (currentLevel >= 2) 400f else 520f
            val l1Threshold = if (currentLevel >= 1) 190f else 240f
            val rttLevel = when {
                rttMs >= l3Threshold -> 3
                rttMs >= l2Threshold -> 2
                rttMs >= l1Threshold -> 1
                else -> 0
            }
            level = maxOf(level, rttLevel)
        }
        if (stallDelta > 0L || dropDelta >= 12L) {
            level = maxOf(level, 3)
        } else if (dropDelta >= 4L || pendingFrames >= 2) {
            level = maxOf(level, 2)
        } else if (dropDelta >= 1L) {
            level = maxOf(level, 1)
        }
        return level
    }

    /**
     * Maps OS thermal signals to a load-shedding stage (0 = nominal .. 4 = emergency).
     * A stage is *entered* at [THERMAL_ENTER_HEADROOM] and only *held* down to
     * `enter - THERMAL_HEADROOM_HYSTERESIS`, so the encoder never oscillates around a threshold.
     */
    private fun classifyThermalStage(headroom: Float?, status: String?, current: Int): Int {
        val validHeadroom = headroom != null && headroom.isFinite() && headroom >= 0f
        val validStatus = status?.trim()?.uppercase() in setOf(
            "NONE", "NOMINAL", "LIGHT", "MODERATE", "SEVERE", "CRITICAL", "EMERGENCY", "SHUTDOWN",
        )
        if (!validHeadroom && !validStatus) return current
        var stage = when (status?.trim()?.uppercase()) {
            "LIGHT" -> 1
            "MODERATE" -> 2
            "SEVERE" -> 3
            "CRITICAL", "EMERGENCY", "SHUTDOWN" -> 4
            else -> 0
        }
        if (headroom != null && headroom.isFinite() && headroom >= 0f) {
            for (candidate in 4 downTo 1) {
                val enter = THERMAL_ENTER_HEADROOM[candidate - 1]
                val threshold =
                    if (current >= candidate) enter - THERMAL_HEADROOM_HYSTERESIS else enter
                if (headroom >= threshold) {
                    stage = maxOf(stage, candidate)
                    break
                }
            }
        }
        return stage
    }

    private fun updateThermalTier(current: ThermalTier, tempC: Float): ThermalTier {
        if (!tempC.isFinite() || tempC <= 0f) return current
        return when (current) {
            ThermalTier.NOMINAL -> when {
                tempC >= criticalTempC -> ThermalTier.CRITICAL
                tempC >= hotTempC -> ThermalTier.HOT
                tempC >= warmTempC -> ThermalTier.WARM
                else -> ThermalTier.NOMINAL
            }
            ThermalTier.WARM -> when {
                tempC >= criticalTempC -> ThermalTier.CRITICAL
                tempC >= hotTempC -> ThermalTier.HOT
                tempC <= warmTempC - thermalHysteresisC -> ThermalTier.NOMINAL
                else -> ThermalTier.WARM
            }
            ThermalTier.HOT -> when {
                tempC >= criticalTempC -> ThermalTier.CRITICAL
                tempC <= hotTempC - thermalHysteresisC -> {
                    if (tempC <= warmTempC - thermalHysteresisC) ThermalTier.NOMINAL else ThermalTier.WARM
                }
                else -> ThermalTier.HOT
            }
            ThermalTier.CRITICAL -> when {
                tempC <= criticalTempC - thermalHysteresisC -> {
                    when {
                        tempC <= warmTempC - thermalHysteresisC -> ThermalTier.NOMINAL
                        tempC <= hotTempC - thermalHysteresisC -> ThermalTier.WARM
                        else -> ThermalTier.HOT
                    }
                }
                else -> ThermalTier.CRITICAL
            }
        }
    }

    companion object {
        /** Headroom enter thresholds for stages 1..4 (OS headroom 1.0 == severe throttling). */
        private val THERMAL_ENTER_HEADROOM = floatArrayOf(0.75f, 0.85f, 0.95f, 1.15f)
        private const val THERMAL_HEADROOM_HYSTERESIS = 0.07f

        const val MIN_H264_BITRATE_BPS: Int = 90_000
        const val MAX_H264_BITRATE_BPS: Int = 12_000_000
        const val MIN_FPS: Int = 2
        const val MAX_FPS: Int = 30
        const val MIN_CAMERA_WIDTH: Int = 320
        const val MAX_CAMERA_WIDTH: Int = 1920

        fun baseBitrateFor(quality: StreamQuality): Int = when (quality) {
            StreamQuality.LOW -> 2_500_000
            StreamQuality.MEDIUM -> 5_000_000
            StreamQuality.HIGH -> 8_500_000
        }

        fun baseFpsFor(quality: StreamQuality): Int = when (quality) {
            StreamQuality.LOW -> 30
            StreamQuality.MEDIUM -> 30
            StreamQuality.HIGH -> 30
        }

        fun defaultProfile(quality: StreamQuality): AdaptiveStreamProfile {
            val fps = baseFpsFor(quality)
            return AdaptiveStreamProfile(
                effectiveQuality = quality,
                cameraIntervalMs = quality.cameraIntervalMs,
                cameraMaxWidth = quality.cameraMaxWidth,
                jpegQuality = quality.jpegQuality,
                h264BitrateBps = baseBitrateFor(quality),
                h264Fps = fps,
                visionIntervalMultiplier = 1.0f,
                skipHeavyVisionPasses = false,
                audioPriorityOnly = false,
                thermalTier = ThermalTier.NOMINAL,
                transport = TransportKind.WIFI,
                reason = "Nominal",
            )
        }
    }
}
