package com.shamim.remotemonitor.host

/**
 * Phase-preserving frame pacer used by [CameraEglPipeline] to cap the encoder FPS
 * (e.g. 30 -> 20 -> 15 -> 10) under thermal pressure by skipping GPU draws to the encoder surface.
 *
 * The next-due timestamp advances by exactly one target interval per emitted frame (instead of
 * "now + interval"), so a 30 fps camera paced to 20 fps really yields 20 fps (not 15).
 * A small [toleranceNs] absorbs camera timestamp jitter. Not thread-safe by design: it is only
 * touched from the EGL thread (the target is a volatile written from the control thread).
 */
internal class FramePacer(private val toleranceNs: Long = 4_000_000L) {
    @Volatile
    private var intervalNs: Long = 0L // 0 == unlimited

    private var lastEmitNs: Long = NONE

    fun setTargetFps(fps: Int) {
        intervalNs = if ((fps <= 0) || (fps >= UNLIMITED_FPS)) 0L else 1_000_000_000L / fps
    }

    fun shouldEmit(ptsNs: Long): Boolean {
        val interval = intervalNs
        if (interval == 0L) {
            lastEmitNs = ptsNs
            return true
        }
        val last = lastEmitNs
        // First frame, or the camera clock went backwards (session restart).
        if (last == NONE || ptsNs < last) {
            lastEmitNs = ptsNs
            return true
        }
        val due = last + interval
        if (ptsNs + toleranceNs < due) return false
        // Keep phase; if we fell more than one interval behind, resync instead of bursting.
        lastEmitNs = if (ptsNs - due > interval) ptsNs else due
        return true
    }

    fun targetFpsLabel(): String =
        if (intervalNs == 0L) "off" else (1_000_000_000L / intervalNs).toString()

    fun reset() {
        lastEmitNs = NONE
    }

    private companion object {
        const val NONE = Long.MIN_VALUE
        const val UNLIMITED_FPS = 30
    }
}
