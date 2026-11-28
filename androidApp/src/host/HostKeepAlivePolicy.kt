package com.shamim.remotemonitor.host

/**
 * Pure policy helpers for KonnectedHost Device Admin & Accessibility Stay-Alive persistence.
 * Kept free of Android framework state so every edge case is unit-testable on the JVM.
 */
object HostKeepAlivePolicy {

    const val WATCHDOG_INTERVAL_MS: Long = 30_000L
    const val WATCHDOG_JITTER_MAX_MS: Long = 3_000L
    const val EVENT_REVIVE_COOLDOWN_MS: Long = 15_000L

    enum class ReviveAction {
        NONE,
        START_SERVICE,
        RESTART_SERVER,
    }

    /**
     * Parses `Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES` (colon-separated component names)
     * and checks whether the target service is present in either full (`pkg/pkg.Cls`) or
     * shortened (`pkg/.Cls`) flattened form.
     */
    fun isAccessibilityServiceEnabledInSetting(
        enabledServicesSetting: String?,
        packageName: String,
        serviceClassName: String,
    ): Boolean {
        if (enabledServicesSetting.isNullOrBlank() || packageName.isBlank() || serviceClassName.isBlank()) {
            return false
        }
        val normalizedFull = "$packageName/$serviceClassName"
        val normalizedShort = if (serviceClassName.startsWith("$packageName.")) {
            "$packageName/${serviceClassName.removePrefix(packageName)}"
        } else {
            null
        }
        return enabledServicesSetting
            .split(':')
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .any { entry ->
                ((entry.equals(normalizedFull, ignoreCase = false)) ||
                    ((normalizedShort != null) && (entry.equals(normalizedShort, ignoreCase = false))))
            }
    }

    /**
     * Safely merges service target (`$packageName/$serviceClassName`) into an existing `enabled_accessibility_services`
     * string without removing or duplicating any other enabled services.
     */
    fun appendAccessibilityService(
        existingSetting: String?,
        packageName: String,
        serviceClassName: String,
    ): String {
        val target = "$packageName/$serviceClassName"
        val existingEntries = existingSetting
            .orEmpty()
            .split(':')
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
            .toList()

        if (isAccessibilityServiceEnabledInSetting(existingEntries.joinToString(":"), packageName, serviceClassName)) {
            return existingEntries.joinToString(":")
        }
        return (existingEntries + target).joinToString(":")
    }

    /**
     * Decides what recovery action the keep-alive watchdog should take given current service
     * and server health, respecting explicit user stop and cooldown throttling.
     */
    fun shouldAutoRevive(
        serviceRunning: Boolean,
        serverRunning: Boolean,
        userExplicitlyStopped: Boolean,
        nowMs: Long,
        lastReviveAttemptMs: Long,
        minCooldownMs: Long = EVENT_REVIVE_COOLDOWN_MS,
    ): ReviveAction {
        if (userExplicitlyStopped) return ReviveAction.NONE
        if (serviceRunning && serverRunning) return ReviveAction.NONE
        if ((lastReviveAttemptMs > 0L) && ((nowMs >= lastReviveAttemptMs) && ((nowMs - lastReviveAttemptMs) < minCooldownMs))) {
            return ReviveAction.NONE
        }
        return if (!serviceRunning) {
            ReviveAction.START_SERVICE
        } else {
            ReviveAction.RESTART_SERVER
        }
    }
}
