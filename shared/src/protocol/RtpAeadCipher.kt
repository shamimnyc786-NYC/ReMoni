package com.shamim.remotemonitor.protocol

import java.nio.ByteBuffer
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * AES-256-GCM AEAD cipher for RemoteMonitor Phase 2 RTP/UDP packets.
 *
 * Wire layout (<= 1150 bytes total for Tailscale 1280-byte WireGuard MTU):
 *   [ 12B RTP Header (AAD, plaintext) ] [ <= 1122B Encrypted Payload ] [ 16B GCM Tag ]
 *
 * Nonce (12 bytes) = baseSalt XOR [ SSRC(4) | ROC(4) | Seq(2) | Domain(2) ]
 */
class RtpAeadCipher(
    private val key: SecretKeySpec,
    private val baseSalt: ByteArray,
    private val domain: Short = DOMAIN_RTP_VIDEO,
) {
    init {
        require(key.encoded.size == 32) { "AES-256 key must be 32 bytes" }
        require(baseSalt.size == NONCE_BYTES) { "GCM baseSalt must be 12 bytes" }
    }

    // Sender monotonic state
    private var sendLastSeq: Int = -1
    private var sendRoc: Long = 0L

    // Receiver RFC 3711 state + 256-packet sliding replay window
    private var recvInitialized: Boolean = false
    private var recvHighestSeq: Int = 0
    private var recvRoc: Long = 0L
    private val replayBitmap = LongArray(4) // 4 * 64 = 256 packets (~2s at 120 pkt/s)

    private val encryptCipher: Cipher = Cipher.getInstance(TRANSFORMATION)
    private val decryptCipher: Cipher = Cipher.getInstance(TRANSFORMATION)

    @Volatile
    var bypassAead: Boolean = false

    /**
     * Encrypts a single RTP packet in one call.
     * Caller MUST store the returned ByteArray verbatim in the NACK ring buffer.
     */
    @Synchronized
    fun encryptRtpPacket(rtpHeader12: ByteArray, plaintextPayload: ByteArray): ByteArray {
        require(rtpHeader12.size == RTP_HEADER_BYTES) { "RTP header must be 12 bytes" }
        require(plaintextPayload.size <= MAX_PLAINTEXT_PAYLOAD_BYTES) {
            "Payload ${plaintextPayload.size}B exceeds Tailscale-safe limit ($MAX_PLAINTEXT_PAYLOAD_BYTES B)"
        }

        if (bypassAead) {
            val out = ByteArray(RTP_HEADER_BYTES + plaintextPayload.size)
            System.arraycopy(rtpHeader12, 0, out, 0, RTP_HEADER_BYTES)
            System.arraycopy(plaintextPayload, 0, out, RTP_HEADER_BYTES, plaintextPayload.size)
            return out
        }

        val seq = readUInt16(rtpHeader12, 2)
        val ssrc = readInt32(rtpHeader12, 8)

        if (sendLastSeq != -1 && seq < sendLastSeq && (sendLastSeq - seq) > 32_768) {
            sendRoc = (sendRoc + 1L) and 0xFFFF_FFFFL
        }
        sendLastSeq = seq

        val nonce = buildNonce(ssrc, sendRoc, seq, domain)
        encryptCipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, nonce))
        encryptCipher.updateAAD(rtpHeader12)

        val out = ByteArray(RTP_HEADER_BYTES + plaintextPayload.size + GCM_TAG_BYTES)
        System.arraycopy(rtpHeader12, 0, out, 0, RTP_HEADER_BYTES)
        encryptCipher.doFinal(plaintextPayload, 0, plaintextPayload.size, out, RTP_HEADER_BYTES)
        return out
    }

    /**
     * Authenticates and decrypts an incoming UDP RTP datagram.
     * Throws AEADBadTagException on tamper/key mismatch or ReplayRejectedException on duplicate/stale packet.
     */
    @Synchronized
    fun decryptRtpPacket(datagram: ByteArray, length: Int = datagram.size): ByteArray {
        if (bypassAead) {
            if (length < RTP_HEADER_BYTES) {
                throw IllegalArgumentException("Datagram too short for bypass: $length bytes")
            }
            val payloadLen = length - RTP_HEADER_BYTES
            val plaintext = ByteArray(payloadLen)
            System.arraycopy(datagram, RTP_HEADER_BYTES, plaintext, 0, payloadLen)
            return plaintext
        }

        if (length < RTP_HEADER_BYTES + GCM_TAG_BYTES) {
            throw IllegalArgumentException("Datagram too short: $length bytes")
        }

        val seq = readUInt16(datagram, 2)
        val ssrc = readInt32(datagram, 8)

        val estimatedRoc = if (!recvInitialized) {
            0L
        } else {
            estimateRoc(recvHighestSeq, recvRoc, seq)
        }

        val packetIndex = (estimatedRoc shl 16) or (seq.toLong() and 0xFFFFL)
        if (recvInitialized && isReplayOrTooOld(packetIndex)) {
            throw ReplayRejectedException("ReplayRejected seq=$seq roc=$estimatedRoc")
        }

        val nonce = buildNonce(ssrc, estimatedRoc, seq, domain)
        decryptCipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, nonce))
        decryptCipher.updateAAD(datagram, 0, RTP_HEADER_BYTES)

        val ciphertextLen = length - RTP_HEADER_BYTES
        val plaintext = try {
            decryptCipher.doFinal(datagram, RTP_HEADER_BYTES, ciphertextLen)
        } catch (e: AEADBadTagException) {
            throw e
        }

        // Commit ROC & replay bitmap ONLY after GCM authentication passes
        acceptPacketIndex(packetIndex, estimatedRoc, seq)
        return plaintext
    }

    private fun buildNonce(ssrc: Int, roc: Long, seq: Int, channelDomain: Short): ByteArray {
        val block = ByteBuffer.allocate(NONCE_BYTES)
            .putInt(ssrc)
            .putInt(roc.toInt())
            .putShort(seq.toShort())
            .putShort(channelDomain)
            .array()
        for (i in 0 until NONCE_BYTES) {
            block[i] = (block[i].toInt() xor baseSalt[i].toInt()).toByte()
        }
        return block
    }

    private fun isReplayOrTooOld(packetIndex: Long): Boolean {
        val highestIndex = (recvRoc shl 16) or (recvHighestSeq.toLong() and 0xFFFFL)
        if (packetIndex > highestIndex) return false
        val diff = (highestIndex - packetIndex).toInt()
        if (diff >= REPLAY_WINDOW_SIZE) return true
        val word = diff ushr 6
        val bit = diff and 63
        return ((replayBitmap[word] ushr bit) and 1L) != 0L
    }

    private fun acceptPacketIndex(packetIndex: Long, estimatedRoc: Long, seq: Int) {
        if (!recvInitialized) {
            recvInitialized = true
            recvRoc = estimatedRoc
            recvHighestSeq = seq and 0xFFFF
            replayBitmap[0] = 1L
            return
        }
        val highestIndex = (recvRoc shl 16) or (recvHighestSeq.toLong() and 0xFFFFL)
        if (packetIndex > highestIndex) {
            val shift = (packetIndex - highestIndex).toInt()
            shiftReplayWindow(shift)
            replayBitmap[0] = replayBitmap[0] or 1L
            recvRoc = estimatedRoc
            recvHighestSeq = seq and 0xFFFF
        } else {
            val diff = (highestIndex - packetIndex).toInt()
            val word = diff ushr 6
            val bit = diff and 63
            replayBitmap[word] = replayBitmap[word] or (1L shl bit)
        }
    }

    private fun shiftReplayWindow(shift: Int) {
        if (shift >= REPLAY_WINDOW_SIZE) {
            replayBitmap.fill(0L)
            return
        }
        val wordShift = shift ushr 6
        val bitShift = shift and 63
        for (i in replayBitmap.lastIndex downTo 0) {
            val srcIdx = i - wordShift
            var v = if (srcIdx >= 0) replayBitmap[srcIdx] shl bitShift else 0L
            if (bitShift != 0 && srcIdx - 1 >= 0) {
                v = v or (replayBitmap[srcIdx - 1] ushr (64 - bitShift))
            }
            replayBitmap[i] = v
        }
    }

    class ReplayRejectedException(message: String) : SecurityException(message)

    companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val RTP_HEADER_BYTES = 12
        const val NONCE_BYTES = 12
        const val GCM_TAG_BYTES = 16
        const val GCM_TAG_BITS = 128
        const val MAX_TAILSCALE_UDP_DATAGRAM_BYTES = 1180
        const val MAX_PLAINTEXT_PAYLOAD_BYTES =
            MAX_TAILSCALE_UDP_DATAGRAM_BYTES - RTP_HEADER_BYTES - GCM_TAG_BYTES // 1152 bytes

        const val DOMAIN_RTP_VIDEO: Short = 0x0000
        const val DOMAIN_UDP_CONTROL: Short = 0x0001
        private const val REPLAY_WINDOW_SIZE = 256

        /** RFC 3711 Section 3.3.1 wrap-safe ROC estimation */
        fun estimateRoc(highestSeq: Int, currentRoc: Long, seq: Int): Long {
            return if (highestSeq < 32_768) {
                if (seq - highestSeq > 32_768) (currentRoc - 1L).coerceAtLeast(0L) else currentRoc
            } else {
                if (highestSeq - seq > 32_768) currentRoc + 1L else currentRoc
            }
        }

        /**
         * Derives independent directional (AES-256 key, 12B salt) from the existing
         * session secret using HKDF-SHA256. Use distinct direction labels for Host vs Viewer.
         */
        fun deriveDirectionalCipher(
            sessionSecret: ByteArray,
            sessionNonceSalt: ByteArray,
            directionLabel: String, // e.g. "RM-RTP-v1-HOST-TO-VIEWER"
            domain: Short = DOMAIN_RTP_VIDEO,
        ): RtpAeadCipher {
            val prk = hmacSha256(sessionNonceSalt, sessionSecret)
            val info = directionLabel.toByteArray(Charsets.UTF_8)
            val okm = hkdfExpand(prk, info, 44) // 32B key + 12B salt
            val aesKey = SecretKeySpec(okm.copyOfRange(0, 32), "AES")
            val salt = okm.copyOfRange(32, 44)
            return RtpAeadCipher(aesKey, salt, domain)
        }

        private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(if (key.isEmpty()) ByteArray(32) else key, "HmacSHA256"))
            return mac.doFinal(data)
        }

        private fun hkdfExpand(prk: ByteArray, info: ByteArray, length: Int): ByteArray {
            val out = ByteArray(length)
            var t = ByteArray(0)
            var offset = 0
            var counter = 1
            while (offset < length) {
                val input = ByteArray(t.size + info.size + 1)
                System.arraycopy(t, 0, input, 0, t.size)
                System.arraycopy(info, 0, input, t.size, info.size)
                input[input.lastIndex] = counter.toByte()
                t = hmacSha256(prk, input)
                val take = minOf(t.size, length - offset)
                System.arraycopy(t, 0, out, offset, take)
                offset += take
                counter++
            }
            return out
        }

        private fun readUInt16(buf: ByteArray, off: Int): Int =
            ((buf[off].toInt() and 0xFF) shl 8) or (buf[off + 1].toInt() and 0xFF)

        private fun readInt32(buf: ByteArray, off: Int): Int =
            ((buf[off].toInt() and 0xFF) shl 24) or
                ((buf[off + 1].toInt() and 0xFF) shl 16) or
                ((buf[off + 2].toInt() and 0xFF) shl 8) or
                (buf[off + 3].toInt() and 0xFF)
    }
}
