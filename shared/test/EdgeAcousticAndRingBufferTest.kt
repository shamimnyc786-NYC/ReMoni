package com.shamim.remotemonitor.analysis

import com.shamim.remotemonitor.protocol.MonitorProtocol
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EdgeAcousticAndRingBufferTest {

    private val sr = MonitorProtocol.AUDIO_SAMPLE_RATE // 16_000 Hz

    @Test
    fun prePostRingBufferWrapsPreRollAndEmitsCompleteClipAfterPostRoll() {
        val ring = PrePostAudioRingBuffer(sampleRate = 1_000, preRollSeconds = 2, postRollSeconds = 2)

        // Push 3 seconds of tagged samples (1, 2, 3) into a 2-second pre-roll -> retains [2, 3].
        ring.push(ShortArray(1_000) { 1 })
        ring.push(ShortArray(1_000) { 2 })
        ring.push(ShortArray(1_000) { 3 })
        assertEquals(2_000, ring.bufferedSamples)
        val preSnapshot = ring.snapshotPreRoll()
        assertEquals(2_000, preSnapshot.size)
        assertEquals(2.toShort(), preSnapshot.first())
        assertEquals(3.toShort(), preSnapshot.last())

        val triggerEvent = EdgeAcousticEvent(
            kind = AcousticEventKind.KNOCK,
            confidence = 0.88f,
            peakDb = -10f,
            timestampMs = 5_000L,
            summary = "Test knock",
        )
        assertTrue(ring.beginCapture(triggerEvent))
        assertTrue(ring.isCapturingPostRoll)
        // Secondary trigger while active is ignored unless forceRestart = true.
        assertFalse(ring.beginCapture(triggerEvent.copy(timestampMs = 5_500L), forceRestart = false))

        // First half of post-roll -> not complete yet.
        assertNull(ring.push(ShortArray(1_000) { 4 }))
        assertTrue(ring.isCapturingPostRoll)

        // Second half of post-roll -> completes and emits pre + post clip (4_000 samples).
        val clip = assertNotNull(ring.push(ShortArray(1_000) { 5 }))
        assertFalse(ring.isCapturingPostRoll)
        assertEquals(triggerEvent, clip.event)
        assertEquals(2_000, clip.preRollMs)
        assertEquals(2_000, clip.postRollMs)
        assertEquals(4_000, clip.pcmSamples.size)
        assertEquals(2.toShort(), clip.pcmSamples[0])
        assertEquals(3.toShort(), clip.pcmSamples[1_000])
        assertEquals(4.toShort(), clip.pcmSamples[2_000])
        assertEquals(5.toShort(), clip.pcmSamples[3_999])

        // Partial capture can be flushed cleanly on shutdown.
        assertTrue(ring.beginCapture(triggerEvent.copy(kind = AcousticEventKind.ALARM)))
        assertNull(ring.push(ShortArray(500) { 9 }))
        val flushed = assertNotNull(ring.flushActiveCapture())
        assertEquals(2_500, flushed.pcmSamples.size)
        assertEquals(500, flushed.postRollMs)
        assertFalse(ring.isCapturingPostRoll)
    }

    @Test
    fun edgeAcousticPreFilterIgnoresQuietAmbientNoise() {
        val filter = EdgeAcousticPreFilter(sampleRate = sr, cooldownMs = 1_000L)
        var now = 1_000L
        repeat(20) {
            val quiet = ShortArray(640) { idx -> (sin(idx * 0.1) * 40.0).roundToInt().toShort() }
            assertNull(filter.processFrame(quiet, timestampMs = now))
            now += 40L
        }
    }

    @Test
    fun edgeAcousticPreFilterDetectsSustainedAlarmTone() {
        val filter = EdgeAcousticPreFilter(sampleRate = sr, cooldownMs = 5_000L)
        var detected: EdgeAcousticEvent? = null
        var now = 1_000L
        // 12 frames * 40ms = 480ms sustained 2600 Hz siren tone
        for (frameIdx in 0 until 12) {
            val frame = ShortArray(640) { i ->
                val sampleIdx = frameIdx * 640 + i
                (sin(2.0 * PI * 2600.0 * sampleIdx / sr) * 9_000.0).roundToInt().toShort()
            }
            val ev = filter.processFrame(frame, timestampMs = now)
            if (ev != null) {
                detected = ev
                break
            }
            now += 40L
        }
        val alarm = assertNotNull(detected, "Expected ALARM detection on sustained 2.6 kHz tone")
        assertEquals(AcousticEventKind.ALARM, alarm.kind)
        assertTrue(alarm.confidence >= 0.70f)
    }

    @Test
    fun edgeAcousticPreFilterDetectsGlassImpactTransient() {
        val filter = EdgeAcousticPreFilter(sampleRate = sr, cooldownMs = 5_000L)
        // High-frequency (5.4 kHz) sharp damped burst -> high peak, high crest factor, strong high-band energy
        val burst = ShortArray(640) { i ->
            if (i < 32) {
                val env = exp(-i / 10.0)
                (sin(2.0 * PI * 5400.0 * i / sr) * 28_000.0 * env).roundToInt().toShort()
            } else {
                0
            }
        }
        val ev = assertNotNull(
            filter.processFrame(burst, timestampMs = 2_000L),
            "Expected GLASS_IMPACT detection on sharp 5.4 kHz transient",
        )
        assertEquals(AcousticEventKind.GLASS_IMPACT, ev.kind)
        assertTrue(ev.kind.urgent)
    }

    @Test
    fun edgeAcousticPreFilterDetectsRhythmicDoorKnocks() {
        val filter = EdgeAcousticPreFilter(sampleRate = sr, cooldownMs = 5_000L)
        // Moderate mid-band (980 Hz) percussive tap (peak ~ -14 dBFS so 2 taps confirm rhythmic knock)
        fun makeKnockFrame(): ShortArray = ShortArray(640) { i ->
            if (i < 42) {
                val env = exp(-i / 14.0)
                (sin(2.0 * PI * 980.0 * i / sr) * 6_500.0 * env).roundToInt().toShort()
            } else {
                0
            }
        }

        // First tap records cadence but should not fire yet at -14 dBFS
        assertNull(filter.processFrame(makeKnockFrame(), timestampMs = 1_000L))
        // Second tap 280 ms later completes rhythmic door knock
        val knock = assertNotNull(
            filter.processFrame(makeKnockFrame(), timestampMs = 1_280L),
            "Expected KNOCK detection on 2 rhythmic mid-band taps",
        )
        assertEquals(AcousticEventKind.KNOCK, knock.kind)
        assertTrue(knock.summary.contains("2 taps"))
    }

    @Test
    fun edgeAcousticPreFilterDetectsRhythmicFootsteps() {
        val filter = EdgeAcousticPreFilter(sampleRate = sr, cooldownMs = 5_000L)
        // Low-frequency (165 Hz) damped thud
        fun makeFootstepFrame(): ShortArray = ShortArray(640) { i ->
            if (i < 110) {
                val env = exp(-i / 35.0)
                (sin(2.0 * PI * 165.0 * i / sr) * 4_500.0 * env).roundToInt().toShort()
            } else {
                0
            }
        }

        assertNull(filter.processFrame(makeFootstepFrame(), timestampMs = 1_000L))
        assertNull(filter.processFrame(makeFootstepFrame(), timestampMs = 1_500L))
        val steps = assertNotNull(
            filter.processFrame(makeFootstepFrame(), timestampMs = 2_000L),
            "Expected FOOTSTEPS detection after 3 low-frequency thuds",
        )
        assertEquals(AcousticEventKind.FOOTSTEPS, steps.kind)
        assertFalse(steps.kind.urgent)
    }

    @Test
    fun matchUrgentKeywordsMatchesBilingualWholeWordsAndRejectsSubstrings() {
        val englishHits = EdgeAcousticPreFilter.matchUrgentKeywords("Please HELP! There is smoke in the kitchen.")
        assertEquals(listOf("help", "smoke"), englishHits.map { it.keyword })
        assertTrue(englishHits.all { it.isBuiltInEmergency })

        val bengaliHits = EdgeAcousticPreFilter.matchUrgentKeywords("দরজা খোলো, বাঁচাও! আগুন লেগেছে।")
        assertEquals(listOf("বাঁচাও", "আগুন"), bengaliHits.map { it.keyword })
        assertTrue(bengaliHits.all { it.isBuiltInEmergency })

        // Custom user keyword is marked non-built-in
        val customHits = EdgeAcousticPreFilter.matchUrgentKeywords(
            text = "Package delivered at gate",
            customKeywords = listOf("package", "gate"),
        )
        assertEquals(listOf("package", "gate"), customHits.map { it.keyword })
        assertTrue(customHits.none { it.isBuiltInEmergency })

        // Whole-word boundary prevents substring false positives ("helpful", "campfire", "stopped")
        val falsePos = EdgeAcousticPreFilter.matchUrgentKeywords("A helpful campfire stopped burning.")
        assertTrue(falsePos.isEmpty(), "Unexpected substring matches: $falsePos")
    }
}
