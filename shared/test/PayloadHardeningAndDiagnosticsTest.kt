package com.shamim.remotemonitor.protocol

import com.shamim.remotemonitor.diagnostics.DiagLevel
import com.shamim.remotemonitor.diagnostics.DiagnosticRingBuffer
import com.shamim.remotemonitor.diagnostics.DiagnosticSnapshot
import com.shamim.remotemonitor.diagnostics.HeartbeatLeaseTracker
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PayloadHardeningAndDiagnosticsTest {

    private val validSha = "a".repeat(64)
    private val otherSha = "b".repeat(64)

    @Test
    fun replayWindowAcceptsMonotonicAndOutOfOrderRejectsDuplicatesAndStale() {
        val window = ReplayWindow(windowSize = 64)

        assertFalse(window.accept(0L))
        assertFalse(window.accept(-5L))
        assertTrue(window.accept(1L))
        assertFalse(window.accept(1L)) // duplicate
        assertTrue(window.accept(5L))
        assertTrue(window.accept(3L)) // out-of-order within window
        assertFalse(window.accept(3L)) // duplicate out-of-order
        assertEquals(5L, window.highestAcceptedSeq())

        // Jump ahead by 70 -> seq 1..6 fall outside 64-slot window
        assertTrue(window.accept(75L))
        assertFalse(window.accept(11L)) // delta = 64 >= 64 -> stale
        assertTrue(window.accept(12L)) // delta = 63 < 64 -> still valid
        assertFalse(window.accept(12L))

        assertEquals(5L, window.acceptedCount())
        assertEquals(6L, window.rejectedCount())

        window.reset()
        assertEquals(0L, window.highestAcceptedSeq())
        assertTrue(window.accept(1L))
    }

    @Test
    fun plainNonHeartbeatFramesAreRejectedAfterSecurePeerNegotiation() {
        listOf(
            FrameType.MESSAGE,
            FrameType.FORENSIC_CHUNK,
            FrameType.AUDIO_PCM,
            FrameType.CAMERA_JPEG,
            FrameType.CAMERA_H264,
            FrameType.SCREEN_JPEG,
        ).forEach { type ->
            assertTrue(PayloadSecurityPolicy.allowsPlainFrame(type, securePeerEstablished = false))
            assertFalse(PayloadSecurityPolicy.allowsPlainFrame(type, securePeerEstablished = true))
        }

        assertTrue(PayloadSecurityPolicy.allowsPlainFrame(FrameType.HEARTBEAT, securePeerEstablished = false))
        assertTrue(PayloadSecurityPolicy.allowsPlainFrame(FrameType.HEARTBEAT, securePeerEstablished = true))
    }

    @Test
    fun onlyHandshakeMessagesAreAcceptedBeforeSecureChannel() {
        assertTrue(PayloadSecurityPolicy.isHandshakeMessage(WireMessage.AuthChallenge("nonce")))
        assertTrue(PayloadSecurityPolicy.isHandshakeMessage(WireMessage.AuthResult(authenticated = true, detail = "")))
        assertFalse(PayloadSecurityPolicy.isHandshakeMessage(WireMessage.RemoteCommand("1", CommandAction.PING, "")))
        assertFalse(PayloadSecurityPolicy.isHandshakeMessage(null))
    }

    @Test
    fun forensicPartMetadataAndResumeValidatorHandleResumeOverlapDuplicateAndGap() {
        val meta = ForensicPartMetadata("seg_20261121_120000", validSha.uppercase(), 100_000L)
        val decoded = assertNotNull(ForensicPartMetadata.decode(meta.encode()))
        assertEquals("seg_20261121_120000", decoded.segmentId)
        assertEquals(validSha, decoded.expectedSha256)
        assertEquals(100_000L, decoded.expectedTotalBytes)
        assertNull(ForensicPartMetadata.decode("bad|meta"))

        val seg = ForensicSegmentInfo(
            segmentId = "seg_20261121_120000",
            startUtcMs = 1_000L,
            endUtcMs = 61_000L,
            sha256 = validSha,
            sizeBytes = 100_000L,
            audioSampleRate = MonitorProtocol.AUDIO_SAMPLE_RATE,
            cameraId = "camera:0",
            fps = 10f,
        )

        // Matching metadata resumes cleanly from existing byte offset
        assertEquals(40_960L, ForensicResumeValidator.computeSafeResumeOffset(40_960L, decoded, seg))
        // Missing metadata or mismatched SHA/size restarts from 0
        assertEquals(0L, ForensicResumeValidator.computeSafeResumeOffset(40_960L, null, seg))
        assertEquals(
            0L,
            ForensicResumeValidator.computeSafeResumeOffset(
                40_960L,
                decoded.copy(expectedSha256 = otherSha),
                seg,
            ),
        )
        assertEquals(0L, ForensicResumeValidator.computeSafeResumeOffset(120_000L, decoded, seg))

        // 1. Contiguous append
        val contiguous = ForensicChunkFrame("seg_20261121_120000", 1_000L, 10_000L, ByteArray(500))
        assertEquals(
            ForensicChunkDecision.ACCEPT_APPEND to 0,
            ForensicResumeValidator.validateChunk(contiguous, currentPartBytes = 1_000L, expectedTotalBytes = 10_000L),
        )

        // 2. Overlapping chunk trims overlap cleanly
        val overlapping = ForensicChunkFrame("seg_20261121_120000", 800L, 10_000L, ByteArray(500))
        assertEquals(
            ForensicChunkDecision.ACCEPT_APPEND to 200,
            ForensicResumeValidator.validateChunk(overlapping, currentPartBytes = 1_000L, expectedTotalBytes = 10_000L),
        )

        // 3. Fully duplicate chunk is ignored
        val duplicate = ForensicChunkFrame("seg_20261121_120000", 500L, 10_000L, ByteArray(500))
        assertEquals(
            ForensicChunkDecision.IGNORE_DUPLICATE to 0,
            ForensicResumeValidator.validateChunk(duplicate, currentPartBytes = 1_000L, expectedTotalBytes = 10_000L),
        )

        // 4. Sparse gap ahead of currentPartBytes is rejected
        val gapped = ForensicChunkFrame("seg_20261121_120000", 1_500L, 10_000L, ByteArray(500))
        assertEquals(
            ForensicChunkDecision.REJECT_GAP_OR_CORRUPT to 0,
            ForensicResumeValidator.validateChunk(gapped, currentPartBytes = 1_000L, expectedTotalBytes = 10_000L),
        )

        // 5. Oversize chunk exceeding totalBytes is rejected
        val oversize = ForensicChunkFrame("seg_20261121_120000", 9_800L, 10_000L, ByteArray(500))
        assertEquals(
            ForensicChunkDecision.REJECT_GAP_OR_CORRUPT to 0,
            ForensicResumeValidator.validateChunk(oversize, currentPartBytes = 9_800L, expectedTotalBytes = 10_000L),
        )
    }

    @Test
    fun heartbeatLeaseTrackerComputesRttStatsAndDetectsLeaseExpiryOncePerEpisode() {
        val tracker = HeartbeatLeaseTracker(leaseTimeoutMs = 45_000L, rttWindowSize = 10)
        tracker.onConnected(nowMs = 1_000L)
        tracker.onProbeAck(rttMs = 20L, nowMs = 2_000L)
        tracker.onProbeAck(rttMs = 40L, nowMs = 3_000L)
        tracker.onProbeAck(rttMs = 60L, nowMs = 4_000L)
        tracker.onProbeAck(rttMs = 100L, nowMs = 5_000L)

        val healthy = tracker.stats(nowMs = 10_000L)
        assertTrue(healthy.leaseHealthy)
        assertEquals(100L, healthy.lastRttMs)
        assertEquals(20L, healthy.minRttMs)
        assertEquals(55L, healthy.avgRttMs)
        assertEquals(4, healthy.sampleCount)
        assertEquals(0, healthy.missedLeases)
        val jitter = assertNotNull(healthy.jitterMs)
        assertTrue(jitter > 0L)

        // Still healthy just before 45s timeout
        assertFalse(tracker.checkLeaseExpired(nowMs = 49_999L))
        // Expires at +45_000ms since last activity (5_000 + 45_000 = 50_000)
        assertTrue(tracker.checkLeaseExpired(nowMs = 50_000L))
        assertFalse(tracker.stats(nowMs = 50_000L).leaseHealthy)
        assertEquals(1, tracker.stats(nowMs = 50_000L).missedLeases)
        // Does not double-count same expiration episode
        assertFalse(tracker.checkLeaseExpired(nowMs = 60_000L))

        // Inbound activity restores lease health
        tracker.onInboundActivity(nowMs = 65_000L)
        assertTrue(tracker.stats(nowMs = 70_000L).leaseHealthy)
    }

    @Test
    fun diagnosticRingBufferSnapshotFormattingAndWireCodecRoundTrip() {
        val ring = DiagnosticRingBuffer(capacity = 3)
        ring.info("Watchdog", "Tick 1", 100L)
        ring.warn("Stream", "Drop \"frame\"\nnewline", 200L)
        ring.error("Sync", "Hash mismatch", 300L)
        ring.info("Watchdog", "Recovered", 400L)

        assertEquals(3, ring.size())
        val logs = ring.snapshot()
        assertEquals(listOf(200L, 300L, 400L), logs.map { it.timestampMs })
        assertEquals(DiagLevel.WARN, logs.first().level)

        val snap = DiagnosticSnapshot(
            role = "Host",
            generatedAtUtcMs = 1_700_000_000_000L,
            connectionSummary = "port=8765 viewers=1",
            transportSummary = "Wi-Fi",
            codecAndStreamSummary = "H264 10fps",
            adaptiveSummary = "Medium 320kbps",
            thermalAndBatterySummary = "33.0C 82%",
            backpressureSummary = "drops=0",
            presenceAndAcousticSummary = "idle",
            forensicSummary = "segments=2",
            securitySummary = "secured=1/1",
            rttStats = null,
            watchdogRecoveries = 1,
            recentLogs = logs,
        )
        val json = snap.toJson()
        assertTrue(json.contains("\"role\":\"Host\""))
        assertTrue(json.contains("\\\"frame\\\"\\nnewline"))
        assertTrue(snap.toReadableReport().contains("=== RemoteMonitor Host Diagnostic Snapshot ==="))

        // WireCodec round-trip for DiagnosticReport and new CommandActions
        val report = WireMessage.DiagnosticReport(
            role = "Host",
            snapshotJson = json,
            timestampMs = 1_700_000_000_000L,
        )
        val decodedReport = assertIs<WireMessage.DiagnosticReport>(
            WireCodec.decodeMessage(WireCodec.encodeMessage(report)),
        )
        assertEquals(report, decodedReport)

        val metricsCmd = WireMessage.RemoteCommand("m1", CommandAction.UPDATE_LINK_METRICS, "42|Wi-Fi")
        assertEquals(metricsCmd, WireCodec.decodeMessage(WireCodec.encodeMessage(metricsCmd)))

        val diagCmd = WireMessage.RemoteCommand("d1", CommandAction.REQUEST_DIAGNOSTICS, "now")
        assertEquals(diagCmd, WireCodec.decodeMessage(WireCodec.encodeMessage(diagCmd)))
    }
}
