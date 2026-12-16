package com.shamim.remotemonitor.analysis

import com.shamim.remotemonitor.protocol.StreamQuality
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AdaptiveStreamControllerTest {

    @Test
    fun transportKindClassifiesWifiCellularTailscaleAndOfflineAccurately() {
        assertEquals(TransportKind.ETHERNET, TransportKind.fromNetworkType("Ethernet"))
        assertEquals(TransportKind.WIFI, TransportKind.fromNetworkType("Wi-Fi"))
        assertEquals(TransportKind.TAILSCALE_WIFI, TransportKind.fromNetworkType("Wi-Fi (VPN)"))
        assertEquals(TransportKind.TAILSCALE_WIFI, TransportKind.fromNetworkType("Wi-Fi", isTailscaleIp = true))
        assertEquals(TransportKind.CELLULAR, TransportKind.fromNetworkType("Cellular"))
        assertEquals(TransportKind.TAILSCALE_CELLULAR, TransportKind.fromNetworkType("Cellular (VPN)"))
        assertEquals(TransportKind.TAILSCALE_CELLULAR, TransportKind.fromNetworkType("5G LTE", isTailscaleIp = true))
        assertEquals(TransportKind.OFFLINE, TransportKind.fromNetworkType("Offline"))
        assertEquals(TransportKind.OFFLINE, TransportKind.fromNetworkType(""))
        assertEquals(TransportKind.UNKNOWN, TransportKind.fromNetworkType("Bluetooth"))
    }

    @Test
    fun defaultProfilesStartAtHdHevcTargetsNeverCif8Fps() {
        val med = AdaptiveStreamController.defaultProfile(StreamQuality.MEDIUM)
        assertEquals(1280, med.cameraMaxWidth)
        assertTrue(med.h264Fps in 24..30, "Expected MED startup FPS in 24..30, got ${med.h264Fps}")
        assertTrue(
            med.h264BitrateBps in 3_000_000..6_000_000,
            "Expected MED bitrate in 3.0..6.0Mbps, got ${med.h264BitrateBps}"
        )

        val low = AdaptiveStreamController.defaultProfile(StreamQuality.LOW)
        assertEquals(960, low.cameraMaxWidth)
        assertTrue(low.h264Fps in 24..30, "Expected LOW startup FPS in 24..30, got ${low.h264Fps}")
        assertTrue(
            low.h264BitrateBps in 1_500_000..3_500_000,
            "Expected LOW bitrate in 1.5..3.5Mbps, got ${low.h264BitrateBps}"
        )

        val high = AdaptiveStreamController.defaultProfile(StreamQuality.HIGH)
        assertEquals(1920, high.cameraMaxWidth)
        assertTrue(
            high.h264Fps in 24..30,
            "Expected HIGH startup FPS in 24..30, got ${high.h264Fps}"
        )
        assertTrue(
            high.h264BitrateBps in 6_000_000..10_000_000,
            "Expected HIGH bitrate in 6.0..10.0Mbps, got ${high.h264BitrateBps}"
        )
    }

    @Test
    fun rttSpikeAndBackpressureScaleDownAndHoldBeforeRecovery() {
        val controller = AdaptiveStreamController(recoveryHoldMs = 10_000L)

        // Baseline healthy Wi-Fi HIGH profile.
        val nominal = controller.evaluate(
            AdaptiveStreamInputs(
                requestedQuality = StreamQuality.HIGH,
                rttMs = 35L,
                transport = TransportKind.WIFI,
                batteryTempC = 32f,
                batteryPercent = 85,
                nowMs = 1_000L,
            ),
        )
        assertEquals(StreamQuality.HIGH, nominal.effectiveQuality)
        assertEquals(30, nominal.h264Fps)
        assertEquals(8_500_000, nominal.h264BitrateBps)
        assertFalse(nominal.skipHeavyVisionPasses)

        // Sudden RTT spike + dropped frames -> immediate downgrade to severe congestion.
        val congested = controller.evaluate(
            AdaptiveStreamInputs(
                requestedQuality = StreamQuality.HIGH,
                rttMs = 950L,
                backpressure = StreamBackpressureSnapshot(
                    droppedVideoFrames = 14L,
                    stalledWrites = 1L,
                    activeViewers = 1,
                    pendingVideoFrames = 2,
                ),
                transport = TransportKind.WIFI,
                batteryTempC = 32f,
                batteryPercent = 85,
                nowMs = 3_000L,
            ),
        )
        assertTrue(congested.h264BitrateBps < nominal.h264BitrateBps / 2)
        assertTrue(congested.h264Fps <= 6)
        assertTrue(congested.skipHeavyVisionPasses)
        assertEquals(StreamQuality.LOW, congested.effectiveQuality)

        // Even if RTT improves immediately 2s later, recovery hold keeps congestion stepped down.
        val held = controller.evaluate(
            AdaptiveStreamInputs(
                requestedQuality = StreamQuality.HIGH,
                rttMs = 30L,
                backpressure = StreamBackpressureSnapshot(
                    droppedVideoFrames = 14L,
                    stalledWrites = 1L,
                    activeViewers = 1,
                    pendingVideoFrames = 0,
                ),
                transport = TransportKind.WIFI,
                batteryTempC = 32f,
                batteryPercent = 85,
                nowMs = 5_000L,
            ),
        )
        assertTrue(held.h264Fps <= 6, "Expected congestion hold before recoveryHoldMs elapses")

        // After repeated low-RTT samples and multiple recoveryHoldMs windows, bitrate steps back up.
        var recovered = held
        var now = 15_000L
        repeat(6) {
            recovered = controller.evaluate(
                AdaptiveStreamInputs(
                    requestedQuality = StreamQuality.HIGH,
                    rttMs = 25L,
                    backpressure = StreamBackpressureSnapshot(
                        droppedVideoFrames = 14L,
                        stalledWrites = 1L,
                        activeViewers = 1,
                        pendingVideoFrames = 0,
                    ),
                    transport = TransportKind.WIFI,
                    batteryTempC = 32f,
                    batteryPercent = 85,
                    nowMs = now,
                ),
            )
            now += 11_000L
        }
        assertEquals(StreamQuality.HIGH, recovered.effectiveQuality)
        assertEquals(30, recovered.h264Fps)
        assertFalse(recovered.skipHeavyVisionPasses)
    }

    @Test
    fun tailscaleCellularCapsResolutionFpsAndBitrateEvenAtLowRtt() {
        val controller = AdaptiveStreamController()
        val cellProfile = controller.evaluate(
            AdaptiveStreamInputs(
                requestedQuality = StreamQuality.HIGH,
                rttMs = 60L,
                transport = TransportKind.TAILSCALE_CELLULAR,
                batteryTempC = 30f,
                batteryPercent = 90,
                nowMs = 1_000L,
            ),
        )
        assertTrue(cellProfile.h264Fps <= TransportKind.TAILSCALE_CELLULAR.maxFpsCap)
        assertTrue(cellProfile.cameraMaxWidth <= StreamQuality.LOW.cameraMaxWidth)
        assertTrue(cellProfile.jpegQuality <= 58)
        assertTrue(cellProfile.h264BitrateBps <= 1_600_000)
        assertTrue(cellProfile.reason.contains("Tailscale (Cellular)"))
    }

    @Test
    fun thermalThrottlingAppliesHysteresisAndProtectsAudioPriorityAtCriticalTemp() {
        val controller = AdaptiveStreamController(
            warmTempC = 39.0f,
            hotTempC = 42.0f,
            criticalTempC = 45.0f,
            thermalHysteresisC = 1.5f,
        )

        val warm = controller.evaluate(
            AdaptiveStreamInputs(
                requestedQuality = StreamQuality.HIGH,
                batteryTempC = 39.5f,
                nowMs = 1_000L,
            ),
        )
        assertEquals(ThermalTier.WARM, warm.thermalTier)
        assertTrue(warm.h264Fps <= 18)
        assertFalse(warm.skipHeavyVisionPasses)

        // Dropping to 38.5C is inside hysteresis band (39.0 - 1.5 = 37.5C), so stays WARM.
        val stillWarm = controller.evaluate(
            AdaptiveStreamInputs(
                requestedQuality = StreamQuality.HIGH,
                batteryTempC = 38.5f,
                nowMs = 2_000L,
            ),
        )
        assertEquals(ThermalTier.WARM, stillWarm.thermalTier)

        // Escalate to HOT -> skips heavy vision passes and caps FPS <= 10.
        val hot = controller.evaluate(
            AdaptiveStreamInputs(
                requestedQuality = StreamQuality.HIGH,
                batteryTempC = 42.5f,
                nowMs = 3_000L,
            ),
        )
        assertEquals(ThermalTier.HOT, hot.thermalTier)
        assertTrue(hot.skipHeavyVisionPasses)
        assertTrue(hot.h264Fps <= 10)
        assertFalse(hot.audioPriorityOnly)

        // Escalate to CRITICAL -> audioPriorityOnly enabled, FPS <= 2, bitrate <= 150 kbps.
        val critical = controller.evaluate(
            AdaptiveStreamInputs(
                requestedQuality = StreamQuality.HIGH,
                batteryTempC = 45.6f,
                nowMs = 4_000L,
            ),
        )
        assertEquals(ThermalTier.CRITICAL, critical.thermalTier)
        assertTrue(critical.audioPriorityOnly)
        assertTrue(critical.skipHeavyVisionPasses)
        assertTrue(critical.h264Fps <= 2)
        assertTrue(critical.h264BitrateBps <= 150_000)

        // Cooling below 37.5C returns cleanly to NOMINAL.
        val cooled = controller.evaluate(
            AdaptiveStreamInputs(
                requestedQuality = StreamQuality.HIGH,
                batteryTempC = 36.5f,
                nowMs = 5_000L,
            ),
        )
        assertEquals(ThermalTier.NOMINAL, cooled.thermalTier)
        assertFalse(cooled.audioPriorityOnly)
        assertFalse(cooled.skipHeavyVisionPasses)
    }

    @Test
    fun lowAndCriticalBatteryThrottleOnlyWhenDischarging() {
        val controller = AdaptiveStreamController()

        val lowDischarging = controller.evaluate(
            AdaptiveStreamInputs(
                requestedQuality = StreamQuality.HIGH,
                batteryPercent = 18,
                isCharging = false,
                nowMs = 1_000L,
            ),
        )
        assertTrue(lowDischarging.skipHeavyVisionPasses)
        assertTrue(lowDischarging.h264Fps <= 10)
        assertFalse(lowDischarging.audioPriorityOnly)

        val criticalDischarging = controller.evaluate(
            AdaptiveStreamInputs(
                requestedQuality = StreamQuality.HIGH,
                batteryPercent = 8,
                isCharging = false,
                nowMs = 2_000L,
            ),
        )
        assertTrue(criticalDischarging.audioPriorityOnly)
        assertTrue(criticalDischarging.h264Fps <= 2)

        // Plugging in charger lifts battery throttle immediately.
        val charging = controller.evaluate(
            AdaptiveStreamInputs(
                requestedQuality = StreamQuality.HIGH,
                batteryPercent = 8,
                isCharging = true,
                nowMs = 3_000L,
            ),
        )
        assertFalse(charging.audioPriorityOnly)
        assertFalse(charging.skipHeavyVisionPasses)
        assertEquals(30, charging.h264Fps)
    }

    @Test
    fun internationalTailscaleRttJitterDoesNotFlapResolutionBetweenL1AndL2() {
        val controller = AdaptiveStreamController(recoveryHoldMs = 10_000L)
        val rttSamples = longArrayOf(333L, 435L, 402L, 317L, 398L, 445L, 360L, 430L, 340L, 418L)
        var now = 1_000L
        val widths = mutableSetOf<Int>()
        for (rtt in rttSamples) {
            val profile = controller.evaluate(
                AdaptiveStreamInputs(
                    requestedQuality = StreamQuality.MEDIUM,
                    rttMs = rtt,
                    transport = TransportKind.TAILSCALE_WIFI,
                    batteryTempC = 33f,
                    batteryPercent = 80,
                    nowMs = now,
                ),
            )
            widths += profile.cameraMaxWidth
            assertFalse(
                profile.reason.contains("L2"),
                "Intercontinental Tailscale jitter (${rtt}ms) should remain in L1, got: ${profile.reason}",
            )
            now += 2_000L
        }
        assertEquals(
            setOf(StreamQuality.MEDIUM.cameraMaxWidth),
            widths,
            "Expected constant MEDIUM width across Tailscale RTT jitter",
        )
    }

    @Test
    fun moderateL2CongestionAdaptsBitrateAndFpsWithoutShrinkingMediumResolution() {
        val controller = AdaptiveStreamController(recoveryHoldMs = 10_000L)
        val baseline = controller.evaluate(
            AdaptiveStreamInputs(
                requestedQuality = StreamQuality.MEDIUM,
                rttMs = 320L,
                transport = TransportKind.TAILSCALE_WIFI,
                nowMs = 1_000L,
            ),
        )
        // Sustained spike past L2 enter threshold (520ms) + transient drop burst.
        val l2 = controller.evaluate(
            AdaptiveStreamInputs(
                requestedQuality = StreamQuality.MEDIUM,
                rttMs = 620L,
                backpressure = StreamBackpressureSnapshot(
                    droppedVideoFrames = 5L,
                    activeViewers = 1
                ),
                transport = TransportKind.TAILSCALE_WIFI,
                nowMs = 3_000L,
            ),
        )
        assertTrue(l2.reason.contains("L2"))
        assertTrue(l2.h264BitrateBps < baseline.h264BitrateBps)
        assertTrue(l2.h264Fps <= 15)
        assertEquals(
            StreamQuality.MEDIUM.cameraMaxWidth,
            l2.cameraMaxWidth,
            "L2 congestion must keep MEDIUM width intact to avoid MediaCodec teardown",
        )

        // RTT dipping slightly into the hysteresis band (460ms >= 400ms exit) stays in L2 rather than flapping.
        val heldInBand = controller.evaluate(
            AdaptiveStreamInputs(
                requestedQuality = StreamQuality.MEDIUM,
                rttMs = 460L,
                backpressure = StreamBackpressureSnapshot(
                    droppedVideoFrames = 5L,
                    activeViewers = 1
                ),
                transport = TransportKind.TAILSCALE_WIFI,
                nowMs = 15_000L,
            ),
        )
        assertTrue(heldInBand.reason.contains("L2"))
        assertEquals(StreamQuality.MEDIUM.cameraMaxWidth, heldInBand.cameraMaxWidth)
    }

    @Test
    fun resolutionHoldPreventsImmediateUpgradeAfterSevereCongestionUnlessUserChangesQuality() {
        val controller = AdaptiveStreamController(
            recoveryHoldMs = 5_000L,
            resolutionRecoveryHoldMs = 30_000L,
        )
        val initial = controller.evaluate(
            AdaptiveStreamInputs(
                requestedQuality = StreamQuality.HIGH,
                rttMs = 30L,
                transport = TransportKind.WIFI,
                nowMs = 1_000L,
            ),
        )
        assertEquals(StreamQuality.HIGH.cameraMaxWidth, initial.cameraMaxWidth)

        val severe = controller.evaluate(
            AdaptiveStreamInputs(
                requestedQuality = StreamQuality.HIGH,
                rttMs = 950L,
                backpressure = StreamBackpressureSnapshot(
                    droppedVideoFrames = 15L,
                    stalledWrites = 1L
                ),
                transport = TransportKind.WIFI,
                nowMs = 3_000L,
            ),
        )
        assertEquals(640, severe.cameraMaxWidth)

        // Congestion recovers before resolutionRecoveryHoldMs elapses -> width stays held at 640px.
        var mid = severe
        var now = 9_000L
        repeat(3) {
            mid = controller.evaluate(
                AdaptiveStreamInputs(
                    requestedQuality = StreamQuality.HIGH,
                    rttMs = 20L,
                    backpressure = StreamBackpressureSnapshot(
                        droppedVideoFrames = 15L,
                        stalledWrites = 1L
                    ),
                    transport = TransportKind.WIFI,
                    nowMs = now,
                ),
            )
            now += 6_000L
        }
        assertEquals(
            640,
            mid.cameraMaxWidth,
            "Expected lower resolution held until resolutionRecoveryHoldMs"
        )

        // Explicit user quality change lifts resolution hold immediately.
        val manualChange = controller.evaluate(
            AdaptiveStreamInputs(
                requestedQuality = StreamQuality.MEDIUM,
                rttMs = 20L,
                backpressure = StreamBackpressureSnapshot(
                    droppedVideoFrames = 15L,
                    stalledWrites = 1L
                ),
                transport = TransportKind.WIFI,
                nowMs = now,
            ),
        )
        assertEquals(StreamQuality.MEDIUM.cameraMaxWidth, manualChange.cameraMaxWidth)
    }

    @Test
    fun chargingBypassesBatteryCapsAndMaintainsFullQuality() {
        val controller = AdaptiveStreamController()

        // Critical battery level (5%) but charging == true
        val chargingProfile = controller.evaluate(
            AdaptiveStreamInputs(
                requestedQuality = StreamQuality.HIGH,
                rttMs = 20L,
                transport = TransportKind.WIFI,
                batteryTempC = 32f,
                batteryPercent = 5,
                isCharging = true,
                nowMs = 1_000L,
            ),
        )
        assertFalse(chargingProfile.audioPriorityOnly)
        assertFalse(chargingProfile.skipHeavyVisionPasses)
        assertEquals(30, chargingProfile.h264Fps)
        assertEquals(StreamQuality.HIGH.cameraMaxWidth, chargingProfile.cameraMaxWidth)
    }

    @Test
    fun samsungSiopThermalStageHysteresisTransitionsWithoutCameraRestart() {
        val controller = AdaptiveStreamController(
            warmTempC = 39.0f,
            hotTempC = 42.0f,
            criticalTempC = 45.0f,
            thermalHysteresisC = 2.5f,
            thermalRecoveryHoldMs = 15_000L,
        )

        // SIOP S1: headroom >= 0.75 or LIGHT status -> sheds ML passes and preview draw, video quality untouched
        val s1 = controller.evaluate(
            AdaptiveStreamInputs(
                requestedQuality = StreamQuality.HIGH,
                thermalHeadroom = 0.76f,
                thermalStatus = "LIGHT",
                batteryTempC = 36f,
                nowMs = 1_000L,
            ),
        )
        assertEquals(1, s1.thermalStage)
        assertTrue(s1.skipHeavyVisionPasses)
        assertFalse(s1.previewEnabled)
        assertEquals(30, s1.h264Fps) // Video FPS intact in S1

        // SIOP S2: MODERATE status -> in-place bitrate scaling & FPS cap 20
        val s2 = controller.evaluate(
            AdaptiveStreamInputs(
                requestedQuality = StreamQuality.HIGH,
                thermalHeadroom = 0.86f,
                thermalStatus = "MODERATE",
                batteryTempC = 38f,
                nowMs = 2_000L,
            ),
        )
        assertEquals(2, s2.thermalStage)
        assertTrue(s2.h264Fps <= 20)

        // SIOP S3: SEVERE status -> frame pacing cap 15
        val s3 = controller.evaluate(
            AdaptiveStreamInputs(
                requestedQuality = StreamQuality.HIGH,
                thermalHeadroom = 0.96f,
                thermalStatus = "SEVERE",
                batteryTempC = 41f,
                nowMs = 3_000L,
            ),
        )
        assertEquals(3, s3.thermalStage)
        assertTrue(s3.h264Fps <= 15)

        // Headroom drops slightly into hysteresis band before hold window elapses -> stage held
        val heldS3 = controller.evaluate(
            AdaptiveStreamInputs(
                requestedQuality = StreamQuality.HIGH,
                thermalHeadroom = 0.88f,
                thermalStatus = "LIGHT",
                batteryTempC = 38f,
                nowMs = 5_000L,
            ),
        )
        assertEquals(3, heldS3.thermalStage)

        // After thermalRecoveryHoldMs (15s), stage steps down smoothly S3 -> S2 -> S1
        val steppedDown = controller.evaluate(
            AdaptiveStreamInputs(
                requestedQuality = StreamQuality.HIGH,
                thermalHeadroom = 0.70f,
                thermalStatus = "NONE",
                batteryTempC = 34f,
                nowMs = 20_000L,
            ),
        )
        assertEquals(2, steppedDown.thermalStage)
    }

    @Test
    fun keyFrameBurstIsNotCongestionButRealBacklogStepsDown() {
        fun bitrateWithPending(pending: Int): Int = AdaptiveStreamController().evaluate(
            AdaptiveStreamInputs(
                requestedQuality = StreamQuality.HIGH,
                rttMs = 20L,
                backpressure = StreamBackpressureSnapshot(activeViewers = 1, pendingVideoFrames = pending),
                transport = TransportKind.WIFI,
                nowMs = 1_000L,
            ),
        ).h264BitrateBps

        val clear = bitrateWithPending(0)
        assertEquals(clear, bitrateWithPending(2))
        assertTrue(bitrateWithPending(3) < clear)
        assertTrue(bitrateWithPending(5) < bitrateWithPending(3))
    }
}
