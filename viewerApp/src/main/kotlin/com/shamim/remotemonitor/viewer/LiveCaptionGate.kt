package com.shamim.remotemonitor.viewer

import com.shamim.remotemonitor.analysis.AudioDsp

/**
 * Absolute loudness gate for automatic live captions.
 *
 * HysteresisSpeechVad triggers on SNR over an adaptive floor, so in a quiet room it will emit
 * "utterances" at -50 dBFS. This is the last check before audio is sent to an ASR provider.
 * The manual "Now" button does not go through it.
 */
internal object LiveCaptionGate {
    const val FLOOR_DB = -42f
    const val MIN_VOICED_MS = 400
    const val MAX_UTTERANCE_AGE_MS = 20_000L

    private const val FRAME_MS = 100
    private const val MIN_RUN_FRAMES = 2

    /** Milliseconds at or above [floorDb], counting only runs of 200 ms+ so clicks and knocks don't add up. */
    fun voicedMs(pcm: ShortArray, sampleRate: Int, floorDb: Float = FLOOR_DB): Int {
        if (pcm.isEmpty() || sampleRate <= 0) return 0
        val safeFloorDb = if (floorDb.isFinite()) floorDb.coerceIn(-100f, 0f) else FLOOR_DB
        val frameSize = ((sampleRate.toLong() * FRAME_MS) / 1000).toInt()
        if (frameSize <= 0) return 0
        var voicedFrames = 0
        var run = 0
        var start = 0
        while ((start + frameSize) <= pcm.size) {
            val frame = pcm.copyOfRange(start, start + frameSize)
            val rms = AudioDsp.computeSpeechBandRmsDb(frame, frameSize, sampleRate)
            if (rms.isFinite() && rms >= safeFloorDb) {
                run++
                if (run == MIN_RUN_FRAMES) voicedFrames += run else if (run > MIN_RUN_FRAMES) voicedFrames++
            } else {
                run = 0
            }
            start += frameSize
        }
        return voicedFrames * FRAME_MS
    }

    fun accepts(pcm: ShortArray, sampleRate: Int): Boolean = voicedMs(pcm, sampleRate) >= MIN_VOICED_MS

    fun isStale(endUtcMs: Long, nowUtcMs: Long): Boolean {
        if (endUtcMs <= 0L || nowUtcMs <= 0L) return true
        val diff = nowUtcMs - endUtcMs
        return diff > MAX_UTTERANCE_AGE_MS || diff < -5_000L
    }
}
