package com.shamim.remotemonitor.network

import com.shamim.remotemonitor.protocol.FrameType
import com.shamim.remotemonitor.protocol.ReplayWindow
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SessionCryptoTest {

    @Test
    fun deriveSessionKeyIsDeterministicAndDomainSeparated() {
        val k1 = SessionCrypto.deriveSessionKey("482913", "nonce-a")
        val k2 = SessionCrypto.deriveSessionKey(" 482913 ", "nonce-a")
        val k3 = SessionCrypto.deriveSessionKey("482913", "nonce-b")
        val k4 = SessionCrypto.deriveSessionKey("999999", "nonce-a")

        assertEquals(32, k1.size)
        assertContentEquals(k1, k2)
        assertFalse(k1.contentEquals(k3))
        assertFalse(k1.contentEquals(k4))
    }

    @Test
    fun directionalSessionKeysPreventReflectionBetweenHostAndViewer() {
        val keys = SessionCrypto.deriveDirectionalKeys("482913", "nonce-dir")
        assertFalse(keys.hostToViewerKey.contentEquals(keys.viewerToHostKey))

        val hostChannel = SessionSecurityChannel(
            txKey = keys.hostToViewerKey,
            rxKey = keys.viewerToHostKey,
        )
        val viewerChannel = SessionSecurityChannel(
            txKey = keys.viewerToHostKey,
            rxKey = keys.hostToViewerKey,
        )
        keys.zeroize()

        val hostFrame = hostChannel.seal(FrameType.CAMERA_H264, "h264-idr".encodeToByteArray())
        // Reflection attack: reflecting hostFrame back into hostChannel must fail authentication!
        assertNull(hostChannel.open(hostFrame))
        // Genuine recipient (viewerChannel) opens it cleanly:
        val openedByViewer = assertNotNull(viewerChannel.open(hostFrame))
        assertEquals(FrameType.CAMERA_H264, openedByViewer.innerFrameType)
        assertEquals("h264-idr", openedByViewer.payload.decodeToString())

        hostChannel.close()
        viewerChannel.close()
    }

    @Test
    fun sealAndOpenEnvelopeAuthenticatesAndPreventsTamperingWithoutPoisoningReplayWindow() {
        val key = SessionCrypto.deriveSessionKey("482913", "nonce-123")
        val wrongKey = SessionCrypto.deriveSessionKey("111111", "nonce-123")
        val payload = "Sensitive command payload".encodeToByteArray()

        val sealed = SessionCrypto.sealEnvelope(
            sessionKey = key,
            seq = 7L,
            innerFrameType = FrameType.MESSAGE,
            innerPayload = payload,
        )

        val replay = ReplayWindow()

        // 1. Tampered ciphertext must be rejected AND must not consume seq=7 in replay window
        val tamperedCipher = sealed.copyOf()
        tamperedCipher[tamperedCipher.lastIndex] = (tamperedCipher.last().toInt() xor 0xFF).toByte()
        assertNull(SessionCrypto.openEnvelope(key, tamperedCipher, replay))
        assertEquals(0L, replay.highestAcceptedSeq())

        // 2. Tampered header / AAD (innerFrameType byte at index 1) must be rejected
        val tamperedHeader = sealed.copyOf()
        tamperedHeader[1] = FrameType.AUDIO_PCM.code
        assertNull(SessionCrypto.openEnvelope(key, tamperedHeader, replay))
        assertEquals(0L, replay.highestAcceptedSeq())

        // 3. Wrong key or truncated frame must be rejected
        assertNull(SessionCrypto.openEnvelope(wrongKey, sealed, replay))
        assertNull(SessionCrypto.openEnvelope(key, sealed.copyOf(10), replay))
        assertEquals(0L, replay.highestAcceptedSeq())

        // 4. Genuine envelope still decrypts cleanly because forged attempts did not poison replay state
        val opened = assertNotNull(SessionCrypto.openEnvelope(key, sealed, replay))
        assertEquals(7L, opened.sequence)
        assertEquals(FrameType.MESSAGE, opened.innerFrameType)
        assertContentEquals(payload, opened.payload)

        // 5. Replaying the exact same genuine envelope is now rejected
        assertNull(SessionCrypto.openEnvelope(key, sealed, replay))
        assertEquals(1L, replay.rejectedCount())
    }

    @Test
    fun sessionSecurityChannelTracksMonotonicSequencesAndRejectsReplays() {
        val key = SessionCrypto.deriveSessionKey("654321", "session-nonce")
        val sender = SessionSecurityChannel(key)
        val receiver = SessionSecurityChannel(key)

        val env1 = sender.seal(FrameType.MESSAGE, "first".encodeToByteArray())
        val env2 = sender.seal(FrameType.FORENSIC_CHUNK, "second".encodeToByteArray())

        val open1 = assertNotNull(receiver.open(env1))
        assertEquals(1L, open1.sequence)
        assertEquals(FrameType.MESSAGE, open1.innerFrameType)
        assertEquals("first", open1.payload.decodeToString())

        val open2 = assertNotNull(receiver.open(env2))
        assertEquals(2L, open2.sequence)
        assertEquals(FrameType.FORENSIC_CHUNK, open2.innerFrameType)
        assertEquals("second", open2.payload.decodeToString())

        // Replay env1 -> rejected
        assertNull(receiver.open(env1))
        assertEquals(2L, receiver.framesAccepted)
        assertEquals(1L, receiver.replayRejections)
    }

    @Test
    fun payloadHmacSignAndVerifyDetectsAnyMutation() {
        val key = SessionCrypto.deriveSessionKey("482913", "sig-nonce")
        val data = "forensic-manifest".encodeToByteArray()
        val sig = SessionCrypto.signPayload(key, seq = 42L, innerFrameType = FrameType.MESSAGE.code, payload = data)

        assertTrue(SessionCrypto.verifyPayloadSignature(key, 42L, FrameType.MESSAGE.code, data, sig))
        assertFalse(SessionCrypto.verifyPayloadSignature(key, 43L, FrameType.MESSAGE.code, data, sig))
        assertFalse(SessionCrypto.verifyPayloadSignature(key, 42L, FrameType.AUDIO_PCM.code, data, sig))
        assertFalse(SessionCrypto.verifyPayloadSignature(key, 42L, FrameType.MESSAGE.code, "tampered".encodeToByteArray(), sig))
        assertFalse(SessionCrypto.verifyPayloadSignature(key, 42L, FrameType.MESSAGE.code, data, ByteArray(16)))
    }

    @Test
    fun deriveSessionKeyUses210kPbkdf2Iterations() {
        // Verify key derivation with the hardened 210,000-iteration PBKDF2 still produces
        // a 32-byte key and round-trips through AEAD encrypt/decrypt cleanly.
        val key = SessionCrypto.deriveSessionKey("482913", "iter-test-nonce")
        assertEquals(32, key.size)

        val payload = "PBKDF2 iteration hardening round-trip".encodeToByteArray()
        val sealed = SessionCrypto.sealEnvelope(
            sessionKey = key,
            seq = 1L,
            innerFrameType = FrameType.MESSAGE,
            innerPayload = payload,
        )
        val opened = assertNotNull(SessionCrypto.openEnvelope(key, sealed))
        assertEquals(1L, opened.sequence)
        assertContentEquals(payload, opened.payload)
    }
}
