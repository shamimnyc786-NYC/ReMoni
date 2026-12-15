package com.shamim.remotemonitor.host

import com.shamim.remotemonitor.network.AuthHandshake
import com.shamim.remotemonitor.network.FrameSocket
import com.shamim.remotemonitor.network.SessionCrypto
import com.shamim.remotemonitor.network.SessionSecurityChannel
import com.shamim.remotemonitor.protocol.CameraLens
import com.shamim.remotemonitor.protocol.CommandAction
import com.shamim.remotemonitor.protocol.FrameType
import com.shamim.remotemonitor.protocol.MonitorEventType
import com.shamim.remotemonitor.protocol.StreamQuality
import com.shamim.remotemonitor.protocol.WireCodec
import com.shamim.remotemonitor.protocol.WireMessage
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class HostServerAndTelemetryTest {

    private fun sampleSnapshot(deviceName: String = "TestHost"): WireMessage.TelemetrySnapshot =
        WireMessage.TelemetrySnapshot(
            deviceName = deviceName,
            manufacturer = "Samsung",
            model = "Galaxy S22",
            androidVersion = "15",
            sdkInt = 35,
            batteryPercent = 82,
            isCharging = true,
            batteryTempC = 31.5f,
            ramUsedMb = 4200L,
            ramTotalMb = 8192L,
            storageUsedGb = 64.5f,
            storageTotalGb = 128.0f,
            networkType = "Wi-Fi (VPN)",
            ipAddress = "100.83.234.40",
            cameraStreaming = true,
            cameraLens = CameraLens.ULTRA_WIDE,
            screenStreaming = false,
            flashlightOn = false,
            timestampMs = 1_700_000_000_000L,
            streamQuality = StreamQuality.HIGH,
            uptimeMinutes = 140L,
            screenOn = true,
            allAddresses = "100.83.234.40, 192.168.1.42",
            audioStreaming = true,
            audioLevelDb = -36.5f,
            audioActive = true,
            motionTrackingEnabled = true,
            motionDetected = false,
            motionScore = 1.2f,
            activeCameraKey = "camera:2",
            activeCameraLabel = "ID 2 · Rear Ultra-Wide 13mm",
            cameraZoomRatio = 0.6f,
        )

    @Test
    fun hostServerAcceptsClientPushesInitialSnapshotHandlesCommandsAndBroadcastsFrames() {
        val startedLatch = CountDownLatch(1)
        val connectedLatch = CountDownLatch(1)
        val disconnectedLatch = CountDownLatch(1)
        val boundPort = AtomicInteger(-1)
        val startError = AtomicReference<String?>(null)
        val connectedLabel = AtomicReference<String?>(null)
        val receivedCommands = mutableListOf<WireMessage.RemoteCommand>()
        val initialSnap = sampleSnapshot("Galaxy-Host")

        val server = HostServer(
            onClientConnected = { label ->
                connectedLabel.set(label)
                connectedLatch.countDown()
            },
            onClientDisconnected = {
                disconnectedLatch.countDown()
            },
            onCommandReceived = { cmd ->
                receivedCommands += cmd
                WireMessage.CommandAck(
                    commandId = cmd.id,
                    action = cmd.action,
                    success = true,
                    detail = "Handled ${cmd.action.name}:${cmd.message}",
                    timestampMs = 1_700_000_000_123L,
                )
            },
            onInitialSnapshot = { initialSnap },
        )

        try {
            server.start(
                preferredPort = 0,
                onStarted = { port ->
                    boundPort.set(port)
                    startedLatch.countDown()
                },
                onError = { err ->
                    startError.set(err)
                    startedLatch.countDown()
                },
            )

            assertTrue(startedLatch.await(5, TimeUnit.SECONDS), "HostServer failed to start in time")
            assertEquals(null, startError.get(), "Unexpected start error: ${startError.get()}")
            assertTrue(server.isRunning.value)
            val port = boundPort.get()
            assertTrue(port > 0, "Expected ephemeral port > 0, got $port")
            assertEquals(port, server.listeningPort.value)

            Socket("127.0.0.1", port).use { client ->
                client.soTimeout = 5_000
                val input = DataInputStream(BufferedInputStream(client.getInputStream()))
                val output = DataOutputStream(BufferedOutputStream(client.getOutputStream()))

                assertTrue(connectedLatch.await(5, TimeUnit.SECONDS), "onClientConnected was not invoked")
                assertEquals(1, server.connectedClients.value)
                assertNotNull(connectedLabel.get())

                // 1) Initial TelemetrySnapshot pushed automatically on connect
                val firstFrame = assertNotNull(FrameSocket.readFrame(input))
                assertEquals(FrameType.MESSAGE, firstFrame.type)
                val decodedSnap = assertIs<WireMessage.TelemetrySnapshot>(
                    WireCodec.decodeMessage(firstFrame.payload),
                )
                assertEquals(initialSnap.deviceName, decodedSnap.deviceName)
                assertEquals(initialSnap.cameraLens, decodedSnap.cameraLens)
                assertEquals(initialSnap.streamQuality, decodedSnap.streamQuality)
                assertEquals(initialSnap.batteryPercent, decodedSnap.batteryPercent)

                // 2) Heartbeat should be accepted silently without closing connection
                FrameSocket.writeFrame(output, FrameType.HEARTBEAT, ByteArray(0))

                // 3) RemoteCommand -> CommandAck round-trip
                val cmd = WireMessage.RemoteCommand(
                    id = "cmd-42",
                    action = CommandAction.SET_STREAM_QUALITY,
                    message = "HIGH",
                )
                FrameSocket.writeFrame(output, FrameType.MESSAGE, WireCodec.encodeMessage(cmd))

                val ackFrame = assertNotNull(FrameSocket.readFrame(input))
                assertEquals(FrameType.MESSAGE, ackFrame.type)
                val ack = assertIs<WireMessage.CommandAck>(WireCodec.decodeMessage(ackFrame.payload))
                assertEquals("cmd-42", ack.commandId)
                assertEquals(CommandAction.SET_STREAM_QUALITY, ack.action)
                assertTrue(ack.success)
                assertEquals("Handled SET_STREAM_QUALITY:HIGH", ack.detail)
                assertEquals(1, receivedCommands.size)

                // 4) Broadcast message (MonitorEvent)
                val event = WireMessage.MonitorEvent(
                    type = MonitorEventType.MOTION,
                    title = "Movement detected",
                    detail = "Hallway",
                    motionScore = 42.5f,
                    location = "Center",
                    timestampMs = 1_700_000_000_500L,
                )
                server.broadcastMessage(event)
                val eventFrame = assertNotNull(FrameSocket.readFrame(input))
                assertEquals(FrameType.MESSAGE, eventFrame.type)
                val decodedEvent = assertIs<WireMessage.MonitorEvent>(
                    WireCodec.decodeMessage(eventFrame.payload),
                )
                assertEquals("Movement detected", decodedEvent.title)
                assertEquals("Center", decodedEvent.location)

                // 5) Broadcast media frame (CAMERA_JPEG)
                val fakeJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3, 4, 0xFF.toByte(), 0xD9.toByte())
                server.broadcastMediaFrame(FrameType.CAMERA_JPEG, fakeJpeg)
                val mediaFrame = assertNotNull(FrameSocket.readFrame(input))
                assertEquals(FrameType.CAMERA_JPEG, mediaFrame.type)
                assertContentEquals(fakeJpeg, mediaFrame.payload)

                // 6) Broadcast audio frame (AUDIO_PCM)
                val fakePcm = ByteArray(128) { idx -> (idx * 3).toByte() }
                server.broadcastAudioFrame(fakePcm)
                val audioFrame = assertNotNull(FrameSocket.readFrame(input))
                assertEquals(FrameType.AUDIO_PCM, audioFrame.type)
                assertContentEquals(fakePcm, audioFrame.payload)
            }

            // Client closed -> server removes broken client
            assertTrue(disconnectedLatch.await(5, TimeUnit.SECONDS), "onClientDisconnected was not invoked")
            assertEquals(0, server.connectedClients.value)
        } finally {
            server.stop()
        }

        assertFalse(server.isRunning.value)
        assertEquals(0, server.connectedClients.value)
    }

    @Test
    fun tailscaleCgnatIpDetectionMatchesRfc6598RangeExactly() {
        assertTrue(TelemetryCollector.isTailscaleIp("100.64.0.1"))
        assertTrue(TelemetryCollector.isTailscaleIp("100.83.234.40"))
        assertTrue(TelemetryCollector.isTailscaleIp("100.127.255.254"))

        assertFalse(TelemetryCollector.isTailscaleIp("100.63.255.254"))
        assertFalse(TelemetryCollector.isTailscaleIp("100.128.0.1"))
        assertFalse(TelemetryCollector.isTailscaleIp("192.168.1.10"))
        assertFalse(TelemetryCollector.isTailscaleIp("10.0.0.1"))
        assertFalse(TelemetryCollector.isTailscaleIp("127.0.0.1"))
        assertFalse(TelemetryCollector.isTailscaleIp("not-an-ip"))
        assertFalse(TelemetryCollector.isTailscaleIp("100.64.1"))
    }

    @Test
    fun hostServerEnforcesHmacAuthAndRejectsInvalidPinBeforeRegisteringClient() {
        val startedLatch = CountDownLatch(1)
        val connectedLatch = CountDownLatch(1)
        val boundPort = AtomicInteger(-1)
        val commandsReceived = AtomicInteger(0)
        val secretPin = "482913"

        val server = HostServer(
            onClientConnected = { connectedLatch.countDown() },
            onClientDisconnected = {},
            onCommandReceived = { cmd ->
                commandsReceived.incrementAndGet()
                WireMessage.CommandAck(
                    commandId = cmd.id,
                    action = cmd.action,
                    success = true,
                    detail = "ok",
                    timestampMs = 1L,
                )
            },
            onInitialSnapshot = { sampleSnapshot("AuthHost") },
            pairingTokenProvider = { secretPin },
        )

        try {
            server.start(
                preferredPort = 0,
                onStarted = { port ->
                    boundPort.set(port)
                    startedLatch.countDown()
                },
            )
            assertTrue(startedLatch.await(5, TimeUnit.SECONDS))
            val port = boundPort.get()

            // 1) Invalid PIN must receive AuthResult(accepted=false) and never register or execute commands
            Socket("127.0.0.1", port).use { badClient ->
                badClient.soTimeout = 5_000
                val input = DataInputStream(BufferedInputStream(badClient.getInputStream()))
                val output = DataOutputStream(BufferedOutputStream(badClient.getOutputStream()))

                val challengeFrame = assertNotNull(FrameSocket.readFrame(input))
                val challenge = assertIs<WireMessage.AuthChallenge>(
                    WireCodec.decodeMessage(challengeFrame.payload),
                )
                assertTrue(challenge.nonce.isNotBlank())

                // Broadcast while unauthenticated must NOT reach badClient
                server.broadcastAudioFrame(byteArrayOf(1, 2, 3, 4))

                val wrongHmac = AuthHandshake.computeHmacHex("000000", challenge.nonce)
                FrameSocket.writeFrame(
                    output,
                    FrameType.MESSAGE,
                    WireCodec.encodeMessage(WireMessage.AuthResponse(wrongHmac)),
                )

                val resultFrame = assertNotNull(FrameSocket.readFrame(input))
                val result = assertIs<WireMessage.AuthResult>(
                    WireCodec.decodeMessage(resultFrame.payload),
                )
                assertFalse(result.authenticated)
                assertEquals(0, server.connectedClients.value)
                assertEquals(0, commandsReceived.get())
            }

            // 2) Valid PIN completes handshake, registers client, and pushes initial snapshot
            Socket("127.0.0.1", port).use { goodClient ->
                goodClient.soTimeout = 5_000
                val input = DataInputStream(BufferedInputStream(goodClient.getInputStream()))
                val output = DataOutputStream(BufferedOutputStream(goodClient.getOutputStream()))

                val challengeFrame = assertNotNull(FrameSocket.readFrame(input))
                val challenge = assertIs<WireMessage.AuthChallenge>(
                    WireCodec.decodeMessage(challengeFrame.payload),
                )
                val validHmac = AuthHandshake.computeHmacHex(secretPin, challenge.nonce)
                FrameSocket.writeFrame(
                    output,
                    FrameType.MESSAGE,
                    WireCodec.encodeMessage(WireMessage.AuthResponse(validHmac)),
                )

                val resultFrame = assertNotNull(FrameSocket.readFrame(input))
                val result = assertIs<WireMessage.AuthResult>(
                    WireCodec.decodeMessage(resultFrame.payload),
                )
                assertTrue(result.authenticated)
                assertTrue(connectedLatch.await(5, TimeUnit.SECONDS))
                assertEquals(1, server.connectedClients.value)

                // The very first post-auth frame must already be encrypted.
                val snapFrame = assertNotNull(FrameSocket.readFrame(input))
                assertEquals(FrameType.SECURE_ENVELOPE, snapFrame.type)
                val keys = SessionCrypto.deriveDirectionalKeys(secretPin, challenge.nonce)
                val opened = assertNotNull(SessionCrypto.openEnvelope(keys.hostToViewerKey, snapFrame.payload))
                val snap = assertIs<WireMessage.TelemetrySnapshot>(WireCodec.decodeMessage(opened.payload))
                assertEquals("AuthHost", snap.deviceName)

                // An authenticated client that never encrypts must not be able to run commands.
                FrameSocket.writeMessage(output, WireMessage.RemoteCommand("plain", CommandAction.START_CAMERA, ""))
                val sealed = SessionCrypto.sealEnvelope(
                    keys.viewerToHostKey,
                    1L,
                    FrameType.MESSAGE,
                    WireCodec.encodeMessage(WireMessage.RemoteCommand("sealed", CommandAction.PING, "")),
                )
                FrameSocket.writeFrame(output, FrameType.SECURE_ENVELOPE, sealed)
                val ackFrame = assertNotNull(FrameSocket.readFrame(input))
                val ackEnvelope = assertNotNull(SessionCrypto.openEnvelope(keys.hostToViewerKey, ackFrame.payload))
                val ack = assertIs<WireMessage.CommandAck>(WireCodec.decodeMessage(ackEnvelope.payload))
                assertEquals("sealed", ack.commandId)
                assertEquals(1, commandsReceived.get())
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun hostServerPreservesStrictFifoOrderForAudioFrames() {
        val startedLatch = CountDownLatch(1)
        val connectedLatch = CountDownLatch(1)
        val boundPort = AtomicInteger(-1)

        val server = HostServer(
            onClientConnected = { connectedLatch.countDown() },
            onClientDisconnected = {},
            onCommandReceived = { cmd ->
                WireMessage.CommandAck(cmd.id, cmd.action, success = true, detail = "ok", timestampMs = 1L)
            },
            onInitialSnapshot = { null },
        )

        try {
            server.start(
                preferredPort = 0,
                onStarted = { port ->
                    boundPort.set(port)
                    startedLatch.countDown()
                },
            )
            assertTrue(startedLatch.await(5, TimeUnit.SECONDS))

            Socket("127.0.0.1", boundPort.get()).use { client ->
                client.soTimeout = 5_000
                val input = DataInputStream(BufferedInputStream(client.getInputStream()))
                assertTrue(connectedLatch.await(5, TimeUnit.SECONDS))

                val frameCount = 12
                for (seq in 0 until frameCount) {
                    val payload = byteArrayOf(seq.toByte(), (seq * 2).toByte(), (seq * 3).toByte(), 0x5A)
                    server.broadcastAudioFrame(payload)
                }

                for (expectedSeq in 0 until frameCount) {
                    val frame = assertNotNull(FrameSocket.readFrame(input))
                    assertEquals(FrameType.AUDIO_PCM, frame.type)
                    assertEquals(expectedSeq.toByte(), frame.payload[0])
                    assertEquals((expectedSeq * 2).toByte(), frame.payload[1])
                }
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun screenCapturePackRgbaRowsHandlesPaddedStrideWithoutLastRowTrailingPadding() {
        val width = 3
        val height = 3
        val pixelStride = 4
        val rowBytes = width * pixelStride // 12 bytes per row
        val rowStride = 16 // 4 bytes GPU alignment padding between rows
        // Buffer omits trailing 4-byte padding on final row: (3 - 1) * 16 + 12 = 44 bytes
        val backing = ByteArray(((height - 1) * rowStride) + rowBytes) { 0x7F.toByte() }
        for (row in 0 until height) {
            val rowOffset = row * rowStride
            for (col in 0 until rowBytes) {
                backing[rowOffset + col] = ((row * 20) + col).toByte()
            }
        }

        val buffer = ByteBuffer.wrap(backing)
        val packed = assertNotNull(
            ScreenCaptureManager.packRgbaRows(
                buffer = buffer,
                width = width,
                height = height,
                pixelStride = pixelStride,
                rowStride = rowStride,
            ),
        )

        assertEquals(width * height * pixelStride, packed.size)
        for (row in 0 until height) {
            for (col in 0 until rowBytes) {
                assertEquals(((row * 20) + col).toByte(), packed[(row * rowBytes) + col])
            }
        }
        // Buffer position should be restored
        assertEquals(0, buffer.position())

        // Too-short buffer must safely return null instead of throwing BufferUnderflowException
        val tooShort = ByteBuffer.wrap(ByteArray(backing.size - 1))
        assertEquals(
            null,
            ScreenCaptureManager.packRgbaRows(tooShort, width, height, pixelStride, rowStride),
        )
    }

    @Test
    fun hostServerBroadcastsH264FramesInOrder() {
        val startedLatch = CountDownLatch(1)
        val connectedLatch = CountDownLatch(1)
        val boundPort = AtomicInteger(-1)

        val server = HostServer(
            onClientConnected = { connectedLatch.countDown() },
            onClientDisconnected = {},
            onCommandReceived = { cmd ->
                WireMessage.CommandAck(cmd.id, cmd.action, success = true, "ok", 1L)
            },
            onInitialSnapshot = { null },
        )

        try {
            server.start(
                preferredPort = 0,
                onStarted = { port ->
                    boundPort.set(port)
                    startedLatch.countDown()
                },
            )
            assertTrue(startedLatch.await(5, TimeUnit.SECONDS))

            Socket("127.0.0.1", boundPort.get()).use { client ->
                client.soTimeout = 5_000
                val input = DataInputStream(BufferedInputStream(client.getInputStream()))
                assertTrue(connectedLatch.await(5, TimeUnit.SECONDS))

                val keyPacket = WireCodec.encodeH264AccessUnit(
                    com.shamim.remotemonitor.protocol.H264AccessUnit(
                        width = 640,
                        height = 480,
                        flags = com.shamim.remotemonitor.protocol.H264AccessUnit.FLAG_KEY_FRAME,
                        ptsUs = 1_000L,
                        data = byteArrayOf(0x00, 0x00, 0x00, 0x01, 0x65, 0x11),
                    ),
                )
                val pPacket = WireCodec.encodeH264AccessUnit(
                    com.shamim.remotemonitor.protocol.H264AccessUnit(
                        width = 640,
                        height = 480,
                        flags = 0,
                        ptsUs = 2_000L,
                        data = byteArrayOf(0x00, 0x00, 0x00, 0x01, 0x41, 0x22),
                    ),
                )

                server.broadcastMediaFrame(FrameType.CAMERA_H264, keyPacket)
                server.broadcastMediaFrame(FrameType.CAMERA_H264, pPacket)

                val frame1 = assertNotNull(FrameSocket.readFrame(input))
                assertEquals(FrameType.CAMERA_H264, frame1.type)
                val unit1 = assertNotNull(WireCodec.decodeH264AccessUnit(frame1.payload))
                assertTrue(unit1.isKeyFrame)

                val frame2 = assertNotNull(FrameSocket.readFrame(input))
                assertEquals(FrameType.CAMERA_H264, frame2.type)
                val unit2 = assertNotNull(WireCodec.decodeH264AccessUnit(frame2.payload))
                assertFalse(unit2.isKeyFrame)
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun hostServerH264ChannelOverflowTriggersKeyFrameRequestAndwaitForH264KeyFrame() {
        val startedLatch = CountDownLatch(1)
        val connectedLatch = CountDownLatch(1)
        val keyFrameRequestedLatch = CountDownLatch(1)
        val boundPort = AtomicInteger(-1)

        val server = HostServer(
            onClientConnected = { connectedLatch.countDown() },
            onClientDisconnected = {},
            onCommandReceived = { cmd ->
                WireMessage.CommandAck(cmd.id, cmd.action, success = true, "ok", 1L)
            },
            onInitialSnapshot = { null },
            onKeyFrameRequested = { keyFrameRequestedLatch.countDown() },
        )

        try {
            server.start(
                preferredPort = 0,
                onStarted = { port ->
                    boundPort.set(port)
                    startedLatch.countDown()
                },
            )
            assertTrue(startedLatch.await(5, TimeUnit.SECONDS))

            Socket("127.0.0.1", boundPort.get()).use { client ->
                client.soTimeout = 5_000
                assertTrue(connectedLatch.await(5, TimeUnit.SECONDS))

                val pPacket = WireCodec.encodeH264AccessUnit(
                    com.shamim.remotemonitor.protocol.H264AccessUnit(
                        width = 640,
                        height = 480,
                        flags = 0,
                        ptsUs = 1_000L,
                        data = byteArrayOf(0x00, 0x00, 0x00, 0x01, 0x41, 0x22),
                    ),
                )
                repeat(26) {
                    server.broadcastMediaFrame(FrameType.CAMERA_H264, pPacket)
                }

                assertTrue(
                    keyFrameRequestedLatch.await(3, TimeUnit.SECONDS),
                    "onKeyFrameRequested should be triggered on queue overflow",
                )
                val bp = server.getBackpressureSnapshot()
                assertTrue(
                    bp.droppedVideoFrames > 0L,
                    "Dropped video frames should be recorded on queue overflow",
                )
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun hostServerNegotiatesSecureEnvelopeEncryptsAckRejectsReplayAndTracksBackpressure() {
        val startedLatch = CountDownLatch(1)
        val connectedLatch = CountDownLatch(1)
        val boundPort = AtomicInteger(-1)
        val commandsHandled = AtomicInteger(0)
        val secretPin = "739201"

        val server = HostServer(
            onClientConnected = { connectedLatch.countDown() },
            onClientDisconnected = {},
            onCommandReceived = { cmd ->
                commandsHandled.incrementAndGet()
                WireMessage.CommandAck(
                    commandId = cmd.id,
                    action = cmd.action,
                    success = true,
                    detail = "secure-ok:${cmd.message}",
                    timestampMs = 42L,
                )
            },
            onInitialSnapshot = { sampleSnapshot("SecureHost") },
            pairingTokenProvider = { secretPin },
        )

        try {
            server.start(
                preferredPort = 0,
                onStarted = { port ->
                    boundPort.set(port)
                    startedLatch.countDown()
                },
            )
            assertTrue(startedLatch.await(5, TimeUnit.SECONDS))

            Socket("127.0.0.1", boundPort.get()).use { client ->
                client.soTimeout = 5_000
                val input = DataInputStream(BufferedInputStream(client.getInputStream()))
                val output = DataOutputStream(BufferedOutputStream(client.getOutputStream()))

                val challengeFrame = assertNotNull(FrameSocket.readFrame(input))
                val challenge = assertIs<WireMessage.AuthChallenge>(
                    WireCodec.decodeMessage(challengeFrame.payload),
                )
                val hmac = AuthHandshake.computeHmacHex(secretPin, challenge.nonce)
                FrameSocket.writeFrame(
                    output,
                    FrameType.MESSAGE,
                    WireCodec.encodeMessage(WireMessage.AuthResponse(hmac)),
                )

                val authFrame = assertNotNull(FrameSocket.readFrame(input))
                val authResult = assertIs<WireMessage.AuthResult>(
                    WireCodec.decodeMessage(authFrame.payload),
                )
                assertTrue(authResult.authenticated)
                assertTrue(
                    authResult.detail.contains(SessionCrypto.PROTOCOL_CAPABILITY_TOKEN),
                    "Expected SEC_V1 capability token in AuthResult.detail: ${authResult.detail}",
                )
                assertTrue(connectedLatch.await(5, TimeUnit.SECONDS))

                // Initial snapshot is encrypted as soon as pairing succeeds.
                val initialSnapFrame = assertNotNull(FrameSocket.readFrame(input))
                assertEquals(FrameType.SECURE_ENVELOPE, initialSnapFrame.type)

                val keys = SessionCrypto.deriveDirectionalKeys(secretPin, challenge.nonce)
                val clientSec = try {
                    SessionSecurityChannel(
                        txKey = keys.viewerToHostKey,
                        rxKey = keys.hostToViewerKey,
                    )
                } finally {
                    keys.zeroize()
                }

                // Send encrypted RemoteCommand over FrameType.SECURE_ENVELOPE.
                val cmd = WireMessage.RemoteCommand("sec-1", CommandAction.REQUEST_DIAGNOSTICS, "now")
                val sealedCmd = clientSec.seal(FrameType.MESSAGE, WireCodec.encodeMessage(cmd))
                FrameSocket.writeFrame(output, FrameType.SECURE_ENVELOPE, sealedCmd)

                // Host must reply with an encrypted SECURE_ENVELOPE wrapping CommandAck.
                val ackFrame = assertNotNull(FrameSocket.readFrame(input))
                assertEquals(FrameType.SECURE_ENVELOPE, ackFrame.type)
                val openedAck = assertNotNull(clientSec.open(ackFrame.payload))
                assertEquals(FrameType.MESSAGE, openedAck.innerFrameType)
                val ack = assertIs<WireMessage.CommandAck>(WireCodec.decodeMessage(openedAck.payload))
                assertEquals("sec-1", ack.commandId)
                assertEquals("secure-ok:now", ack.detail)
                assertEquals(1, commandsHandled.get())

                // Replay the exact same sealedCmd -> must be silently rejected and NOT re-execute command.
                FrameSocket.writeFrame(output, FrameType.SECURE_ENVELOPE, sealedCmd)
                // Send a fresh second command to synchronize the reader loop and verify replay was skipped.
                val cmd2 = WireMessage.RemoteCommand("sec-2", CommandAction.UPDATE_LINK_METRICS, "38|Wi-Fi")
                val sealedCmd2 = clientSec.seal(FrameType.MESSAGE, WireCodec.encodeMessage(cmd2))
                FrameSocket.writeFrame(output, FrameType.SECURE_ENVELOPE, sealedCmd2)

                val ack2Frame = assertNotNull(FrameSocket.readFrame(input))
                assertEquals(FrameType.SECURE_ENVELOPE, ack2Frame.type)
                val openedAck2 = assertNotNull(clientSec.open(ack2Frame.payload))
                val ack2 = assertIs<WireMessage.CommandAck>(WireCodec.decodeMessage(openedAck2.payload))
                assertEquals("sec-2", ack2.commandId)
                assertEquals(2, commandsHandled.get())

                assertTrue(server.getSecuritySummary().contains("securedViewers=1/1"))
                assertTrue(server.getSecuritySummary().contains("replayOrAuthRejects=1"))

                val bp = server.getBackpressureSnapshot()
                assertEquals(1, bp.activeViewers)
                assertEquals(0L, bp.stalledWrites)
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun hostServerRejectsPlaintextCommandsAfterSecurePeerNegotiation() {
        val startedLatch = CountDownLatch(1)
        val boundPort = AtomicInteger(-1)
        val commandsHandled = AtomicInteger(0)
        val secretPin = "739201"
        val server = HostServer(
            onClientConnected = {},
            onClientDisconnected = {},
            onCommandReceived = { cmd ->
                commandsHandled.incrementAndGet()
                WireMessage.CommandAck(cmd.id, cmd.action, true, "ok:${cmd.id}", 42L)
            },
            onInitialSnapshot = { null },
            pairingTokenProvider = { secretPin },
        )

        try {
            server.start(
                preferredPort = 0,
                onStarted = { port ->
                    boundPort.set(port)
                    startedLatch.countDown()
                },
            )
            assertTrue(startedLatch.await(5, TimeUnit.SECONDS))

            Socket("127.0.0.1", boundPort.get()).use { client ->
                client.soTimeout = 5_000
                val input = DataInputStream(BufferedInputStream(client.getInputStream()))
                val output = DataOutputStream(BufferedOutputStream(client.getOutputStream()))

                val challengeFrame = assertNotNull(FrameSocket.readFrame(input))
                val challenge = assertIs<WireMessage.AuthChallenge>(WireCodec.decodeMessage(challengeFrame.payload))
                val hmac = AuthHandshake.computeHmacHex(secretPin, challenge.nonce)
                FrameSocket.writeMessage(output, WireMessage.AuthResponse(hmac))
                val authFrame = assertNotNull(FrameSocket.readFrame(input))
                val authResult = assertIs<WireMessage.AuthResult>(WireCodec.decodeMessage(authFrame.payload))
                assertTrue(authResult.authenticated)

                val keys = SessionCrypto.deriveDirectionalKeys(secretPin, challenge.nonce)
                val clientSec = try {
                    SessionSecurityChannel(
                        txKey = keys.viewerToHostKey,
                        rxKey = keys.hostToViewerKey,
                    )
                } finally {
                    keys.zeroize()
                }
                fun sendSecure(id: String) {
                    val cmd = WireMessage.RemoteCommand(id, CommandAction.PING, "")
                    FrameSocket.writeFrame(
                        output,
                        FrameType.SECURE_ENVELOPE,
                        clientSec.seal(FrameType.MESSAGE, WireCodec.encodeMessage(cmd)),
                    )
                }
                fun readSecureAck(): WireMessage.CommandAck {
                    val frame = assertNotNull(FrameSocket.readFrame(input))
                    assertEquals(FrameType.SECURE_ENVELOPE, frame.type)
                    val opened = assertNotNull(clientSec.open(frame.payload))
                    return assertIs(WireCodec.decodeMessage(opened.payload))
                }

                sendSecure("secure-1")
                assertEquals("secure-1", readSecureAck().commandId)
                assertEquals(1, commandsHandled.get())

                val plaintext = WireMessage.RemoteCommand("plain-2", CommandAction.PING, "")
                FrameSocket.writeMessage(output, plaintext)
                sendSecure("secure-3")

                assertEquals("secure-3", readSecureAck().commandId)
                assertEquals(2, commandsHandled.get())
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun hostServerTriggersKeyFrameRequestOnClientConnected() {
        val startedLatch = CountDownLatch(1)
        val keyFrameLatch = CountDownLatch(1)
        val boundPort = AtomicInteger(-1)

        val server = HostServer(
            onClientConnected = {},
            onClientDisconnected = {},
            onCommandReceived = { cmd -> WireMessage.CommandAck(cmd.id, cmd.action, true, "ok", 0L) },
            onInitialSnapshot = { null },
            onKeyFrameRequested = { keyFrameLatch.countDown() },
            pairingTokenProvider = { "123456" },
        )

        try {
            server.start(
                preferredPort = 0,
                onStarted = { port ->
                    boundPort.set(port)
                    startedLatch.countDown()
                },
            )
            assertTrue(startedLatch.await(5, TimeUnit.SECONDS))

            Socket("127.0.0.1", boundPort.get()).use { client ->
                client.soTimeout = 5_000
                val input = DataInputStream(BufferedInputStream(client.getInputStream()))
                val output = DataOutputStream(BufferedOutputStream(client.getOutputStream()))

                val challengeFrame = assertNotNull(FrameSocket.readFrame(input))
                val challenge = assertIs<WireMessage.AuthChallenge>(WireCodec.decodeMessage(challengeFrame.payload))
                val hmac = AuthHandshake.computeHmacHex("123456", challenge.nonce)
                FrameSocket.writeMessage(output, WireMessage.AuthResponse(hmac))

                val authFrame = assertNotNull(FrameSocket.readFrame(input))
                val authResult = assertIs<WireMessage.AuthResult>(WireCodec.decodeMessage(authFrame.payload))
                assertTrue(authResult.authenticated)

                assertTrue(keyFrameLatch.await(3, TimeUnit.SECONDS), "Expected keyframe request on viewer attach")
            }
        } finally {
            server.stop()
        }
    }
}
