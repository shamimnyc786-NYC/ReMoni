package com.shamim.remotemonitor.viewer

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ZonesProductionDataTest {
    private val source: String = run {
        val relative = "src/main/kotlin/com/shamim/remotemonitor/viewer/ui/screens/zones/ZonesScreen.kt"
        listOf(File(relative), File("viewerApp/$relative"))
            .firstOrNull { it.isFile }?.readText()
            ?: error("Cannot locate ZonesScreen.kt from ${System.getProperty("user.dir")}")
    }

    @Test
    fun unknownCameraAndBitrateAreNotFabricated() {
        assertFalse(source.contains("Living Room PTZ Feed"))
        assertFalse(source.contains("\"2.4 Mbps\""))
        assertFalse(source.contains("coerceAtLeast(DefaultZoneNames.size)"))
        assertTrue(source.contains("Camera information unavailable"))
    }
}
