package com.shamim.remotemonitor.network

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Challenge-response HMAC-SHA256 authentication helper for HostServer <-> ViewerClient pairing.
 */
object AuthHandshake {
    private val secureRandom = SecureRandom()
    private val hexChars = "0123456789abcdef".toCharArray()

    fun generateNonceHex(numBytes: Int = 16): String {
        val bytes = ByteArray(numBytes.coerceAtLeast(8))
        secureRandom.nextBytes(bytes)
        return bytesToHex(bytes)
    }

    fun generatePairingPin(digits: Int = 6): String {
        val len = digits.coerceIn(4, 12)
        val sb = StringBuilder(len)
        repeat(len) {
            sb.append(secureRandom.nextInt(10))
        }
        return sb.toString()
    }

    fun normalizePin(pin: String): String =
        pin.replace("-", "").replace(" ", "").trim()

    fun computeHmacHex(secret: String, nonce: String): String {
        val cleanSecret = normalizePin(secret)
        val mac = Mac.getInstance("HmacSHA256")
        val keySpec = SecretKeySpec(cleanSecret.toByteArray(Charsets.UTF_8), "HmacSHA256")
        mac.init(keySpec)
        val digest = mac.doFinal("RemoteMonitorAuth:$nonce".toByteArray(Charsets.UTF_8))
        return bytesToHex(digest)
    }

    fun verifyHmacHex(secret: String, nonce: String, candidateHex: String): Boolean {
        val cleanSecret = normalizePin(secret)
        if (cleanSecret.isBlank() || nonce.isBlank() || candidateHex.isBlank()) return false
        val expected = computeHmacHex(cleanSecret, nonce).toByteArray(Charsets.US_ASCII)
        val actual = candidateHex.trim().lowercase().toByteArray(Charsets.US_ASCII)
        return MessageDigest.isEqual(expected, actual)
    }

    private fun bytesToHex(bytes: ByteArray): String {
        val out = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            out[i * 2] = hexChars[v ushr 4]
            out[(i * 2) + 1] = hexChars[v and 0x0F]
        }
        return String(out)
    }
}
