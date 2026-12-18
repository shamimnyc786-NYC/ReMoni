package com.shamim.remotemonitor.viewer

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import com.shamim.remotemonitor.security.SecurePrefsCipher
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

class SavedHostStore(
    context: Context,
    private val fleet: FleetAddresses = FleetConfig.current,
) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE,
    )

    fun loadHosts(): List<SavedHost> {
        val stored = prefs.getString(KEY_HOSTS, null)
        if (stored.isNullOrBlank()) {
            val defaults = defaultHosts()
            saveHosts(defaults)
            return defaults
        }
        val (raw, needsMigration) = SecurePrefsCipher.open(appContext, stored, AAD_HOSTS)
        if (raw.isNullOrBlank()) {
            val fallback = defaultHosts()
            saveHosts(fallback)
            return fallback
        }
        val parsed = runCatching {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val host = obj.optString("host").trim()
                    val port = obj.optInt("port", 8765)
                    if ((host.isNotEmpty()) && (port in 1..65535)) {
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

        val legacyDefaults = legacyDefaultHosts(fleet)
        val filtered = parsed.filterNot { it.host in legacyDefaults }
        val finalHosts = if (filtered.isEmpty()) {
            defaultHosts()
        } else {
            filtered
        }
        if (finalHosts.size != parsed.size || needsMigration) {
            saveHosts(finalHosts)
        }
        return finalHosts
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

    fun clearHostPin(host: String, port: Int): List<SavedHost> {
        val cleanHost = host.trim()
        val existing = loadHosts()
        val updated = existing.map { item ->
            if (item.host == cleanHost && item.port == port) {
                item.copy(pairingPin = "")
            } else {
                item
            }
        }
        saveHosts(updated)
        return updated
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
        val payload = runCatching {
            SecurePrefsCipher.seal(appContext, array.toString(), AAD_HOSTS)
        }.onFailure { err ->
            Log.e(TAG, "Refusing to write unencrypted saved hosts: ${err.message}", err)
        }.getOrNull() ?: return
        prefs.edit(commit = true) { putString(KEY_HOSTS, payload) }
    }

    /** The configured sole host, or nothing when no host address is configured. */
    private fun defaultHosts(): List<SavedHost> = defaultSavedHosts(fleet, System.currentTimeMillis())

    private companion object {
        const val TAG = "SavedHostStore"
        const val PREFS_NAME = "remotemonitor_viewer_prefs"
        const val KEY_HOSTS = "saved_hosts_v1"
        const val AAD_HOSTS = "remotemonitor_viewer_saved_hosts_v1"
        const val KEY_AUTO_RECONNECT = "auto_reconnect"
        const val MAX_SAVED_HOSTS = 8
    }
}

internal fun defaultSavedHosts(fleet: FleetAddresses, nowMs: Long): List<SavedHost> =
    if (fleet.hasHostIp) {
        listOf(SavedHost(fleet.hostIp, 8765, "Galaxy A56 (Sole Host)", nowMs))
    } else {
        emptyList()
    }

/**
 * Saved entries replaced by the configured default. The MagicDNS name is only
 * dropped when a host IP is configured to take its place.
 */
internal fun legacyDefaultHosts(fleet: FleetAddresses): Set<String> = buildSet {
    add("127.0.0.1")
    if (fleet.emulatorIp.isNotEmpty()) add(fleet.emulatorIp)
    if (fleet.hasHostIp) add(FleetAddresses.PRIMARY_HOST_NAME)
}
