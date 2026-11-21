package com.example.remotemonitor.host

import android.util.Log
import com.example.remotemonitor.network.AuthHandshake
import com.example.remotemonitor.network.FrameSocket
import com.example.remotemonitor.network.WireFrame
import com.example.remotemonitor.protocol.FrameType
import com.example.remotemonitor.protocol.H264AccessUnit
import com.example.remotemonitor.protocol.MonitorProtocol
import com.example.remotemonitor.protocol.WireCodec
import com.example.remotemonitor.protocol.WireMessage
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
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

class HostServer(
    private val onClientConnected: (String) -> Unit,
    private val onClientDisconnected: (String) -> Unit,
    private val onCommandReceived: suspend (WireMessage.RemoteCommand) -> WireMessage.CommandAck,
    private val onInitialSnapshot: () -> WireMessage.TelemetrySnapshot?,
    private val pairingTokenProvider: () -> String = { "" },
) {
    private var scope: CoroutineScope? = null
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private var watchdogJob: Job? = null
    private val clients = CopyOnWriteArrayList<ClientSession>()
    private val startingOrRunning = AtomicBoolean(false)

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _listeningPort = MutableStateFlow(MonitorProtocol.DEFAULT_PORT)
    val listeningPort: StateFlow<Int> = _listeningPort.asStateFlow()

    private val _connectedClients = MutableStateFlow(0)
    val connectedClients: StateFlow<Int> = _connectedClients.asStateFlow()

    fun start(
        preferredPort: Int = MonitorProtocol.DEFAULT_PORT,
        onStarted: (Int) -> Unit = {},
        onError: (String) -> Unit = {},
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
                    if (startedAt != 0L && (now - startedAt) > WRITE_TIMEOUT_NS) {
                        Log.w(TAG, "Evicting stalled client ${client.remoteLabel} (write blocked > ${WRITE_TIMEOUT_MS}ms)")
                        removeBrokenClient(client)
                    }
                }
            }
        }

        acceptJob = serverScope.launch {
            val server = bindServerSocket(preferredPort)
            if (server == null) {
                startingOrRunning.set(false)
                _isRunning.value = false
                onError("Failed to bind server socket on port $preferredPort")
                watchdogJob?.cancel()
                watchdogJob = null
                scope?.cancel()
                scope = null
                return@launch
            }

            serverSocket = server
            val boundPort = server.localPort
            _listeningPort.value = boundPort
            _isRunning.value = true
            Log.i(TAG, "HostServer bound on 0.0.0.0:$boundPort")
            runCatching { onStarted(boundPort) }.onFailure { e ->
                Log.w(TAG, "onStarted callback failed: ${e.message}")
            }

            while (isActive && !server.isClosed) {
                val socket = try {
                    server.accept()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (!server.isClosed) {
                        Log.w(TAG, "accept() error: ${e.message}")
                    }
                    break
                }
                runCatching {
                    socket.tcpNoDelay = true
                    socket.keepAlive = true
                    // Cap OS TCP send buffer to 64 KB so low-priority forensic chunks cannot
                    // accumulate multi-second kernel bufferbloat on constrained Cellular LTE uplinks.
                    socket.sendBufferSize = SOCKET_SEND_BUFFER_BYTES
                    socket.soTimeout = AUTH_TIMEOUT_MS
                }
                val session = try {
                    ClientSession(socket)
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to create session for ${socket.inetAddress}: ${e.message}")
                    runCatching { socket.close() }
                    // One bad socket must not kill the accept loop for all future viewers.
                    continue
                }
                launch {
                    handleClient(session)
                }
            }
        }
    }

    private suspend fun bindServerSocket(preferredPort: Int): ServerSocket? {
        repeat(3) { attempt ->
            try {
                return ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(preferredPort))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Bind attempt ${attempt + 1} on :$preferredPort failed: ${e.message}")
                if (attempt < 2) delay(250L)
            }
        }
        return runCatching {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(0))
            }
        }.onFailure { e ->
            Log.e(TAG, "Ephemeral ServerSocket bind failed", e)
        }.getOrNull()
    }

    private fun authenticateClient(session: ClientSession, expectedToken: String): Boolean {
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
                        WireMessage.AuthResult(false, "Authentication required"),
                    )
                    return false
                }
                val decoded = runCatching { WireCodec.decodeMessage(frame.payload) }.getOrNull()
                if (decoded !is WireMessage.AuthResponse) {
                    FrameSocket.writeMessage(
                        session.output,
                        WireMessage.AuthResult(false, "Expected pairing code authentication"),
                    )
                    return false
                }
                val valid = AuthHandshake.verifyHmacHex(expectedToken, nonce, decoded.hmacHex)
                if (!valid) {
                    Log.w(TAG, "Rejected unauthenticated client ${session.remoteLabel}")
                    FrameSocket.writeMessage(
                        session.output,
                        WireMessage.AuthResult(false, "Invalid pairing PIN"),
                    )
                    return false
                }
                FrameSocket.writeMessage(
                    session.output,
                    WireMessage.AuthResult(true, "Authenticated"),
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
                val frame = try {
                    FrameSocket.readFrame(session.input)
                } catch (_: SocketTimeoutException) {
                    Log.w(TAG, "Client ${session.remoteLabel} timed out (no heartbeat for ${CLIENT_READ_TIMEOUT_MS}ms)")
                    break
                } ?: break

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
                    }
                    FrameType.CAMERA_JPEG,
                    FrameType.CAMERA_H264,
                    FrameType.SCREEN_JPEG,
                    FrameType.AUDIO_PCM,
                    FrameType.FORENSIC_CHUNK,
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

                session.writeStartedAtNs = System.nanoTime()
                try {
                    FrameSocket.writeFrame(session.output, nextFrame.type, nextFrame.payload)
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
     * congestion. If a client's H.264 buffer fills up, P-frames are skipped until the next IDR
     * keyframe or SPS/PPS config packet arrives, which flushes stale frames and resumes cleanly.
     */
    private fun enqueueH264Frame(client: ClientSession, frame: WireFrame) {
        // WireCodec.encodeH264AccessUnit layout: width(4) + height(4) + flags(1)
        val flags = if (frame.payload.size > H264_FLAGS_OFFSET) {
            frame.payload[H264_FLAGS_OFFSET].toInt() and 0xFF
        } else {
            0
        }
        val isKeyOrConfig =
            (flags and (H264AccessUnit.FLAG_KEY_FRAME or H264AccessUnit.FLAG_CODEC_CONFIG)) != 0
        if (isKeyOrConfig) {
            // Drain stale queued P-frames before queuing a fresh keyframe/config
            if ((flags and H264AccessUnit.FLAG_KEY_FRAME) != 0) {
                while (client.h264Channel.tryReceive().isSuccess) {
                    // discard stale pre-keyframe frames
                }
            }
            client.waitForH264KeyFrame = false
            client.h264Channel.trySend(frame)
            return
        }
        if (client.waitForH264KeyFrame) return
        if (!client.h264Channel.trySend(frame).isSuccess) {
            client.waitForH264KeyFrame = true
        }
    }

    fun broadcastAudioFrame(pcmBytes: ByteArray) {
        if (clients.isEmpty()) return
        val frame = WireFrame(FrameType.AUDIO_PCM, pcmBytes)
        for (client in clients) {
            val result = client.audioChannel.trySend(frame)
            if (result.isClosed) {
                removeBrokenClient(client)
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
            }.getOrDefault(false)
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
        var writerJob: Job? = null

        @Volatile
        var writeStartedAtNs: Long = 0L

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
            runCatching { socket.close() }
        }
    }

    private companion object {
        const val TAG = "RemoteMonitorHost"
        const val AUTH_TIMEOUT_MS = 12_000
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
        const val H264_QUEUE_CAPACITY = 8
        const val AUDIO_QUEUE_CAPACITY = 16
        const val FORENSIC_QUEUE_CAPACITY = 2
    }
}
