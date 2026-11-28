package com.shamim.remotemonitor.protocol

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class RtpProtocolTest {

    @Test
    fun avcFragmentedNalSetsStartEndMarkerAndFitsTailscaleAeadMtu() {
        // 3200-byte AVC IDR NAL unit (type 5, NRI 3 -> header byte 0x65)
        val nalBody = ByteArray(3200) { ((it * 7) and 0xFF).toByte() }
        val annexB = ByteArray(4 + 1 + nalBody.size).apply {
            this[0] = 0; this[1] = 0; this[2] = 0; this[3] = 1
            this[4] = 0x65.toByte()
            nalBody.copyInto(this, destinationOffset = 5)
        }
        val unit = EncodedAccessUnit(
            codec = VideoCodec.AVC,
            width = 1280,
            height = 720,
            flags = H264AccessUnit.FLAG_KEY_FRAME,
            ptsUs = 100_000L,
            data = annexB,
        )

        val packets = RtpProtocol.packetize(unit, ssrc = 0x11223344L, startSeq = 65535)
        assertTrue(packets.size >= 3, "Expected >=3 FU-A fragments, got ${packets.size}")

        val sender = RtpAeadCipher.deriveDirectionalCipher(
            ByteArray(32) { 0x11 },
            ByteArray(16) { 0x22 },
            "RM-RTP-v1-HOST-TO-VIEWER",
        )
        val receiver = RtpAeadCipher.deriveDirectionalCipher(
            ByteArray(32) { 0x11 },
            ByteArray(16) { 0x22 },
            "RM-RTP-v1-HOST-TO-VIEWER",
        )

        val reassembled = ArrayList<Byte>()
        packets.forEachIndexed { idx, pkt ->
            assertTrue(
                pkt.size <= RtpProtocol.MAX_UDP_PAYLOAD_BYTES - RtpAeadCipher.GCM_TAG_BYTES,
                "Packet $idx size ${pkt.size} exceeds AEAD plaintext budget",
            )
            val hdr = RtpProtocol.RtpHeader.decode(pkt)
            assertNotNull(hdr)
            assertEquals(RtpProtocol.PT_AVC, hdr.payloadType)
            assertEquals((65535 + idx) and 0xFFFF, hdr.sequenceNumber)
            assertEquals(idx == packets.lastIndex, hdr.marker)

            val fuIndicator = pkt[RtpProtocol.RTP_HEADER_SIZE].toInt() and 0xFF
            val fuHeader = pkt[RtpProtocol.RTP_HEADER_SIZE + 1].toInt() and 0xFF
            assertEquals(28, fuIndicator and 0x1F) // FU-A
            assertEquals(5, fuHeader and 0x1F) // IDR NAL type
            assertEquals(idx == 0, (fuHeader and 0x80) != 0) // S bit
            assertEquals(idx == packets.lastIndex, (fuHeader and 0x40) != 0) // E bit

            // Verify end-to-end AEAD encryption fits Tailscale 1150B datagram cap
            val headerBytes = pkt.copyOfRange(0, RtpProtocol.RTP_HEADER_SIZE)
            val payloadBytes = pkt.copyOfRange(RtpProtocol.RTP_HEADER_SIZE, pkt.size)
            val encrypted = sender.encryptRtpPacket(headerBytes, payloadBytes)
            assertTrue(encrypted.size <= RtpAeadCipher.MAX_TAILSCALE_UDP_DATAGRAM_BYTES)
            val decrypted = receiver.decryptRtpPacket(encrypted)
            assertContentEquals(payloadBytes, decrypted)

            for (i in 2 until decrypted.size) {
                reassembled.add(decrypted[i])
            }
        }
        assertContentEquals(nalBody, reassembled.toByteArray())
    }

    @Test
    fun hevcFragmentedNalSetsStartEndMarkerAndRespects3ByteFuHeader() {
        // 3500-byte HEVC IDR_W_RADL NAL unit (type 19 -> header0 = (19 shl 1) = 0x26, header1 = 0x01)
        val nalBody = ByteArray(3500) { ((it * 13) and 0xFF).toByte() }
        val annexB = ByteArray(4 + 2 + nalBody.size).apply {
            this[0] = 0; this[1] = 0; this[2] = 0; this[3] = 1
            this[4] = 0x26.toByte()
            this[5] = 0x01.toByte()
            nalBody.copyInto(this, destinationOffset = 6)
        }
        val unit = EncodedAccessUnit(
            codec = VideoCodec.HEVC,
            width = 1280,
            height = 720,
            flags = H264AccessUnit.FLAG_KEY_FRAME or H264AccessUnit.FLAG_CODEC_HEVC,
            ptsUs = 200_000L,
            data = annexB,
        )

        val packets = RtpProtocol.packetize(unit, ssrc = 0x55667788L, startSeq = 10)
        assertTrue(packets.size >= 4, "Expected >=4 HEVC FU fragments, got ${packets.size}")

        val reassembled = ArrayList<Byte>()
        packets.forEachIndexed { idx, pkt ->
            assertTrue(
                pkt.size <= RtpProtocol.MAX_UDP_PAYLOAD_BYTES - RtpAeadCipher.GCM_TAG_BYTES,
                "HEVC packet $idx size ${pkt.size} exceeds AEAD plaintext budget",
            )
            val hdr = RtpProtocol.RtpHeader.decode(pkt)
            assertNotNull(hdr)
            assertEquals(RtpProtocol.PT_HEVC, hdr.payloadType)
            assertEquals(idx == packets.lastIndex, hdr.marker)

            val payloadHdr0 = pkt[RtpProtocol.RTP_HEADER_SIZE].toInt() and 0xFF
            val fuHeader = pkt[RtpProtocol.RTP_HEADER_SIZE + 2].toInt() and 0xFF
            assertEquals(49, (payloadHdr0 ushr 1) and 0x3F) // HEVC FU type 49
            assertEquals(19, fuHeader and 0x3F) // IDR_W_RADL
            assertEquals(idx == 0, (fuHeader and 0x80) != 0) // S bit
            assertEquals(idx == packets.lastIndex, (fuHeader and 0x40) != 0) // E bit
            if (idx > 0 && idx < packets.lastIndex) {
                assertFalse((fuHeader and 0xC0) != 0)
            }

            for (i in RtpProtocol.RTP_HEADER_SIZE + 3 until pkt.size) {
                reassembled.add(pkt[i])
            }
        }
        assertContentEquals(nalBody, reassembled.toByteArray())
    }
}
