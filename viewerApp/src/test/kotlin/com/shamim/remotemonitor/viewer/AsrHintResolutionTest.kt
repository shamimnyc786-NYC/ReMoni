package com.shamim.remotemonitor.viewer

import com.shamim.remotemonitor.analysis.TranscriptLanguageMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AsrHintResolutionTest {
    @Test
    fun fallbackVocabularyIsUsedInActualWhisperPrompt() {
        val hints = resolveAsrHints("", emptyList(), "<calibration_context>safe</calibration_context>", listOf("শামিম"), emptyList())
        assertTrue(hints.whisperPrompt.contains("শামিম"))
        assertEquals("<calibration_context>safe</calibration_context>", hints.adaptiveHints)
    }

    @Test
    fun explicitVocabularyTakesPrecedenceAndBlankEntriesFallBack() {
        val explicit = resolveAsrHints("explicit", listOf("  বাংলা  "), "fallback", listOf("শামিম"), emptyList())
        assertTrue(explicit.whisperPrompt.contains("বাংলা"))
        assertFalse(explicit.whisperPrompt.contains("শামিম"))
        assertEquals("explicit", explicit.adaptiveHints)
        val blank = resolveAsrHints(" ", listOf("  "), "fallback", listOf("শামিম"), emptyList())
        assertTrue(blank.whisperPrompt.contains("শামিম"))
    }
}
