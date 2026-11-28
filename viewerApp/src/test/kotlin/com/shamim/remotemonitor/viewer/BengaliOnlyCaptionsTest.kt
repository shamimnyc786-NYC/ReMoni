package com.shamim.remotemonitor.viewer

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse

class BengaliOnlyCaptionsTest {
    private val source: String = run {
        val relative = "src/main/kotlin/com/shamim/remotemonitor/viewer/ui/screens/captions/LiveStreamBilingualCaptionsScreen.kt"
        listOf(File(relative), File("viewerApp/$relative"))
            .firstOrNull { it.isFile }?.readText()
            ?: error("Cannot locate LiveStreamBilingualCaptionsScreen.kt")
    }

    @Test
    fun captionsContainNoBilingualEnglishTranslationPromises() {
        assertFalse(source.contains("BILINGUAL AI CAPTIONS"))
        assertFalse(source.contains("englishSubline"))
        assertFalse(source.contains("English translation will appear here"))
    }
}
