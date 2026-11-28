package com.shamim.remotemonitor.viewer

import android.content.Context
import com.shamim.remotemonitor.analysis.TranscriberProviderId
import com.shamim.remotemonitor.analysis.TranscriptLanguageMode
import com.shamim.remotemonitor.analysis.TranscriptionCombineMode

/**
 * Legacy compatibility facade delegating to [MultiProviderTranscriber].
 * Kept so external references continue to compile cleanly while all new features
 * run through the unified multi-provider Gold Fusion transcription engine.
 */
class GeminiTranscriber(context: Context) {
    private val multi = MultiProviderTranscriber(context)

    fun loadApiKey(): String =
        multi.loadConfig().provider(TranscriberProviderId.GOOGLE_GEMINI).apiKey

    fun saveApiKey(key: String) {
        val current = multi.loadConfig()
        val updated = current.copy(
            providers = current.providers + (
                TranscriberProviderId.GOOGLE_GEMINI to
                    current.provider(TranscriberProviderId.GOOGLE_GEMINI).copy(apiKey = key.trim())
                ),
        )
        multi.saveConfig(updated)
    }

    suspend fun transcribePcm(
        apiKey: String,
        pcmSamples: ShortArray,
        languageMode: TranscriptLanguageMode,
    ): Pair<Boolean, String> {
        val base = multi.loadConfig()
        val singleConfig = base.copy(
            combineMode = TranscriptionCombineMode.SINGLE,
            primaryProvider = TranscriberProviderId.GOOGLE_GEMINI,
            languageMode = languageMode,
            providers = base.providers + (
                TranscriberProviderId.GOOGLE_GEMINI to
                    base.provider(TranscriberProviderId.GOOGLE_GEMINI).copy(
                        enabled = true,
                        apiKey = apiKey.trim(),
                    )
                ),
        )
        val res = multi.transcribePcm(singleConfig, pcmSamples)
        return if (res.ok) Pair(true, res.finalText) else Pair(false, res.error)
    }
}
