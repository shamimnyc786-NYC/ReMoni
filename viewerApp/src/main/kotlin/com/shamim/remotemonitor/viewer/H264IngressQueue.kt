package com.shamim.remotemonitor.viewer

import com.shamim.remotemonitor.protocol.H264AccessUnit

/**
 * Bounded, keyframe-aware ingress queue between the socket reader and the dedicated decoder loop.
 *
 * It holds no reference to the socket / control session, so flushing or resuming the video path can
 * never tear down the control connection. All methods are thread-safe and non-blocking.
 *
 * Policy:
 * - Config-only packets (SPS/PPS/VPS) are never lost to a flush; only the most recent one is kept.
 * - A delta frame arriving on a full queue flushes ALL stale non-config frames (so latency cannot
 *   drift), flips into "wait for IDR" mode and reports [Outcome.OVERFLOW_NEED_KEY] so the caller can
 *   ask the host for a fresh sync frame.
 * - While waiting, delta frames are dropped ([Outcome.DROPPED_WAITING_KEY]) until an IDR arrives.
 * - An IDR flushes everything stale (keeping the latest config) and clears the wait state.
 */
internal class H264IngressQueue(private val capacity: Int = DEFAULT_CAPACITY) {

    enum class Outcome { QUEUED, KEY_QUEUED_FLUSHED, DROPPED_WAITING_KEY, OVERFLOW_NEED_KEY }

    private val lock = Any()
    private val queue = ArrayDeque<ByteArray>(capacity * 2)
    private var waitForKeyFrame = false

    var totalDroppedFrames: Long = 0L
        get() = synchronized(lock) { field }
        private set

    var totalOverflows: Long = 0L
        get() = synchronized(lock) { field }
        private set

    val size: Int get() = synchronized(lock) { queue.size }
    val isWaitingForKeyFrame: Boolean get() = synchronized(lock) { waitForKeyFrame }

    fun offer(payload: ByteArray): Outcome = synchronized(lock) {
        val flags = flagsOf(payload)
        val isConfig = (flags and H264AccessUnit.FLAG_CODEC_CONFIG) != 0
        val isKey = (flags and H264AccessUnit.FLAG_KEY_FRAME) != 0
        when {
            isConfig && !isKey -> {
                // Config supersedes older config; keep the queue bounded.
                queue.removeAll { isConfigOnly(it) }
                if (queue.size >= capacity) {
                    queue.removeFirstOrNull()
                    totalDroppedFrames++
                }
                queue.addLast(payload)
                Outcome.QUEUED
            }
            isKey -> {
                val flushed = queue.any { !isConfigOnly(it) }
                dropStaleKeepingLatestConfig()
                waitForKeyFrame = false
                queue.addLast(payload)
                if (flushed) Outcome.KEY_QUEUED_FLUSHED else Outcome.QUEUED
            }
            waitForKeyFrame -> {
                totalDroppedFrames++
                Outcome.DROPPED_WAITING_KEY
            }
            queue.size >= capacity -> {
                dropStaleKeepingLatestConfig()
                waitForKeyFrame = true
                totalOverflows++
                totalDroppedFrames++
                Outcome.OVERFLOW_NEED_KEY
            }
            else -> {
                queue.addLast(payload)
                Outcome.QUEUED
            }
        }
    }

    fun poll(): ByteArray? = synchronized(lock) { queue.removeFirstOrNull() }

    /** Drops everything. [requireKeyFrame] = true makes subsequent deltas wait for the next IDR. */
    fun clear(requireKeyFrame: Boolean = false) = synchronized(lock) {
        queue.clear()
        waitForKeyFrame = requireKeyFrame
    }

    private fun dropStaleKeepingLatestConfig() {
        var latestConfig: ByteArray? = null
        for (queued in queue) {
            if (isConfigOnly(queued)) latestConfig = queued
        }
        queue.clear()
        latestConfig?.let { queue.addLast(it) }
    }

    companion object {
        const val DEFAULT_CAPACITY = 16
        private const val FLAGS_OFFSET = 8

        internal fun flagsOf(payload: ByteArray): Int =
            if (payload.size > FLAGS_OFFSET) payload[FLAGS_OFFSET].toInt() and 0xFF else 0

        internal fun isConfigOnly(payload: ByteArray): Boolean {
            val f = flagsOf(payload)
            return ((f and H264AccessUnit.FLAG_CODEC_CONFIG) != 0) && ((f and H264AccessUnit.FLAG_KEY_FRAME) == 0)
        }
    }
}
