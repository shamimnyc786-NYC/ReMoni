package com.example.remotemonitor.host

import android.content.Context
import android.util.Log
import com.example.remotemonitor.protocol.ForensicSegmentInfo
import com.example.remotemonitor.protocol.ForensicSyncProtocol
import com.example.remotemonitor.protocol.MonitorProtocol
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ArrayBlockingQueue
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
 * - On segment close: finalizes WAV header, computes SHA-256 off the Main thread, and writes
 *   a sidecar `.json` (`segment_id`, `start_utc_ms`, `end_utc_ms`, `sha256`, `camera_id`,
 *   `fps`, `audio_sample_rate`, `size_bytes`).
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
        var segFile: File? = null
        var segOut: BufferedOutputStream? = null
        var segStartUtcMs = 0L
        var segDataBytes = 0

        fun openNewSegment() {
            val now = System.currentTimeMillis()
            val fmt = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            segId = "seg_${fmt.format(Date(now))}"
            currentOpenSegmentId = segId
            val file = File(archiveDir, "$segId.wav")
            try {
                val out = BufferedOutputStream(FileOutputStream(file), 16 * 1024)
                out.write(buildWavHeader(sampleRate, 0))
                segFile = file
                segOut = out
            } catch (e: Exception) {
                runCatching { file.delete() }
                if (currentOpenSegmentId == segId) currentOpenSegmentId = ""
                segId = ""
                throw e
            }
            segStartUtcMs = now
            segDataBytes = 0
            _stats.value = _stats.value.copy(enabled = enabled, activeSegmentId = segId)
        }

        fun closeCurrentSegment() {
            val file = segFile ?: return
            val out = segOut
            val id = segId
            val startMs = segStartUtcMs
            val dataBytes = segDataBytes
            segFile = null
            segOut = null
            segId = ""
            segDataBytes = 0

            runCatching {
                out?.flush()
                out?.close()
            }

            if (dataBytes <= 0 || !file.exists()) {
                runCatching { file.delete() }
                if (currentOpenSegmentId == id) currentOpenSegmentId = ""
                return
            }

            val endMs = System.currentTimeMillis()
            runCatching {
                patchWavHeaderSizes(file, dataBytes)
                val sha256 = computeFileSha256(file)
                val (cameraId, fps) = metadataProvider()
                val sidecar = File(archiveDir, "$id.json")
                val tmpSidecar = File(archiveDir, "$id.json.tmp")
                val json = buildString {
                    append("{\n")
                    append("  \"segment_id\": \"").append(id).append("\",\n")
                    append("  \"start_utc_ms\": ").append(startMs).append(",\n")
                    append("  \"end_utc_ms\": ").append(endMs).append(",\n")
                    append("  \"sha256\": \"").append(sha256).append("\",\n")
                    append("  \"camera_id\": \"").append(cameraId.replace("\"", "")).append("\",\n")
                    append("  \"fps\": ").append(String.format(Locale.US, "%.1f", fps)).append(",\n")
                    append("  \"audio_sample_rate\": ").append(sampleRate).append(",\n")
                    append("  \"size_bytes\": ").append(file.length()).append("\n")
                    append("}\n")
                }
                tmpSidecar.writeText(json, Charsets.UTF_8)
                if (!tmpSidecar.renameTo(sidecar)) {
                    sidecar.writeText(json, Charsets.UTF_8)
                    runCatching { tmpSidecar.delete() }
                }
                if (currentOpenSegmentId == id) currentOpenSegmentId = ""
                pruneRingBufferIfNeeded()
                refreshStats(lastSha256 = sha256, lastPath = file.absolutePath)
                _stats.value = _stats.value.copy(lastError = "")
                Log.i(TAG, "Forensic segment sealed: $id (${file.length() / 1024} KB, sha256=${sha256.take(12)}...)")
                val sealedInfo = ForensicSegmentInfo(
                    segmentId = id,
                    startUtcMs = startMs,
                    endUtcMs = endMs,
                    sha256 = sha256,
                    sizeBytes = file.length(),
                    audioSampleRate = sampleRate,
                    cameraId = cameraId,
                    fps = fps,
                )
                runCatching { onSegmentSealed?.invoke(sealedInfo) }
            }.onFailure { err ->
                if (currentOpenSegmentId == id) currentOpenSegmentId = ""
                Log.w(TAG, "Failed sealing forensic segment $id: ${err.message}")
            }
        }

        try {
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
                    try {
                        openNewSegment()
                    } catch (e: Exception) {
                        // Disk full / permission loss: report, back off, and retry instead
                        // of killing the archiver loop.
                        reportWriterError("Segment open failed: ${e.message ?: "I/O error"}")
                        if (!sleepInterruptibly(OPEN_RETRY_BACKOFF_MS)) break
                        continue
                    }
                }
                try {
                    segOut?.write(chunk)
                    segDataBytes += chunk.size
                } catch (e: Exception) {
                    // Disk error mid-segment: seal what we have, then back off and retry.
                    closeCurrentSegment()
                    reportWriterError("Segment write failed: ${e.message ?: "I/O error"}")
                    if (!sleepInterruptibly(OPEN_RETRY_BACKOFF_MS)) break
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
     * Never exposes the currently recording segment.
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
            val info = runCatching {
                val obj = JSONObject(sidecar.readText(Charsets.UTF_8))
                val sha = obj.optString("sha256", "").trim().lowercase(Locale.US)
                if (!ForensicSyncProtocol.isValidSha256(sha)) return@runCatching null
                val actualLen = wavFile.length()
                ForensicSegmentInfo(
                    segmentId = obj.optString("segment_id", stem).ifBlank { stem },
                    startUtcMs = obj.optLong("start_utc_ms", wavFile.lastModified()),
                    endUtcMs = obj.optLong("end_utc_ms", wavFile.lastModified()),
                    sha256 = sha,
                    sizeBytes = actualLen,
                    audioSampleRate = obj.optInt("audio_sample_rate", MonitorProtocol.AUDIO_SAMPLE_RATE),
                    cameraId = obj.optString("camera_id", "none"),
                    fps = obj.optDouble("fps", 0.0).toFloat(),
                )
            }.getOrNull() ?: continue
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
        runCatching { sidecar.delete() }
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
                runCatching { oldest.delete() }
                runCatching { sidecar.delete() }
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
        private const val MAX_QUEUE_CHUNKS = 64
        private const val OPEN_RETRY_BACKOFF_MS = 1_000L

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
