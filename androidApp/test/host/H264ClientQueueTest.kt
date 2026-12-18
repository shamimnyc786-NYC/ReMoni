package com.shamim.remotemonitor.host

import com.shamim.remotemonitor.network.WireFrame
import com.shamim.remotemonitor.protocol.FrameType
import com.shamim.remotemonitor.protocol.H264AccessUnit
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class H264ClientQueueTest {

    private fun mockFrame(flags: Int, id: Byte = 0): WireFrame {
        // Layout: 4 bytes width, 4 bytes height, 1 byte flags, plus payload
        val payload = ByteArray(16)
        payload[8] = flags.toByte()
        payload[9] = id
        return WireFrame(type = FrameType.CAMERA_H264, payload = payload)
    }

    private fun configFrame() = mockFrame(H264AccessUnit.FLAG_CODEC_CONFIG)
    private fun keyFrame() = mockFrame(H264AccessUnit.FLAG_KEY_FRAME)
    private fun deltaFrame(id: Byte = 0) = mockFrame(0, id)

    @Test
    fun initialQueueState_requiresKeyFrame() {
        val queue = H264ClientQueue(capacity = 3, keyFrameRetryMs = 500L)
        assertTrue(queue.waitForKeyFrame)
    }

    @Test
    fun offerConfigFrame_queuesWithoutClearingWaitState() {
        val queue = H264ClientQueue(capacity = 3)
        val config = configFrame()
        val (dropped, requestKeyFrame) = queue.offer(config, nowMs = 1_000L)
        assertEquals(0, dropped)
        assertFalse(requestKeyFrame)
        assertTrue(queue.waitForKeyFrame)

        val item = queue.channel.tryReceive().getOrNull()
        assertEquals(config, item)
    }

    @Test
    fun offerKeyFrame_flushesStaleAndUnblocksQueue() {
        val queue = H264ClientQueue(capacity = 3)
        queue.seedConfig(configFrame())

        val key = keyFrame()
        val (_, requestKeyFrame) = queue.offer(key, nowMs = 1_000L)
        assertFalse(queue.waitForKeyFrame)
        assertFalse(requestKeyFrame)

        // Config preserved + keyframe queued
        val first = queue.channel.tryReceive().getOrNull()
        val second = queue.channel.tryReceive().getOrNull()
        assertTrue(H264ClientQueue.isConfigOnly(first!!))
        assertEquals(key, second)
    }

    @Test
    fun offerDeltaWhileWaiting_dropsAndRearmsKeyFrameRequest() {
        val queue = H264ClientQueue(capacity = 3, keyFrameRetryMs = 500L)

        // First delta re-arms request immediately
        val (dropped, requestKeyFrame) = queue.offer(deltaFrame(1), nowMs = 1_000L)
        assertEquals(1, dropped)
        assertTrue(requestKeyFrame)

        // Delta 100ms later drops without re-arming
        val res2 = queue.offer(deltaFrame(2), nowMs = 1_100L)
        assertEquals(1, res2.dropped)
        assertFalse(res2.requestKeyFrame)

        // Delta 600ms later (>= 500ms retry) re-arms request
        val res3 = queue.offer(deltaFrame(3), nowMs = 1_600L)
        assertEquals(1, res3.dropped)
        assertTrue(res3.requestKeyFrame)
    }

    @Test
    fun queueOverflow_flushesPFrameTailAndRequestsKeyFrame() {
        val queue = H264ClientQueue(capacity = 2)
        val config = configFrame()
        val key = keyFrame()
        queue.offer(config, 1_000L)
        queue.offer(key, 1_000L)
        // Drain channel to clear queue after keyframe unblock
        queue.channel.tryReceive()
        queue.channel.tryReceive()

        // Queue 2 delta frames to fill capacity
        queue.offer(deltaFrame(1), 1_100L)
        queue.offer(deltaFrame(2), 1_200L)

        // Offering a 3rd delta frame causes overflow -> flushes stale P-frames, enters waitForKeyFrame
        val overflowResult = queue.offer(deltaFrame(3), 1_300L)
        assertTrue(overflowResult.requestKeyFrame)
        assertTrue(queue.waitForKeyFrame)
        assertTrue(overflowResult.dropped >= 2)
    }

    @Test
    fun requireKeyFrame_resetsWaitState() {
        val queue = H264ClientQueue(capacity = 3)
        queue.offer(keyFrame(), 1_000L)
        assertFalse(queue.waitForKeyFrame)

        queue.requireKeyFrame()
        assertTrue(queue.waitForKeyFrame)
    }

    @Test
    fun queueOverflow_tracksDropAndKeyframeRequestCounters() {
        val queue = H264ClientQueue(capacity = 2, keyFrameRetryMs = 500L)
        assertEquals(0L, queue.totalDroppedFrames)
        assertEquals(0L, queue.totalKeyFrameRequests)

        queue.offer(configFrame(), 1_000L)
        queue.offer(keyFrame(), 1_000L)
        queue.channel.tryReceive()
        queue.channel.tryReceive()

        queue.offer(deltaFrame(1), 1_100L)
        queue.offer(deltaFrame(2), 1_200L)

        // Overflow
        val res = queue.offer(deltaFrame(3), 1_300L)
        assertTrue(res.requestKeyFrame)
        assertTrue(queue.totalDroppedFrames >= 2L)
        assertTrue(queue.totalKeyFrameRequests >= 1L)
    }

    @Test
    fun pendingFrames_tracksDepthAcrossOfferDequeueFlushAndOverflow() {
        val queue = H264ClientQueue(capacity = 3)
        queue.offer(configFrame(), 1_000L)
        queue.offer(keyFrame(), 1_000L)
        queue.offer(deltaFrame(1), 1_000L)
        assertEquals(3, queue.pendingFrames)

        // Overflow keeps only the config packet.
        assertTrue(queue.offer(deltaFrame(2), 1_010L).requestKeyFrame)
        assertEquals(1, queue.pendingFrames)

        queue.offer(keyFrame(), 1_020L)
        assertEquals(2, queue.pendingFrames)
        repeat(2) {
            assertTrue(queue.channel.tryReceive().isSuccess)
            queue.onDequeued()
        }
        assertEquals(0, queue.pendingFrames)
    }

    @Test
    fun pendingFrames_doesNotDriftWithConcurrentWriter() {
        val queue = H264ClientQueue(capacity = 4)
        val writer = kotlin.concurrent.thread {
            runBlocking {
                for (ignored in queue.channel) queue.onDequeued()
            }
        }
        repeat(50_000) { i ->
            queue.offer(if (i % 20 == 0) keyFrame() else deltaFrame(), i.toLong())
        }
        queue.channel.close()
        writer.join(10_000L)
        assertFalse(writer.isAlive)
        assertEquals(0, queue.pendingFrames)
    }
}
