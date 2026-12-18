package com.shamim.remotemonitor.viewer

/**
 * Device addresses for the owner's fleet.
 *
 * The values are never committed. They are compiled in from `local.properties`
 * (`fleet.hostIp`, `fleet.viewerIp`, `fleet.emulatorIp`) or the matching
 * `REMONI_*_IP` environment variables; see docs/DEVICE_CONFIG.md. Every field
 * is blank when unconfigured, and callers must treat blank as "not known".
 */
data class FleetAddresses(
    val hostIp: String = "",
    val viewerIp: String = "",
    val emulatorIp: String = "",
) {
    val hasHostIp: Boolean get() = hostIp.isNotEmpty()

    /** True for the MagicDNS name of the sole host or its configured IP. */
    fun isPrimaryHost(host: String?): Boolean {
        val h = host?.trim()?.lowercase().orEmpty()
        if (h.isEmpty()) return false
        return h == PRIMARY_HOST_NAME ||
            h == "$PRIMARY_HOST_NAME.tailscale.net" ||
            (hasHostIp && h == hostIp.lowercase())
    }

    companion object {
        const val PRIMARY_HOST_NAME = "android-device"
        val EMPTY = FleetAddresses()
    }
}

object FleetConfig {
    val current: FleetAddresses by lazy {
        FleetAddresses(
            hostIp = BuildConfig.FLEET_HOST_IP.trim(),
            viewerIp = BuildConfig.FLEET_VIEWER_IP.trim(),
            emulatorIp = BuildConfig.FLEET_EMULATOR_IP.trim(),
        )
    }
}
