package com.shamim.remotemonitor.host

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FramePacerTest {

    @Test
    fun unlimitedFps_emitsEveryFrame() {
        val pacer = FramePacer()
        pacer.setTargetFps(30) // 30 or 0 == unlimited
        assertEquals("off", pacer.targetFpsLabel())

        assertTrue(pacer.shouldEmit(100_000_000L))
        assertTrue(pacer.shouldEmit(133_333_333L))
        assertTrue(pacer.shouldEmit(166_666_666L))
    }

    @Test
    fun targetFps20_pagesFramesToFiftyMsIntervals() {
        val pacer = FramePacer(toleranceNs = 4_000_000L) // 4ms tolerance
        pacer.setTargetFps(20) // 50ms interval (50_000_000 ns)
        assertEquals("20", pacer.targetFpsLabel())

        // First frame always emits
        assertTrue(pacer.shouldEmit(100_000_000L))

        // Frame 33ms later (camera 30fps stream) is too early for 20fps target (due at 150ms)
        assertFalse(pacer.shouldEmit(133_333_333L))

        // Frame 66.6ms later (pts 166.6ms >= 150ms - 4ms) emits!
        assertTrue(pacer.shouldEmit(166_666_666L))
    }

    @Test
    fun lagRecovery_preventsBurstingByResyncingPhase() {
        val pacer = FramePacer(toleranceNs = 4_000_000L)
        pacer.setTargetFps(20) // 50ms interval

        assertTrue(pacer.shouldEmit(100_000_000L)) // emits at 100ms, due next at 150ms

        // Large gap (lag of 500ms -> pts 600ms)
        // Due was 150ms. 600 - 150 = 450ms > 50ms interval.
        // Pacer resyncs lastEmitNs = 600ms instead of trying to catch up with a burst.
        assertTrue(pacer.shouldEmit(600_000_000L))

        // Immediately following frame at 610ms should be rejected (due at 650ms)
        assertFalse(pacer.shouldEmit(610_000_000L))
    }

    @Test
    fun backwardClock_resetsLastEmitNsAndEmits() {
        val pacer = FramePacer()
        pacer.setTargetFps(15) // 66.6ms

        assertTrue(pacer.shouldEmit(500_000_000L))
        // Clock resets backwards to 100ms
        assertTrue(pacer.shouldEmit(100_000_000L))
    }
}
