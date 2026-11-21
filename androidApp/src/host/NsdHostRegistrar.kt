package com.example.remotemonitor.host

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import com.example.remotemonitor.protocol.MonitorProtocol
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class NsdHostRegistrar(context: Context) {
    private val nsdManager = context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private var activeListener: NsdManager.RegistrationListener? = null

    private val _isRegistered = MutableStateFlow(false)
    val isRegistered: StateFlow<Boolean> = _isRegistered.asStateFlow()

    private val _registeredName = MutableStateFlow("")
    val registeredName: StateFlow<String> = _registeredName.asStateFlow()

    fun register(port: Int, onEvent: (String) -> Unit) {
        unregister()
        val manager = nsdManager ?: run {
            onEvent("NSD unavailable on this device")
            return
        }

        val info = NsdServiceInfo().apply {
            serviceName = "RemoteMonitor-${Build.MODEL}"
            serviceType = MonitorProtocol.NSD_SERVICE_TYPE
            this.port = port
        }

        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {
                _registeredName.value = serviceInfo.serviceName
                _isRegistered.value = true
                onEvent("Advertised on LAN as ${serviceInfo.serviceName} (:$port)")
            }

            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                _isRegistered.value = false
                onEvent("NSD registration failed (code $errorCode)")
            }

            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {
                _isRegistered.value = false
                _registeredName.value = ""
            }

            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                _isRegistered.value = false
            }
        }

        activeListener = listener
        runCatching {
            manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
        }.onFailure { err ->
            activeListener = null
            onEvent("NSD error: ${err.message ?: "failed"}")
        }
    }

    fun unregister() {
        val listener = activeListener ?: return
        activeListener = null
        runCatching { nsdManager?.unregisterService(listener) }
        _isRegistered.value = false
        _registeredName.value = ""
    }
}
