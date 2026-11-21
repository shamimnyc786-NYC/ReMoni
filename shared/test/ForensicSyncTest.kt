package com.example.remotemonitor.protocol

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ForensicSyncTest {

    @Test
    fun forensicSegmentListSnapshotRoundTrips() {
        val sha1 = "a".repeat(64)
        val sha2 = "0123456789abcdef".repeat(4)
        val snapshot = WireMessage.ForensicSegmentListSnapshot(
            segments = listOf(
                ForensicSegmentInfo(
                    segmentId = "seg_20261120_190000_000",
                    startUtcMs = 1_795_200_000_000L,
                    endUtcMs = 1_795_200_060_000L,
                    sha256 = sha1,
                    sizeBytes = 1_920_044L,
                    audioSampleRate = MonitorProtocol.AUDIO_SAMPLE_RATE,
                    cameraId = "camera:0",
                    fps = 8.0f,
                ),
                ForensicSegmentInfo(
                    segmentId = "seg_20261120_185900_000",
                    startUtcMs = 1_795_199_940_000L,
                    endUtcMs = 1_795_200_000_000L,
                    sha256 = sha2,
                    sizeBytes = 1_920_044L,
                    audioSampleRate = 16_000,
                    cameraId = "BACK",
                    fps = 11.8f,
                ),
            ),
        )

        val encoded = WireCodec.encodeMessage(snapshot)
        val decoded = WireCodec.decodeMessage(encoded)
        assertEquals(snapshot, decoded)

        val empty = WireMessage.ForensicSegmentListSnapshot(emptyList())
        assertEquals(empty, WireCodec.decodeMessage(WireCodec.encodeMessage(empty)))
    }

    @Test
    fun forensicChunkBinaryFramingRoundTripsAndRejectsInvalidFrames() {
        assertEquals(FrameType.FORENSIC_CHUNK, FrameType.fromCode(6))
        val chunkBytes = MonitorProtocol.FORENSIC_CHUNK_BYTES
        assertEquals(36 * 1024, chunkBytes)

        val payload = ByteArray(chunkBytes) { i -> ((i * 31) and 0xFF).toByte() }
        val chunk = ForensicChunkFrame(
            segmentId = "seg_20261120_191500_123",
            offsetBytes = 73_728L,
            totalBytes = 1_920_044L,
            data = payload,
        )

        val encoded = WireCodec.encodeForensicChunk(chunk)
        assertTrue(encoded.size < MonitorProtocol.MAX_FRAME_BYTES)
        val decoded = WireCodec.decodeForensicChunk(encoded)
        assertNotNull(decoded)
        assertEquals(chunk, decoded)

        // Reject path traversal in segmentId
        val traversalChunk = chunk.copy(segmentId = "../evil")
        assertNull(WireCodec.decodeForensicChunk(WireCodec.encodeForensicChunk(traversalChunk)))

        // Reject out-of-bounds offset + data.size > totalBytes
        val outOfBounds = ForensicChunkFrame(
            segmentId = "seg_20261120_191500_123",
            offsetBytes = 100L,
            totalBytes = 110L,
            data = ByteArray(20),
        )
        assertNull(WireCodec.decodeForensicChunk(WireCodec.encodeForensicChunk(outOfBounds)))
    }

    @Test
    fun commandPayloadsAndSegmentIdValidationRejectTraversal() {
        val validSha = "0123456789abcdef".repeat(4)

        // Segment ID validation
        assertTrue(ForensicSyncProtocol.isValidSegmentId("seg_20261120_191500_123"))
        assertFalse(ForensicSyncProtocol.isValidSegmentId(""))
        assertFalse(ForensicSyncProtocol.isValidSegmentId("../etc/passwd"))
        assertFalse(ForensicSyncProtocol.isValidSegmentId("seg..evil"))
        assertFalse(ForensicSyncProtocol.isValidSegmentId("dir/seg_1"))
        assertFalse(ForensicSyncProtocol.isValidSegmentId("dir\\seg_1"))
        assertFalse(ForensicSyncProtocol.isValidSegmentId(".hidden"))

        // FETCH command payload round-trip
        val fetchEncoded = ForensicSyncProtocol.encodeFetchPayload("seg_20261120_191500_123", 73_728L)
        val parsedFetch = ForensicSyncProtocol.decodeFetchPayload(fetchEncoded)
        assertNotNull(parsedFetch)
        assertEquals("seg_20261120_191500_123", parsedFetch.first)
        assertEquals(73_728L, parsedFetch.second)
        assertNull(ForensicSyncProtocol.decodeFetchPayload("../escape|0"))
        assertNull(ForensicSyncProtocol.decodeFetchPayload("seg_valid|-10"))

        // ACK command payload round-trip
        val ackEncoded = ForensicSyncProtocol.encodeAckPayload(
            segmentId = "seg_20261120_191500_123",
            sha256 = validSha,
            deleteAfterVerify = true,
        )
        assertEquals(
            Triple("seg_20261120_191500_123", validSha, true),
            ForensicSyncProtocol.decodeAckPayload(ackEncoded),
        )
        assertNull(ForensicSyncProtocol.decodeAckPayload("seg_valid|not_a_sha|true"))

        // RemoteCommand WireCodec round-trip for all 3 new CommandActions
        val commands = listOf(
            WireMessage.RemoteCommand("c1", CommandAction.LIST_FORENSIC_SEGMENTS, ""),
            WireMessage.RemoteCommand("c2", CommandAction.FETCH_FORENSIC_SEGMENT, fetchEncoded),
            WireMessage.RemoteCommand("c3", CommandAction.ACK_FORENSIC_SEGMENT, ackEncoded),
        )
        commands.forEach { cmd ->
            assertEquals(cmd, WireCodec.decodeMessage(WireCodec.encodeMessage(cmd)))
        }
    }

    @Test
    fun resumableChunkReassemblyAndSha256VerificationAndMismatchRejection() {
        // Sanity check pure-Kotlin SHA-256 against NIST test vector ("abc")
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            sha256Hex("abc".encodeToByteArray()),
        )

        // Build a synthetic ~150 KB WAV payload spanning multiple 36 KB chunks
        val totalSize = MonitorProtocol.FORENSIC_CHUNK_BYTES * 4 + 5_123
        val sourceWav = ByteArray(totalSize) { i -> ((i * 73 + (i ushr 7)) and 0xFF).toByte() }
        val expectedSha = sha256Hex(sourceWav)
        val segmentId = "seg_20261120_193000_555"

        // Phase A: Transfer first 2 chunks, then simulate disconnect
        val partBuffer = ByteArray(totalSize)
        var receivedBytes = 0L
        var offset = 0
        repeat(2) {
            val end = minOf(offset + MonitorProtocol.FORENSIC_CHUNK_BYTES, totalSize)
            val wireBytes = WireCodec.encodeForensicChunk(
                ForensicChunkFrame(
                    segmentId = segmentId,
                    offsetBytes = offset.toLong(),
                    totalBytes = totalSize.toLong(),
                    data = sourceWav.copyOfRange(offset, end),
                ),
            )
            val rx = WireCodec.decodeForensicChunk(wireBytes)
            assertNotNull(rx)
            rx.data.copyInto(partBuffer, destinationOffset = rx.offsetBytes.toInt())
            receivedBytes = rx.offsetBytes + rx.data.size
            offset = end
        }
        assertEquals((MonitorProtocol.FORENSIC_CHUNK_BYTES * 2).toLong(), receivedBytes)

        // Phase B: Reconnect and resume from non-zero offsetBytes == receivedBytes
        val resumePayload = ForensicSyncProtocol.encodeFetchPayload(segmentId, receivedBytes)
        val parsedResume = ForensicSyncProtocol.decodeFetchPayload(resumePayload)
        assertEquals(segmentId to receivedBytes, parsedResume)

        var resumeOffset = parsedResume!!.second.toInt()
        while (resumeOffset < totalSize) {
            val end = minOf(resumeOffset + MonitorProtocol.FORENSIC_CHUNK_BYTES, totalSize)
            val wireBytes = WireCodec.encodeForensicChunk(
                ForensicChunkFrame(
                    segmentId = segmentId,
                    offsetBytes = resumeOffset.toLong(),
                    totalBytes = totalSize.toLong(),
                    data = sourceWav.copyOfRange(resumeOffset, end),
                ),
            )
            val rx = WireCodec.decodeForensicChunk(wireBytes)
            assertNotNull(rx)
            rx.data.copyInto(partBuffer, destinationOffset = rx.offsetBytes.toInt())
            receivedBytes = rx.offsetBytes + rx.data.size
            resumeOffset = end
        }

        // Verify full reassembly and matching SHA-256
        assertEquals(totalSize.toLong(), receivedBytes)
        assertContentEquals(sourceWav, partBuffer)
        assertEquals(expectedSha, sha256Hex(partBuffer))

        // Verify 1-bit corruption causes SHA-256 mismatch rejection
        val corrupted = partBuffer.copyOf()
        corrupted[corrupted.size / 2] = (corrupted[corrupted.size / 2].toInt() xor 0x01).toByte()
        assertNotEquals(expectedSha, sha256Hex(corrupted))
    }

    /**
     * Pure-Kotlin FIPS 180-4 SHA-256 for multiplatform `:shared/test` verification.
     */
    private fun sha256Hex(input: ByteArray): String {
        val k = intArrayOf(
            0x428a2f98, 0x71374491, 0xb5c0fbcf.toInt(), 0xe9b5dba5.toInt(),
            0x3956c25b, 0x59f111f1, 0x923f82a4.toInt(), 0xab1c5ed5.toInt(),
            0xd807aa98.toInt(), 0x12835b01, 0x243185be, 0x550c7dc3,
            0x72be5d74, 0x80deb1fe.toInt(), 0x9bdc06a7.toInt(), 0xc19bf174.toInt(),
            0xe49b69c1.toInt(), 0xefbe4786.toInt(), 0x0fc19dc6, 0x240ca1cc,
            0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
            0x983e5152.toInt(), 0xa831c66d.toInt(), 0xb00327c8.toInt(), 0xbf597fc7.toInt(),
            0xc6e00bf3.toInt(), 0xd5a79147.toInt(), 0x06ca6351, 0x14292967,
            0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13,
            0x650a7354, 0x766a0abb, 0x81c2c92e.toInt(), 0x92722c85.toInt(),
            0xa2bfe8a1.toInt(), 0xa81a664b.toInt(), 0xc24b8b70.toInt(), 0xc76c51a3.toInt(),
            0xd192e819.toInt(), 0xd6990624.toInt(), 0xf40e3585.toInt(), 0x106aa070,
            0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5,
            0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
            0x748f82ee, 0x78a5636f, 0x84c87814.toInt(), 0x8cc70208.toInt(),
            0x90befffa.toInt(), 0xa4506ceb.toInt(), 0xbef9a3f7.toInt(), 0xc67178f2.toInt(),
        )
        var h0 = 0x6a09e667
        var h1 = 0xbb67ae85.toInt()
        var h2 = 0x3c6ef372
        var h3 = 0xa54ff53a.toInt()
        var h4 = 0x510e527f
        var h5 = 0x9b05688c.toInt()
        var h6 = 0x1f83d9ab
        var h7 = 0x5be0cd19

        val bitLen = input.size.toLong() * 8L
        val paddedLen = ((input.size + 9 + 63) / 64) * 64
        val padded = ByteArray(paddedLen)
        input.copyInto(padded)
        padded[input.size] = 0x80.toByte()
        for (i in 0 until 8) {
            padded[paddedLen - 8 + i] = ((bitLen ushr (56 - i * 8)) and 0xFFL).toByte()
        }

        val w = IntArray(64)
        var chunkStart = 0
        while (chunkStart < paddedLen) {
            for (i in 0 until 16) {
                val idx = chunkStart + i * 4
                w[i] = ((padded[idx].toInt() and 0xFF) shl 24) or
                    ((padded[idx + 1].toInt() and 0xFF) shl 16) or
                    ((padded[idx + 2].toInt() and 0xFF) shl 8) or
                    (padded[idx + 3].toInt() and 0xFF)
            }
            for (i in 16 until 64) {
                val s0 = w[i - 15].rotateRight(7) xor w[i - 15].rotateRight(18) xor (w[i - 15] ushr 3)
                val s1 = w[i - 2].rotateRight(17) xor w[i - 2].rotateRight(19) xor (w[i - 2] ushr 10)
                w[i] = w[i - 16] + s0 + w[i - 7] + s1
            }
            var a = h0
            var b = h1
            var c = h2
            var d = h3
            var e = h4
            var f = h5
            var g = h6
            var h = h7
            for (i in 0 until 64) {
                val s1 = e.rotateRight(6) xor e.rotateRight(11) xor e.rotateRight(25)
                val ch = (e and f) xor (e.inv() and g)
                val temp1 = h + s1 + ch + k[i] + w[i]
                val s0 = a.rotateRight(2) xor a.rotateRight(13) xor a.rotateRight(22)
                val maj = (a and b) xor (a and c) xor (b and c)
                val temp2 = s0 + maj
                h = g
                g = f
                f = e
                e = d + temp1
                d = c
                c = b
                b = a
                a = temp1 + temp2
            }
            h0 += a
            h1 += b
            h2 += c
            h3 += d
            h4 += e
            h5 += f
            h6 += g
            h7 += h
            chunkStart += 64
        }

        val words = intArrayOf(h0, h1, h2, h3, h4, h5, h6, h7)
        val hexChars = "0123456789abcdef"
        return buildString(64) {
            for (word in words) {
                for (shift in 28 downTo 0 step 4) {
                    append(hexChars[(word ushr shift) and 0xF])
                }
            }
        }
    }
}
