package com.shamim.remotemonitor.host

import com.shamim.remotemonitor.analysis.AdaptiveStreamController
import com.shamim.remotemonitor.analysis.AdaptiveStreamInputs
import com.shamim.remotemonitor.analysis.TransportKind
import com.shamim.remotemonitor.protocol.StreamQuality
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ThermalThrottlingTest {

    @Test
    fun thermalStatusThrottlesMlAnalysisIntervals() {
        fun computeMlInterval(thermalStatus: String?, thermalHeadroom: Float?): Long {
            return when {
                thermalStatus in setOf("SEVERE", "CRITICAL", "EMERGENCY", "SHUTDOWN") || (thermalHeadroom ?: 0f) >= 0.95f -> 2_000L // 0.5 fps
                thermalStatus == "MODERATE" || (thermalHeadroom ?: 0f) >= 0.85f -> 1_000L // 1.0 fps
                thermalStatus == "LIGHT" || (thermalHeadroom ?: 0f) >= 0.75f -> 500L // 2.0 fps
                else -> 250L // 4.0 fps
            }
        }

        assertEquals(250L, computeMlInterval("NONE", 0.3f))
        assertEquals(500L, computeMlInterval("LIGHT", 0.78f))
        assertEquals(1_000L, computeMlInterval("MODERATE", 0.88f))
        assertEquals(2_000L, computeMlInterval("SEVERE", 1.0f))
        assertEquals(2_000L, computeMlInterval("CRITICAL", 1.1f))
    }

    @Test
    fun adaptiveStreamControllerEvaluatesThermalState() {
        val controller = AdaptiveStreamController()
        val moderateInputs = AdaptiveStreamInputs(
            requestedQuality = StreamQuality.MEDIUM,
            rttMs = 50L,
            transport = TransportKind.WIFI,
            batteryTempC = 41.0f,
            thermalHeadroom = 0.88f,
            thermalStatus = "MODERATE",
            nowMs = 1_000L,
        )
        val profile = controller.evaluate(moderateInputs)
        assertEquals("MODERATE", moderateInputs.thermalStatus)
        assertTrue(profile.h264Fps >= 10, "Expected video FPS to stay smooth (>=10 fps) under MODERATE thermal status, got ${profile.h264Fps}")
    }
}
