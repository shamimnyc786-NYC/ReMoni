package com.shamim.remotemonitor.diagnostics

import kotlin.math.abs
import kotlin.math.roundToLong

enum class DiagLevel(val code: String) {
    INFO("I"),
    WARN("W"),
    ERROR("E"),
}

data class DiagnosticLogEntry(
    val timestampMs: Long,
    val level: DiagLevel,
    val tag: String,
    val message: String,
)

/**
 * Compact bounded ring buffer for operational telemetry and recovery milestones.
 * Keeps normal operation quiet (no verbose Logcat spam on heartbeats/RTT probes)
 * while retaining full forensic/diagnostic context for on-demand snapshots.
 */
class DiagnosticRingBuffer(private val capacity: Int = 160) {
    private val entries = ArrayDeque<DiagnosticLogEntry>(capacity.coerceAtLeast(16))

    @Synchronized
    fun record(level: DiagLevel, tag: String, message: String, timestampMs: Long) {
        if (entries.size >= capacity) {
            entries.removeFirst()
        }
        entries.addLast(
            DiagnosticLogEntry(
                timestampMs = timestampMs,
                level = level,
                tag = tag.take(24),
                message = message.take(240),
            ),
        )
    }

    @Synchronized
    fun info(tag: String, message: String, timestampMs: Long) =
        record(DiagLevel.INFO, tag, message, timestampMs)

    @Synchronized
    fun warn(tag: String, message: String, timestampMs: Long) =
        record(DiagLevel.WARN, tag, message, timestampMs)

    @Synchronized
    fun error(tag: String, message: String, timestampMs: Long) =
        record(DiagLevel.ERROR, tag, message, timestampMs)

    @Synchronized
    fun snapshot(limit: Int = capacity): List<DiagnosticLogEntry> {
        if (entries.isEmpty()) return emptyList()
        val takeCount = limit.coerceIn(1, entries.size)
        return entries.toList().takeLast(takeCount)
    }

    @Synchronized
    fun clear() {
        entries.clear()
    }

    @Synchronized
    fun size(): Int = entries.size
}

/**
 * Aggregated RTT and heartbeat lease health statistics.
 */
data class HeartbeatRttStats(
    val lastRttMs: Long?,
    val minRttMs: Long?,
    val avgRttMs: Long?,
    val p95RttMs: Long?,
    val jitterMs: Long?,
    val sampleCount: Int,
    val missedLeases: Int,
    val leaseHealthy: Boolean,
)

/**
 * Tracks heartbeat lease expiration and rolling RTT percentiles/jitter without
 * requiring verbose logging on every probe.
 */
class HeartbeatLeaseTracker(
    private val leaseTimeoutMs: Long = 45_000L,
    private val rttWindowSize: Int = 32,
) {
    private val rttSamples = ArrayDeque<Long>(rttWindowSize + 1)
    private var lastActivityMs: Long = 0L
    private var lastProbeSentMs: Long = 0L
    private var missedLeases: Int = 0
    private var leaseExpiredFlag: Boolean = false

    @Synchronized
    fun reset(nowMs: Long = 0L) {
        rttSamples.clear()
        lastActivityMs = nowMs
        lastProbeSentMs = 0L
        missedLeases = 0
        leaseExpiredFlag = false
    }

    @Synchronized
    fun onConnected(nowMs: Long) {
        lastActivityMs = nowMs
        leaseExpiredFlag = false
    }

    @Synchronized
    fun onInboundActivity(nowMs: Long) {
        lastActivityMs = nowMs
        leaseExpiredFlag = false
    }

    @Synchronized
    fun onProbeSent(nowMs: Long) {
        lastProbeSentMs = nowMs
    }

    @Synchronized
    fun onProbeAck(rttMs: Long, nowMs: Long) {
        val clamped = rttMs.coerceIn(0L, 60_000L)
        rttSamples.addLast(clamped)
        while (rttSamples.size > rttWindowSize) {
            rttSamples.removeFirst()
        }
        lastActivityMs = nowMs
        leaseExpiredFlag = false
    }

    /**
     * Checks whether the heartbeat lease has expired. Returns `true` on the transition
     * into expired state (incrementing [missedLeases] once per expiration episode).
     */
    @Synchronized
    fun checkLeaseExpired(nowMs: Long): Boolean {
        if (lastActivityMs <= 0L) return false
        val expired = (nowMs - lastActivityMs) >= leaseTimeoutMs
        if (expired && !leaseExpiredFlag) {
            leaseExpiredFlag = true
            missedLeases++
            return true
        }
        return false
    }

    @Synchronized
    fun isLeaseExpired(nowMs: Long): Boolean {
        return lastActivityMs > 0L && (nowMs - lastActivityMs) >= leaseTimeoutMs
    }

    @Synchronized
    fun stats(nowMs: Long): HeartbeatRttStats {
        if (rttSamples.isEmpty()) {
            return HeartbeatRttStats(
                lastRttMs = null,
                minRttMs = null,
                avgRttMs = null,
                p95RttMs = null,
                jitterMs = null,
                sampleCount = 0,
                missedLeases = missedLeases,
                leaseHealthy = !isLeaseExpired(nowMs),
            )
        }
        val list = rttSamples.toList()
        val sorted = list.sorted()
        val min = sorted.first()
        val avg = (list.sum().toDouble() / list.size).roundToLong()
        val p95Index = ((sorted.size - 1) * 0.95).toInt().coerceIn(0, sorted.lastIndex)
        val p95 = sorted[p95Index]
        val jitter = if (list.size >= 2) {
            var diffSum = 0L
            for (i in 1 until list.size) {
                diffSum += abs(list[i] - list[i - 1])
            }
            diffSum / (list.size - 1)
        } else {
            0L
        }
        return HeartbeatRttStats(
            lastRttMs = list.last(),
            minRttMs = min,
            avgRttMs = avg,
            p95RttMs = p95,
            jitterMs = jitter,
            sampleCount = list.size,
            missedLeases = missedLeases,
            leaseHealthy = !isLeaseExpired(nowMs),
        )
    }
}

/**
 * Structured on-demand diagnostic snapshot capturing compact ring-buffer logs,
 * codec/stream stats, adaptive bitrate/thermal state, link transitions, and RTT metrics.
 */
data class DiagnosticSnapshot(
    val role: String,
    val generatedAtUtcMs: Long,
    val connectionSummary: String,
    val transportSummary: String,
    val codecAndStreamSummary: String,
    val adaptiveSummary: String,
    val thermalAndBatterySummary: String,
    val backpressureSummary: String,
    val presenceAndAcousticSummary: String,
    val forensicSummary: String,
    val securitySummary: String,
    val rttStats: HeartbeatRttStats?,
    val watchdogRecoveries: Int,
    val recentLogs: List<DiagnosticLogEntry>,
) {
    fun toJson(): String = buildString(1024) {
        append('{')
        appendField("role", role); append(',')
        append("\"generatedAtUtcMs\":").append(generatedAtUtcMs).append(',')
        appendField("connection", connectionSummary); append(',')
        appendField("transport", transportSummary); append(',')
        appendField("codecAndStream", codecAndStreamSummary); append(',')
        appendField("adaptive", adaptiveSummary); append(',')
        appendField("thermalAndBattery", thermalAndBatterySummary); append(',')
        appendField("backpressure", backpressureSummary); append(',')
        appendField("presenceAndAcoustic", presenceAndAcousticSummary); append(',')
        appendField("forensic", forensicSummary); append(',')
        appendField("security", securitySummary); append(',')
        append("\"watchdogRecoveries\":").append(watchdogRecoveries).append(',')
        append("\"rtt\":")
        if (rttStats == null) {
            append("null")
        } else {
            append('{')
            append("\"lastMs\":").append(rttStats.lastRttMs).append(',')
            append("\"minMs\":").append(rttStats.minRttMs).append(',')
            append("\"avgMs\":").append(rttStats.avgRttMs).append(',')
            append("\"p95Ms\":").append(rttStats.p95RttMs).append(',')
            append("\"jitterMs\":").append(rttStats.jitterMs).append(',')
            append("\"samples\":").append(rttStats.sampleCount).append(',')
            append("\"missedLeases\":").append(rttStats.missedLeases).append(',')
            append("\"healthy\":").append(rttStats.leaseHealthy)
            append('}')
        }
        append(",\"logs\":[")
        recentLogs.forEachIndexed { idx, entry ->
            if (idx > 0) append(',')
            append('{')
            append("\"ts\":").append(entry.timestampMs).append(',')
            appendField("lvl", entry.level.code); append(',')
            appendField("tag", entry.tag); append(',')
            appendField("msg", entry.message)
            append('}')
        }
        append("]}")
    }

    fun toReadableReport(): String = buildString(1024) {
        appendLine("=== RemoteMonitor $role Diagnostic Snapshot ===")
        appendLine("Generated UTC ms : $generatedAtUtcMs")
        appendLine("Connection       : $connectionSummary")
        appendLine("Transport        : $transportSummary")
        appendLine("Codec & Stream   : $codecAndStreamSummary")
        appendLine("Adaptive Policy  : $adaptiveSummary")
        appendLine("Thermal/Battery  : $thermalAndBatterySummary")
        appendLine("Backpressure     : $backpressureSummary")
        appendLine("Presence/Audio   : $presenceAndAcousticSummary")
        appendLine("Forensic Sync    : $forensicSummary")
        appendLine("Security         : $securitySummary")
        appendLine("Watchdog Recov.  : $watchdogRecoveries")
        if (rttStats != null) {
            appendLine(
                "RTT & Lease      : last=${rttStats.lastRttMs ?: "-"}ms, " +
                    "avg=${rttStats.avgRttMs ?: "-"}ms, p95=${rttStats.p95RttMs ?: "-"}ms, " +
                    "jitter=${rttStats.jitterMs ?: "-"}ms, missed=${rttStats.missedLeases}, " +
                    "healthy=${rttStats.leaseHealthy}",
            )
        }
        appendLine("--- Ring Buffer Logs (${recentLogs.size}) ---")
        for (entry in recentLogs) {
            appendLine("[${entry.timestampMs}] ${entry.level.code}/${entry.tag}: ${entry.message}")
        }
    }

    private fun StringBuilder.appendField(key: String, value: String) {
        append('"').append(key).append("\":\"")
        for (ch in value) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch.code < 0x20) append(' ') else append(ch)
            }
        }
        append('"')
    }
}
