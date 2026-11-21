package com.example.remotemonitor.viewer

import android.content.Context
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject

data class SavedHost(
    val host: String,
    val port: Int,
    val label: String = "",
    val lastConnectedMs: Long = 0L,
    val pairingPin: String = "",
) {
    val displayTitle: String
        get() = label.ifBlank { host }

    val addressText: String
        get() = "$host:$port"
}

class SavedHostStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE,
    )

    fun loadHosts(): List<SavedHost> {
        val raw = prefs.getString(KEY_HOSTS, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val host = obj.optString("host").trim()
                    val port = obj.optInt("port", 8765)
                    if (host.isNotEmpty() && port in 1..65535) {
                        add(
                            SavedHost(
                                host = host,
                                port = port,
                                label = obj.optString("label", "").trim(),
                                lastConnectedMs = obj.optLong("lastConnectedMs", 0L),
                                pairingPin = obj.optString("pairingPin", "").trim(),
                            ),
                        )
                    }
                }
            }.sortedByDescending { it.lastConnectedMs }
        }.getOrDefault(emptyList())
    }

    fun recordHost(
        host: String,
        port: Int,
        label: String = "",
        pairingPin: String = "",
    ): List<SavedHost> {
        val cleanHost = host.trim()
        if (cleanHost.isEmpty() || port !in 1..65535) return loadHosts()
        val existing = loadHosts()
        val previous = existing.firstOrNull { it.host == cleanHost && it.port == port }
        val resolvedLabel = label.trim().ifBlank { previous?.label.orEmpty() }
        val resolvedPin = pairingPin.trim().ifBlank { previous?.pairingPin.orEmpty() }
        val updatedEntry = SavedHost(
            host = cleanHost,
            port = port,
            label = resolvedLabel,
            lastConnectedMs = System.currentTimeMillis(),
            pairingPin = resolvedPin,
        )
        val merged = (listOf(updatedEntry) + existing.filterNot {
            it.host == cleanHost && it.port == port
        }).take(MAX_SAVED_HOSTS)
        saveHosts(merged)
        return merged
    }

    fun removeHost(host: String, port: Int): List<SavedHost> {
        val updated = loadHosts().filterNot { it.host == host && it.port == port }
        saveHosts(updated)
        return updated
    }

    fun isAutoReconnectEnabled(): Boolean = prefs.getBoolean(KEY_AUTO_RECONNECT, true)

    fun setAutoReconnectEnabled(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_AUTO_RECONNECT, enabled) }
    }

    private fun saveHosts(hosts: List<SavedHost>) {
        val array = JSONArray()
        hosts.forEach { item ->
            array.put(
                JSONObject().apply {
                    put("host", item.host)
                    put("port", item.port)
                    put("label", item.label)
                    put("lastConnectedMs", item.lastConnectedMs)
                    put("pairingPin", item.pairingPin)
                },
            )
        }
        prefs.edit { putString(KEY_HOSTS, array.toString()) }
    }

    private companion object {
        const val PREFS_NAME = "remotemonitor_viewer_prefs"
        const val KEY_HOSTS = "saved_hosts_v1"
        const val KEY_AUTO_RECONNECT = "auto_reconnect"
        const val MAX_SAVED_HOSTS = 8
    }
}
