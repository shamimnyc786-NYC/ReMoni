package com.shamim.remotemonitor.viewer

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HostDashboardProductionDataTest {
    private val source: String = run {
        val relative = "src/main/kotlin/com/shamim/remotemonitor/viewer/ui/screens/host/HostScreen.kt"
        listOf(File(relative), File("viewerApp/$relative"))
            .firstOrNull { it.isFile }?.readText()
            ?: error("Cannot locate HostScreen.kt from ${System.getProperty("user.dir")}")
    }

    @Test
    fun dashboardDoesNotManufactureCameraFeedsOrMeasurements() {
        assertFalse(source.contains("Living Room PTZ"))
        assertFalse(source.contains("Server Rack · Voice ID"))
        assertFalse(source.contains("\"2.4 Mbps\""))
        assertFalse(source.contains("\"24ms\""))
        assertFalse(source.contains("coerceAtLeast(4)"))
        assertTrue(source.contains("No camera sources reported"))
    }
}
