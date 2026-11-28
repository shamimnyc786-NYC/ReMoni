package com.shamim.remotemonitor.host

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock

/**
 * Cached thermal headroom query. Call from a background telemetry path; the framework API is
 * sampled at most once every two seconds and is unavailable before Android R (API 30).
 */
@Suppress("unused")
object SystemHealth {
    @Volatile private var cachedHeadroom: Float? = null
    @Volatile private var lastPollMs: Long = 0L
    private const val POLL_INTERVAL_MS = 2_000L

    @SuppressLint("NewApi")
    fun getThermalHeadroom(context: Context): Float {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return 0f
        val now = SystemClock.elapsedRealtime()
        if ((lastPollMs == 0L) || ((now - lastPollMs) >= POLL_INTERVAL_MS)) {
            lastPollMs = now
            val power = context.applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
            cachedHeadroom = runCatching { power?.getThermalHeadroom(10) }.getOrNull()
                ?.takeIf { it.isFinite() }
                ?.coerceIn(0f, 1f)
        }
        return cachedHeadroom ?: 0f
    }
}
