package com.shamim.remotemonitor.viewer

import com.shamim.remotemonitor.protocol.H264AccessUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class H264IngressQueueTest {

    private fun mockPayload(flags: Int, id: Byte = 0): ByteArray {
        val payload = ByteArray(16)
        payload[8] = flags.toByte()
        payload[9] = id
        return payload
    }

    private fun configPayload() = mockPayload(H264AccessUnit.FLAG_CODEC_CONFIG)
    private fun keyPayload() = mockPayload(H264AccessUnit.FLAG_KEY_FRAME)
    private fun deltaPayload(id: Byte = 0) = mockPayload(0, id)

    @Test
    fun offerConfigPayload_replacesOlderConfigAndQueues() {
        val queue = H264IngressQueue(capacity = 5)
        val config1 = configPayload().also { it[9] = 1 }
        val config2 = configPayload().also { it[9] = 2 }

        assertEquals(H264IngressQueue.Outcome.QUEUED, queue.offer(config1))
        assertEquals(1, queue.size)

        assertEquals(H264IngressQueue.Outcome.QUEUED, queue.offer(config2))
        assertEquals(1, queue.size)

        val polled = queue.poll()
        assertNotNull(polled)
        assertEquals(2, polled[9])
    }

    @Test
    fun offerDeltaFrames_queuesUntilCapacityThenOverflows() {
        val queue = H264IngressQueue(capacity = 3)
        assertEquals(H264IngressQueue.Outcome.QUEUED, queue.offer(deltaPayload(1)))
        assertEquals(H264IngressQueue.Outcome.QUEUED, queue.offer(deltaPayload(2)))
        assertEquals(H264IngressQueue.Outcome.QUEUED, queue.offer(deltaPayload(3)))

        // 4th delta frame exceeds capacity 3 -> flushes P-frames and enters OVERFLOW_NEED_KEY
        assertEquals(H264IngressQueue.Outcome.OVERFLOW_NEED_KEY, queue.offer(deltaPayload(4)))
        assertTrue(queue.isWaitingForKeyFrame)

        // Subsequent delta drops while waiting
        assertEquals(H264IngressQueue.Outcome.DROPPED_WAITING_KEY, queue.offer(deltaPayload(5)))
    }

    @Test
    fun keyframeArrival_flushesStaleAndClearsWaitState() {
        val queue = H264IngressQueue(capacity = 5)
        val config = configPayload()
        queue.offer(config)
        queue.offer(deltaPayload(1))
        queue.offer(deltaPayload(2))
        assertEquals(3, queue.size)

        val key = keyPayload()
        val outcome = queue.offer(key)
        assertEquals(H264IngressQueue.Outcome.KEY_QUEUED_FLUSHED, outcome)
        assertFalse(queue.isWaitingForKeyFrame)

        // Polling yields preserved config then keyframe
        val polledConfig = queue.poll()
        val polledKey = queue.poll()
        assertNotNull(polledConfig)
        assertTrue(H264IngressQueue.isConfigOnly(polledConfig))
        assertEquals(key, polledKey)
    }

    @Test
    fun clearWithRequireKeyFrame_clearsQueueAndSetsWaitState() {
        val queue = H264IngressQueue(capacity = 5)
        queue.offer(deltaPayload(1))
        assertEquals(1, queue.size)

        queue.clear(requireKeyFrame = true)
        assertEquals(0, queue.size)
        assertTrue(queue.isWaitingForKeyFrame)

        assertEquals(H264IngressQueue.Outcome.DROPPED_WAITING_KEY, queue.offer(deltaPayload(2)))
    }

    @Test
    fun ingressQueueOverflow_tracksDropAndOverflowCounters() {
        val queue = H264IngressQueue(capacity = 2)
        assertEquals(0L, queue.totalDroppedFrames)
        assertEquals(0L, queue.totalOverflows)

        queue.offer(deltaPayload(1))
        queue.offer(deltaPayload(2))

        // Overflow
        assertEquals(H264IngressQueue.Outcome.OVERFLOW_NEED_KEY, queue.offer(deltaPayload(3)))
        assertTrue(queue.totalOverflows >= 1L)
        assertTrue(queue.totalDroppedFrames >= 1L)
    }
}
