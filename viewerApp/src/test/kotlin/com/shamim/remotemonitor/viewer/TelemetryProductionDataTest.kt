package com.shamim.remotemonitor.viewer

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse

class TelemetryProductionDataTest {
    private val source: String = run {
        val relative = "src/main/kotlin/com/shamim/remotemonitor/viewer/ui/screens/telemetry/TelemetryScreen.kt"
        listOf(File(relative), File("viewerApp/$relative"))
            .firstOrNull { it.isFile }?.readText()
            ?: error("Cannot locate TelemetryScreen.kt")
    }

    @Test
    fun telemetryContainsNoExampleFiltersOrFakeMeasurements() {
        assertFalse(source.contains("Living Room"))
        assertFalse(source.contains("Gateway Hub"))
        assertFalse(source.contains("Backyard Arc"))
        assertFalse(source.contains("\"24ms\""))
        assertFalse(source.contains("coerceAtLeast(4)"))
        assertFalse(source.contains("\"0.0 Mbps\""))
    }
}
