package com.shamim.remotemonitor.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class WireCodecFaceTest {

    @Test
    fun faceReport_roundTrips() {
        val original = WireMessage.FaceObservationReport(
            trackId = 7,
            memberId = "member-1",
            displayName = "আম্মু",
            similarity = 0.91f,
            qualityScore = 0.77f,
            boxLeft = 0.1f,
            boxTop = 0.2f,
            boxRight = 0.5f,
            boxBottom = 0.8f,
            timestampMs = 123_456_789L,
        )
        assertEquals(original, WireCodec.decodeMessage(WireCodec.encodeMessage(original)))
    }

    @Test
    fun decodeUnknownAndTruncated_returnsNull() {
        assertNull(WireCodec.decodeMessage(byteArrayOf(99)))
        assertNull(WireCodec.decodeMessage(byteArrayOf(11)))
        val full = WireCodec.encodeMessage(
            WireMessage.FaceObservationReport(1, "", "", 0f, 0f, 0f, 0f, 0f, 0f, 0L),
        )
        assertNull(WireCodec.decodeMessage(full.dropLast(5).toByteArray()))
    }
}
