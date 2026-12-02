package com.shamim.remotemonitor.host

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Stub NSD host registrar for compilation. */
class NsdHostRegistrar(private val context: Context) {
    private val _isRegistered = MutableStateFlow(false)
    val isRegistered: StateFlow<Boolean> = _isRegistered.asStateFlow()

    private val _registeredName = MutableStateFlow("")
    val registeredName: StateFlow<String> = _registeredName.asStateFlow()

    fun register(port: Int, callback: (String) -> Unit) {
        _isRegistered.value = true
        _registeredName.value = "RemoteMonitor-$port"
    }

    fun unregister() {
        _isRegistered.value = false
        _registeredName.value = ""
    }
}
