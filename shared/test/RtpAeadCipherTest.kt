package com.shamim.remotemonitor.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import java.nio.ByteBuffer
import javax.crypto.AEADBadTagException

class RtpAeadCipherTest {

    private val sessionSecret = ByteArray(32) { (0xA0 + it).toByte() }
    private val sessionSalt = ByteArray(16) { (0x10 + it).toByte() }
    private val testSsrc = 0x524D_1024.toInt()

    private fun createPair(
        direction: String = "RM-RTP-v1-HOST-TO-VIEWER",
        domain: Short = RtpAeadCipher.DOMAIN_RTP_VIDEO,
    ): Pair<RtpAeadCipher, RtpAeadCipher> {
        val sender = RtpAeadCipher.deriveDirectionalCipher(sessionSecret, sessionSalt, direction, domain)
        val receiver = RtpAeadCipher.deriveDirectionalCipher(sessionSecret, sessionSalt, direction, domain)
        return sender to receiver
    }

    private fun makeRtpHeader(
        seq: Int,
        timestamp: Int = seq * 3000,
        payloadType: Int = 97, // HEVC
        marker: Boolean = true,
        ssrc: Int = testSsrc,
    ): ByteArray {
        val ptByte = ((if (marker) 0x80 else 0x00) or (payloadType and 0x7F)).toByte()
        return ByteBuffer.allocate(RtpAeadCipher.RTP_HEADER_BYTES)
            .put(0x80.toByte()) // V=2, P=0, X=0, CC=0
            .put(ptByte)
            .putShort((seq and 0xFFFF).toShort())
            .putInt(timestamp)
            .putInt(ssrc)
            .array()
    }

    @Test
    fun tailscaleMtuLimitAllows1122BytePayloadAndRejectsOversize() {
        val (sender, receiver) = createPair()
        val maxPayload = ByteArray(RtpAeadCipher.MAX_PLAINTEXT_PAYLOAD_BYTES) { (it and 0xFF).toByte() }
        val header = makeRtpHeader(seq = 1)

        val datagram = sender.encryptRtpPacket(header, maxPayload)
        assertEquals(RtpAeadCipher.MAX_TAILSCALE_UDP_DATAGRAM_BYTES, datagram.size) // 1150B exact

        val decrypted = receiver.decryptRtpPacket(datagram)
        assertArrayEquals(maxPayload, decrypted)

        val oversized = ByteArray(RtpAeadCipher.MAX_PLAINTEXT_PAYLOAD_BYTES + 1)
        try {
            sender.encryptRtpPacket(makeRtpHeader(seq = 2), oversized)
            fail("Expected IllegalArgumentException for payload exceeding Tailscale MTU cap")
        } catch (_: IllegalArgumentException) {
            // Expected
        }
    }

    @Test
    fun sequenceRolloverAcross65535To0HandlesLatePacketsCleanly() {
        val (sender, receiver) = createPair()
        val seqOrder = listOf(65533, 65534, 65535, 0, 1, 2)
        val encryptedPackets = seqOrder.associateWith { seq ->
            val payload = "nalu-seq-$seq".toByteArray()
            sender.encryptRtpPacket(makeRtpHeader(seq = seq), payload) to payload
        }

        // Deliver out-of-order across the 16-bit boundary: 65534 -> 0 -> 1 -> late 65535 -> late 65533 -> 2
        val arrivalOrder = listOf(65534, 0, 1, 65535, 65533, 2)
        for (seq in arrivalOrder) {
            val (datagram, expected) = encryptedPackets.getValue(seq)
            val actual = receiver.decryptRtpPacket(datagram)
            assertArrayEquals("Mismatch on seq=$seq", expected, actual)
        }
    }

    @Test
    fun outOfOrderPacketsInside256WindowSucceedAndStalePacketsReject() {
        val (sender, receiver) = createPair()
        val packets = (100..400).associateWith { seq ->
            val payload = ByteArray(64) { ((seq + it) and 0xFF).toByte() }
            sender.encryptRtpPacket(makeRtpHeader(seq = seq), payload) to payload
        }

        // Scrambled arrival inside window
        for (seq in listOf(105, 102, 110, 100, 108, 101, 109, 103, 104, 106, 107)) {
            val (datagram, expected) = packets.getValue(seq)
            assertArrayEquals(expected, receiver.decryptRtpPacket(datagram))
        }

        // Advance receiver past seq=390 so seq=120 falls outside the 256-packet window
        assertArrayEquals(packets.getValue(390).second, receiver.decryptRtpPacket(packets.getValue(390).first))

        try {
            receiver.decryptRtpPacket(packets.getValue(120).first)
            fail("Expected ReplayRejectedException for stale packet > 256 behind highest")
        } catch (_: RtpAeadCipher.ReplayRejectedException) {
            // Expected
        }
    }

    @Test
    fun duplicatePacketTriggersReplayRejectionWithoutBreakingStream() {
        val (sender, receiver) = createPair()
        val p1 = sender.encryptRtpPacket(makeRtpHeader(seq = 42), "frame-42".toByteArray())
        val p2 = sender.encryptRtpPacket(makeRtpHeader(seq = 43), "frame-43".toByteArray())

        assertArrayEquals("frame-42".toByteArray(), receiver.decryptRtpPacket(p1))

        // Simulate duplicate NACK retransmission arriving after original already decrypted
        try {
            receiver.decryptRtpPacket(p1)
            fail("Expected ReplayRejectedException on duplicate packet")
        } catch (_: RtpAeadCipher.ReplayRejectedException) {
            // Expected
        }

        // Stream must remain intact for seq=43
        assertArrayEquals("frame-43".toByteArray(), receiver.decryptRtpPacket(p2))
    }

    @Test
    fun aadHeaderTamperAndSpoofedFutureSeqFailWithoutCorruptingReceiverState() {
        val (sender, receiver) = createPair()
        val legit1 = sender.encryptRtpPacket(makeRtpHeader(seq = 10), "idr-10".toByteArray())
        val legit2 = sender.encryptRtpPacket(makeRtpHeader(seq = 11), "delta-11".toByteArray())

        assertArrayEquals("idr-10".toByteArray(), receiver.decryptRtpPacket(legit1))

        // Flip 1 bit in RTP header (AAD) of legit2
        val headerTampered = legit2.copyOf()
        headerTampered[1] = (headerTampered[1].toInt() xor 0x80).toByte() // flip Marker bit
        try {
            receiver.decryptRtpPacket(headerTampered)
            fail("Expected AEADBadTagException on RTP header AAD tamper")
        } catch (_: AEADBadTagException) {
            // Expected
        }

        // Flip 1 bit in GCM tag of a spoofed far-future packet (seq = 10 + 500)
        val spoofedFarFuture = sender.encryptRtpPacket(makeRtpHeader(seq = 510), "spoof".toByteArray())
        spoofedFarFuture[spoofedFarFuture.lastIndex] =
            (spoofedFarFuture[spoofedFarFuture.lastIndex].toInt() xor 0x01).toByte()
        try {
            receiver.decryptRtpPacket(spoofedFarFuture)
            fail("Expected AEADBadTagException on tampered far-future packet")
        } catch (_: AEADBadTagException) {
            // Expected
        }

        // Crucial check: spoofed far-future seq must NOT have advanced replay window; legit2 (seq=11) MUST still decrypt
        assertArrayEquals("delta-11".toByteArray(), receiver.decryptRtpPacket(legit2))
    }

    @Test
    fun directionalKeysAndChannelDomainsAreCryptographicallyIsolated() {
        val hostSender = RtpAeadCipher.deriveDirectionalCipher(
            sessionSecret, sessionSalt, "RM-RTP-v1-HOST-TO-VIEWER", RtpAeadCipher.DOMAIN_RTP_VIDEO,
        )
        val wrongDirectionReceiver = RtpAeadCipher.deriveDirectionalCipher(
            sessionSecret, sessionSalt, "RM-RTP-v1-VIEWER-TO-HOST", RtpAeadCipher.DOMAIN_RTP_VIDEO,
        )
        val wrongDomainReceiver = RtpAeadCipher.deriveDirectionalCipher(
            sessionSecret, sessionSalt, "RM-RTP-v1-HOST-TO-VIEWER", RtpAeadCipher.DOMAIN_UDP_CONTROL,
        )

        val packet = hostSender.encryptRtpPacket(makeRtpHeader(seq = 7), "secret-video".toByteArray())

        try {
            wrongDirectionReceiver.decryptRtpPacket(packet)
            fail("Expected AEADBadTagException for mismatched direction key")
        } catch (_: AEADBadTagException) {
            // Expected
        }

        try {
            wrongDomainReceiver.decryptRtpPacket(packet)
            fail("Expected AEADBadTagException for mismatched channel domain")
        } catch (_: AEADBadTagException) {
            // Expected
        }
    }
}
