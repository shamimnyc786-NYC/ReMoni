package com.example.remotemonitor.viewer

import android.content.Context
import android.util.Log
import com.example.remotemonitor.analysis.AdaptiveMemoryEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import kotlin.time.Duration.Companion.milliseconds

/**
 * Atomic JSON persistence store for [AdaptiveMemoryEngine] on Galaxy S22 Ultra (`:viewerApp`).
 *
 * Writes atomically to `filesDir/adaptive_memory.json` via a sibling `.tmp` file + rename
 * strictly on [Dispatchers.IO], supporting both debounced periodic saves (10s default) and
 * immediate saves on room switch or user feedback.
 */
class AdaptiveMemoryStore(
    context: Context,
    private val scope: CoroutineScope,
) {
    private val targetFile = File(context.applicationContext.filesDir, FILE_NAME)
    private val tempFile = File(context.applicationContext.filesDir, "$FILE_NAME.tmp")
    private val ioLock = Any()

    @Volatile
    private var debouncedJob: Job? = null

    fun load(): AdaptiveMemoryEngine {
        synchronized(ioLock) {
            if (!targetFile.exists()) return AdaptiveMemoryEngine()
            return runCatching {
                val raw = targetFile.readText(StandardCharsets.UTF_8)
                AdaptiveMemoryEngine.fromJson(raw)
            }.onFailure { err ->
                Log.w(TAG, "Failed to read adaptive memory store; using defaults: ${err.message}")
            }.getOrDefault(AdaptiveMemoryEngine())
        }
    }

    fun saveImmediately(engine: AdaptiveMemoryEngine) {
        debouncedJob?.cancel()
        debouncedJob = null
        val json = engine.toJson()
        scope.launch(Dispatchers.IO) {
            writeAtomically(json)
        }
    }

    fun scheduleDebouncedSave(
        engine: AdaptiveMemoryEngine,
        debounceMs: Long = DEFAULT_DEBOUNCE_MS,
    ) {
        debouncedJob?.cancel()
        debouncedJob = scope.launch(Dispatchers.IO) {
            delay(debounceMs.milliseconds)
            val json = engine.toJson()
            writeAtomically(json)
        }
    }

    private fun writeAtomically(json: String) {
        synchronized(ioLock) {
            runCatching {
                targetFile.parentFile?.mkdirs()
                FileOutputStream(tempFile).use { fos ->
                    fos.write(json.toByteArray(StandardCharsets.UTF_8))
                    fos.flush()
                    runCatching { fos.fd.sync() }
                }
                if (targetFile.exists() && !tempFile.renameTo(targetFile)) {
                    // Fallback on filesystems where renameTo does not overwrite existing targets
                    tempFile.copyTo(targetFile, overwrite = true)
                    tempFile.delete()
                } else if (!targetFile.exists()) {
                    tempFile.renameTo(targetFile)
                }
            }.onFailure { err ->
                Log.w(TAG, "Atomic save failed for $FILE_NAME: ${err.message}")
                runCatching { tempFile.delete() }
            }
        }
    }

    companion object {
        private const val TAG = "AdaptiveMemoryStore"
        private const val FILE_NAME = "adaptive_memory.json"
        const val DEFAULT_DEBOUNCE_MS = 10_000L
    }
}
