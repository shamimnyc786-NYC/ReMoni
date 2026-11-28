package com.shamim.remotemonitor.neural

import com.shamim.remotemonitor.analysis.SpeakerIdentifier

/**
 * Speaker embedding extractor. The heuristic MFCC implementation always works;
 * the ORT backend (wrespeaker-class models) takes over when weights are present.
 * Embeddings are always L2-normalized; dims differ per backend and must never
 * be mixed (the repository enforces per-member dim consistency).
 */
interface SpeakerEmbeddingExtractor {
    val embeddingDim: Int
    val backend: EmbeddingBackend

    /** Null when the audio is too short or degenerate. */
    fun extractEmbedding(samples: ShortArray, sampleRate: Int): FloatArray?
}

/** 20-D heuristic fallback delegating to the proven voiceprint extractor. */
class HeuristicSpeakerEmbedding(
    private val identifier: SpeakerIdentifier = SpeakerIdentifier(),
) : SpeakerEmbeddingExtractor {
    override val embeddingDim: Int = SpeakerIdentifier.EMBEDDING_DIM
    override val backend: EmbeddingBackend = EmbeddingBackend.HEURISTIC

    override fun extractEmbedding(samples: ShortArray, sampleRate: Int): FloatArray? =
        identifier.extractEmbedding(samples, sampleRate)
}
