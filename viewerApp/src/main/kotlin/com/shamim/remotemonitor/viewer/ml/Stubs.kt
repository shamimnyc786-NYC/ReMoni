package com.shamim.remotemonitor.viewer.ml

import android.content.Context

class TranscriptAdaptationEngine {
    fun recordCorrection(sourceRecordId: Long? = null, originalText: String = "", correctedText: String = "") {}
    fun getLearnedBengaliVocabulary(limit: Int = 40): List<String> = emptyList()
    fun recordTranscription(
        timestampMs: Long = 0L,
        provider: String = "",
        combineMode: String = "",
        languageMode: String = "",
        rawText: String = "",
        confidence: Float = 0f,
        agreementPercent: Int = 0,
        latencyMs: Long = 0L,
        isNoSpeech: Boolean = false,
        acousticNotes: String? = null,
        speakerLabel: String? = null,
        audioHash: String? = null,
    ) {}
    fun correctLocally(text: String): String = text
    fun correctionCount(): Int = 0
}

object TranscriptAdaptationEngineFactory {
    fun create(context: Context): TranscriptAdaptationEngine = TranscriptAdaptationEngine()
}

class LocalAcousticClassifier {
    fun isAvailable(): Boolean = false
    fun classify(features: Any?): AcousticClassification? = null

    companion object {
        fun create(context: Context, modelFileName: String, labelFileName: String): LocalAcousticClassifier =
            LocalAcousticClassifier()
    }
}

class AcousticClassification(
    val isSpeechVal: Boolean = false,
    val confidence: Float = 0f,
    val label: String = "",
) {
    fun isSpeech(): Boolean = isSpeechVal
}

object AcousticFeatureExtractor {
    fun extract(samples: Any? = null, sampleRate: Int = 0, targetSize: Int = 0): Any = Any()
}

object ModelBundle {
    fun ensureModelsAvailable(context: Context) {}
}
