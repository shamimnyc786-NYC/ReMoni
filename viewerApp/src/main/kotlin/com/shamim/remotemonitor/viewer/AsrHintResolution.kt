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
): ResolvedAsrHints {
    val explicit = suppliedVocabulary.map(String::trim).filter(String::isNotEmpty)
    val vocabulary = (explicit.ifEmpty { fallbackVocabulary.map(String::trim).filter(String::isNotEmpty) })
        .distinct().take(40)
    return ResolvedAsrHints(
        adaptiveHints = suppliedHints.ifBlank { fallbackHints },
        vocabulary = vocabulary,
        whisperPrompt = TranscriptConsensus.buildWhisperContextPrompt(
            languageMode = TranscriptLanguageMode.BENGALI_ONLY,
            recentContext = history,
            vocabularyTerms = vocabulary,
        ),
    )
}
