package com.shamim.remotemonitor.viewer

import com.shamim.remotemonitor.analysis.TranscriptConsensus
import com.shamim.remotemonitor.analysis.TranscriptLanguageMode

internal data class ResolvedAsrHints(
    val adaptiveHints: String,
    val vocabulary: List<String>,
    val whisperPrompt: String,
)

internal fun resolveAsrHints(
    suppliedHints: String,
    suppliedVocabulary: List<String>,
    fallbackHints: String,
    fallbackVocabulary: List<String>,
    history: List<String>,
    negativeSamples: List<String> = emptyList(),
    lowSnrClip: Boolean = false,
): ResolvedAsrHints {
    val blocked = negativeSamples.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
    fun isBlocked(text: String): Boolean {
        val lower = text.lowercase()
        return blocked.any { lower.contains(it) }
    }

    val explicit = suppliedVocabulary.map(String::trim).filter { it.isNotEmpty() && !isBlocked(it) }
    val vocabulary = (explicit.ifEmpty {
        fallbackVocabulary.map(String::trim).filter { it.isNotEmpty() && !isBlocked(it) }
    }).distinct().take(40)

    // Keep recent context clean so hallucinations cannot echo back into Whisper's initial_prompt
    val cleanHistory = history.map(String::trim).filter { it.isNotEmpty() && !isBlocked(it) }

    // On low-SNR clips, omit aggressive vocab/history hints to avoid forced hallucinations
    val whisperPrompt = if (lowSnrClip) {
        TranscriptConsensus.buildWhisperContextPrompt(
            languageMode = TranscriptLanguageMode.BENGALI_ONLY,
            recentContext = emptyList(),
            vocabularyTerms = emptyList(),
        )
    } else {
        TranscriptConsensus.buildWhisperContextPrompt(
            languageMode = TranscriptLanguageMode.BENGALI_ONLY,
            recentContext = cleanHistory.takeLast(3),
            vocabularyTerms = vocabulary.take(20),
        )
    }

    return ResolvedAsrHints(
        adaptiveHints = suppliedHints.ifBlank { fallbackHints },
        vocabulary = vocabulary,
        whisperPrompt = whisperPrompt,
    )
}
