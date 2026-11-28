package com.shamim.remotemonitor.neural

import com.shamim.remotemonitor.analysis.SpeakerIdentifier
import kotlin.math.sqrt

/** One embedded utterance offered for clustering. */
data class DiarizerUtterance(
    val utteranceId: String,
    val embedding: FloatArray,
    val startMs: Long,
    val endMs: Long,
)

/** Streaming speaker diarization: labels each utterance with a global speaker. */
interface SpeakerDiarizer {
    fun observeUtterance(utterance: DiarizerUtterance): DiarizedTurn
    fun reset()
}

/**
 * Online agglomerative clustering over utterance embeddings: joins the
 * nearest cluster at cosine >= [joinThreshold], else opens a new speaker up
 * to [maxSpeakers] (then joins the nearest). Centroids drift with a running
 * mean so labels stay stable across a session.
 */
class AgglomerativeDiarizer(
    private val joinThreshold: Float = 0.65f,
    private val maxSpeakers: Int = 6,
) : SpeakerDiarizer {
    private class Cluster(
        var centroid: FloatArray,
        var count: Int,
        val label: String,
    )

    private val clusters = ArrayList<Cluster>()
    private var nextSpeakerSeq = 1
    private var turnSeq = 0L

    @Synchronized
    override fun observeUtterance(utterance: DiarizerUtterance): DiarizedTurn {
        var best: Cluster? = null
        var bestSim = -1f
        for (cluster in clusters) {
            if (cluster.centroid.size != utterance.embedding.size) continue
            val sim = SpeakerIdentifier.cosineSimilarity(utterance.embedding, cluster.centroid)
            if (sim > bestSim) {
                bestSim = sim
                best = cluster
            }
        }
        val target = when {
            best != null && bestSim >= joinThreshold -> {
                val total = best.count + 1
                for (i in best.centroid.indices) {
                    best.centroid[i] =
                        (best.centroid[i] * best.count + utterance.embedding[i]) / total
                }
                l2Normalize(best.centroid)
                best.count = total
                best
            }
            clusters.size < maxSpeakers.coerceAtLeast(1) -> {
                Cluster(
                    centroid = utterance.embedding.copyOf().also { l2Normalize(it) },
                    count = 1,
                    label = "NEURAL_S${nextSpeakerSeq++}",
                ).also { clusters.add(it) }
            }
            else -> best ?: Cluster(
                centroid = utterance.embedding.copyOf().also { l2Normalize(it) },
                count = 1,
                label = "NEURAL_S${nextSpeakerSeq++}",
            ).also { clusters.add(it) }
        }
        return DiarizedTurn(
            turnId = "t${++turnSeq}",
            speakerLabel = target.label,
            startMs = utterance.startMs,
            endMs = utterance.endMs,
            embedding = utterance.embedding.copyOf(),
        )
    }

    @Synchronized
    override fun reset() {
        clusters.clear()
        nextSpeakerSeq = 1
        turnSeq = 0L
    }

    private fun l2Normalize(v: FloatArray) {
        var sum = 0.0
        for (x in v) sum += (x * x).toDouble()
        if (sum <= 0.0) return
        val inv = (1.0 / sqrt(sum)).toFloat()
        if (!inv.isFinite()) return
        for (i in v.indices) v[i] = v[i] * inv
    }
}
