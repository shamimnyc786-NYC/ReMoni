package com.shamim.remotemonitor.viewer

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse

class HostDetailsProductionDataTest {
    private val source: String = run {
        val relative = "src/main/kotlin/com/shamim/remotemonitor/viewer/ui/screens/hostdetails/HostDetailsScreen.kt"
        listOf(File(relative), File("viewerApp/$relative"))
            .firstOrNull { it.isFile }?.readText()
            ?: error("Cannot locate HostDetailsScreen.kt")
    }

    @Test
    fun hostDetailsContainsNoFakeMeasurementsOrFallbacks() {
        assertFalse(source.contains("coerceAtLeast(4)"))
        assertFalse(source.contains("\"24ms\""))
        assertFalse(source.contains("Living Room Cam 01"))
    }
}
