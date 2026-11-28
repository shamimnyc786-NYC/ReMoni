package com.shamim.remotemonitor.network

import com.shamim.remotemonitor.protocol.FrameType
import com.shamim.remotemonitor.protocol.ReplayWindow
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Authenticated encryption (AES-256-GCM) and HMAC-SHA256 payload signing built on top
 * of the pairing PIN + per-session handshake nonce.
 *
 * Wire format of [FrameType.SECURE_ENVELOPE] payload:
 * - `version: 1 byte` (`0x01`)
 * - `innerFrameType: 1 byte` (original [FrameType.code])
 * - `sequence: 8 bytes` (big-endian monotonic positive `Long`)
 * - `iv: 12 bytes` (unique per-frame random/sequence-mixed GCM IV)
 * - `ciphertextAndTag: remaining bytes` (AES-256-GCM ciphertext + 16-byte auth tag)
 *
 * AAD binds `[version, innerFrameType, sequence(8 bytes)]`, preventing downgrade,
 * cross-type spoofing, truncation, or replay attacks.
 */
object SessionCrypto {
    const val PROTOCOL_CAPABILITY_TOKEN: String = "SEC_V1"
    private const val ENVELOPE_VERSION: Byte = 1
    private const val GCM_IV_BYTES: Int = 12
    private const val GCM_TAG_BITS: Int = 128
    private const val HEADER_BYTES: Int = 1 + 1 + 8 + GCM_IV_BYTES // 22 bytes
    private const val PBKDF2_ITERATIONS: Int = 210_000
    private const val KEY_BITS: Int = 256

    private val secureRandom = SecureRandom()

    /**
     * Derives a 32-byte (256-bit) per-session master key from the shared pairing PIN
     * and the random per-connection auth handshake nonce using PBKDF2-HMAC-SHA256
     * (10,000 iterations) to resist offline PIN brute-force over the 6-digit PIN space.
     */
    fun deriveSessionKey(secret: String, nonce: String): ByteArray {
        val cleanSecret = AuthHandshake.normalizePin(secret)
        val cleanChars = cleanSecret.toCharArray()
        val salt = "ReMoni-SessionKey-v1|$nonce".toByteArray(Charsets.UTF_8)
        val spec = PBEKeySpec(cleanChars, salt, PBKDF2_ITERATIONS, KEY_BITS)
        return try {
            val skf = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            skf.generateSecret(spec).encoded
        } catch (_: Exception) {
            // Fallback multi-round HMAC-SHA256 stretching if PBKDF2 provider is unavailable
            val mac = Mac.getInstance("HmacSHA256")
            val secretBytes = cleanSecret.toByteArray(Charsets.UTF_8)
            try {
                mac.init(SecretKeySpec(secretBytes, "HmacSHA256"))
                var block = mac.doFinal(salt)
                val acc = block.copyOf()
                repeat(PBKDF2_ITERATIONS - 1) {
                    block = mac.doFinal(block)
                    for (b in acc.indices) {
                        acc[b] = (acc[b].toInt() xor block[b].toInt()).toByte()
                    }
                }
                acc
            } finally {
                secretBytes.fill(0)
            }
        } finally {
            spec.clearPassword()
            cleanChars.fill('\u0000')
        }
    }

    /**
     * Derives distinct directional AES-256-GCM keys (`hostToViewerKey` and `viewerToHostKey`)
     * via HKDF-Expand (HMAC-SHA256) over the stretched per-session master key, preventing
     * reflection attacks across the full-duplex TCP stream.
     */
    fun deriveDirectionalKeys(secret: String, nonce: String): DirectionalSessionKeys {
        val masterKey = deriveSessionKey(secret, nonce)
        return try {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(masterKey, "HmacSHA256"))
            val h2v = mac.doFinal("ReMoni-H2V-v1|$nonce\u0001".toByteArray(Charsets.UTF_8))
            mac.init(SecretKeySpec(masterKey, "HmacSHA256"))
            val v2h = mac.doFinal("ReMoni-V2H-v1|$nonce\u0001".toByteArray(Charsets.UTF_8))
            DirectionalSessionKeys(
                hostToViewerKey = h2v,
                viewerToHostKey = v2h,
            )
        } finally {
            masterKey.fill(0)
        }
    }

    /**
     * Computes a 32-byte HMAC-SHA256 signature over `seq || innerFrameType || payload`.
     */
    fun signPayload(sessionKey: ByteArray, seq: Long, innerFrameType: Byte, payload: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(sessionKey, "HmacSHA256"))
        val header = ByteBuffer.allocate(9).putLong(seq).put(innerFrameType).array()
        mac.update(header)
        return mac.doFinal(payload)
    }

    fun verifyPayloadSignature(
        sessionKey: ByteArray,
        seq: Long,
        innerFrameType: Byte,
        payload: ByteArray,
        signature: ByteArray,
    ): Boolean {
        if (signature.size != 32) return false
        val expected = signPayload(sessionKey, seq, innerFrameType, payload)
        return MessageDigest.isEqual(expected, signature)
    }

    fun sealEnvelope(
        sessionKey: ByteArray,
        seq: Long,
        innerFrameType: FrameType,
        innerPayload: ByteArray,
    ): ByteArray {
        require(sessionKey.size == 32) { "Expected 32-byte AES-256 session key" }
        require(seq > 0L) { "Sequence number must be strictly positive" }

        val iv = ByteArray(GCM_IV_BYTES)
        secureRandom.nextBytes(iv)
        // XOR low 4 bytes with sequence bits to further guarantee uniqueness.
        iv[8] = (iv[8].toInt() xor ((seq ushr 24) and 0xFFL).toInt()).toByte()
        iv[9] = (iv[9].toInt() xor ((seq ushr 16) and 0xFFL).toInt()).toByte()
        iv[10] = (iv[10].toInt() xor ((seq ushr 8) and 0xFFL).toInt()).toByte()
        iv[11] = (iv[11].toInt() xor (seq and 0xFFL).toInt()).toByte()

        val aad = buildAad(ENVELOPE_VERSION, innerFrameType.code, seq)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(sessionKey, "AES"),
            GCMParameterSpec(GCM_TAG_BITS, iv),
        )
        cipher.updateAAD(aad)
        val ciphertext = cipher.doFinal(innerPayload)

        val out = ByteBuffer.allocate(HEADER_BYTES + ciphertext.size)
        out.put(ENVELOPE_VERSION)
        out.put(innerFrameType.code)
        out.putLong(seq)
        out.put(iv)
        out.put(ciphertext)
        return out.array()
    }

    fun openEnvelope(
        sessionKey: ByteArray,
        envelopeBytes: ByteArray,
        replayWindow: ReplayWindow? = null,
    ): DecryptedEnvelope? {
        if (sessionKey.size != 32) return null
        if (envelopeBytes.size < HEADER_BYTES + 16) return null

        val buf = ByteBuffer.wrap(envelopeBytes)
        val version = buf.get()
        if (version != ENVELOPE_VERSION) return null
        val innerTypeCode = buf.get()
        val innerType = FrameType.fromCode(innerTypeCode) ?: return null
        val seq = buf.long
        if (seq <= 0L) return null
        val iv = ByteArray(GCM_IV_BYTES)
        buf.get(iv)
        val ciphertext = ByteArray(buf.remaining())
        buf.get(ciphertext)

        // Decrypt and authenticate BEFORE advancing replay window so forged packets cannot
        // poison the sliding replay window!
        val plaintext = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(sessionKey, "AES"),
                GCMParameterSpec(GCM_TAG_BITS, iv),
            )
            cipher.updateAAD(buildAad(version, innerTypeCode, seq))
            cipher.doFinal(ciphertext)
        } catch (_: Exception) {
            return null
        }

        if (replayWindow != null && !replayWindow.accept(seq)) {
            return null
        }
        return DecryptedEnvelope(
            sequence = seq,
            innerFrameType = innerType,
            payload = plaintext,
        )
    }

    private fun buildAad(version: Byte, innerTypeCode: Byte, seq: Long): ByteArray =
        ByteBuffer.allocate(10)
            .put(version)
            .put(innerTypeCode)
            .putLong(seq)
            .array()
}

class DirectionalSessionKeys(
    val hostToViewerKey: ByteArray,
    val viewerToHostKey: ByteArray,
) {
    fun zeroize() {
        hostToViewerKey.fill(0)
        viewerToHostKey.fill(0)
    }
}

data class DecryptedEnvelope(
    val sequence: Long,
    val innerFrameType: FrameType,
    val payload: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        return this === other || (other is DecryptedEnvelope) &&
                sequence == other.sequence &&
                innerFrameType == other.innerFrameType &&
                payload.contentEquals(other.payload)
    }

    override fun hashCode(): Int {
        var result = sequence.hashCode()
        result = 31 * result + innerFrameType.hashCode()
        result = 31 * result + payload.contentHashCode()
        return result
    }
}

/**
 * Per-connection stateful authenticated-encryption + replay-protection channel.
 *
 * Supports distinct directional (`txKey` / `rxKey`) keys so frames sent in one direction
 * cannot be reflected back to the sender, while preserving a single-key secondary constructor
 * for unit tests.
 */
class SessionSecurityChannel(
    txKey: ByteArray,
    rxKey: ByteArray,
    windowSize: Int = 64,
) {
    constructor(sessionKey: ByteArray, windowSize: Int = 64) : this(
        txKey = sessionKey,
        rxKey = sessionKey,
        windowSize = windowSize,
    )

    private val txKeyBytes: ByteArray = txKey.copyOf()
    private val rxKeyBytes: ByteArray = rxKey.copyOf()
    private val txSequence = AtomicLong(0L)
    private val rxReplayWindow = ReplayWindow(windowSize)

    @Volatile
    private var closed: Boolean = false

    val replayRejections: Long
        get() = rxReplayWindow.rejectedCount()

    val framesAccepted: Long
        get() = rxReplayWindow.acceptedCount()

    fun seal(innerFrameType: FrameType, innerPayload: ByteArray): ByteArray {
        check(!closed) { "SessionSecurityChannel is closed" }
        val seq = txSequence.incrementAndGet()
        return SessionCrypto.sealEnvelope(txKeyBytes, seq, innerFrameType, innerPayload)
    }

    fun open(envelopeBytes: ByteArray): DecryptedEnvelope? {
        if (closed) return null
        return SessionCrypto.openEnvelope(rxKeyBytes, envelopeBytes, rxReplayWindow)
    }

    fun close() {
        if (closed) return
        closed = true
        txKeyBytes.fill(0)
        rxKeyBytes.fill(0)
    }
}
