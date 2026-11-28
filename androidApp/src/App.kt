package com.shamim.remotemonitor

import android.app.Application
import android.os.StrictMode
import androidx.core.content.edit
import java.nio.charset.StandardCharsets

/**
 * Custom Application entry point for the RemoteMonitor host app.
 *
 * Configures StrictMode so that disk reads on the main thread are *detected and logged*
 * but never fatal. The Android framework itself performs disk I/O during
 * LoadedApk.getResources / LoadedApk.getAssets while binding the application
 * (handleBindApplication), and a `penaltyDeath()` policy would crash the app before
 * any user code runs.
 *
 * StrictMode is configured in the constructor's `init` block rather than [onCreate]
 * because `makeApplicationInner()` calls `getResources()` -> `getAssets()` (which
 * triggers BlockGuardOs checks) *after* the Application instance is constructed but
 * *before* [onCreate] runs. Putting the policy here ensures it is active during
 * framework resource binding.
 */
class App : Application() {

    init {
        if (BuildConfig.DEBUG) {
            // Detect main-thread disk reads/writes and log them in debug builds only.
            StrictMode.setThreadPolicy(
                StrictMode.ThreadPolicy.Builder()
                    .detectDiskReads()
                    .detectDiskWrites()
                    .detectNetwork()
                    .penaltyLog()
                    .build(),
            )

            StrictMode.setVmPolicy(
                StrictMode.VmPolicy.Builder()
                    .detectLeakedSqlLiteObjects()
                    .detectLeakedClosableObjects()
                    .penaltyLog()
                    .build(),
            )
        }
    }

    override fun onCreate() {
        super.onCreate()
        installCrashQuarantineHandler()
    }

    private fun installCrashQuarantineHandler() {
        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                val now = System.currentTimeMillis()
                val prefs = getSharedPreferences("crash_loop_guard", MODE_PRIVATE)
                val historyStr = prefs.getString("crash_timestamps", "").orEmpty()
                val timestamps = historyStr.split(",")
                    .asSequence()
                    .mapNotNull { it.toLongOrNull() }
                    .filter { (now - it) < 300_000L }
                    .toMutableList()
                timestamps.add(now)
                prefs.edit { putString("crash_timestamps", timestamps.joinToString(",")) }

                val sw = java.io.StringWriter()
                throwable.printStackTrace(java.io.PrintWriter(sw))
                com.shamim.remotemonitor.storage.AtomicFileOps.quarantine(
                    baseDir = filesDir,
                    artifactPrefix = if (timestamps.size > 3) "crash_loop_quarantine" else "uncaught_crash",
                    reason = throwable.javaClass.simpleName,
                    diagnosticDetail = "thread=${thread.name}, crashCount=${timestamps.size}\n$sw",
                    rawBytes = throwable.stackTraceToString().toByteArray(StandardCharsets.UTF_8),
                    rawExtension = "txt",
                )
            }
            defaultHandler?.uncaughtException(thread, throwable)
        }
    }
}
