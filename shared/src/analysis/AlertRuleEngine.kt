package com.shamim.remotemonitor.analysis

/**
 * Alert categories produced by [AlertRuleEngine] for the Viewer background watchdog.
 */
enum class AlertCategory {
    KEYWORD,
    LIVE_PERSON,
    AMBIENT_DRIFT,
    LOW_BATTERY,
    HOST_OFFLINE,
    ACOUSTIC_EVENT,
}

/**
 * Persisted Viewer-side alert configuration (stored in `remote_monitor_viewer_prefs`).
 */
data class ViewerAlertConfig(
    val watchdogEnabled: Boolean = false,
    val alertOnLivePerson: Boolean = true,
    val alertOnAmbientDrift: Boolean = true,
    val alertOnLowHostBattery: Boolean = true,
    val keywords: List<String> = listOf("help", "door", "দরজা", "সাহায্য"),
    val cooldownSeconds: Int = 20,
) {
    companion object {
        /** Host battery alert threshold: fires when `batteryPercent <= 15 && !isCharging`. */
        const val LOW_BATTERY_THRESHOLD_PERCENT: Int = 15
    }
}

/**
 * A single fired alert ready to surface as a high-priority notification.
 */
data class AlertTrigger(
    val category: AlertCategory,
    val title: String,
    val body: String,
    val timestampMs: Long,
)

/**
 * Pure-Kotlin, thread-safe alert rule engine shared by the Viewer app and its
 * background watchdog. Zero external dependencies.
 *
 * Each category is independently rate-limited: a category fires at most once per
 * `config.cooldownSeconds` while other categories may still fire immediately.
 */
class AlertRuleEngine {
    private val lastTriggerMsByCategory = HashMap<AlertCategory, Long>()

    /**
     * Unicode-aware (Latin + Bengali U+0980–U+09FF), case-insensitive keyword matcher.
     *
     * Both the transcript and every keyword are normalized (lowercased, punctuation
     * replaced by word separators) and matched only on whole-word/phrase boundaries,
     * so short English words never hit as substrings (`"door"` matches `"the door!"`,
     * never `"outdoor"` or `"doors"`).
     *
     * @return the matched keywords in the form they were provided, deduplicated.
     */
    @Synchronized
    fun matchKeywords(transcriptText: String, keywords: List<String>): List<String> {
        if (transcriptText.isBlank()) return emptyList()
        val haystack = " " + normalizeForMatch(transcriptText) + " "
        if (haystack.isBlank()) return emptyList()
        val matched = LinkedHashSet<String>()
        val seenNormalized = HashSet<String>()
        for (keyword in keywords) {
            val normalized = normalizeForMatch(keyword)
            if (normalized.isEmpty()) continue
            // Dedupe by normalized form so ["help", "HELP"] reports a single hit.
            if (haystack.contains(" $normalized ") && seenNormalized.add(normalized)) {
                matched.add(keyword.trim())
            }
        }
        return matched.toList()
    }

    /**
     * Evaluates a structured transcript event. `TV_MEDIA` is always skipped.
     * Keyword hits take highest priority, then live-person detection.
     */
    @Synchronized
    fun evaluateTranscript(
        event: StructuredTranscriptEvent,
        config: ViewerAlertConfig,
        nowMs: Long,
    ): AlertTrigger? {
        if (event.sourceType == AudioSourceType.TV_MEDIA) return null
        val combinedText = "${event.originalText} ${event.englishText}"
        val hits = matchKeywords(combinedText, config.keywords)
        if (hits.isNotEmpty()) {
            return fireIfOffCooldown(
                category = AlertCategory.KEYWORD,
                title = "Keyword alert: ${hits.first()}",
                body = event.originalText.ifBlank { event.englishText }.take(MAX_BODY_CHARS),
                nowMs = nowMs,
                config = config,
            )
        }
        if (config.alertOnLivePerson && event.sourceType == AudioSourceType.LIVE_PERSON) {
            return fireIfOffCooldown(
                category = AlertCategory.LIVE_PERSON,
                title = "Live person detected",
                body = "${event.speaker} • ${event.originalText.ifBlank { event.englishText }}".take(MAX_BODY_CHARS),
                nowMs = nowMs,
                config = config,
            )
        }
        return null
    }

    /**
     * Evaluates a 3-band FFT ambient drift event (no-op when
     * `alertOnAmbientDrift` is disabled or the drift is outdoor cricket/insect chirping).
     */
    @Synchronized
    fun evaluateAmbientDrift(
        event: AmbientDriftEvent,
        config: ViewerAlertConfig,
        nowMs: Long,
    ): AlertTrigger? {
        if (!config.alertOnAmbientDrift) return null
        if (event.acousticClass.equals(
                "crickets_or_high_tonal_chirp",
                ignoreCase = true
            )
        ) return null
        val deltaStr = "+${formatOneDecimal(event.deltaDb)} dB"
        return fireIfOffCooldown(
            category = AlertCategory.AMBIENT_DRIFT,
            title = "Ambient drift (${event.band.label})",
            body = "$deltaStr • ${event.acousticClass.replace('_', ' ')}".take(MAX_BODY_CHARS),
            nowMs = nowMs,
            config = config,
        )
    }

    /**
     * Evaluates host battery telemetry. Fires when
     * `batteryPercent <= 15 && !isCharging` (no-op when
     * `alertOnLowHostBattery` is disabled).
     */
    @Synchronized
    fun evaluateHostBattery(
        batteryPercent: Int,
        isCharging: Boolean,
        config: ViewerAlertConfig,
        nowMs: Long,
    ): AlertTrigger? {
        if (!config.alertOnLowHostBattery) return null
        if (isCharging) return null
        if (batteryPercent > ViewerAlertConfig.LOW_BATTERY_THRESHOLD_PERCENT) return null
        return fireIfOffCooldown(
            category = AlertCategory.LOW_BATTERY,
            title = "Host battery low",
            body = "Host battery at $batteryPercent% and not charging".take(MAX_BODY_CHARS),
            nowMs = nowMs,
            config = config,
        )
    }

    /**
     * Evaluates an unexpected host disconnect. Callers gate this on
     * `watchdogEnabled` and only for non-user-initiated drops.
     */
    @Synchronized
    fun evaluateHostOffline(
        hostLabel: String,
        config: ViewerAlertConfig,
        nowMs: Long,
    ): AlertTrigger? {
        val label = hostLabel.trim().ifEmpty { "Host" }
        return fireIfOffCooldown(
            category = AlertCategory.HOST_OFFLINE,
            title = "Host offline",
            body = "$label disconnected unexpectedly — auto-reconnecting".take(MAX_BODY_CHARS),
            nowMs = nowMs,
            config = config,
        )
    }

    /**
     * Evaluates an offline-first edge acoustic event (knock, footsteps, alarm, glass/impact).
     */
    @Synchronized
    fun evaluateAcousticEvent(
        event: EdgeAcousticEvent,
        config: ViewerAlertConfig,
        nowMs: Long,
    ): AlertTrigger? {
        if (!config.alertOnAmbientDrift && !event.kind.urgent) return null
        return fireIfOffCooldown(
            category = AlertCategory.ACOUSTIC_EVENT,
            title = "Acoustic alert: ${event.kind.label}",
            body = event.summary.take(MAX_BODY_CHARS),
            nowMs = nowMs,
            config = config,
        )
    }

    /** Clears all per-category cooldowns (e.g. when the watchdog is stopped). */
    @Synchronized
    fun resetCooldowns() {
        lastTriggerMsByCategory.clear()
    }

    private fun fireIfOffCooldown(
        category: AlertCategory,
        title: String,
        body: String,
        nowMs: Long,
        config: ViewerAlertConfig,
    ): AlertTrigger? {
        val cooldownMs = config.cooldownSeconds.coerceAtLeast(0) * 1000L
        val lastMs = lastTriggerMsByCategory[category] ?: Long.MIN_VALUE / 2
        if (nowMs - lastMs < cooldownMs) return null
        lastTriggerMsByCategory[category] = nowMs
        return AlertTrigger(
            category = category,
            title = title,
            body = body.ifBlank { title },
            timestampMs = nowMs,
        )
    }

    companion object {
        private const val MAX_BODY_CHARS: Int = 220
    }
}

/**
 * Formats a float with exactly one decimal digit without `String.format`
 * (unavailable in shared common code): `10f -> "10.0"`, `-3.25f -> "-3.3"`.
 */
private fun formatOneDecimal(value: Float): String {
    val tenths = kotlin.math.round(value * 10).toInt()
    val sign = if (tenths < 0) "-" else ""
    val absTenths = kotlin.math.abs(tenths)
    return "$sign${absTenths / 10}.${absTenths % 10}"
}

/**
 * Normalizes text for keyword matching: keeps Latin/Bengali letters and digits
 * (lowercased), folds every other character (punctuation, symbols, whitespace)
 * into single spaces, and trims the result.
 */
private fun normalizeForMatch(text: String): String {
    val sb = StringBuilder(text.length)
    var pendingSpace = false
    for (ch in text) {
        if (ch.isLetterOrDigit()) {
            if (pendingSpace && sb.isNotEmpty()) sb.append(' ')
            pendingSpace = false
            sb.append(ch.lowercaseChar())
        } else {
            pendingSpace = true
        }
    }
    return sb.toString()
}
