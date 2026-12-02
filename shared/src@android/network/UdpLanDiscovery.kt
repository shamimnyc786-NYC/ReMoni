package com.shamim.remotemonitor.network

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.shamim.remotemonitor.protocol.DiscoveredHost
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress

object UdpDiscoveryConfig {
    const val DISCOVERY_PORT: Int = 8766
    const val PROBE_PREFIX: String = "RM_DISCOVER"
    const val ANNOUNCE_PREFIX: String = "RM_HOST"
}

class UdpHostAdvertiser(context: Context) {
    private val appContext = context.applicationContext
    private val stateLock = Any()
    private var generation = 0
    private var scope: CoroutineScope? = null
    private var socket: DatagramSocket? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    fun start(tcpPort: Int, onEvent: (String) -> Unit) {
        stop()
        val errorHandler = CoroutineExceptionHandler { _, t ->
            Log.w(TAG, "UDP advertiser error: ${t.message}")
        }
        val advScope = CoroutineScope(SupervisorJob() + errorHandler + Dispatchers.IO)
        val myGen = synchronized(stateLock) {
            scope = advScope
            ++generation
        }

        advScope.launch {
            val localLock = acquireMulticastLock()
            val stillActiveAfterLock = synchronized(stateLock) {
                if (generation == myGen && isActive) {
                    multicastLock = localLock
                    true
                } else {
                    false
                }
            }
            if (!stillActiveAfterLock) {
                releaseLockSafe(localLock)
                return@launch
            }

            var localSock: DatagramSocket? = null
            try {
                val sock = try {
                    DatagramSocket(null).apply {
                        reuseAddress = true
                        broadcast = true
                        bind(InetSocketAddress(UdpDiscoveryConfig.DISCOVERY_PORT))
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to bind UDP responder on ${UdpDiscoveryConfig.DISCOVERY_PORT}: ${e.message}")
                    runCatching {
                        DatagramSocket().apply { broadcast = true }
                    }.getOrNull()
                } ?: return@launch
                localSock = sock

                val registered = synchronized(stateLock) {
                    if (generation == myGen && isActive) {
                        socket = sock
                        true
                    } else {
                        false
                    }
                }
                if (!registered) return@launch

                val serviceName = "RemoteMonitor-${Build.MODEL}"
                val payloadBytes = "${UdpDiscoveryConfig.ANNOUNCE_PREFIX}|$serviceName|$tcpPort".encodeToByteArray()

                // Listener for direct viewer probe packets
                launch {
                    val buf = ByteArray(512)
                    while (isActive && !sock.isClosed) {
                        try {
                            val packet = DatagramPacket(buf, buf.size)
                            sock.receive(packet)
                            val text = packet.data.decodeToString(0, packet.length)
                            if (text.startsWith(UdpDiscoveryConfig.PROBE_PREFIX)) {
                                val reply = DatagramPacket(
                                    payloadBytes,
                                    payloadBytes.size,
                                    packet.address,
                                    packet.port,
                                )
                                sock.send(reply)
                            }
                        } catch (_: Exception) {
                            if (sock.isClosed) break
                        }
                    }
                }

                // Periodic LAN broadcast beacon with exponential backoff
                onEvent("UDP LAN beacon active on :${UdpDiscoveryConfig.DISCOVERY_PORT}")
                var beaconDelayMs = 2000L
                while (isActive && !sock.isClosed) {
                    sendBroadcast(sock, payloadBytes)
                    delay(beaconDelayMs)
                    beaconDelayMs = (beaconDelayMs * 2L).coerceAtMost(30_000L)
                }
            } finally {
                synchronized(stateLock) {
                    if (socket === localSock) socket = null
                    if (multicastLock === localLock) multicastLock = null
                }
                runCatching { localSock?.close() }
                releaseLockSafe(localLock)
            }
        }
    }

    private fun sendBroadcast(sock: DatagramSocket, payload: ByteArray) {
        val targets = buildSet {
            runCatching { add(InetAddress.getByName("255.255.255.255")) }
            runCatching { FrameSocket.getLocalInterfaceIps() }.getOrDefault(emptyList()).forEach { info ->
                info.broadcastAddress?.let { add(it) }
            }
        }
        for (target in targets) {
            runCatching {
                val packet = DatagramPacket(payload, payload.size, target, UdpDiscoveryConfig.DISCOVERY_PORT)
                sock.send(packet)
            }
        }
    }

    fun stop() {
        val (oldSock, oldScope, oldLock) = synchronized(stateLock) {
            generation++
            val s = socket
            val sc = scope
            val l = multicastLock
            socket = null
            scope = null
            multicastLock = null
            Triple(s, sc, l)
        }
        runCatching { oldSock?.close() }
        oldScope?.cancel()
        releaseLockSafe(oldLock)
    }

    private fun acquireMulticastLock(): WifiManager.MulticastLock? =
        runCatching {
            val wm = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            wm?.createMulticastLock("RemoteMonitorHostUdp")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }.getOrNull()

    private fun releaseLockSafe(lock: WifiManager.MulticastLock?) {
        runCatching {
            if (lock?.isHeld == true) lock.release()
        }
    }

    private companion object {
        const val TAG = "RemoteMonitorHost"
    }
}

class UdpHostScanner(context: Context) {
    private val appContext = context.applicationContext
    private val stateLock = Any()
    private var generation = 0
    private var scope: CoroutineScope? = null
    private var beaconSocket: DatagramSocket? = null
    private var probeSocket: DatagramSocket? = null
    private var scanJob: Job? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    fun start(onHostDiscovered: (DiscoveredHost) -> Unit) {
        stop()
        val errorHandler = CoroutineExceptionHandler { _, t ->
            Log.w(TAG, "UDP scanner error: ${t.message}")
        }
        val scanScope = CoroutineScope(SupervisorJob() + errorHandler + Dispatchers.IO)
        val myGen = synchronized(stateLock) {
            scope = scanScope
            ++generation
        }

        scanJob = scanScope.launch {
            val localLock = acquireMulticastLock()
            val activeAfterLock = synchronized(stateLock) {
                if (generation == myGen && isActive) {
                    multicastLock = localLock
                    true
                } else {
                    false
                }
            }
            if (!activeAfterLock) {
                releaseLockSafe(localLock)
                return@launch
            }

            try {
                // Socket 1: listen for periodic host beacons on 8766
                launch {
                    val sock = runCatching {
                        DatagramSocket(null).apply {
                            reuseAddress = true
                            broadcast = true
                            bind(InetSocketAddress(UdpDiscoveryConfig.DISCOVERY_PORT))
                        }
                    }.getOrNull() ?: return@launch
                    try {
                        val registered = synchronized(stateLock) {
                            if (generation == myGen && isActive) {
                                beaconSocket = sock
                                true
                            } else {
                                false
                            }
                        }
                        if (!registered) return@launch
                        listenLoop(sock, onHostDiscovered)
                    } finally {
                        synchronized(stateLock) {
                            if (beaconSocket === sock) beaconSocket = null
                        }
                        runCatching { sock.close() }
                    }
                }

                // Socket 2: send active probes from an ephemeral port and read unicast replies
                launch {
                    val sock = runCatching {
                        DatagramSocket().apply { broadcast = true }
                    }.getOrNull() ?: return@launch
                    try {
                        val registered = synchronized(stateLock) {
                            if (generation == myGen && isActive) {
                                probeSocket = sock
                                true
                            } else {
                                false
                            }
                        }
                        if (!registered) return@launch

                        launch { listenLoop(sock, onHostDiscovered) }

                        val probeBytes = UdpDiscoveryConfig.PROBE_PREFIX.encodeToByteArray()
                        var probeDelayMs = 2500L
                        while (isActive && !sock.isClosed) {
                            val targets = buildSet {
                                runCatching { add(InetAddress.getByName("255.255.255.255")) }
                                runCatching { FrameSocket.getLocalInterfaceIps() }.getOrDefault(emptyList()).forEach { info ->
                                    info.broadcastAddress?.let { add(it) }
                                }
                            }
                            for (target in targets) {
                                runCatching {
                                    sock.send(
                                        DatagramPacket(
                                            probeBytes,
                                            probeBytes.size,
                                            target,
                                            UdpDiscoveryConfig.DISCOVERY_PORT,
                                        ),
                                    )
                                }
                            }
                            delay(probeDelayMs)
                            probeDelayMs = (probeDelayMs * 2L).coerceAtMost(30_000L)
                        }
                    } finally {
                        synchronized(stateLock) {
                            if (probeSocket === sock) probeSocket = null
                        }
                        runCatching { sock.close() }
                    }
                }

                // Keep parent coroutine alive until cancelled so finally releases localLock on stop
                while (isActive) {
                    delay(10_000L)
                }
            } finally {
                synchronized(stateLock) {
                    if (multicastLock === localLock) multicastLock = null
                }
                releaseLockSafe(localLock)
            }
        }
    }

    private fun listenLoop(sock: DatagramSocket, onHostDiscovered: (DiscoveredHost) -> Unit) {
        val buf = ByteArray(512)
        var localIps = runCatching { FrameSocket.getLocalIpv4Addresses() }.getOrDefault(emptyList()).toSet()
        var lastIpRefreshMs = SystemClock.elapsedRealtime()
        while (!sock.isClosed) {
            try {
                val packet = DatagramPacket(buf, buf.size)
                sock.receive(packet)
                val now = SystemClock.elapsedRealtime()
                if (now - lastIpRefreshMs >= LOCAL_IP_REFRESH_INTERVAL_MS) {
                    localIps = runCatching { FrameSocket.getLocalIpv4Addresses() }.getOrDefault(emptyList()).toSet()
                    lastIpRefreshMs = now
                }
                val senderIp = packet.address?.hostAddress ?: continue
                if (senderIp in localIps) continue
                val text = packet.data.decodeToString(0, packet.length)
                if (text.startsWith("${UdpDiscoveryConfig.ANNOUNCE_PREFIX}|")) {
                    val parts = text.split('|')
                    if (parts.size >= 3) {
                        val name = parts[1].ifBlank { "RemoteMonitor Host" }
                        val port = parts[2].toIntOrNull() ?: continue
                        if (port in 1..65535) {
                            Log.i(TAG, "UDP discovered host $name at $senderIp:$port")
                            onHostDiscovered(
                                DiscoveredHost(
                                    serviceName = name,
                                    hostAddress = senderIp,
                                    port = port,
                                ),
                            )
                        }
                    }
                }
            } catch (_: Exception) {
                if (sock.isClosed) break
            }
        }
    }

    fun stop() {
        val oldJob: Job?
        val oldBeacon: DatagramSocket?
        val oldProbe: DatagramSocket?
        val oldScope: CoroutineScope?
        val oldLock: WifiManager.MulticastLock?
        synchronized(stateLock) {
            generation++
            oldJob = scanJob
            oldBeacon = beaconSocket
            oldProbe = probeSocket
            oldScope = scope
            oldLock = multicastLock
            scanJob = null
            beaconSocket = null
            probeSocket = null
            scope = null
            multicastLock = null
        }
        oldJob?.cancel()
        runCatching { oldBeacon?.close() }
        runCatching { oldProbe?.close() }
        oldScope?.cancel()
        releaseLockSafe(oldLock)
    }

    private fun acquireMulticastLock(): WifiManager.MulticastLock? =
        runCatching {
            val wm = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            wm?.createMulticastLock("RemoteMonitorViewerUdp")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }.getOrNull()

    private fun releaseLockSafe(lock: WifiManager.MulticastLock?) {
        runCatching {
            if (lock?.isHeld == true) lock.release()
        }
    }

    private companion object {
        const val TAG = "RemoteMonitorViewer"
        const val LOCAL_IP_REFRESH_INTERVAL_MS = 10_000L
    }
}
