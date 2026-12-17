package com.shamim.remotemonitor.viewer

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

class LiveCaptionGateTest {
    private val rate = 16_000

    private fun tone(ms: Int, rmsDb: Double): ShortArray {
        val amp = 10.0.pow(rmsDb / 20.0) * sqrt(2.0) * 32767.0
        return ShortArray(rate * ms / 1000) { (amp * sin(2 * PI * 900.0 * it / rate)).toInt().toShort() }
    }

    private fun silence(ms: Int) = ShortArray(rate * ms / 1000)

    @Test
    fun rejectsSilence() = assertFalse(LiveCaptionGate.accepts(silence(5_000), rate))

    @Test
    fun rejectsRoomToneAtMinus50() = assertFalse(LiveCaptionGate.accepts(tone(15_000, -50.0), rate))

    @Test
    fun acceptsSustainedSpeechLevel() = assertTrue(LiveCaptionGate.accepts(tone(1_500, -25.0), rate))

    @Test
    fun rejectsLoudButTooShort() =
        assertFalse(LiveCaptionGate.accepts(silence(1_000) + tone(200, -20.0) + silence(1_000), rate))

    @Test
    fun rejectsScatteredClicks() {
        var pcm = ShortArray(0)
        repeat(10) { pcm += tone(100, -15.0) + silence(400) }
        assertFalse(LiveCaptionGate.accepts(pcm, rate))
    }

    @Test
    fun staleness() {
        assertFalse(LiveCaptionGate.isStale(endUtcMs = 100_000, nowUtcMs = 110_000))
        assertTrue(LiveCaptionGate.isStale(endUtcMs = 100_000, nowUtcMs = 125_000))
    }
}
