package com.shamim.remotemonitor.neural

import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime
import com.shamim.remotemonitor.family.BiometricVectorIndex
import com.shamim.remotemonitor.family.CosineBruteForceVectorIndex

class NeuralPipelineTest {

    private fun sine440(durationSec: Double, sampleRate: Int = 16_000): ShortArray {
        val n = (durationSec * sampleRate).toInt()
        return ShortArray(n) { i ->
            (sin(2.0 * PI * 440.0 * i / sampleRate) * 20000.0).toInt().toShort()
        }
    }

    @Test
    fun melFilterbank_shapeDeterministicAndFinite() {
        val pcm = sine440(1.0)
        val mel1 = MelFilterbank.computeLogMel(pcm, 16_000)
        assertEquals(98, mel1.size)
        assertTrue(mel1.all { it.size == MelFilterbank.NUM_MELS })
        assertTrue(mel1.all { row -> row.all { it.isFinite() } })
        val mel2 = MelFilterbank.computeLogMel(pcm, 16_000)
        assertTrue(mel1.contentDeepEquals(mel2))
        assertTrue(MelFilterbank.computeLogMel(ShortArray(100), 16_000).isEmpty())
        assertTrue(MelFilterbank.computeLogMel(ShortArray(0), 16_000).isEmpty())
    }

    @Test
    fun blurVariance_sharpBeatsFlat() {
        val size = 32
        val checker = FloatArray(size * size) { i ->
            if (((i % size) / 4 + (i / size) / 4) % 2 == 0) 255f else 0f
        }
        val flat = FloatArray(size * size) { 128f }
        val sharpVar = FaceImageStats.laplacianVariance(checker, size, size)
        assertTrue(sharpVar > 1000f)
        assertEquals(0f, FaceImageStats.laplacianVariance(flat, size, size))
        assertEquals(0f, FaceImageStats.laplacianVariance(FloatArray(4), 2, 2))
    }

    @Test
    fun faceQualityGate_acceptsGoodRejectsBad() {
        val good = FaceQualityGate.assess(
            FaceQualityMetrics(96, 96, 480, 320, 5f, 10f, 300f),
        )
        assertTrue(good.accepted)
        assertTrue(good.qualityScore in 0.4f..0.7f)

        assertEquals(
            "face too small",
            FaceQualityGate.assess(FaceQualityMetrics(32, 32, 480, 320, 0f, 0f, 300f)).reason,
        )
        assertEquals(
            "face too small in frame",
            FaceQualityGate.assess(FaceQualityMetrics(64, 64, 1920, 1080, 0f, 0f, 300f)).reason,
        )
        assertEquals(
            "pose too extreme",
            FaceQualityGate.assess(FaceQualityMetrics(96, 96, 480, 320, 0f, 60f, 300f)).reason,
        )
        assertEquals(
            "face blurred",
            FaceQualityGate.assess(FaceQualityMetrics(96, 96, 480, 320, 0f, 0f, 5f)).reason,
        )
    }

    @Test
    fun heuristicSpeakerExtractor_matchesIdentifierContract() {
        val extractor = HeuristicSpeakerEmbedding()
        assertEquals(20, extractor.embeddingDim)
        val emb = extractor.extractEmbedding(sine440(1.0), 16_000)
        kotlin.test.assertNotNull(emb)
        assertEquals(20, emb.size)
        var norm = 0.0
        for (v in emb) norm += (v * v).toDouble()
        assertTrue(norm > 0.999 && norm < 1.001)
        kotlin.test.assertNull(extractor.extractEmbedding(ShortArray(100), 16_000))
    }

    @Test
    fun vectorIndexBenchmark_ranks500TemplatesFast() {
        val random = Random(7)
        val dim = 256
        val candidates = List(500) { i ->
            BiometricVectorIndex.Candidate(
                templateId = "t$i",
                memberId = "m${i % 10}",
                embedding = FloatArray(dim) { random.nextFloat() * 2f - 1f },
                qualityScore = 0.9f,
            )
        }
        val query = candidates[42].embedding.copyOf().also { it[0] = it[0] + 0.001f }
        val index = CosineBruteForceVectorIndex()
        var top: List<BiometricVectorIndex.Match> = emptyList()
        val elapsed = measureTime {
            repeat(3) { top = index.rank(query, candidates, 5) }
        }
        assertEquals("t42", top.first().templateId)
        assertEquals(5, index.rank(query, candidates, 5).size)
        println("Brute-force 500x256 rank x3: $elapsed")
        // Generous guardrail (~100x headroom over the measured ~10 ms): exact
        // cosine stays until template scale ever threatens it.
        assertTrue(elapsed < 2.seconds)
    }
}
