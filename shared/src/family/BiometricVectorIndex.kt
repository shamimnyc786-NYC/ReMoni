package com.shamim.remotemonitor.family

import com.shamim.remotemonitor.analysis.SpeakerIdentifier

/**
 * Nearest-neighbor search over biometric templates. Phase 1 ships the brute-force
 * cosine implementation; Phase 2 can plug `sqlite-vec` or ObjectBox behind this
 * same interface without touching repository callers.
 */
interface BiometricVectorIndex {

    /**
     * One stored template offered for ranking. The embedding array is compared by
     * content only inside [rank]; callers must not rely on data-class equality.
     */
    @Suppress("DataClassContainsArray", "DataClassArrayEqualsHashCode")
    data class Candidate(
        val templateId: String,
        val memberId: String,
        val embedding: FloatArray,
        val qualityScore: Float,
    )

    data class Match(
        val templateId: String,
        val memberId: String,
        val similarity: Float,
        val qualityScore: Float,
    )

    /**
     * Ranks [candidates] against [query] by cosine similarity (descending) and
     * returns at most [topK]. Candidates whose dimension disagrees with the query
     * are skipped.
     */
    fun rank(
        query: FloatArray,
        candidates: List<Candidate>,
        topK: Int,
    ): List<Match>
}

/**
 * Exact cosine ranking over all templates. Uses the same
 * [SpeakerIdentifier.cosineSimilarity] math as the heuristic voice pipeline so
 * thresholds stay comparable across old and new code.
 */
class CosineBruteForceVectorIndex : BiometricVectorIndex {

    override fun rank(
        query: FloatArray,
        candidates: List<BiometricVectorIndex.Candidate>,
        topK: Int,
    ): List<BiometricVectorIndex.Match> {
        if (query.isEmpty() || candidates.isEmpty()) return emptyList()
        return candidates
            .asSequence()
            .filter { it.embedding.size == query.size }
            .map { candidate ->
                BiometricVectorIndex.Match(
                    templateId = candidate.templateId,
                    memberId = candidate.memberId,
                    similarity = SpeakerIdentifier.cosineSimilarity(query, candidate.embedding),
                    qualityScore = candidate.qualityScore,
                )
            }
            .sortedByDescending { it.similarity }
            .take(topK.coerceAtLeast(1))
            .toList()
    }
}
