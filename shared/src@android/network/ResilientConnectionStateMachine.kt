package com.shamim.remotemonitor.network

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.math.min
import kotlin.time.Duration.Companion.milliseconds
import kotlin.math.roundToLong
import kotlin.random.Random

enum class EndpointTier {
    TAILSCALE_PRIMARY,
    LAN_FALLBACK,
    EMULATOR_BRIDGE,
    SECONDARY_RELAY,
}

data class PeerEndpoint(
    val host: String,
    val port: Int = 8765,
    val tier: EndpointTier,
    val connectTimeoutMs: Int = when (tier) {
        EndpointTier.TAILSCALE_PRIMARY -> 8000
        EndpointTier.LAN_FALLBACK -> 2500
        EndpointTier.EMULATOR_BRIDGE -> 2000
        EndpointTier.SECONDARY_RELAY -> 5000
    },
) {
    val label: String get() = "$host:$port"
}

enum class TransportDisplayMode(val displayLabel: String) {
    TAILSCALE_DIRECT("Tailscale Direct"),
    TAILSCALE_VPN_DERP("Tailscale DERP/VPN"),
    LAN_FALLBACK("LAN Fallback"),
    OFFLINE("Offline"),
}

sealed interface ConnectionState {
    data object Disconnected : ConnectionState
    data class ProbingPrimary(val endpoint: PeerEndpoint) : ConnectionState
    data class ConnectedTailscale(val endpoint: PeerEndpoint, val rttMs: Long) : ConnectionState
    data class FallbackActive(val endpoint: PeerEndpoint, val rttMs: Long) : ConnectionState
    data class Reconnecting(val attempt: Int, val backoffMs: Long, val reason: String) : ConnectionState
}

data class TransportTelemetry(
    val state: ConnectionState = ConnectionState.Disconnected,
    val mode: TransportDisplayMode = TransportDisplayMode.OFFLINE,
    val activePeerIp: String = "None",
    val rttMs: Long? = null,
    val lastDisconnectReason: String = "None",
    val consecutiveFailures: Int = 0,
    val updatedAtMs: Long = System.currentTimeMillis(),
)

interface PeerTransportAdapter {
    /**
     * Opens a resilient TCP socket (SO_KEEPALIVE, TCP_NODELAY, explicit timeouts)
     * and returns the initial handshake RTT in milliseconds, or throws IOException.
     */
    suspend fun connect(endpoint: PeerEndpoint): Long

    /**
     * Executes a lightweight application-level ping/pong heartbeat over the active socket.
     * Returns round-trip latency in ms, or throws IOException on timeout/half-open drop.
     */
    suspend fun ping(): Long

    /**
     * Closes the active socket cleanly without throwing.
     */
    suspend fun close()
}

/**
 * Default TCP socket adapter with SO_KEEPALIVE, explicit connect/read timeouts,
 * and single-byte/line ping-pong health verification.
 */
@Suppress("unused")
class ResilientTcpTransportAdapter(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val readTimeoutMs: Int = 20_000,
) : PeerTransportAdapter {

    @Volatile
    private var activeSocket: Socket? = null

    override suspend fun connect(endpoint: PeerEndpoint): Long = withContext(ioDispatcher) {
        closeInternal()
        val startNs = System.nanoTime()
        val socket = Socket().apply {
            keepAlive = true
            tcpNoDelay = true
            soTimeout = readTimeoutMs
            reuseAddress = true
        }
        try {
            socket.connect(InetSocketAddress(endpoint.host, endpoint.port), endpoint.connectTimeoutMs)
            activeSocket = socket
            ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
        } catch (t: Throwable) {
            runCatching { socket.close() }
            (t as? CancellationException)?.let { throw it }
            throw IOException("Connect failed to ${endpoint.label}: ${t.message}", t)
        }
    }

    override suspend fun ping(): Long = withContext(ioDispatcher) {
        val sock = activeSocket ?: throw IOException("Socket is not connected")
        if (sock.isClosed || !sock.isConnected) throw IOException("Socket closed")
        val startNs = System.nanoTime()
        try {
            // Lightweight application-level ping frame; host replies with PONG\n
            val out = sock.getOutputStream()
            out.write("PING\n".toByteArray(Charsets.UTF_8))
            out.flush()

            val reader = sock.getInputStream().bufferedReader(Charsets.UTF_8)
            val line = reader.readLine() ?: throw IOException("EOF on heartbeat (half-open socket)")
            if (!line.startsWith("PONG", ignoreCase = true)) {
                // Accept any valid frame as liveness if multiplexed
                if (line.isBlank()) throw IOException("Empty heartbeat response")
            }
            ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
        } catch (t: Throwable) {
            (t as? CancellationException)?.let { throw it }
            closeInternal()
            throw IOException("Heartbeat failed: ${t.message}", t)
        }
    }

    override suspend fun close() = withContext(NonCancellable + ioDispatcher) {
        closeInternal()
    }

    private fun closeInternal() {
        val s = activeSocket
        activeSocket = null
        if (s != null) {
            runCatching { s.close() }
        }
    }
}

/**
 * Deterministic fallback & reconnection state machine with:
 * - Ordered endpoint priority (Tailscale -> LAN -> Emulator -> Secondary Relay)
 * - Bounded exponential backoff with jitter (1s -> 2s -> 4s -> 8s -> max 30s)
 * - Instant backoff reset + fast-path probe on NetworkCallback availability/capability changes
 * - 15-second keepalive heartbeat with RTT telemetry
 */
class ResilientConnectionStateMachine(
    private val transportAdapter: PeerTransportAdapter,
    private val endpointsProvider: () -> List<PeerEndpoint>,
    private val networkEvents: Flow<NetworkChangeEvent>,
    private val transportSnapshotProvider: () -> TransportSnapshot,
    private val heartbeatIntervalMs: Long = 15_000L,
    private val baseBackoffMs: Long = 1_000L,
    private val maxBackoffMs: Long = 30_000L,
    private val jitterFraction: Double = 0.15,
    private val random: Random = Random.Default,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val _telemetry = MutableStateFlow(TransportTelemetry())
    val telemetry: StateFlow<TransportTelemetry> = _telemetry.asStateFlow()

    private val fastPathTrigger = Channel<String>(capacity = Channel.CONFLATED)
    private var supervisorJob: Job? = null

    fun start(scope: CoroutineScope) {
        if (supervisorJob?.isActive == true) return
        supervisorJob = scope.launch(dispatcher) {
            val eventCollector = launch {
                networkEvents.collect { (reason) ->
                    if (reason.contains("available") || reason.contains("capabilities_changed")) {
                        fastPathTrigger.trySend(reason)
                    }
                }
            }
            try {
                runConnectionLoop()
            } finally {
                eventCollector.cancel()
                withContext(NonCancellable) {
                    transportAdapter.close()
                    _telemetry.update {
                        it.copy(
                            state = ConnectionState.Disconnected,
                            mode = TransportDisplayMode.OFFLINE,
                            activePeerIp = "None",
                            rttMs = null,
                            updatedAtMs = System.currentTimeMillis(),
                        )
                    }
                }
            }
        }
    }

    fun stop() {
        supervisorJob?.cancel()
        supervisorJob = null
    }

    @Suppress("unused")
    fun triggerImmediateProbe(reason: String = "manual_probe") {
        fastPathTrigger.trySend(reason)
    }

    private suspend fun runConnectionLoop() {
        var attempt = 0
        while (currentCoroutineContext().isActive) {
            val orderedEndpoints = buildOrderedEndpoints(endpointsProvider(), transportSnapshotProvider())
            var connectedEndpoint: PeerEndpoint? = null
            var initialRttMs = 0L
            var lastError = "No reachable endpoints"

            for (ep in orderedEndpoints) {
                currentCoroutineContext().ensureActive()
                updateState(
                    state = ConnectionState.ProbingPrimary(ep),
                    mode = TransportDisplayMode.OFFLINE,
                    peerIp = ep.host,
                    rttMs = null,
                    reason = _telemetry.value.lastDisconnectReason,
                    failures = attempt,
                )
                try {
                    initialRttMs = transportAdapter.connect(ep)
                    connectedEndpoint = ep
                    break
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    lastError = "${ep.label}: ${e.message ?: e::class.java.simpleName}"
                }
            }

            if (connectedEndpoint != null) {
                attempt = 0
                val isTailscale = connectedEndpoint.tier == EndpointTier.TAILSCALE_PRIMARY
                val mode = resolveDisplayMode(connectedEndpoint, initialRttMs)
                val activeState = if (isTailscale) {
                    ConnectionState.ConnectedTailscale(connectedEndpoint, initialRttMs)
                } else {
                    ConnectionState.FallbackActive(connectedEndpoint, initialRttMs)
                }
                updateState(
                    state = activeState,
                    mode = mode,
                    peerIp = connectedEndpoint.label,
                    rttMs = initialRttMs,
                    reason = "None",
                    failures = 0,
                )

                val disconnectReason = runHeartbeatLoop(connectedEndpoint)
                transportAdapter.close()
                lastError = disconnectReason
                // If network just recovered while on fallback, fast-path back to primary Tailscale
                if (disconnectReason == "tailscale_recovered_reprobe") {
                    attempt = 0
                    continue
                }
            }

            attempt++
            val backoffMs = computeBackoffMs(attempt)
            updateState(
                state = ConnectionState.Reconnecting(attempt = attempt, backoffMs = backoffMs, reason = lastError),
                mode = TransportDisplayMode.OFFLINE,
                peerIp = "None",
                rttMs = null,
                reason = lastError,
                failures = attempt,
            )

            // Wait for backoff duration OR immediately wake & reset backoff on NetworkCallback fast-path
            val wokeEarly = waitBackoffOrFastPath(backoffMs)
            if (wokeEarly) {
                attempt = 0
            }
        }
    }

    private suspend fun runHeartbeatLoop(endpoint: PeerEndpoint): String {
        while (currentCoroutineContext().isActive) {
            val wokeByNetwork = waitBackoffOrFastPath(heartbeatIntervalMs)
            if (wokeByNetwork && (endpoint.tier != EndpointTier.LAN_FALLBACK)) {
                if (transportSnapshotProvider().isTailscaleReady) {
                    return "tailscale_recovered_reprobe"
                }
            }
            try {
                val rtt = transportAdapter.ping()
                val mode = resolveDisplayMode(endpoint, rtt)
                val updatedState = if (endpoint.tier == EndpointTier.TAILSCALE_PRIMARY) {
                    ConnectionState.ConnectedTailscale(endpoint, rtt)
                } else {
                    ConnectionState.FallbackActive(endpoint, rtt)
                }
                updateState(
                    state = updatedState,
                    mode = mode,
                    peerIp = endpoint.label,
                    rttMs = rtt,
                    reason = "None",
                    failures = 0,
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                return "Heartbeat timeout/drop (${e.message ?: "IO error"})"
            }
        }
        return "Cancelled"
    }

    private suspend fun waitBackoffOrFastPath(durationMs: Long): Boolean {
        val timerJob = CoroutineScope(currentCoroutineContext() + Job(currentCoroutineContext()[Job])).launch {
            delay(durationMs.milliseconds)
        }
        return try {
            select {
                fastPathTrigger.onReceive {
                    true
                }
                timerJob.onJoin {
                    false
                }
            }
        } finally {
            timerJob.cancel()
        }
    }

    fun computeBackoffMs(attempt: Int): Long {
        val shift = (attempt - 1).coerceIn(0, 10)
        val raw = min(baseBackoffMs * (1L shl shift), maxBackoffMs)
        if (jitterFraction <= 0.0) return raw
        val delta = (raw * jitterFraction).roundToLong()
        val jittered = raw + random.nextLong(-delta, delta + 1)
        return jittered.coerceIn(baseBackoffMs, maxBackoffMs)
    }

    private fun resolveDisplayMode(endpoint: PeerEndpoint, rttMs: Long): TransportDisplayMode {
        return when (endpoint.tier) {
            EndpointTier.TAILSCALE_PRIMARY ->
                if (rttMs <= 80L) TransportDisplayMode.TAILSCALE_DIRECT else TransportDisplayMode.TAILSCALE_VPN_DERP
            EndpointTier.LAN_FALLBACK, EndpointTier.EMULATOR_BRIDGE, EndpointTier.SECONDARY_RELAY ->
                TransportDisplayMode.LAN_FALLBACK
        }
    }

    private fun updateState(
        state: ConnectionState,
        mode: TransportDisplayMode,
        peerIp: String,
        rttMs: Long?,
        reason: String,
        failures: Int,
    ) {
        _telemetry.value = TransportTelemetry(
            state = state,
            mode = mode,
            activePeerIp = peerIp,
            rttMs = rttMs,
            lastDisconnectReason = reason,
            consecutiveFailures = failures,
            updatedAtMs = System.currentTimeMillis(),
        )
    }

    companion object {
        val DEFAULT_ENDPOINTS: List<PeerEndpoint> = listOf(
            PeerEndpoint(host = "100.83.234.40", port = 8765, tier = EndpointTier.TAILSCALE_PRIMARY),
            PeerEndpoint(host = "100.80.120.118", port = 8765, tier = EndpointTier.TAILSCALE_PRIMARY),
            PeerEndpoint(host = "192.168.1.242", port = 8765, tier = EndpointTier.LAN_FALLBACK),
            PeerEndpoint(host = "10.0.2.2", port = 8765, tier = EndpointTier.EMULATOR_BRIDGE),
        )

        fun buildOrderedEndpoints(
            configured: List<PeerEndpoint>,
            snapshot: TransportSnapshot,
        ): List<PeerEndpoint> {
            val base = configured.ifEmpty { DEFAULT_ENDPOINTS }
            val tailscale = base.filter { (_, _, tier) -> tier == EndpointTier.TAILSCALE_PRIMARY }
            val lan = base.filter { (_, _, tier) -> tier == EndpointTier.LAN_FALLBACK }
            val emu = base.filter { (_, _, tier) -> tier == EndpointTier.EMULATOR_BRIDGE }
            val relay = base.filter { (_, _, tier) -> tier == EndpointTier.SECONDARY_RELAY }
            return if (snapshot.isTailscaleReady) {
                tailscale + lan + emu + relay
            } else {
                // When TRANSPORT_VPN is down, try LAN/bridge first, then Tailscale/relay
                lan + emu + tailscale + relay
            }
        }
    }
}
