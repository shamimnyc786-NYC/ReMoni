package com.shamim.remotemonitor.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class RtpFrameReassemblerTest {

    @Test
    fun reassemblesSingleNalAndFragmentedAvcUnitsInOrderAndOutOfOrder() {
        var syncFrameRequestedCount = 0
        var reassembledUnit: EncodedAccessUnit? = null

        val reassembler = RtpFrameReassembler(
            jitterDeadlineMs = 60L,
            onMissingPacketRequestSyncFrame = { syncFrameRequestedCount++ },
            onFrameReassembled = { reassembledUnit = it }
        )

        // 1. Single NAL packet
        val singleNalData = ByteArray(100) { (it + 1).toByte() }
        val singleNalAnnexB = ByteArray(5 + singleNalData.size).apply {
            this[0] = 0; this[1] = 0; this[2] = 0; this[3] = 1
            // NAL header: type 5 (IDR)
            this[4] = 0x65.toByte()
            singleNalData.copyInto(this, destinationOffset = 5)
        }
        val singleUnit = EncodedAccessUnit(
            codec = VideoCodec.AVC,
            width = 1280,
            height = 720,
            flags = H264AccessUnit.FLAG_KEY_FRAME,
            ptsUs = 50_000L,
            data = singleNalAnnexB
        )

        val singlePackets = RtpProtocol.packetize(singleUnit, ssrc = 0x1111L, startSeq = 1)
        assertEquals(1, singlePackets.size)
        reassembler.submitRtpPacket(singlePackets[0], nowMs = 1000L)

        val unit1 = reassembledUnit
        assertNotNull(unit1)
        assertEquals(VideoCodec.AVC, unit1.codec)
        assertTrue(unit1.isKeyFrame)

        // 2. Fragmented AVC NAL delivered out of order
        reassembledUnit = null
        val fragmentedData = ByteArray(3000) { (it * 3).toByte() }
        val fragAnnexB = ByteArray(4 + 1 + fragmentedData.size).apply {
            this[0] = 0; this[1] = 0; this[2] = 0; this[3] = 1
            this[4] = 0x65.toByte()
            fragmentedData.copyInto(this, destinationOffset = 5)
        }
        val fragUnit = EncodedAccessUnit(
            codec = VideoCodec.AVC,
            width = 1280,
            height = 720,
            flags = H264AccessUnit.FLAG_KEY_FRAME,
            ptsUs = 100_000L,
            data = fragAnnexB
        )

        val fragPackets = RtpProtocol.packetize(fragUnit, ssrc = 0x2222L, startSeq = 10)
        assertTrue(fragPackets.size >= 3)

        // Submit out-of-order: packet 1, then packet 2, then packet 0
        reassembler.submitRtpPacket(fragPackets[1], nowMs = 2000L)
        reassembler.submitRtpPacket(fragPackets[2], nowMs = 2000L)
        assertEquals(null, reassembledUnit, "Frame should not be complete before first fragment arrives")

        reassembler.submitRtpPacket(fragPackets[0], nowMs = 2000L)
        val unit2 = reassembledUnit
        assertNotNull(unit2, "Frame should complete when missing fragment arrives")
        assertTrue(unit2.isKeyFrame)
        assertEquals(0, syncFrameRequestedCount)
    }

    @Test
    fun jitterDeadlineExpirationTriggersRequestSyncFrameOnMissingPackets() {
        var syncFrameRequested = false
        val reassembler = RtpFrameReassembler(
            jitterDeadlineMs = 60L,
            onMissingPacketRequestSyncFrame = { syncFrameRequested = true },
            onFrameReassembled = {}
        )

        val fragData = ByteArray(3000) { (it * 5).toByte() }
        val fragAnnexB = ByteArray(4 + 1 + fragData.size).apply {
            this[0] = 0; this[1] = 0; this[2] = 0; this[3] = 1
            this[4] = 0x65.toByte()
            fragData.copyInto(this, destinationOffset = 5)
        }
        val unit = EncodedAccessUnit(
            codec = VideoCodec.AVC,
            width = 1280,
            height = 720,
            flags = H264AccessUnit.FLAG_KEY_FRAME,
            ptsUs = 150_000L,
            data = fragAnnexB
        )

        val packets = RtpProtocol.packetize(unit, ssrc = 0x3333L, startSeq = 50)
        assertTrue(packets.size >= 3)

        // Submit fragment 0 and fragment 1, but DROP fragment 2 (end marker)
        reassembler.submitRtpPacket(packets[0], nowMs = 1000L)
        reassembler.submitRtpPacket(packets[1], nowMs = 1000L)
        assertFalse(syncFrameRequested)

        // Advance time past the 60ms jitter deadline (nowMs = 1070L)
        reassembler.submitRtpPacket(ByteArray(0), nowMs = 1070L)
        assertTrue(syncFrameRequested, "Missing packet past jitter deadline must trigger REQUEST_SYNC_FRAME")
    }
}
