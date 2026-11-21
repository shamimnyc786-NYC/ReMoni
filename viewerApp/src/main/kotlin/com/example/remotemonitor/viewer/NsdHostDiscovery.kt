package com.example.remotemonitor.viewer

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import com.example.remotemonitor.protocol.DiscoveredHost
import com.example.remotemonitor.protocol.MonitorProtocol
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.net.Inet4Address
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

class NsdHostDiscovery(context: Context) {
    private val nsdManager = context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val executor = Executors.newSingleThreadExecutor()
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private val infoCallbacks = ConcurrentHashMap<String, NsdManager.ServiceInfoCallback>()

    // Legacy NsdManager.resolveService() (API < 34) allows only one concurrent resolution at a time.
    private val legacyResolveLock = Any()
    private val legacyResolveQueue = ArrayDeque<NsdServiceInfo>()
    private var legacyResolveInFlight = false
    private var discoveryGeneration = 0

    private val _hosts = MutableStateFlow<List<DiscoveredHost>>(emptyList())
    val hosts: StateFlow<List<DiscoveredHost>> = _hosts.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    fun startDiscovery(onEvent: (String) -> Unit) {
        stopDiscovery()
        val manager = nsdManager ?: run {
            onEvent("NSD unavailable on this device")
            return
        }
        val gen = synchronized(legacyResolveLock) { ++discoveryGeneration }
        _hosts.value = emptyList()

        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {
                _isScanning.value = true
                onEvent("Scanning LAN for RemoteMonitor hosts...")
            }

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                resolveServiceInfo(manager, serviceInfo, gen)
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                removeService(serviceInfo.serviceName)
            }

            override fun onDiscoveryStopped(serviceType: String) {
                _isScanning.value = false
            }

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                _isScanning.value = false
                onEvent("LAN discovery failed to start (code $errorCode)")
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                _isScanning.value = false
            }
        }

        discoveryListener = listener
        runCatching {
            manager.discoverServices(
                MonitorProtocol.NSD_SERVICE_TYPE,
                NsdManager.PROTOCOL_DNS_SD,
                listener,
            )
        }.onFailure { err ->
            discoveryListener = null
            _isScanning.value = false
            onEvent("LAN discovery error: ${err.message ?: "failed"}")
        }
    }

    private fun resolveServiceInfo(manager: NsdManager, serviceInfo: NsdServiceInfo, gen: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val key = serviceInfo.serviceName
            val existing = infoCallbacks.remove(key)
            if (existing != null) {
                runCatching { manager.unregisterServiceInfoCallback(existing) }
            }
            val callback = object : NsdManager.ServiceInfoCallback {
                override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) = Unit

                override fun onServiceUpdated(updated: NsdServiceInfo) {
                    val addr = updated.hostAddresses
                        .firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
                        ?: updated.hostAddresses.firstOrNull()
                    val ip = addr?.hostAddress ?: return
                    if (updated.port > 0) {
                        upsertHost(
                            DiscoveredHost(
                                serviceName = updated.serviceName,
                                hostAddress = ip,
                                port = updated.port,
                            ),
                        )
                    }
                }

                override fun onServiceLost() {
                    removeService(key)
                    val cb = infoCallbacks.remove(key)
                    if (cb != null) {
                        runCatching { manager.unregisterServiceInfoCallback(cb) }
                    }
                }

                override fun onServiceInfoCallbackUnregistered() = Unit
            }
            infoCallbacks[key] = callback
            runCatching {
                manager.registerServiceInfoCallback(serviceInfo, executor, callback)
            }
        } else {
            enqueueLegacyResolve(manager, serviceInfo, gen)
        }
    }

    private fun enqueueLegacyResolve(manager: NsdManager, serviceInfo: NsdServiceInfo, gen: Int) {
        val startNow = synchronized(legacyResolveLock) {
            if (gen != discoveryGeneration) return
            legacyResolveQueue.addLast(serviceInfo)
            if (!legacyResolveInFlight) {
                legacyResolveInFlight = true
                true
            } else {
                false
            }
        }
        if (startNow) {
            drainNextLegacyResolve(manager, gen)
        }
    }

    private fun drainNextLegacyResolve(manager: NsdManager, gen: Int) {
        val next = synchronized(legacyResolveLock) {
            // A stale generation must never clear a newer generation's in-flight flag.
            if (gen != discoveryGeneration) return
            if (legacyResolveQueue.isEmpty()) {
                legacyResolveInFlight = false
                return
            }
            legacyResolveQueue.removeFirst()
        }

        val listener = object : NsdManager.ResolveListener {
            override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                drainNextLegacyResolve(manager, gen)
            }

            override fun onServiceResolved(resolved: NsdServiceInfo) {
                if (synchronized(legacyResolveLock) { gen == discoveryGeneration }) {
                    @Suppress("DEPRECATION")
                    val ip = resolved.host?.hostAddress
                    if (ip != null && resolved.port > 0) {
                        upsertHost(
                            DiscoveredHost(
                                serviceName = resolved.serviceName,
                                hostAddress = ip,
                                port = resolved.port,
                            ),
                        )
                    }
                }
                drainNextLegacyResolve(manager, gen)
            }
        }

        val started = runCatching {
            @Suppress("DEPRECATION")
            manager.resolveService(next, listener)
            true
        }.getOrDefault(false)

        if (!started) {
            drainNextLegacyResolve(manager, gen)
        }
    }

    private fun upsertHost(host: DiscoveredHost) {
        _hosts.update { current ->
            val filtered = current.filterNot {
                it.serviceName == host.serviceName ||
                    (it.hostAddress == host.hostAddress && it.port == host.port)
            }
            filtered + host
        }
    }

    private fun removeService(serviceName: String) {
        _hosts.update { current -> current.filterNot { it.serviceName == serviceName } }
    }

    fun stopDiscovery() {
        synchronized(legacyResolveLock) {
            discoveryGeneration++
            legacyResolveQueue.clear()
            legacyResolveInFlight = false
        }
        val manager = nsdManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && manager != null) {
            infoCallbacks.values.forEach { cb ->
                runCatching { manager.unregisterServiceInfoCallback(cb) }
            }
            infoCallbacks.clear()
        }
        val listener = discoveryListener
        discoveryListener = null
        if (listener != null && manager != null) {
            runCatching { manager.stopServiceDiscovery(listener) }
        }
        _isScanning.value = false
    }
}
