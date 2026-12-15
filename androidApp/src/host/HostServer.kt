package com.shamim.remotemonitor.host

import android.util.Log
import com.shamim.remotemonitor.analysis.StreamBackpressureSnapshot
import com.shamim.remotemonitor.network.AuthHandshake
import com.shamim.remotemonitor.network.FrameSocket
import com.shamim.remotemonitor.network.SessionCrypto
import com.shamim.remotemonitor.network.SessionSecurityChannel
import com.shamim.remotemonitor.network.WireFrame
import com.shamim.remotemonitor.protocol.FrameType
import com.shamim.remotemonitor.protocol.H264AccessUnit
import com.shamim.remotemonitor.protocol.MonitorProtocol
import com.shamim.remotemonitor.protocol.PayloadSecurityPolicy
import com.shamim.remotemonitor.protocol.WireCodec
import com.shamim.remotemonitor.protocol.WireMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class HostServer(
    private val onClientConnected: (String) -> Unit,
    private val onClientDisconnected: (String) -> Unit,
    private val onCommandReceived: suspend (WireMessage.RemoteCommand) -> WireMessage.CommandAck,
    private val onInitialSnapshot: () -> WireMessage.TelemetrySnapshot?,
    private val onKeyFrameRequested: () -> Unit = {},
    private val pairingTokenProvider: () -> String = { "" },
    private val onSyncMessage: suspend (WireMessage) -> Unit = {},
) {
    private data class AuthFailureWindow(
        val consecutiveFailures: Int,
        val lockedUntilMs: Long,
        val lastAttemptMs: Long,
    )

    private var scope: CoroutineScope? = null
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private var watchdogJob: Job? = null
    private val clients = CopyOnWriteArrayList<ClientSession>()
    private val authFailuresByIp = ConcurrentHashMap<String, AuthFailureWindow>()
    private val startingOrRunning = AtomicBoolean(false)
    private val droppedVideoFrames = AtomicLong(0L)
    private val sentVideoFrames = AtomicLong(0L)
    private val droppedAudioChunks = AtomicLong(0L)
    private val stalledWrites = AtomicLong(0L)
    private val securityRejections = AtomicLong(0L)

    private val _isRunning = MutableStateFlow(value = false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _listeningPort = MutableStateFlow(MonitorProtocol.DEFAULT_PORT)
    val listeningPort: StateFlow<Int> = _listeningPort.asStateFlow()

    private val _connectedClients = MutableStateFlow(0)
    val connectedClients: StateFlow<Int> = _connectedClients.asStateFlow()

    @OptIn(ExperimentalCoroutinesApi::class)
    fun getBackpressureSnapshot(): StreamBackpressureSnapshot {
        var pendingVideo = 0
        for (client in clients) {
            if (!client.h264Channel.isEmpty) pendingVideo++
            if (!client.cameraChannel.isEmpty) pendingVideo++
        }
        return StreamBackpressureSnapshot(
            droppedVideoFrames = droppedVideoFrames.get(),
            droppedAudioChunks = droppedAudioChunks.get(),
            stalledWrites = stalledWrites.get(),
            activeViewers = clients.size,
            pendingVideoFrames = pendingVideo,
        )
    }

    fun getSecuritySummary(): String {
        val secured = clients.count { it.peerSupportsSecureEnvelope }
        return "securedViewers=$secured/${clients.size}, replayOrAuthRejects=${securityRejections.get()}"
    }

    @Suppress("unused")
    fun getVideoSendStats(): String =
        "sentVideo=${sentVideoFrames.get()}, droppedVideo=${droppedVideoFrames.get()}, viewers=${clients.size}"

    fun start(
        preferredPort: Int = MonitorProtocol.DEFAULT_PORT,
        onStarted: (Int) -> Unit = {},
        @Suppress("UNUSED_PARAMETER") onError: (String) -> Unit = {},
    ) {
        if (!startingOrRunning.compareAndSet(false, true)) {
            if (_isRunning.value) {
                onStarted(_listeningPort.value)
            }
            return
        }

        val handler = CoroutineExceptionHandler { _, t ->
            Log.e(TAG, "HostServer uncaught: ${t.message}", t)
        }
        val serverScope = CoroutineScope(SupervisorJob() + handler + Dispatchers.IO)
        scope = serverScope


        // Watchdog evicts clients whose blocking socket writes stall past WRITE_TIMEOUT_MS.
        watchdogJob = serverScope.launch {
            while (isActive) {
                delay(WATCHDOG_INTERVAL_MS)
                val now = System.nanoTime()
                for (client in clients) {
                    val startedAt = client.writeStartedAtNs
                    if ((startedAt != 0L) && ((now - startedAt) > WRITE_TIMEOUT_NS)) {
                        stalledWrites.incrementAndGet()
                        Log.w(TAG, "Evicting stalled client ${client.remoteLabel} (write blocked > ${WRITE_TIMEOUT_MS}ms)")
                        removeBrokenClient(client)
                    }
                }
            }
        }

        acceptJob = serverScope.launch {
            var rebindAttempt = 0
            while (isActive) {
                val server = bindServerSocket(preferredPort)
                if (server == null) {
                    rebindAttempt++
                    val backoff = computeRebindBackoffMs(rebindAttempt)
                    Log.w(TAG, "Bind failed; rebinding in ${backoff}ms (attempt #$rebindAttempt)")
                    if (!sleepInterruptibly(backoff)) break
                    continue
                }

                serverSocket = server
                val boundPort = server.localPort
                val localAddr = server.localSocketAddress
                _listeningPort.value = boundPort
                _isRunning.value = true
                rebindAttempt = 0
                Log.i(TAG, "HostServer bound on $localAddr (wildcard 0.0.0.0:$boundPort)")
                runCatching { onStarted(boundPort) }.onFailure { e ->
                    Log.w(TAG, "onStarted callback failed: ${e.message}")
                }

                var consecutiveAcceptErrors = 0
                try {
                    while (isActive && !server.isClosed) {
                        val socket = try {
                            val accepted = server.accept()
                            consecutiveAcceptErrors = 0
                            accepted
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            if (server.isClosed || !isActive) break
                            consecutiveAcceptErrors++
                            Log.w(TAG, "accept() error #$consecutiveAcceptErrors: ${e.message}")
                            if (consecutiveAcceptErrors >= MAX_CONSECUTIVE_ACCEPT_ERRORS) {
                                Log.e(TAG, "Accept loop exceeded max consecutive errors; stopping listener")
                                break
                            }
                            delay((250L * consecutiveAcceptErrors).coerceAtMost(2_000L))
                            continue
                        }
                        runCatching {
                            socket.tcpNoDelay = true
                            socket.keepAlive = true
                            socket.sendBufferSize = SOCKET_SEND_BUFFER_BYTES
                            socket.soTimeout = AUTH_TIMEOUT_MS
                        }
                        val session = try {
                            ClientSession(socket)
                        } catch (e: Exception) {
                            Log.w(TAG, "Failed to create session for ${socket.inetAddress}: ${e.message}")
                            runCatching { socket.close() }
                            continue
                        }
                        launch {
                            handleClient(session)
                        }
                    }
                } finally {
                    if (serverSocket === server) {
                        runCatching { server.close() }
                        serverSocket = null
                    }
                }

                // Accept loop exited. If we're still supposed to be running, rebind with jittered backoff.
                // stop() sets startingOrRunning=false and cancels this job, so we won't reach here.
                if (!isActive) break
                _isRunning.value = false
                startingOrRunning.set(false)
                rebindAttempt++
                val backoff = computeRebindBackoffMs(rebindAttempt)
                Log.w(TAG, "Accept loop exited; rebinding in ${backoff}ms (attempt #$rebindAttempt)")
                if (!sleepInterruptibly(backoff)) break
            }
            _isRunning.value = false
            startingOrRunning.set(false)
            scope?.cancel()
            scope = null
            Log.i(TAG, "HostServer accept loop terminated")
        }
    }

    private suspend fun bindServerSocket(preferredPort: Int): ServerSocket? {
        // Bind all interfaces (Tailscale VPN, Wi-Fi LAN, and loopback).
        // Enforce preferredPort (8765) strictly in production so viewers and ADB reverse
        // tunnels (adb reverse tcp:8765 tcp:8765) never drift to random ephemeral ports.
        val maxAttempts = if (preferredPort == 0) 1 else 5
        repeat(maxAttempts) { attempt ->
            try {
                return ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(InetAddress.getByName("0.0.0.0"), preferredPort))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Bind attempt ${attempt + 1}/$maxAttempts on :$preferredPort failed: ${e.message}")
                if (attempt < maxAttempts - 1) delay(300L * (attempt + 1))
            }
        }
        if (preferredPort == 0) {
            return runCatching {
                ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(0))
                }
            }.getOrNull()
        }
        Log.e(TAG, "HostServer strictly requires port :$preferredPort — refusing to drift to ephemeral port.")
        return null
    }

    private fun checkAuthLockoutRemainingMs(remoteIp: String, nowMs: Long): Long {
        val state = authFailuresByIp[remoteIp] ?: return 0L
        if (nowMs >= state.lockedUntilMs) return 0L
        return state.lockedUntilMs - nowMs
    }

    private fun recordAuthFailure(remoteIp: String, nowMs: Long) {
        if (authFailuresByIp.size > MAX_TRACKED_AUTH_IPS) {
            authFailuresByIp.entries.removeIf { nowMs - it.value.lastAttemptMs > AUTH_FAILURE_TTL_MS }
        }
        authFailuresByIp.compute(remoteIp) { _, prev ->
            val count = if (prev != null && nowMs - prev.lastAttemptMs <= AUTH_FAILURE_TTL_MS) {
                prev.consecutiveFailures + 1
            } else {
                1
            }
            val lockMs = if (count >= MAX_AUTH_FAILURES_BEFORE_LOCKOUT) {
                val shift = (count - MAX_AUTH_FAILURES_BEFORE_LOCKOUT).coerceAtMost(4)
                (AUTH_LOCKOUT_BASE_MS shl shift).coerceAtMost(AUTH_LOCKOUT_MAX_MS)
            } else {
                0L
            }
            AuthFailureWindow(
                consecutiveFailures = count,
                lockedUntilMs = if (lockMs > 0L) nowMs + lockMs else 0L,
                lastAttemptMs = nowMs,
            )
        }
    }

    private fun authenticateClient(session: ClientSession, expectedToken: String): Boolean {
        val remoteIp = session.socket.inetAddress?.hostAddress ?: session.remoteLabel
        val nowMs = System.currentTimeMillis()
        val lockoutRemaining = checkAuthLockoutRemainingMs(remoteIp, nowMs)
        if (lockoutRemaining > 0L) {
            securityRejections.incrementAndGet()
            Log.w(TAG, "Rate-limited auth attempt from $remoteIp (${lockoutRemaining / 1000L}s remaining)")
            runCatching {
                FrameSocket.writeMessage(
                    session.output,
                    WireMessage.AuthResult(authenticated = false, detail = "Too many failed attempts; retry in ${(lockoutRemaining / 1000L).coerceAtLeast(1L)}s"),
                )
            }
            return false
        }
        val nonce = AuthHandshake.generateNonceHex()
        val challenge = WireMessage.AuthChallenge(nonce)
        try {
            FrameSocket.writeMessage(session.output, challenge)
            while (scope?.isActive == true && !session.socket.isClosed) {
                val frame = FrameSocket.readFrame(session.input) ?: return false
                if (frame.type == FrameType.HEARTBEAT) continue
                if (frame.type != FrameType.MESSAGE) {
                    FrameSocket.writeMessage(
                        session.output,
                        WireMessage.AuthResult(authenticated = false, detail = "Authentication required"),
                    )
                    return false
                }
                val decoded = runCatching { WireCodec.decodeMessage(frame.payload) }.getOrNull()
                if (decoded !is WireMessage.AuthResponse) {
                    FrameSocket.writeMessage(
                        session.output,
                        WireMessage.AuthResult(authenticated = false, detail = "Expected pairing code authentication"),
                    )
                    return false
                }
                val valid = AuthHandshake.verifyHmacHex(expectedToken, nonce, decoded.hmacHex)
                if (!valid) {
                    securityRejections.incrementAndGet()
                    recordAuthFailure(remoteIp, System.currentTimeMillis())
                    Log.w(TAG, "Rejected unauthenticated client ${session.remoteLabel}")
                    FrameSocket.writeMessage(
                        session.output,
                        WireMessage.AuthResult(authenticated = false, detail = "Invalid pairing PIN"),
                    )
                    return false
                }
                authFailuresByIp.remove(remoteIp)
                val keys = SessionCrypto.deriveDirectionalKeys(expectedToken, nonce)
                try {
                    session.securityChannel = SessionSecurityChannel(
                        txKey = keys.hostToViewerKey,
                        rxKey = keys.viewerToHostKey,
                    )
                } finally {
                    keys.zeroize()
                }
                // The PIN is proven and keys exist: from here on neither side may use plaintext.
                session.peerSupportsSecureEnvelope = true
                FrameSocket.writeMessage(
                    session.output,
                    WireMessage.AuthResult(authenticated = true, detail = "Authenticated|${SessionCrypto.PROTOCOL_CAPABILITY_TOKEN}"),
                )
                return true
            }
            return false
        } catch (e: Exception) {
            Log.w(TAG, "Auth handshake failed for ${session.remoteLabel}: ${e.message}")
            return false
        }
    }

    private suspend fun handleClient(session: ClientSession) {
        val currentScope = scope ?: run {
            session.close()
            return
        }
        var registered = false
        try {
            val expectedToken = pairingTokenProvider().trim()
            if (expectedToken.isNotEmpty()) {
                if (!authenticateClient(session, expectedToken)) {
                    session.close()
                    return
                }
            }
            runCatching { session.socket.soTimeout = CLIENT_READ_TIMEOUT_MS }

            clients.add(session)
            registered = true
            _connectedClients.value = clients.size
            Log.i(TAG, "Accepted viewer connection from ${session.remoteLabel}")
            runCatching { onClientConnected(session.remoteLabel) }.onFailure { e ->
                Log.w(TAG, "onClientConnected failed for ${session.remoteLabel}: ${e.message}")
            }
            runCatching { onKeyFrameRequested() }

            // Start the dedicated single writer coroutine for this client so all frames
            // (especially PCM audio chunks) are written in strict FIFO order without
            // spawning unbounded coroutines per frame.
            session.writerJob = currentScope.launch {
                runClientWriter(session)
            }

            val initialSnapshot = runCatching { onInitialSnapshot() }.onFailure { e ->
                Log.w(TAG, "onInitialSnapshot failed for ${session.remoteLabel}: ${e.message}")
            }.getOrNull()
            initialSnapshot?.let { snapshot ->
                if (!session.enqueueControl(WireCodec.encodeMessage(snapshot))) return
            }

            while (currentScope.isActive && !session.socket.isClosed) {
                val rawFrame = try {
                    FrameSocket.readFrame(session.input)
                } catch (_: SocketTimeoutException) {
                    Log.w(TAG, "Client ${session.remoteLabel} timed out (no heartbeat for ${CLIENT_READ_TIMEOUT_MS}ms)")
                    break
                } ?: break

                if (rawFrame.type != FrameType.SECURE_ENVELOPE &&
                    !PayloadSecurityPolicy.allowsPlainFrame(rawFrame.type, session.peerSupportsSecureEnvelope)
                ) {
                    securityRejections.incrementAndGet()
                    Log.w(TAG, "Rejected plaintext sensitive ${rawFrame.type} frame after SEC_V1 negotiation")
                    continue
                }

                val frame = if (rawFrame.type == FrameType.SECURE_ENVELOPE) {
                    val sec = session.securityChannel
                    val opened = sec?.open(rawFrame.payload)
                    if (opened == null) {
                        securityRejections.incrementAndGet()
                        Log.w(TAG, "Rejected forged or replayed secure envelope from ${session.remoteLabel}")
                        continue
                    }
                    session.peerSupportsSecureEnvelope = true
                    WireFrame(opened.innerFrameType, opened.payload)
                } else {
                    rawFrame
                }

                when (frame.type) {
                    FrameType.HEARTBEAT -> Unit
                    FrameType.MESSAGE -> {
                        val decoded = runCatching { WireCodec.decodeMessage(frame.payload) }.getOrNull()
                        if (decoded is WireMessage.RemoteCommand) {
                            val ack = runCatching { onCommandReceived(decoded) }.getOrElse { e ->
                                Log.w(TAG, "onCommandReceived failed for ${decoded.action}: ${e.message}")
                                WireMessage.CommandAck(
                                    commandId = decoded.id,
                                    action = decoded.action,
                                    success = false,
                                    detail = "Host command handler failed: ${e.message ?: "error"}",
                                    timestampMs = System.currentTimeMillis(),
                                )
                            }
                            if (!session.enqueueControl(WireCodec.encodeMessage(ack))) break
                        }
                        if (decoded is WireMessage.SyncRequest || decoded is WireMessage.SyncBatch ||
                            decoded is WireMessage.TeachHudObject || decoded is WireMessage.ForgetHudObject ||
                            decoded is WireMessage.UpdateVisionProxyConfig
                        ) {
                            runCatching { onSyncMessage(decoded) }
                                .onFailure { Log.w(TAG, "onSyncMessage failed: ${it.message}") }
                        }
                    }
                    FrameType.CAMERA_JPEG,
                    FrameType.CAMERA_H264,
                    FrameType.SCREEN_JPEG,
                    FrameType.AUDIO_PCM,
                    FrameType.FORENSIC_CHUNK,
                    FrameType.SECURE_ENVELOPE,
                    -> Unit
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.i(TAG, "Client ${session.remoteLabel} session ended: ${e.message}")
        } finally {
            if (registered) {
                removeBrokenClient(session)
            } else {
                session.close()
            }
        }
    }

    private suspend fun runClientWriter(session: ClientSession) {
        try {
            while (!session.socket.isClosed) {
                val nextFrame: WireFrame? = select {
                    session.controlChannel.onReceiveCatching { it.getOrNull() }
                    session.audioChannel.onReceiveCatching { it.getOrNull() }
                    session.telemetryChannel.onReceiveCatching { it.getOrNull() }
                    session.h264Channel.onReceiveCatching { it.getOrNull() }
                    session.cameraChannel.onReceiveCatching { it.getOrNull() }
                    session.screenChannel.onReceiveCatching { it.getOrNull() }
                    session.forensicChannel.onReceiveCatching { it.getOrNull() }
                }
                if (nextFrame == null) break

                val sec = session.securityChannel
                // close() clears the channel; never fall back to plaintext for a secured session.
                if (sec == null && session.peerSupportsSecureEnvelope) break
                val outType: FrameType
                val outPayload: ByteArray
                if (sec != null &&
                    session.peerSupportsSecureEnvelope &&
                    nextFrame.type != FrameType.HEARTBEAT &&
                    nextFrame.type != FrameType.SECURE_ENVELOPE
                ) {
                    outType = FrameType.SECURE_ENVELOPE
                    outPayload = sec.seal(nextFrame.type, nextFrame.payload)
                } else {
                    outType = nextFrame.type
                    outPayload = nextFrame.payload
                }

                session.writeStartedAtNs = System.nanoTime()
                try {
                    FrameSocket.writeFrame(session.output, outType, outPayload)
                    if (nextFrame.type == FrameType.CAMERA_H264 || nextFrame.type == FrameType.CAMERA_JPEG) {
                        val totalSent = sentVideoFrames.incrementAndGet()
                        if (totalSent == 1L || totalSent % 150L == 0L) {
                            Log.i(
                                TAG,
                                "HostServer sent video frame #$totalSent (${nextFrame.type.name}, ${nextFrame.payload.size}B, encrypted=${outType == FrameType.SECURE_ENVELOPE}, droppedVideo=${droppedVideoFrames.get()}) to ${session.remoteLabel}",
                            )
                        }
                    }
                } finally {
                    session.writeStartedAtNs = 0L
                }
            }
        } catch (_: Exception) {
            // Socket closed or write failed; removeBrokenClient handles cleanup.
        } finally {
            session.writeStartedAtNs = 0L
            removeBrokenClient(session)
        }
    }

    fun broadcastMessage(message: WireMessage) {
        if (clients.isEmpty()) return
        val encoded = try {
            WireCodec.encodeMessage(message)
        } catch (e: Exception) {
            Log.w(TAG, "broadcastMessage encode failed: ${e.message}")
            return
        }
        for (client in clients) {
            try {
                if (!client.enqueueControl(encoded)) {
                    removeBrokenClient(client)
                }
            } catch (e: Exception) {
                Log.w(TAG, "broadcastMessage to ${client.remoteLabel} failed: ${e.message}")
                removeBrokenClient(client)
            }
        }
    }

    fun broadcastTelemetry(snapshot: WireMessage.TelemetrySnapshot) {
        if (clients.isEmpty()) return
        val encoded = WireCodec.encodeMessage(snapshot)
        val frame = WireFrame(FrameType.MESSAGE, encoded)
        for (client in clients) {
            client.telemetryChannel.trySend(frame)
        }
    }

    fun broadcastMediaFrame(type: FrameType, bytes: ByteArray) {
        if (clients.isEmpty()) return
        val frame = WireFrame(type, bytes)
        for (client in clients) {
            when (type) {
                FrameType.CAMERA_JPEG -> client.cameraChannel.trySend(frame)
                FrameType.CAMERA_H264 -> enqueueH264Frame(client, frame)
                FrameType.SCREEN_JPEG -> client.screenChannel.trySend(frame)
                else -> client.controlChannel.trySend(frame)
            }
        }
    }

    /**
     * Keyframe-aware H.264 queueing: never corrupts a P-frame dependency chain on Tailscale
     * congestion and never drops a freshly queued SPS/PPS codec-config packet when the
     * following IDR keyframe flushes stale P-frames.
     */
    private fun enqueueH264Frame(client: ClientSession, frame: WireFrame) {
        // WireCodec.encodeH264AccessUnit layout: width(4) + height(4) + flags(1)
        val flags = if (frame.payload.size > H264_FLAGS_OFFSET) {
            frame.payload[H264_FLAGS_OFFSET].toInt() and 0xFF
        } else {
            0
        }
        val isConfig = (flags and H264AccessUnit.FLAG_CODEC_CONFIG) != 0
        val isKey = (flags and H264AccessUnit.FLAG_KEY_FRAME) != 0

        if (isConfig && !isKey) {
            // Preserve SPS/PPS config packet without prematurely unblocking P-frames before an IDR.
            if (!client.h264Channel.trySend(frame).isSuccess) {
                if (client.h264Channel.tryReceive().isSuccess) {
                    droppedVideoFrames.incrementAndGet()
                }
                if (!client.h264Channel.trySend(frame).isSuccess) {
                    droppedVideoFrames.incrementAndGet()
                }
            }
            return
        }

        if (isKey) {
            // Drain stale queued P-frames before queuing a fresh keyframe, while preserving
            // the latest queued SPS/PPS codec-config packet so decoders receive CSD before IDR.
            var preservedConfig: WireFrame? = null
            while (true) {
                val queued = client.h264Channel.tryReceive().getOrNull() ?: break
                val qFlags = if (queued.payload.size > H264_FLAGS_OFFSET) {
                    queued.payload[H264_FLAGS_OFFSET].toInt() and 0xFF
                } else {
                    0
                }
                if ((qFlags and H264AccessUnit.FLAG_CODEC_CONFIG) != 0 &&
                    (qFlags and H264AccessUnit.FLAG_KEY_FRAME) == 0
                ) {
                    preservedConfig = queued
                } else {
                    droppedVideoFrames.incrementAndGet()
                }
            }
            if (preservedConfig != null) {
                client.h264Channel.trySend(preservedConfig)
            }
            client.waitForH264KeyFrame = false
            client.keyFrameRequestIssued = false
            if (!client.h264Channel.trySend(frame).isSuccess) {
                droppedVideoFrames.incrementAndGet()
            }
            return
        }

        if (client.waitForH264KeyFrame) {
            droppedVideoFrames.incrementAndGet()
            if (!client.keyFrameRequestIssued) {
                client.keyFrameRequestIssued = true
                runCatching { onKeyFrameRequested() }
            }
            return
        }
        if (!client.h264Channel.trySend(frame).isSuccess) {
            droppedVideoFrames.incrementAndGet()
            client.waitForH264KeyFrame = true
            runCatching { onKeyFrameRequested() }
        }
    }

    fun broadcastAudioFrame(pcmBytes: ByteArray) {
        if (clients.isEmpty()) return
        val frame = WireFrame(FrameType.AUDIO_PCM, pcmBytes)
        for (client in clients) {
            val result = client.audioChannel.trySend(frame)
            if (result.isClosed) {
                removeBrokenClient(client)
            } else if (!result.isSuccess) {
                droppedAudioChunks.incrementAndGet()
            }
        }
    }

    /**
     * Returns true if any connected viewer has queued live control, audio, video, screen,
     * or telemetry frames waiting to hit the wire, allowing background forensic streaming
     * to yield proactively.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun hasLiveTrafficBacklog(): Boolean = clients.any { client ->
        !client.audioChannel.isEmpty ||
            !client.h264Channel.isEmpty ||
            !client.cameraChannel.isEmpty ||
            !client.screenChannel.isEmpty ||
            !client.telemetryChannel.isEmpty ||
            !client.controlChannel.isEmpty
    }

    /**
     * Sends a lowest-priority forensic archive chunk with suspending backpressure so
     * 0 forensic bytes are dropped while never starving live camera, audio, or control lanes.
     */
    suspend fun broadcastForensicChunk(payload: ByteArray): Boolean {
        if (clients.isEmpty()) return false
        val frame = WireFrame(FrameType.FORENSIC_CHUNK, payload)
        var delivered = false
        for (client in clients) {
            val ok = runCatching {
                client.forensicChannel.send(frame)
                true
            }.getOrDefault(defaultValue = false)
            if (ok) {
                delivered = true
            }
        }
        return delivered
    }

    private fun removeBrokenClient(client: ClientSession) {
        if (clients.remove(client)) {
            client.close()
            _connectedClients.value = clients.size
            runCatching { onClientDisconnected(client.remoteLabel) }.onFailure { e ->
                Log.w(TAG, "onClientDisconnected failed for ${client.remoteLabel}: ${e.message}")
            }
        }
    }

    fun stop() {
        if (!startingOrRunning.getAndSet(false) && !_isRunning.value && serverSocket == null && clients.isEmpty()) {
            // Already stopped; ensure scope is cancelled
            scope?.cancel()
            scope = null
            return
        }
        _isRunning.value = false
        watchdogJob?.cancel()
        watchdogJob = null
        acceptJob?.cancel()
        acceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        // Snapshot to avoid ConcurrentModification if close() mutates list via removeBrokenClient
        val snapshot = clients.toList()
        clients.clear()
        snapshot.forEach { client ->
            runCatching { client.close() }
        }
        _connectedClients.value = 0
        scope?.cancel()
        scope = null
        Log.i(TAG, "HostServer stopped")
    }

    private class ClientSession(val socket: Socket) {
        val remoteLabel: String = socket.inetAddress?.hostAddress ?: "Viewer"
        val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
        val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
        val controlChannel = Channel<WireFrame>(capacity = CONTROL_QUEUE_CAPACITY)
        val telemetryChannel = Channel<WireFrame>(capacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        val h264Channel = Channel<WireFrame>(capacity = H264_QUEUE_CAPACITY)
        val cameraChannel = Channel<WireFrame>(capacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        val screenChannel = Channel<WireFrame>(capacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        val audioChannel = Channel<WireFrame>(capacity = AUDIO_QUEUE_CAPACITY, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        val forensicChannel = Channel<WireFrame>(capacity = FORENSIC_QUEUE_CAPACITY)

        @Volatile
        var waitForH264KeyFrame: Boolean = true

        @Volatile
        var keyFrameRequestIssued: Boolean = false

        @Volatile
        var writerJob: Job? = null

        @Volatile
        var writeStartedAtNs: Long = 0L

        @Volatile
        var securityChannel: SessionSecurityChannel? = null

        @Volatile
        var peerSupportsSecureEnvelope: Boolean = false

        fun enqueueControl(encodedMessage: ByteArray): Boolean {
            return controlChannel.trySend(WireFrame(FrameType.MESSAGE, encodedMessage)).isSuccess
        }

        fun close() {
            controlChannel.close()
            telemetryChannel.close()
            h264Channel.close()
            cameraChannel.close()
            screenChannel.close()
            audioChannel.close()
            forensicChannel.close()
            writerJob?.cancel()
            writerJob = null
            securityChannel?.close()
            securityChannel = null
            runCatching { socket.close() }
        }
    }

    private companion object {
        const val TAG = "RemoteMonitorHost"
        const val AUTH_TIMEOUT_MS = 12_000
        const val MAX_CONSECUTIVE_ACCEPT_ERRORS = 12
        const val MAX_AUTH_FAILURES_BEFORE_LOCKOUT = 5
        const val AUTH_LOCKOUT_BASE_MS = 30_000L
        const val AUTH_LOCKOUT_MAX_MS = 300_000L
        const val AUTH_FAILURE_TTL_MS = 10 * 60_000L
        const val MAX_TRACKED_AUTH_IPS = 64
        // Heartbeat contract: the viewer sends HEARTBEAT every 5s (ViewerClient
        // HEARTBEAT_INTERVAL); 30s tolerates ~6 missed beats across GC pauses and
        // Tailscale/LTE stalls. (Viewer read timeout is 20s vs the host 2s telemetry
        // cadence, so both directions stay well under their peer timeout.)
        const val CLIENT_READ_TIMEOUT_MS = 30_000
        // Byte offset of `flags` in WireCodec.encodeH264AccessUnit: width(4) + height(4).
        const val H264_FLAGS_OFFSET = 8
        const val WRITE_TIMEOUT_MS = 12_000L
        const val WRITE_TIMEOUT_NS = WRITE_TIMEOUT_MS * 1_000_000L
        const val WATCHDOG_INTERVAL_MS = 1_000L
        const val SOCKET_SEND_BUFFER_BYTES = 64 * 1024
        const val CONTROL_QUEUE_CAPACITY = 64
        const val H264_QUEUE_CAPACITY = 128
        const val AUDIO_QUEUE_CAPACITY = 16
        const val FORENSIC_QUEUE_CAPACITY = 2

        // Rebind backoff: jittered exponential, base 1s -> 2s -> 4s -> 8s -> 15s cap, +/-25% jitter.
        private const val REBIND_BASE_MS = 1_000L
        private const val REBIND_MAX_MS = 15_000L

        /** Jittered exponential backoff in ms for server-socket rebind attempts. */
        fun computeRebindBackoffMs(attempt: Int): Long {
            val base = when (attempt) {
                1 -> REBIND_BASE_MS
                2 -> 2_000L
                3 -> 4_000L
                4 -> 8_000L
                else -> REBIND_MAX_MS
            }
            val jitter = (base * ThreadLocalRandom.current().nextDouble(0.75, 1.25)).toLong()
            return (base + jitter).coerceAtLeast(500L).coerceAtMost(REBIND_MAX_MS)
        }

        /** Sleeps interruptibly; returns false if interrupted (break out of rebind loop). */
        fun sleepInterruptibly(ms: Long): Boolean {
            return try {
                Thread.sleep(ms)
                true
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                false
            }
        }
    }
}
