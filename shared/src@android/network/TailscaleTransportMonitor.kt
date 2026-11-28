package com.shamim.remotemonitor.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.concurrent.atomic.AtomicBoolean

data class TransportSnapshot(
    val hasActiveVpn: Boolean = false,
    val tailscaleIpv4: String? = null,
    val tailscaleInterfaceName: String? = null,
    val lanIpv4: String? = null,
    val hasWifi: Boolean = false,
    val hasCellular: Boolean = false,
    val hasValidatedInternet: Boolean = false,
    val updatedAtMs: Long = System.currentTimeMillis()
) {
    val isTailscaleReady: Boolean
        get() = hasActiveVpn && !tailscaleIpv4.isNullOrBlank()
}

data class NetworkChangeEvent(
    val reason: String,
    val snapshot: TransportSnapshot,
    val timestampMs: Long = System.currentTimeMillis()
)

/**
 * Observes Android ConnectivityManager for active Tailscale VPN tunnels
 * (TRANSPORT_VPN + 100.64.0.0/10 CGNAT IPv4 on tailscale0/tun0) as well as
 * Wi-Fi/Cellular handoffs. Thread-safe and lifecycle-aware.
 */
class TailscaleTransportMonitor(context: Context) {

    private val appContext = context.applicationContext
    private val connectivityManager =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    private val started = AtomicBoolean(false)

    private val _snapshot = MutableStateFlow(scanCurrentTransport())
    val snapshot: StateFlow<TransportSnapshot> = _snapshot.asStateFlow()

    private val _networkEvents = MutableSharedFlow<NetworkChangeEvent>(
        replay = 0,
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val networkEvents: SharedFlow<NetworkChangeEvent> = _networkEvents.asSharedFlow()

    private val vpnCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            refreshAndEmit("vpn_available")
        }

        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            refreshAndEmit("vpn_capabilities_changed")
        }

        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            refreshAndEmit("vpn_link_properties_changed")
        }

        override fun onLost(network: Network) {
            refreshAndEmit("vpn_lost")
        }
    }

    private val defaultCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            refreshAndEmit("default_network_available")
        }

        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            refreshAndEmit("default_capabilities_changed")
        }

        override fun onLost(network: Network) {
            refreshAndEmit("default_network_lost")
        }
    }

    @Suppress("MissingPermission")
    fun start() {
        if (!started.compareAndSet(false, true)) return
        val vpnRequest = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        try {
            connectivityManager.registerNetworkCallback(vpnRequest, vpnCallback)
            connectivityManager.registerDefaultNetworkCallback(defaultCallback)
        } catch (_: SecurityException) {
            started.set(false)
        }
        refreshAndEmit("monitor_started")
    }

    fun stop() {
        if (!started.compareAndSet(true, false)) return
        runCatching { connectivityManager.unregisterNetworkCallback(vpnCallback) }
        runCatching { connectivityManager.unregisterNetworkCallback(defaultCallback) }
    }

    fun refreshNow(reason: String = "manual_refresh"): TransportSnapshot {
        val next = scanCurrentTransport()
        _snapshot.value = next
        _networkEvents.tryEmit(NetworkChangeEvent(reason = reason, snapshot = next))
        return next
    }

    private fun refreshAndEmit(reason: String) {
        val next = scanCurrentTransport()
        _snapshot.value = next
        _networkEvents.tryEmit(NetworkChangeEvent(reason = reason, snapshot = next))
    }

    @Suppress("MissingPermission")
    private fun scanCurrentTransport(): TransportSnapshot {
        var hasVpn = false
        var hasWifi = false
        var hasCell = false
        var hasValidated = false
        var tsIpFromCm: String? = null
        var tsIfaceFromCm: String? = null

        runCatching {
            @Suppress("DEPRECATION")
            val networks = connectivityManager.allNetworks
            for (net in networks) {
                val caps = connectivityManager.getNetworkCapabilities(net) ?: continue
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                    hasVpn = true
                    val lp = connectivityManager.getLinkProperties(net)
                    if (lp != null) {
                        val cgnat = lp.linkAddresses
                            .mapNotNull { it.address as? Inet4Address }
                            .firstOrNull { isTailscaleCgnat(it) }
                        if (cgnat != null) {
                            tsIpFromCm = cgnat.hostAddress
                            tsIfaceFromCm = lp.interfaceName
                        }
                    }
                }
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) hasWifi = true
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) hasCell = true
                if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) hasValidated = true
            }
        }

        val (tsIpNic, tsIfaceNic, lanIp) = scanNetworkInterfaces()
        val resolvedTsIp = tsIpFromCm ?: tsIpNic
        val resolvedTsIface = tsIfaceFromCm ?: tsIfaceNic

        return TransportSnapshot(
            hasActiveVpn = hasVpn || !resolvedTsIp.isNullOrBlank(),
            tailscaleIpv4 = resolvedTsIp,
            tailscaleInterfaceName = resolvedTsIface,
            lanIpv4 = lanIp,
            hasWifi = hasWifi,
            hasCellular = hasCell,
            hasValidatedInternet = hasValidated,
            updatedAtMs = System.currentTimeMillis()
        )
    }

    private fun scanNetworkInterfaces(): Triple<String?, String?, String?> {
        var tsIp: String? = null
        var tsName: String? = null
        var lanIp: String? = null

        runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            for (nic in ifaces) {
                if (!nic.isUp || nic.isLoopback) continue
                val name = nic.name.orEmpty()
                for (addr in nic.inetAddresses.toList()) {
                    if (addr !is Inet4Address || addr.isLoopbackAddress) continue
                    val host = addr.hostAddress ?: continue
                    if (isTailscaleCgnat(addr) && (name.startsWith("tun") || name.startsWith("tailscale") || tsIp == null)) {
                        tsIp = host
                        tsName = name
                    } else if (addr.isSiteLocalAddress && lanIp == null) {
                        lanIp = host
                    }
                }
            }
        }
        return Triple(tsIp, tsName, lanIp)
    }

    companion object {
        /**
         * Returns true when IPv4 address falls inside Tailscale's 100.64.0.0/10 CGNAT range
         * (100.64.0.0 - 100.127.255.255).
         */
        fun isTailscaleCgnat(address: Inet4Address): Boolean {
            val bytes = address.address
            if (bytes.size != 4) return false
            val firstOctet = bytes[0].toInt() and 0xFF
            val secondOctet = bytes[1].toInt() and 0xFF
            return firstOctet == 100 && (secondOctet in 64..127)
        }
    }
}
