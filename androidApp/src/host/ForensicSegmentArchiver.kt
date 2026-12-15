package com.shamim.remotemonitor.host

import android.content.Context
import android.util.Log
import com.shamim.remotemonitor.protocol.ForensicSegmentInfo
import com.shamim.remotemonitor.protocol.ForensicSyncProtocol
import com.shamim.remotemonitor.protocol.MonitorProtocol
import com.shamim.remotemonitor.storage.AtomicFileOps
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

data class ForensicArchiveStats(
    val enabled: Boolean = true,
    val activeSegmentId: String = "",
    val segmentCount: Int = 0,
    val totalBytes: Long = 0L,
    val lastCompletedSha256: String = "",
    val lastSegmentPath: String = "",
    val lastError: String = "",
)

/**
 * Zero-loss local forensic ring-buffer archiver for Galaxy A56 (`:androidApp`).
 *
 * Writes rolling 60-second **Path A untouched lossless PCM16 WAV** segments to
 * `filesDir/forensic_archive/` on a dedicated low-priority background writer thread:
 * - Zero heavy AI inference on host CPU.
 * - Records into `$segId.wav.part`, fsyncs PCM + WAV header patch, atomically promotes
 *   to `$segId.wav`, computes SHA-256 off the Main thread, and writes an atomic `.json` sidecar.
 * - Quarantines corrupt sidecars/segments into `forensic_archive/failed_healed/`.
 * - Enforces a configurable storage ring-buffer cap (default 200 MB) by pruning the oldest
 *   completed segment + sidecar pair only when the cap is exceeded.
 */
class ForensicSegmentArchiver(
    context: Context,
    private val segmentDurationSeconds: Int = DEFAULT_SEGMENT_SECONDS,
    private val maxRingBytes: Long = DEFAULT_MAX_RING_BYTES,
    private val metadataProvider: () -> Pair<String, Float> = { "none" to 0f },
    private val onSegmentSealed: ((ForensicSegmentInfo) -> Unit)? = null,
) {
    private val archiveDir = File(context.applicationContext.filesDir, "forensic_archive")
    private val queue = ArrayBlockingQueue<ByteArray>(MAX_QUEUE_CHUNKS)
    private val running = AtomicBoolean(false)
    private val writerGeneration = AtomicInteger(0)
    private val archiveMutationLock = Any()

    @Volatile
    private var currentOpenSegmentId: String = ""

    @Volatile
    private var writerThread: Thread? = null

    @Volatile
    var enabled: Boolean = true
        set(value) {
            field = value
            refreshStats()
        }

    private val _stats = MutableStateFlow(ForensicArchiveStats(enabled = true))
    val stats: StateFlow<ForensicArchiveStats> = _stats.asStateFlow()

    // High-water mark: refuse to start new segments when free disk falls below 15% of total
    // or below 500 MB absolute, whichever is larger. Existing segments continue to be served.
    private val minFreeBytesFloor = 500L * 1024L * 1024L // 500 MB
    private val minFreePercent = 15.0

    init {
        archiveDir.mkdirs()
        refreshStats()
    }

    fun start() {
        if (!enabled) return
        if (!running.compareAndSet(false, true)) return
        // Invalidate any still-draining previous writer so its finally block cannot
        // clobber this generation's running flag or stats (stop/start race).
        val myGen = writerGeneration.incrementAndGet()
        archiveDir.mkdirs()
        queue.clear()
        val t = Thread({ writerLoop(myGen) }, "RemoteMonitor-ForensicArchiver")
        t.priority = Thread.NORM_PRIORITY - 1
        writerThread = t
        t.start()
    }

    fun stop() {
        if (!running.getAndSet(false)) return
        writerGeneration.incrementAndGet()
        writerThread?.interrupt()
        writerThread = null
    }

    /**
     * Non-blocking tap called from `AudioStreamer` with raw untouched Path A PCM16 LE bytes.
     */
    fun offerRawPcmBytes(pcmLeBytes: ByteArray) {
        if (!enabled || !running.get() || pcmLeBytes.isEmpty()) return
        // Copy is tiny (2.5 KB per 80ms); bounded queue guarantees AudioRecord thread never blocks.
        if (!queue.offer(pcmLeBytes.copyOf())) {
            queue.poll()
            queue.offer(pcmLeBytes.copyOf())
        }
    }

    private fun writerLoop(myGen: Int) {
        val sampleRate = MonitorProtocol.AUDIO_SAMPLE_RATE
        val bytesPerSegment = segmentDurationSeconds.coerceIn(15, 120) * sampleRate * 2

        var segId = ""
        var segPartFile: File? = null
        var segOut: BufferedOutputStream? = null
        var segStartUtcMs = 0L
        var segDataBytes = 0
        var consecutiveIoFailures = 0

        fun computeBackoffMs(attempt: Int): Long {
            val base = (OPEN_RETRY_BACKOFF_MS shl (attempt - 1).coerceAtMost(5))
                .coerceAtMost(MAX_RETRY_BACKOFF_MS)
            val jitter = (base * ThreadLocalRandom.current().nextDouble(-0.25, 0.25)).toLong()
            return (base + jitter).coerceAtLeast(250L)
        }

        fun openNewSegment() {
            val freeBytes = archiveDir.freeSpace
            val totalBytes = archiveDir.totalSpace
            val minFreeRequired = maxOf(50L * 1024L * 1024L, (totalBytes * 0.15).toLong())
            if ((totalBytes > 0) && (freeBytes < minFreeRequired)) {
                throw IOException("ENOSPC: Insufficient disk space (${freeBytes / (1024 * 1024)} MB free; minimum 15% or 50 MB required)")
            }
            val now = System.currentTimeMillis()
            val fmt = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            segId = "seg_${fmt.format(Date(now))}"
            currentOpenSegmentId = segId
            val partFile = File(archiveDir, "$segId.wav.part")
            try {
                val fos = FileOutputStream(partFile)
                val out = BufferedOutputStream(fos, 16 * 1024)
                out.write(buildWavHeader(sampleRate, 0))
                segPartFile = partFile
                segOut = out
            } catch (e: Exception) {
                runCatching { partFile.delete() }
                if (currentOpenSegmentId == segId) currentOpenSegmentId = ""
                segId = ""
                throw e
            }
            segStartUtcMs = now
            segDataBytes = 0
            _stats.value = _stats.value.copy(enabled = enabled, activeSegmentId = segId)
        }

        fun closeCurrentSegment() {
            val partFile = segPartFile ?: return
            val out = segOut
            val id = segId
            val startMs = segStartUtcMs
            val dataBytes = segDataBytes
            segPartFile = null
            segOut = null
            segId = ""
            segDataBytes = 0

            runCatching {
                out?.flush()
                out?.close()
            }

            if (dataBytes <= 0 || !partFile.exists()) {
                runCatching { partFile.delete() }
                if (currentOpenSegmentId == id) currentOpenSegmentId = ""
                return
            }

            val endMs = System.currentTimeMillis()
            val finalFile = File(archiveDir, "$id.wav")
            runCatching {
                patchWavHeaderSizes(partFile, dataBytes)
                AtomicFileOps.atomicReplace(partFile, finalFile)
                val sha256 = computeFileSha256(finalFile)
                val (cameraId, fps) = metadataProvider()
                val safeFps = if (fps.isFinite() && fps >= 0f) {
                    (kotlin.math.round(fps * 10.0f) / 10.0)
                } else {
                    0.0
                }
                val sidecar = File(archiveDir, "$id.json")
                val jsonObj = JSONObject().apply {
                    put("segment_id", id)
                    put("start_utc_ms", startMs)
                    put("end_utc_ms", endMs)
                    put("sha256", sha256)
                    put("camera_id", cameraId.ifBlank { "none" })
                    put("fps", safeFps)
                    put("audio_sample_rate", sampleRate)
                    put("size_bytes", finalFile.length())
                }
                AtomicFileOps.writeTextAtomically(sidecar, jsonObj.toString(2) + "\n")
                if (currentOpenSegmentId == id) currentOpenSegmentId = ""
                pruneRingBufferIfNeeded()
                refreshStats(lastSha256 = sha256, lastPath = finalFile.absolutePath)
                _stats.value = _stats.value.copy(lastError = "")
                Log.i(TAG, "Forensic segment sealed: $id (${finalFile.length() / 1024} KB, sha256=${sha256.take(12)}...)")
                val sealedInfo = ForensicSegmentInfo(
                    segmentId = id,
                    startUtcMs = startMs,
                    endUtcMs = endMs,
                    sha256 = sha256,
                    sizeBytes = finalFile.length(),
                    audioSampleRate = sampleRate,
                    cameraId = cameraId,
                    fps = fps,
                )
                runCatching { onSegmentSealed?.invoke(sealedInfo) }
            }.onFailure { err ->
                if (currentOpenSegmentId == id) currentOpenSegmentId = ""
                Log.w(TAG, "Failed sealing forensic segment $id: ${err.message}")
                val badFile = if (partFile.exists()) partFile else finalFile
                if (badFile.exists()) {
                    AtomicFileOps.quarantine(
                        baseDir = archiveDir,
                        artifactPrefix = "forensic_seal_$id",
                        reason = "Forensic segment sealing failed for $id",
                        diagnosticDetail = err.stackTraceToString(),
                        source = badFile,
                    )
                }
            }
        }

        try {
            // Clean up any abandoned .part files left by a prior hard crash.
            archiveDir.listFiles { f -> f.isFile && f.name.endsWith(".wav.part") }.orEmpty().forEach { stale ->
                AtomicFileOps.quarantine(
                    baseDir = archiveDir,
                    artifactPrefix = "forensic_stale_${stale.nameWithoutExtension}",
                    reason = "Incomplete .wav.part left by prior interrupted session",
                    diagnosticDetail = "file=${stale.name}, bytes=${stale.length()}",
                    source = stale,
                )
            }

            while (running.get() && writerGeneration.get() == myGen && !Thread.currentThread().isInterrupted) {
                val chunk = try {
                    queue.take()
                } catch (_: InterruptedException) {
                    break
                }
                if (writerGeneration.get() != myGen) break
                if (!enabled) {
                    closeCurrentSegment()
                    continue
                }
                if (segOut == null) {
                    if (!hasSufficientFreeSpace()) {
                        reportWriterError("Insufficient free disk space; pausing archiver until space is available")
                        if (!sleepInterruptibly(10_000L)) break
                        continue
                    }
                    try {
                        openNewSegment()
                    } catch (e: Exception) {
                        consecutiveIoFailures++
                        reportWriterError("Segment open failed (#$consecutiveIoFailures): ${e.message ?: "I/O error"}")
                        if (consecutiveIoFailures >= MAX_CONSECUTIVE_IO_FAILURES) {
                            reportWriterError("Circuit breaker tripped after $consecutiveIoFailures I/O failures (disk full or permission denied); pausing archiver")
                            break
                        }
                        if (!sleepInterruptibly(computeBackoffMs(consecutiveIoFailures))) break
                        continue
                    }
                }
                try {
                    segOut?.write(chunk)
                    segDataBytes += chunk.size
                    consecutiveIoFailures = 0
                } catch (e: Exception) {
                    consecutiveIoFailures++
                    closeCurrentSegment()
                    reportWriterError("Segment write failed (#$consecutiveIoFailures): ${e.message ?: "I/O error"}")
                    if (consecutiveIoFailures >= MAX_CONSECUTIVE_IO_FAILURES) {
                        reportWriterError("Circuit breaker tripped after $consecutiveIoFailures I/O failures (disk full or permission denied); pausing archiver")
                        break
                    }
                    if (!sleepInterruptibly(computeBackoffMs(consecutiveIoFailures))) break
                    continue
                }

                if (segDataBytes >= bytesPerSegment) {
                    closeCurrentSegment()
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Forensic archiver loop stopped: ${t.message}")
        } finally {
            closeCurrentSegment()
            if (writerGeneration.get() == myGen) {
                currentOpenSegmentId = ""
                if (writerThread === Thread.currentThread()) {
                    writerThread = null
                }
                running.set(false)
                _stats.value = _stats.value.copy(activeSegmentId = "")
            }
        }
    }

    private fun reportWriterError(message: String) {
        Log.w(TAG, "Forensic archiver: $message")
        _stats.value = _stats.value.copy(lastError = message)
    }

    /** Returns true when free disk space on the archive volume is above the high-water mark. */
    private fun hasSufficientFreeSpace(): Boolean {
        return try {
            val total = archiveDir.totalSpace
            val free = archiveDir.freeSpace
            if (total <= 0L) return free > minFreeBytesFloor
            val freePercent = (free.toDouble() / total.toDouble()) * 100.0
            free > minFreeBytesFloor && freePercent >= minFreePercent
        } catch (_: Exception) {
            // Cannot query disk space; allow writing but the circuit breaker will catch ENOSPC.
            true
        }
    }

    private fun sleepInterruptibly(ms: Long): Boolean {
        return try {
            Thread.sleep(ms)
            true
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }

    /**
     * Returns all sealed (completed `.wav` + `.json` sidecar) forensic segments, newest-first.
     * Never exposes the currently recording segment. Quarantines corrupt sidecars.
     */
    fun listCompletedSegments(): List<ForensicSegmentInfo> {
        val canonicalDir = runCatching { archiveDir.canonicalFile }.getOrNull() ?: return emptyList()
        val openId = currentOpenSegmentId
        val sidecars = archiveDir.listFiles { f -> f.isFile && f.name.endsWith(".json") }.orEmpty()
        val results = mutableListOf<ForensicSegmentInfo>()
        for (sidecar in sidecars) {
            val stem = sidecar.nameWithoutExtension
            if (stem.isBlank() || stem == openId || !ForensicSyncProtocol.isValidSegmentId(stem)) continue
            val wavFile = File(archiveDir, "$stem.wav")
            val wavCanonical = runCatching { wavFile.canonicalFile }.getOrNull() ?: continue
            if (wavCanonical.parentFile != canonicalDir || !wavFile.isFile || wavFile.length() <= 44L) continue
            var parseErr: Throwable? = null
            val info = try {
                val sidecarLen = sidecar.length()
                if (sidecarLen !in 2L..MAX_SIDECAR_BYTES) {
                    throw IllegalArgumentException("Invalid sidecar size ($sidecarLen B) for $stem.json")
                }
                val rawJson = sidecar.readText(Charsets.UTF_8).trim()
                if (rawJson.isEmpty() || !rawJson.startsWith("{")) {
                    throw IllegalArgumentException("Empty or non-object sidecar JSON for $stem.json")
                }
                val obj = JSONObject(rawJson)
                val sha = obj.optString("sha256", "").trim().lowercase(Locale.US)
                if (!ForensicSyncProtocol.isValidSha256(sha)) {
                    parseErr = IllegalArgumentException("Invalid sha256 in sidecar $stem.json")
                    null
                } else {
                    val actualLen = wavFile.length()
                    val startMs = obj.optLong("start_utc_ms", wavFile.lastModified()).coerceAtLeast(0L)
                    val endMs = obj.optLong("end_utc_ms", wavFile.lastModified()).coerceAtLeast(startMs)
                    val sr = obj.optInt("audio_sample_rate", MonitorProtocol.AUDIO_SAMPLE_RATE)
                        .takeIf { it in 8_000..96_000 } ?: MonitorProtocol.AUDIO_SAMPLE_RATE
                    val rawFps = obj.optDouble("fps", 0.0)
                    val safeFps = if (rawFps.isFinite() && rawFps >= 0.0) rawFps.toFloat() else 0f
                    ForensicSegmentInfo(
                        segmentId = obj.optString("segment_id", stem).trim().ifBlank { stem },
                        startUtcMs = startMs,
                        endUtcMs = endMs,
                        sha256 = sha,
                        sizeBytes = actualLen,
                        audioSampleRate = sr,
                        cameraId = obj.optString("camera_id", "none").trim().ifBlank { "none" },
                        fps = safeFps,
                    )
                }
            } catch (t: Throwable) {
                parseErr = t
                null
            }
            if (info == null) {
                AtomicFileOps.quarantine(
                    baseDir = archiveDir,
                    artifactPrefix = "forensic_sidecar_$stem",
                    reason = "Corrupt forensic sidecar JSON for $stem",
                    diagnosticDetail = parseErr?.stackTraceToString() ?: "Invalid sidecar payload",
                    source = sidecar,
                )
                continue
            }
            if (info.segmentId == stem) {
                results.add(info)
            }
        }
        return results.sortedByDescending { it.startUtcMs }
    }

    /**
     * Safely resolves a sealed forensic `.wav` segment for read-only transfer.
     * Rejects path traversal (`..`, `/`, `\`), invalid IDs, and the active open segment.
     */
    fun openSegmentForRead(segmentId: String): File? {
        if (!ForensicSyncProtocol.isValidSegmentId(segmentId)) return null
        if (segmentId == currentOpenSegmentId) return null
        val canonicalDir = runCatching { archiveDir.canonicalFile }.getOrNull() ?: return null
        val wavFile = File(archiveDir, "$segmentId.wav")
        val sidecar = File(archiveDir, "$segmentId.json")
        val wavCanonical = runCatching { wavFile.canonicalFile }.getOrNull() ?: return null
        val sidecarCanonical = runCatching { sidecar.canonicalFile }.getOrNull() ?: return null
        if (wavCanonical.parentFile != canonicalDir || sidecarCanonical.parentFile != canonicalDir) {
            return null
        }
        if (!wavFile.isFile || !sidecar.isFile || wavFile.length() <= 44L) return null
        return wavFile
    }

    /**
     * Deletes a sealed segment (`.wav` + `.json`) ONLY after verifying its recomputed SHA-256
     * matches [expectedSha256] (case-insensitive).
     */
    fun deleteVerifiedSegment(segmentId: String, expectedSha256: String): Boolean = synchronized(archiveMutationLock) {
        if (!ForensicSyncProtocol.isValidSegmentId(segmentId)) return false
        if (!ForensicSyncProtocol.isValidSha256(expectedSha256)) return false
        if (segmentId == currentOpenSegmentId) return false
        val wavFile = openSegmentForRead(segmentId) ?: return false
        val actualSha = runCatching { computeFileSha256(wavFile) }.getOrNull() ?: return false
        if (!actualSha.equals(expectedSha256.trim(), ignoreCase = true)) {
            Log.w(TAG, "Refusing to delete $segmentId: SHA-256 mismatch")
            return false
        }
        val sidecar = File(archiveDir, "$segmentId.json")
        val deletedWav = runCatching { wavFile.delete() }.getOrDefault(false)
        runCatching { sidecar.delete() }.getOrNull()
        refreshStats()
        if (deletedWav) {
            Log.i(TAG, "Pruned verified forensic segment on Host: $segmentId")
        }
        deletedWav
    }

    private fun pruneRingBufferIfNeeded() {
        synchronized(archiveMutationLock) {
            val openId = currentOpenSegmentId
            val wavFiles = archiveDir.listFiles { f ->
                f.isFile && f.name.endsWith(".wav") && f.nameWithoutExtension != openId
            }?.sortedBy { it.lastModified() } ?: return
            var total = wavFiles.sumOf { it.length() }
            var idx = 0
            while (total > maxRingBytes && idx < wavFiles.size - 1) {
                val oldest = wavFiles[idx++]
                total -= oldest.length()
                val sidecar = File(archiveDir, oldest.nameWithoutExtension + ".json")
                runCatching { oldest.delete() }.getOrNull()
                runCatching { sidecar.delete() }.getOrNull()
            }
            // Enforce bounded quarantine retention so corrupt sidecars/.part artifacts never accumulate.
            val quarantineDir = File(archiveDir, "failed_healed")
            if (quarantineDir.isDirectory) {
                val qFiles = quarantineDir.listFiles { f -> f.isFile }?.sortedBy { it.lastModified() }.orEmpty()
                var qBytes = qFiles.sumOf { it.length() }
                var qCount = qFiles.size
                var qIdx = 0
                while ((qCount > MAX_QUARANTINE_FILES || qBytes > MAX_QUARANTINE_BYTES) && qIdx < qFiles.size) {
                    val qOld = qFiles[qIdx++]
                    qBytes -= qOld.length()
                    qCount--
                    runCatching { qOld.delete() }
                }
            }
        }
    }

    private fun refreshStats(lastSha256: String? = null, lastPath: String? = null) {
        val wavFiles = archiveDir.listFiles { f -> f.isFile && f.name.endsWith(".wav") }.orEmpty()
        val total = wavFiles.sumOf { it.length() }
        _stats.value = _stats.value.copy(
            enabled = enabled,
            segmentCount = wavFiles.size,
            totalBytes = total,
            lastCompletedSha256 = lastSha256 ?: _stats.value.lastCompletedSha256,
            lastSegmentPath = lastPath ?: _stats.value.lastSegmentPath,
        )
    }

    companion object {
        private const val TAG = "RemoteMonitorHost"
        private const val DEFAULT_SEGMENT_SECONDS = 60
        private const val DEFAULT_MAX_RING_BYTES = 200L * 1024L * 1024L // 200 MB ring buffer
        private const val MAX_SIDECAR_BYTES = 64L * 1024L
        private const val MAX_QUARANTINE_FILES = 16
        private const val MAX_QUARANTINE_BYTES = 25L * 1024L * 1024L
        private const val MAX_QUEUE_CHUNKS = 64
        private const val OPEN_RETRY_BACKOFF_MS = 1_000L
        private const val MAX_RETRY_BACKOFF_MS = 30_000L
        private const val MAX_CONSECUTIVE_IO_FAILURES = 8

        private fun buildWavHeader(sampleRate: Int, dataBytes: Int): ByteArray {
            val header = ByteArray(44)
            fun ascii(off: Int, s: String) {
                for (i in s.indices) header[off + i] = s[i].code.toByte()
            }
            fun intLe(off: Int, v: Int) {
                header[off] = (v and 0xFF).toByte()
                header[off + 1] = ((v ushr 8) and 0xFF).toByte()
                header[off + 2] = ((v ushr 16) and 0xFF).toByte()
                header[off + 3] = ((v ushr 24) and 0xFF).toByte()
            }
            fun shortLe(off: Int, v: Int) {
                header[off] = (v and 0xFF).toByte()
                header[off + 1] = ((v ushr 8) and 0xFF).toByte()
            }
            ascii(0, "RIFF")
            intLe(4, 36 + dataBytes)
            ascii(8, "WAVE")
            ascii(12, "fmt ")
            intLe(16, 16)
            shortLe(20, 1)
            shortLe(22, 1)
            intLe(24, sampleRate)
            intLe(28, sampleRate * 2)
            shortLe(32, 2)
            shortLe(34, 16)
            ascii(36, "data")
            intLe(40, dataBytes)
            return header
        }

        private fun patchWavHeaderSizes(file: File, dataBytes: Int) {
            RandomAccessFile(file, "rw").use { raf ->
                val riffSize = 36 + dataBytes
                raf.seek(4L)
                raf.write(
                    byteArrayOf(
                        (riffSize and 0xFF).toByte(),
                        ((riffSize ushr 8) and 0xFF).toByte(),
                        ((riffSize ushr 16) and 0xFF).toByte(),
                        ((riffSize ushr 24) and 0xFF).toByte(),
                    ),
                )
                raf.seek(40L)
                raf.write(
                    byteArrayOf(
                        (dataBytes and 0xFF).toByte(),
                        ((dataBytes ushr 8) and 0xFF).toByte(),
                        ((dataBytes ushr 16) and 0xFF).toByte(),
                        ((dataBytes ushr 24) and 0xFF).toByte(),
                    ),
                )
                runCatching { raf.fd.sync() }
            }
        }

        fun computeFileSha256(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(16 * 1024)
            file.inputStream().use { input ->
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    md.update(buf, 0, read)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
