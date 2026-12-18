package com.shamim.remotemonitor

import com.shamim.remotemonitor.analysis.AudioDsp
import com.shamim.remotemonitor.network.AuthHandshake
import com.shamim.remotemonitor.network.FrameSocket
import com.shamim.remotemonitor.network.SessionCrypto
import com.shamim.remotemonitor.network.SessionSecurityChannel
import com.shamim.remotemonitor.protocol.CameraSourceInfo
import com.shamim.remotemonitor.protocol.CommandAction
import com.shamim.remotemonitor.protocol.ForensicChunkFrame
import com.shamim.remotemonitor.protocol.ForensicSyncProtocol
import com.shamim.remotemonitor.protocol.FrameType
import com.shamim.remotemonitor.protocol.MonitorProtocol
import com.shamim.remotemonitor.protocol.StreamQuality
import com.shamim.remotemonitor.protocol.WireCodec
import com.shamim.remotemonitor.protocol.WireMessage
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class LiveDeviceEndToEndTest {

    private fun isOptedIn(): Boolean = System.getProperty("runLiveDeviceTest") == "true"

    // From -PhostIp, or REMONI_HOST_IP / fleet.hostIp (see docs/DEVICE_CONFIG.md).
    private fun hostIp(): String =
        System.getProperty("hostIp")?.takeIf { it.isNotBlank() }
            ?: System.getenv("REMONI_HOST_IP")?.takeIf { it.isNotBlank() }
            ?: error("Provide -PhostIp=<host address> or set REMONI_HOST_IP")
    private fun hostPort(): Int = System.getProperty("hostPort")?.toIntOrNull() ?: MonitorProtocol.DEFAULT_PORT
    private fun hostPin(): String = System.getProperty("hostPin") ?: ""

    private fun openSocket(): Socket = Socket().apply {
        connect(InetSocketAddress(hostIp(), hostPort()), 8_000)
        tcpNoDelay = true
        soTimeout = 12_000
    }

    private fun authenticate(
        input: DataInputStream,
        out: DataOutputStream,
        pin: String,
    ): Pair<WireMessage.AuthResult, String> {
        val frame = FrameSocket.readFrame(input)
        assertNotNull(frame, "Expected AuthChallenge frame from host")
        assertEquals(FrameType.MESSAGE, frame.type)
        val challenge = WireCodec.decodeMessage(frame.payload)
        assertTrue(challenge is WireMessage.AuthChallenge, "Expected AuthChallenge, got $challenge")
        val hmac = AuthHandshake.computeHmacHex(pin, challenge.nonce)
        FrameSocket.writeMessage(out, WireMessage.AuthResponse(hmac))

        val resFrame = FrameSocket.readFrame(input)
        assertNotNull(resFrame, "Expected AuthResult frame from host")
        val res = WireCodec.decodeMessage(resFrame.payload)
        assertTrue(res is WireMessage.AuthResult, "Expected AuthResult, got $res")
        return res to challenge.nonce
    }

    @Test
    fun runFullFeatureSuiteAgainstLiveHost() {
        if (!isOptedIn()) return
        val pin = hostPin()
        assertTrue(pin.isNotBlank(), "Provide -PhostPin=<pin>")

        val report = mutableListOf<String>()
        fun logResult(name: String, pass: Boolean, detail: String) {
            val line = "[${if (pass) "PASS" else "FAIL"}] $name: $detail"
            println(line)
            report.add(line)
        }

        // 1. Auth rejection with wrong PIN
        openSocket().use { sock ->
            val input = DataInputStream(BufferedInputStream(sock.getInputStream()))
            val out = DataOutputStream(BufferedOutputStream(sock.getOutputStream()))
            val (authenticated, detail) = authenticate(input, out, "000000").first
            logResult("AUTH_WRONG_PIN", !authenticated, "authenticated=$authenticated, detail=$detail")
            assertFalse(authenticated, "Wrong PIN should be rejected")
        }

        // 2. Authenticated session for full feature matrix
        openSocket().use { sock ->
            val input = DataInputStream(BufferedInputStream(sock.getInputStream()))
            val out = DataOutputStream(BufferedOutputStream(sock.getOutputStream()))
            val (authResult, nonce) = authenticate(input, out, pin)
            val (authenticated, authDetail) = authResult
            logResult("AUTH_VALID_PIN", authenticated, "authenticated=$authenticated, detail=$authDetail")
            assertTrue(authenticated, "Valid PIN should authenticate: $authDetail")
            val keys = SessionCrypto.deriveDirectionalKeys(pin, nonce)
            val secure = SessionSecurityChannel(txKey = keys.viewerToHostKey, rxKey = keys.hostToViewerKey)

            val latestTelemetry = AtomicReference<WireMessage.TelemetrySnapshot?>(null)
            val acks = CopyOnWriteArrayList<WireMessage.CommandAck>()
            val appLists = CopyOnWriteArrayList<WireMessage.AppListSnapshot>()
            val forensicCatalogs = CopyOnWriteArrayList<WireMessage.ForensicSegmentListSnapshot>()
            val forensicChunks = CopyOnWriteArrayList<ForensicChunkFrame>()
            val monitorEvents = CopyOnWriteArrayList<WireMessage.MonitorEvent>()
            val cameraFrames = AtomicInteger(0)
            val validCameraJpegs = AtomicInteger(0)
            val lastCameraBytes = AtomicInteger(0)
            val screenFrames = AtomicInteger(0)
            val audioPackets = AtomicInteger(0)
            val audioBytesList = CopyOnWriteArrayList<ByteArray>()

            val readerRunning = AtomicBoolean(true)
            val readerThread = Thread {
                try {
                    while (readerRunning.get() && !sock.isClosed) {
                        val rawFrame = FrameSocket.readFrame(input) ?: break
                        if (rawFrame.type != FrameType.SECURE_ENVELOPE) continue
                        val (_, frameType, payload) = secure.open(rawFrame.payload) ?: continue
                        when (frameType) {
                            FrameType.MESSAGE -> {
                                when (val msg = WireCodec.decodeMessage(payload)) {
                                    is WireMessage.TelemetrySnapshot -> latestTelemetry.set(msg)
                                    is WireMessage.CommandAck -> acks.add(msg)
                                    is WireMessage.AppListSnapshot -> appLists.add(msg)
                                    is WireMessage.ForensicSegmentListSnapshot -> forensicCatalogs.add(msg)
                                    is WireMessage.MonitorEvent -> monitorEvents.add(msg)
                                    else -> Unit
                                }
                            }
                            FrameType.CAMERA_JPEG -> {
                                cameraFrames.incrementAndGet()
                                lastCameraBytes.set(payload.size)
                                if ((payload.size >= 4) &&
                                    (payload[0] == 0xFF.toByte()) &&
                                    (payload[1] == 0xD8.toByte())
                                ) {
                                    validCameraJpegs.incrementAndGet()
                                }
                            }
                            FrameType.CAMERA_H264 -> {
                                cameraFrames.incrementAndGet()
                                lastCameraBytes.set(payload.size)
                                val unit = WireCodec.decodeH264AccessUnit(payload)
                                if (unit != null && unit.data.isNotEmpty()) {
                                    validCameraJpegs.incrementAndGet()
                                }
                            }
                            FrameType.SCREEN_JPEG -> screenFrames.incrementAndGet()
                            FrameType.AUDIO_PCM -> {
                                audioPackets.incrementAndGet()
                                if (audioBytesList.size < 200) {
                                    audioBytesList.add(payload)
                                }
                            }
                            FrameType.FORENSIC_CHUNK -> {
                                WireCodec.decodeForensicChunk(payload)?.let { forensicChunks.add(it) }
                            }
                            FrameType.HEARTBEAT -> Unit
                            FrameType.SECURE_ENVELOPE -> Unit
                        }
                    }
                } catch (e: Exception) {
                    if (readerRunning.get()) println("Reader ended: ${e.message}")
                }
            }.apply {
                isDaemon = true
                start()
            }

            fun waitFor(timeoutMs: Long, predicate: () -> Boolean): Boolean {
                val deadline = System.currentTimeMillis() + timeoutMs
                while (System.currentTimeMillis() < deadline) {
                    if (predicate()) return true
                    Thread.sleep(50)
                }
                return predicate()
            }

            fun sendCmd(action: CommandAction, message: String = "", timeoutMs: Long = 8_000): Pair<WireMessage.CommandAck?, Long> {
                val id = UUID.randomUUID().toString()
                val t0 = System.currentTimeMillis()
                synchronized(out) {
                    val command = WireCodec.encodeMessage(WireMessage.RemoteCommand(id, action, message))
                    FrameSocket.writeFrame(out, FrameType.SECURE_ENVELOPE, secure.seal(FrameType.MESSAGE, command))
                }
                waitFor(timeoutMs) { acks.any { it.commandId == id } }
                val ack = acks.firstOrNull { it.commandId == id }
                return ack to (System.currentTimeMillis() - t0)
            }

            try {
                // 3. Initial Telemetry
                val gotTel = waitFor(5_000) { latestTelemetry.get() != null }
                val tel = latestTelemetry.get()
                val cameras = CameraSourceInfo.decodeList(tel?.availableCamerasEncoded.orEmpty())
                logResult(
                    "TELEMETRY",
                    gotTel && (tel != null),
                    "model=${tel?.model}, android=${tel?.androidVersion} (SDK ${tel?.sdkInt}), batt=${tel?.batteryPercent}% (charging=${tel?.isCharging}, ${tel?.batteryTempC}C), ram=${tel?.ramUsedMb}/${tel?.ramTotalMb}MB, storage=${tel?.storageUsedGb}/${tel?.storageTotalGb}GB, net=${tel?.networkType}, ip=${tel?.ipAddress}, cameras=${cameras.size} [${cameras.joinToString { "${it.key}:${it.label}" }}]",
                )

                // 4. Heartbeat
                synchronized(out) {
                    FrameSocket.writeFrame(out, FrameType.HEARTBEAT, ByteArray(0))
                }
                logResult("HEARTBEAT", pass = true, "Sent HEARTBEAT frame cleanly")

                // 5. PING
                val (pingAck, pingMs) = sendCmd(CommandAction.PING)
                logResult("PING", pingAck?.success == true, "rtt=${pingMs}ms, detail=${pingAck?.detail}")

                // 6. Stream Quality (LOW -> HIGH -> MEDIUM)
                val (qLow, _) = sendCmd(CommandAction.SET_STREAM_QUALITY, StreamQuality.LOW.name)
                waitFor(2_500) { latestTelemetry.get()?.streamQuality == StreamQuality.LOW }
                val sawLow = latestTelemetry.get()?.streamQuality == StreamQuality.LOW
                val (qHigh, _) = sendCmd(CommandAction.SET_STREAM_QUALITY, StreamQuality.HIGH.name)
                waitFor(2_500) { latestTelemetry.get()?.streamQuality == StreamQuality.HIGH }
                val sawHigh = latestTelemetry.get()?.streamQuality == StreamQuality.HIGH
                val (qMed, _) = sendCmd(CommandAction.SET_STREAM_QUALITY, StreamQuality.MEDIUM.name)
                logResult(
                    "SET_STREAM_QUALITY",
                    (qLow?.success == true) && (qHigh?.success == true) && (qMed?.success == true) && sawLow && sawHigh,
                    "low=${qLow?.detail}(tel=$sawLow), high=${qHigh?.detail}(tel=$sawHigh), med=${qMed?.detail}",
                )

                // 7. Camera: START_CAMERA + test each lens + ZOOM + SWITCH_CAMERA + MOTION + STOP_CAMERA
                cameraFrames.set(0)
                validCameraJpegs.set(0)
                val (startCamAck, startCamMs) = sendCmd(CommandAction.START_CAMERA, timeoutMs = 10_000)
                waitFor(3_000) { cameraFrames.get() >= 3 }
                logResult(
                    "START_CAMERA",
                    (startCamAck?.success == true) && (validCameraJpegs.get() > 0),
                    "ack=${startCamAck?.success} (${startCamMs}ms) '${startCamAck?.detail}', frames=${cameraFrames.get()}, validJpeg=${validCameraJpegs.get()}, lastBytes=${lastCameraBytes.get()}",
                )

                for (cam in cameras) {
                    val before = validCameraJpegs.get()
                    val (lensAck, lensMs) = sendCmd(CommandAction.SET_CAMERA_LENS, cam.key, timeoutMs = 10_000)
                    waitFor(2_500) { validCameraJpegs.get() >= before + 2 }
                    val gained = validCameraJpegs.get() - before
                    logResult(
                        "SET_CAMERA_LENS(${cam.key})",
                        (lensAck?.success == true) && (gained > 0),
                        "label='${cam.label}', ack=${lensAck?.success} (${lensMs}ms) '${lensAck?.detail}', newValidJpegs=$gained, lastBytes=${lastCameraBytes.get()}",
                    )
                }

                val (zoom2Ack, _) = sendCmd(CommandAction.SET_CAMERA_ZOOM, "2.0")
                val (zoom1Ack, _) = sendCmd(CommandAction.SET_CAMERA_ZOOM, "1.0")
                logResult(
                    "SET_CAMERA_ZOOM",
                    (zoom2Ack?.success == true) && (zoom1Ack?.success == true),
                    "2.0x='${zoom2Ack?.detail}', 1.0x='${zoom1Ack?.detail}'",
                )

                val (switchAck, switchMs) = sendCmd(CommandAction.SWITCH_CAMERA, timeoutMs = 10_000)
                logResult("SWITCH_CAMERA", switchAck?.success == true, "ack=${switchAck?.success} (${switchMs}ms) '${switchAck?.detail}'")

                val (motionOn, _) = sendCmd(CommandAction.TOGGLE_MOTION, "true")
                Thread.sleep(1_000)
                val motionTelOn = latestTelemetry.get()?.motionTrackingEnabled == true
                val (motionOff, _) = sendCmd(CommandAction.TOGGLE_MOTION, "false")
                logResult(
                    "TOGGLE_MOTION",
                    (motionOn?.success == true) && (motionOff?.success == true) && motionTelOn,
                    "on='${motionOn?.detail}'(tel=$motionTelOn), off='${motionOff?.detail}', motionEvents=${monitorEvents.size}",
                )

                val (stopCamAck, _) = sendCmd(CommandAction.STOP_CAMERA)
                waitFor(2_500) { latestTelemetry.get()?.cameraStreaming == false }
                logResult("STOP_CAMERA", stopCamAck?.success == true, "detail='${stopCamAck?.detail}', streaming=${latestTelemetry.get()?.cameraStreaming}")

                // 8. Flashlight ON then OFF
                val (flashOn, _) = sendCmd(CommandAction.TOGGLE_FLASHLIGHT)
                Thread.sleep(500)
                val (flashOff, _) = sendCmd(CommandAction.TOGGLE_FLASHLIGHT)
                logResult(
                    "TOGGLE_FLASHLIGHT",
                    (flashOn?.success == true) && (flashOff?.success == true),
                    "first='${flashOn?.detail}', second='${flashOff?.detail}'",
                )

                // 9. Ambient Audio Streaming
                audioPackets.set(0)
                audioBytesList.clear()
                val (startAudAck, _) = sendCmd(CommandAction.START_AUDIO)
                if (startAudAck?.success == true) {
                    Thread.sleep(3_000)
                }
                val (stopAudAck, _) = sendCmd(CommandAction.STOP_AUDIO)
                val totalAudioBytes = audioBytesList.sumOf { it.size }
                val pcmSamples = ShortArray(totalAudioBytes / 2)
                var idx = 0
                for (chunk in audioBytesList) {
                    var i = 0
                    while ((i + 1 < chunk.size) && (idx < pcmSamples.size)) {
                        val lo = chunk[i].toInt() and 0xFF
                        val hi = chunk[i + 1].toInt()
                        pcmSamples[idx++] = ((hi shl 8) or lo).toShort()
                        i += 2
                    }
                }
                val rmsDb = if (pcmSamples.isNotEmpty()) AudioDsp.computeRmsDb(pcmSamples) else -96f
                val meter = AudioDsp.dbToMeterFraction(rmsDb)
                logResult(
                    "AMBIENT_AUDIO",
                    (startAudAck?.success == true) && (audioPackets.get() > 0) && (stopAudAck?.success == true),
                    "start='${startAudAck?.detail}', stop='${stopAudAck?.detail}', packets=${audioPackets.get()}, bytes=$totalAudioBytes, samples=${pcmSamples.size}, rmsDb=${"%.1f".format(rmsDb)}, meter=${"%.2f".format(meter)}",
                )

                // 10. Remote Device Commands
                val (vibAck, _) = sendCmd(CommandAction.VIBRATE)
                logResult("VIBRATE", vibAck?.success == true, vibAck?.detail.orEmpty())

                val (ringAck, _) = sendCmd(CommandAction.RING)
                logResult("RING", ringAck?.success == true, ringAck?.detail.orEmpty())

                val (notifAck, _) = sendCmd(CommandAction.SHOW_NOTIFICATION, "RemoteMonitor live E2E test OK")
                logResult("SHOW_NOTIFICATION", notifAck?.success == true, notifAck?.detail.orEmpty())

                val (ttsAck, ttsMs) = sendCmd(CommandAction.SPEAK_TEXT, "Remote Monitor check complete", timeoutMs = 10_000)
                logResult("SPEAK_TEXT", ttsAck?.success == true, "(${ttsMs}ms) ${ttsAck?.detail}")

                val (wakeAck, _) = sendCmd(CommandAction.WAKE_SCREEN)
                logResult("WAKE_SCREEN", wakeAck?.success == true, wakeAck?.detail.orEmpty())

                val (volDownAck, _) = sendCmd(CommandAction.VOLUME_DOWN)
                val (volUpAck, _) = sendCmd(CommandAction.VOLUME_UP)
                logResult(
                    "VOLUME_DOWN_UP",
                    (volDownAck?.success == true) && (volUpAck?.success == true),
                    "down='${volDownAck?.detail}', up='${volUpAck?.detail}'",
                )

                // 11. App Inventory + safe negative LAUNCH_APP check
                appLists.clear()
                val (appListAck, _) = sendCmd(CommandAction.REQUEST_APP_LIST)
                val gotApps = waitFor(8_000) { appLists.isNotEmpty() }
                val apps = appLists.firstOrNull()?.apps.orEmpty()
                val userApps = apps.count { !it.isSystemApp }
                val sysApps = apps.count { it.isSystemApp }
                val sampleNames = apps.asSequence().filter { !it.isSystemApp }.take(5).joinToString { it.name }
                logResult(
                    "REQUEST_APP_LIST",
                    (appListAck?.success == true) && gotApps && apps.isNotEmpty(),
                    "ack='${appListAck?.detail}', total=${apps.size} (user=$userApps, system=$sysApps), sample=[$sampleNames]",
                )

                val (launchInvalidAck, _) = sendCmd(CommandAction.LAUNCH_APP, "com.example.nonexistent.remotemonitor.test")
                logResult(
                    "LAUNCH_APP_NEGATIVE",
                    (launchInvalidAck != null) && (!launchInvalidAck.success),
                    "gracefully rejected invalid package: '${launchInvalidAck?.detail}'",
                )

                // 12. Screen Share stop (when stopped) + request prompt
                val (stopScrAck, _) = sendCmd(CommandAction.STOP_SCREEN)
                logResult("STOP_SCREEN_IDLE", stopScrAck?.success == true, stopScrAck?.detail.orEmpty())

                val (reqScrAck, _) = sendCmd(CommandAction.REQUEST_SCREEN_SHARE)
                logResult("REQUEST_SCREEN_SHARE", reqScrAck?.success == true, reqScrAck?.detail.orEmpty())

                // 13. Forensic Archive Sync (LIST + traversal guard + live chunk & SHA-256 verification)
                forensicCatalogs.clear()
                val (listForensicAck, _) = sendCmd(CommandAction.LIST_FORENSIC_SEGMENTS)
                val gotForensicCatalog = waitFor(6_000) { forensicCatalogs.isNotEmpty() }
                val sealedSegments = forensicCatalogs.firstOrNull()?.segments.orEmpty()
                logResult(
                    "LIST_FORENSIC_SEGMENTS",
                    (listForensicAck?.success == true) && gotForensicCatalog,
                    "ack='${listForensicAck?.detail}', sealedSegments=${sealedSegments.size}",
                )

                val (traversalAck, _) = sendCmd(CommandAction.FETCH_FORENSIC_SEGMENT, "../secret|0")
                logResult(
                    "FETCH_FORENSIC_TRAVERSAL_GUARD",
                    (traversalAck != null) && (!traversalAck.success),
                    "rejected traversal: '${traversalAck?.detail}'",
                )

                val sampleSeg = sealedSegments.firstOrNull()
                if (sampleSeg != null) {
                    forensicChunks.clear()
                    val (fetchAck, _) = sendCmd(
                        CommandAction.FETCH_FORENSIC_SEGMENT,
                        ForensicSyncProtocol.encodeFetchPayload(sampleSeg.segmentId, 0L),
                    )
                    val completed = waitFor(15_000) {
                        val last = forensicChunks.lastOrNull()
                        (last != null) &&
                            (last.segmentId == sampleSeg.segmentId) &&
                            (last.offsetBytes + last.data.size >= last.totalBytes)
                    }
                    val assembled = ByteArrayOutputStream(sampleSeg.sizeBytes.toInt().coerceAtLeast(64))
                    forensicChunks
                        .filter { it.segmentId == sampleSeg.segmentId }
                        .sortedBy { it.offsetBytes }
                        .forEach { assembled.write(it.data) }
                    val actualBytes = assembled.toByteArray()
                    val actualSha = MessageDigest.getInstance("SHA-256")
                        .digest(actualBytes)
                        .joinToString("") { "%02x".format(it) }
                    val shaMatch = completed && actualSha.equals(sampleSeg.sha256, ignoreCase = true)
                    logResult(
                        "FETCH_FORENSIC_SEGMENT_VERIFY",
                        (fetchAck?.success == true) && shaMatch,
                        "seg=${sampleSeg.segmentId}, chunks=${forensicChunks.size}, bytes=${actualBytes.size}/${sampleSeg.sizeBytes}, shaMatch=$shaMatch",
                    )
                    if (shaMatch) {
                        val (ackSeg, _) = sendCmd(
                            CommandAction.ACK_FORENSIC_SEGMENT,
                            ForensicSyncProtocol.encodeAckPayload(sampleSeg.segmentId, actualSha, deleteAfterVerify = false),
                        )
                        logResult(
                            "ACK_FORENSIC_SEGMENT",
                            ackSeg?.success == true,
                            ackSeg?.detail.orEmpty(),
                        )
                    }
                }
            } finally {
                readerRunning.set(false)
                runCatching { sock.close() }
                readerThread.join(1_000)
            }
        }

        println("================ LIVE E2E SUMMARY ================")
        report.forEach { println(it) }
        println("==================================================")
    }
}
