package com.shamim.remotemonitor.neural

import com.shamim.remotemonitor.analysis.AudioSourceClassifier
import com.shamim.remotemonitor.analysis.AudioSourceType
import com.shamim.remotemonitor.analysis.HysteresisSpeechVad
import com.shamim.remotemonitor.analysis.SpeakerIdentifier
import com.shamim.remotemonitor.analysis.VadUtterance
import com.shamim.remotemonitor.family.BiometricModality
import com.shamim.remotemonitor.family.FamilyInteractionRepository

/** Produces VAD-gated utterances; hysteresis ships, neural segmenters plug in. */
interface SpeechSegmenter {
    fun processChunk(pcm: ShortArray, nowMs: Long): List<VadUtterance>
    fun reset()
}

class HysteresisSegmenter(
    private val vad: HysteresisSpeechVad = HysteresisSpeechVad(),
) : SpeechSegmenter {
    override fun processChunk(pcm: ShortArray, nowMs: Long): List<VadUtterance> =
        vad.processRawPcm(pcm, pcm.size, nowMs)

    override fun reset() = vad.reset()
}

/**
 * Viewer-side voice pipeline: VAD utterances → source classify → embed →
 * diarizer label + repo member match → [VoiceObservation]. Emits at most the
 * utterances completed by each chunk (usually zero or one). Never throws.
 */
class VoiceObservationTracker(
    private val repo: FamilyInteractionRepository,
    private val extractor: SpeakerEmbeddingExtractor,
    private val diarizer: SpeakerDiarizer = AgglomerativeDiarizer(),
    private val segmenter: SpeechSegmenter = HysteresisSegmenter(),
    private val sampleRate: Int = 16_000,
) {
    suspend fun observeChunk(pcm: ShortArray, nowMs: Long): List<VoiceObservation> {
        if (pcm.isEmpty()) return emptyList()
        val utterances = runCatching { segmenter.processChunk(pcm, nowMs) }.getOrDefault(emptyList())
        if (utterances.isEmpty()) return emptyList()
        val out = ArrayList<VoiceObservation>(utterances.size)
        for (utt in utterances) {
            out.add(observeUtterance(utt))
        }
        return out
    }

    private suspend fun observeUtterance(utt: VadUtterance): VoiceObservation {
        val cls = runCatching {
            AudioSourceClassifier.classify(utt.rawPcmPathA, sampleRate)
        }.getOrNull()
        val sourceType = cls?.sourceType ?: AudioSourceType.LIVE_PERSON
        val sourceConf = cls?.confidence ?: 0.5f
        val emb = runCatching {
            extractor.extractEmbedding(utt.rawPcmPathA, sampleRate)
        }.getOrNull()

        var clusterLabel = "UNKNOWN"
        if (emb != null) {
            val turn = runCatching {
                diarizer.observeUtterance(
                    DiarizerUtterance(
                        utteranceId = "u${utt.startUtcMs}-${utt.endUtcMs}",
                        embedding = emb,
                        startMs = utt.startUtcMs,
                        endMs = utt.endUtcMs,
                    ),
                )
            }.getOrNull()
            if (turn != null) clusterLabel = turn.speakerLabel
        }

        var memberId: String? = null
        var similarity = 0f
        if (emb != null && sourceType == AudioSourceType.LIVE_PERSON) {
            val best = runCatching {
                repo.matchTopK(BiometricModality.VOICE_SPEAKER, emb, 1)
            }.getOrNull()?.firstOrNull()
            if (best != null) {
                similarity = best.similarity
                if (similarity >= SpeakerIdentifier.DEFAULT_SIMILARITY_THRESHOLD) {
                    memberId = best.memberId
                }
            }
        }
        return VoiceObservation(
            memberId = memberId,
            clusterLabel = clusterLabel,
            similarity = similarity,
            sourceType = sourceType,
            sourceConfidence = sourceConf,
            vadPeakProb = utt.vadPeakProb,
            startMs = utt.startUtcMs,
            endMs = utt.endUtcMs,
            embedding = emb ?: FloatArray(0),
            backend = extractor.backend,
        )
    }

    fun reset() {
        runCatching { segmenter.reset() }
        runCatching { diarizer.reset() }
    }
}
