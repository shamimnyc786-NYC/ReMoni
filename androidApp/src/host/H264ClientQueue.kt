package com.shamim.remotemonitor.host

import com.shamim.remotemonitor.network.WireFrame
import com.shamim.remotemonitor.protocol.H264AccessUnit
import kotlinx.coroutines.channels.Channel
import java.util.concurrent.atomic.AtomicInteger

/**
 * Per-viewer, GOP-aware H.264/HEVC egress queue used by [HostServer].
 *
 * Contract (all methods are non-blocking so the encoder output thread is never stalled by a
 * slow socket):
 *  - Delta (P) frames are only queued while the viewer has a clean reference chain.
 *  - If the queue overflows, **every** stale queued P-frame is flushed (latest SPS/PPS is kept),
 *    [waitForKeyFrame] is set and the caller is told to request a fresh sync frame, so the
 *    stream self-heals on the next IDR instead of accumulating multi-second latency.
 *  - While waiting for an IDR, delta frames are dropped and the IDR request is re-armed every
 *    [keyFrameRetryMs] (a lost/late IDR never leaves the viewer frozen until the next GOP).
 *  - Incoming IDR frames flush stale frames but always preserve the latest standalone codec
 *    config so decoders receive CSD (SPS/PPS/VPS) before the keyframe.
 */
internal class H264ClientQueue(
    capacity: Int = DEFAULT_CAPACITY,
    private val keyFrameRetryMs: Long = KEY_FRAME_RETRY_MS,
) {
    val channel = Channel<WireFrame>(capacity = capacity)

    @Volatile
    var waitForKeyFrame: Boolean = true
        private set

    var totalDroppedFrames: Long = 0L
        private set
    var totalKeyFrameRequests: Long = 0L
        private set

    private var lastKeyFrameRequestMs: Long = NEVER

    private val depth = AtomicInteger(0)

    /** Frames queued but not yet picked up by the socket writer. */
    val pendingFrames: Int get() = depth.get().coerceAtLeast(0)

    /** Must be called once by the socket writer for every frame it receives from [channel]. */
    fun onDequeued() {
        depth.decrementAndGet()
    }

    // Count before sending: the writer may receive the frame (and decrement) before trySend
    // returns, and counting afterwards would leave a permanent phantom backlog.
    private fun push(frame: WireFrame): Boolean {
        depth.incrementAndGet()
        val queued = channel.trySend(frame).isSuccess
        if (!queued) depth.decrementAndGet()
        return queued
    }

    private fun pop(): WireFrame? = channel.tryReceive().getOrNull()?.also { onDequeued() }

    /** @property dropped frames discarded by this call; @property requestKeyFrame ask encoder for IDR. */
    data class Result(val dropped: Int, val requestKeyFrame: Boolean)

    @Synchronized
    fun offer(frame: WireFrame, nowMs: Long): Result {
        val flags = flagsOf(frame)
        val isConfig = (flags and H264AccessUnit.FLAG_CODEC_CONFIG) != 0
        val isKey = (flags and H264AccessUnit.FLAG_KEY_FRAME) != 0

        if (isConfig && !isKey) {
            // Standalone SPS/PPS: never unblocks P-frames, but must never be lost.
            var dropped = 0
            if (!push(frame)) {
                if (pop() != null) dropped++
                if (!push(frame)) dropped++
            }
            if (dropped > 0) totalDroppedFrames += dropped.toLong()
            return Result(dropped, requestKeyFrame = false)
        }

        if (isKey) {
            val flushed = flushStaleKeepingConfig()
            waitForKeyFrame = false
            val queued = push(frame)
            val droppedCount = flushed + if (queued) 0 else 1
            if (droppedCount > 0) totalDroppedFrames += droppedCount.toLong()
            return Result(droppedCount, requestKeyFrame = false)
        }

        if (waitForKeyFrame) {
            val rearm = (nowMs - lastKeyFrameRequestMs) >= keyFrameRetryMs
            if (rearm) {
                lastKeyFrameRequestMs = nowMs
                totalKeyFrameRequests++
            }
            totalDroppedFrames++
            return Result(dropped = 1, requestKeyFrame = rearm)
        }

        if (push(frame)) return Result(dropped = 0, requestKeyFrame = false)

        // Overflow: flush the whole stale GOP tail, wait for IDR, request one immediately.
        val flushed = flushStaleKeepingConfig()
        waitForKeyFrame = true
        lastKeyFrameRequestMs = nowMs
        totalKeyFrameRequests++
        val droppedCount = flushed + 1
        totalDroppedFrames += droppedCount.toLong()
        return Result(dropped = droppedCount, requestKeyFrame = true)
    }

    /** Seeds the viewer queue with the latest cached SPS/PPS so CSD always precedes the first IDR. */
    @Synchronized
    fun seedConfig(config: WireFrame) {
        if (!isConfigOnly(config)) return
        push(config)
    }

    /** Forces the next delta frames to be dropped until an IDR arrives (e.g. viewer reconnect). */
    @Synchronized
    fun requireKeyFrame() {
        waitForKeyFrame = true
        lastKeyFrameRequestMs = NEVER
    }

    private fun flushStaleKeepingConfig(): Int {
        var dropped = 0
        var preserved: WireFrame? = null
        while (true) {
            val queued = pop() ?: break
            if (isConfigOnly(queued)) {
                preserved = queued
            } else {
                dropped++
            }
        }
        preserved?.let { push(it) }
        return dropped
    }

    companion object {
        const val DEFAULT_CAPACITY = 8
        const val KEY_FRAME_RETRY_MS = 750L
        private const val NEVER = Long.MIN_VALUE / 4

        // WireCodec.encodeH264AccessUnit layout: width(4) + height(4) + flags(1)
        private const val FLAGS_OFFSET = 8

        fun flagsOf(frame: WireFrame): Int =
            if (frame.payload.size > FLAGS_OFFSET) frame.payload[FLAGS_OFFSET].toInt() and 0xFF else 0

        fun isConfigOnly(frame: WireFrame): Boolean {
            val f = flagsOf(frame)
            return (f and H264AccessUnit.FLAG_CODEC_CONFIG) != 0 && (f and H264AccessUnit.FLAG_KEY_FRAME) == 0
        }
    }
}
