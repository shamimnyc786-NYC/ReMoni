package com.shamim.remotemonitor.viewer

import android.content.Context
import android.util.Log
import com.shamim.remotemonitor.analysis.AdaptiveMemoryEngine
import com.shamim.remotemonitor.family.FamilyInteractionRepository
import com.shamim.remotemonitor.family.migrateLegacyJsonIfNeeded
import com.shamim.remotemonitor.storage.AtomicFileOps
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.nio.charset.StandardCharsets
import kotlin.time.Duration.Companion.milliseconds

/**
 * Atomic JSON persistence store for [AdaptiveMemoryEngine] on Galaxy S22 Ultra (`:viewerApp`).
 *
 * Writes atomically to `filesDir/adaptive_memory.json` via [AtomicFileOps] (same-FS `.tmp` +
 * `fsync` + atomic replace) strictly on [Dispatchers.IO], supporting both debounced periodic
 * saves (10s default) and immediate saves on room switch or user feedback.
 */
class AdaptiveMemoryStore(
    context: Context,
    private val scope: CoroutineScope,
) {
    private val appContext = context.applicationContext
    private val targetFile = File(appContext.filesDir, FILE_NAME)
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
                Log.w(TAG, "Failed to read adaptive memory store; quarantining corrupt file: ${err.message}")
                AtomicFileOps.quarantine(
                    baseDir = appContext.filesDir,
                    artifactPrefix = "adaptive_memory_corrupt",
                    reason = "json_parse_failure",
                    diagnosticDetail = err.stackTraceToString(),
                    source = targetFile,
                )
            }.getOrDefault(AdaptiveMemoryEngine())
        }
    }

    /**
     * Phase 1: one-time idempotent copy of the legacy JSON into the encrypted
     * Family DB using an already-initialized [FamilyInteractionRepository].
     * Caller should invoke this on [Dispatchers.IO].
     */
    suspend fun migrateLegacyJsonIfNeeded(repo: FamilyInteractionRepository) {
        runCatching {
            if (!targetFile.exists()) return
            val raw = synchronized(ioLock) {
                if (!targetFile.exists()) return
                targetFile.readText(StandardCharsets.UTF_8)
            }
            val report = repo.migrateLegacyJsonIfNeeded(raw)
            Log.i(TAG, "Legacy JSON migration into encrypted DB: $report")
        }.onFailure { err ->
            Log.w(TAG, "Legacy migration deferred, JSON path unaffected: ${err.message}")
        }
    }

    /**
     * Phase 1: one-time idempotent copy of the legacy JSON into the encrypted
     * Family DB using the caller's shared [FamilyInteractionRepository] so no
     * duplicate SQLCipher driver is opened or leaked.
     */
    fun launchLegacyMigrationIfNeeded(repoProvider: () -> FamilyInteractionRepository?) {
        scope.launch(Dispatchers.IO) {
            if (!targetFile.exists()) return@launch
            val repo = repoProvider() ?: return@launch
            migrateLegacyJsonIfNeeded(repo)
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
                AtomicFileOps.writeTextAtomically(targetFile, json, requireNonZero = true)
            }.onFailure { err ->
                Log.w(TAG, "Atomic save failed for $FILE_NAME: ${err.message}")
            }
        }
    }

    companion object {
        private const val TAG = "AdaptiveMemoryStore"
        private const val FILE_NAME = "adaptive_memory.json"
        const val DEFAULT_DEBOUNCE_MS = 10_000L
    }
}
