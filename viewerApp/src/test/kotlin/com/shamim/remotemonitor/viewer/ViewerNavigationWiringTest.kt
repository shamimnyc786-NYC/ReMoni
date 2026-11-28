package com.shamim.remotemonitor.viewer

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ViewerNavigationWiringTest {
    private val source: String = run {
        val relative = "src/main/kotlin/com/shamim/remotemonitor/viewer/ViewerMainActivity.kt"
        listOf(File(relative), File("viewerApp/$relative"))
            .firstOrNull { it.isFile }?.readText()
            ?: error("Cannot locate ViewerMainActivity.kt from ${System.getProperty("user.dir")}")
    }

    @Test
    fun nestedScreensReturnToTheirActualOrigin() {
        assertTrue(source.contains("navigateBack()"), "Back actions must pop navigation history")
        assertFalse(source.contains("onBack = { activeDestination = ViewerDestination.HOST_DASHBOARD }"))
        assertFalse(source.contains("onBack = { activeDestination = ViewerDestination.SETTINGS }"))
        assertTrue(source.contains("onSaveInstanceState"), "Navigation history must survive activity recreation")
    }
}
