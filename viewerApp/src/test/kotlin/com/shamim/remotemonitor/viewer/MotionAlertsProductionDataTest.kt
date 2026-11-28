package com.shamim.remotemonitor.viewer

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MotionAlertsProductionDataTest {
    private val source: String = run {
        val relative = "src/main/kotlin/com/shamim/remotemonitor/viewer/ui/screens/alerts/MotionAlertsScreen.kt"
        val candidates = listOf(File(relative), File("viewerApp/$relative"))
        candidates.firstOrNull { it.isFile }?.readText()
            ?: error("Cannot locate MotionAlertsScreen.kt from ${System.getProperty("user.dir")}")
    }

    @Test
    fun emptyMonitorEventsNeverProduceExampleAlerts() {
        assertFalse(source.contains("id = \"seed_1\""), "Production alert list must not manufacture demo events")
        assertFalse(source.contains("id = \"seed_2\""), "Production alert list must not manufacture demo events")
        assertFalse(source.contains("id = \"seed_3\""), "Production alert list must not manufacture demo events")
        assertTrue(source.contains("No alerts"), "Show an honest empty state when no events exist")
    }

    @Test
    fun missingAlertMeasurementsDoNotAppearAsRealLatencyOrZone() {
        assertFalse(source.contains("?: \"24ms\""), "Unknown latency must not appear as a measurement")
        assertFalse(source.contains("idx % 4"), "Unknown event location must not invent a zone")
    }
}
