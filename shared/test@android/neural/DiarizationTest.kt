package com.shamim.remotemonitor.neural

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DiarizationTest {

    private val embA = FloatArray(20) { i -> if (i < 10) 1f else 0f }
    private val embB = FloatArray(20) { i -> if (i < 10) 0f else 1f }
    private val embC = FloatArray(20) { i -> if (i % 2 == 0) 1f else -1f }

    private var seq = 0L

    private fun utt(emb: FloatArray, startMs: Long): DiarizerUtterance {
        seq++
        return DiarizerUtterance("u$seq", emb, startMs, startMs + 1000)
    }

    @Test
    fun singleSpeaker_stableLabel() {
        val diarizer = AgglomerativeDiarizer()
        val labels = (0 until 5).map { diarizer.observeUtterance(utt(embA, it * 1000L)).speakerLabel }
        assertTrue(labels.all { it == "NEURAL_S1" })
    }

    @Test
    fun twoSpeakers_alternatingSeparates() {
        val diarizer = AgglomerativeDiarizer()
        val a1 = diarizer.observeUtterance(utt(embA, 0L)).speakerLabel
        val b1 = diarizer.observeUtterance(utt(embB, 1000L)).speakerLabel
        val a2 = diarizer.observeUtterance(utt(embA, 2000L)).speakerLabel
        val b2 = diarizer.observeUtterance(utt(embB, 3000L)).speakerLabel
        assertEquals(a1, a2)
        assertEquals(b1, b2)
        assertTrue(a1 != b1)
    }

    @Test
    fun maxSpeakers_capsLabels() {
        val diarizer = AgglomerativeDiarizer(maxSpeakers = 2)
        val labels = setOf(
            diarizer.observeUtterance(utt(embA, 0L)).speakerLabel,
            diarizer.observeUtterance(utt(embB, 1000L)).speakerLabel,
            diarizer.observeUtterance(utt(embC, 2000L)).speakerLabel,
        )
        assertEquals(2, labels.size)
    }

    @Test
    fun reset_clearsState() {
        val diarizer = AgglomerativeDiarizer()
        diarizer.observeUtterance(utt(embA, 0L))
        diarizer.observeUtterance(utt(embB, 1000L))
        diarizer.reset()
        assertEquals("NEURAL_S1", diarizer.observeUtterance(utt(embA, 2000L)).speakerLabel)
    }

    @Test
    fun dimMismatch_doesNotJoin() {
        val diarizer = AgglomerativeDiarizer()
        val first = diarizer.observeUtterance(utt(embA, 0L)).speakerLabel
        val otherDim = diarizer.observeUtterance(
            DiarizerUtterance("ux", FloatArray(30) { 0.1f }, 1000L, 2000L),
        ).speakerLabel
        assertTrue(first != otherDim)
    }
}
