package com.shamim.remotemonitor.storage

import android.os.Build
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicLong

/**
 * Atomic persistence, SHA-256 verification, and `failed_healed/` quarantine utilities.
 *
 * All state writes go to a same-filesystem `.tmp` file, flush + `fsync`, verify size,
 * and atomically replace the destination without deleting an existing target first.
 */
object AtomicFileOps {
    const val QUARANTINE_DIR_NAME = "failed_healed"
    private val tmpSeq = AtomicLong(0L)

    fun writeBytesAtomically(
        target: File,
        bytes: ByteArray,
        requireNonZero: Boolean = true,
    ) {
        if (requireNonZero && bytes.isEmpty()) {
            throw IOException("Refusing to write zero-length atomic payload to ${target.name}")
        }
        val parent = target.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val tmp = File(parent, ".${target.name}.${tmpSeq.incrementAndGet()}.tmp")
        var succeeded = false
        try {
            FileOutputStream(tmp).use { fos ->
                fos.write(bytes)
                fos.flush()
                fos.fd.sync()
            }
            if (tmp.length() != bytes.size.toLong()) {
                throw IOException("Short write to ${tmp.name}: expected ${bytes.size}, got ${tmp.length()}")
            }
            atomicReplace(tmp, target)
            succeeded = true
        } finally {
            if (!succeeded && tmp.exists()) {
                runCatching { tmp.delete() }
            }
        }
    }

    fun writeTextAtomically(
        target: File,
        text: String,
        requireNonZero: Boolean = true,
    ) {
        writeBytesAtomically(
            target = target,
            bytes = text.toByteArray(StandardCharsets.UTF_8),
            requireNonZero = requireNonZero,
        )
    }

    /**
     * Atomically replaces [target] with [source] on the same filesystem without
     * ever unlinking [target] before replacement succeeds.
     */
    fun atomicReplace(source: File, target: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                Files.move(
                    source.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
                return
            } catch (_: UnsupportedOperationException) {
                // Fall through to standard REPLACE_EXISTING on filesystems without ATOMIC_MOVE.
            } catch (_: IOException) {
                // Retry with non-atomic REPLACE_EXISTING if cross-mount or FS quirk.
            }
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
            return
        }
        if (source.renameTo(target)) return
        // Pre-API-26 safe backup swap: never leave target missing if rename fails.
        val backup = File(target.parentFile, ".${target.name}.${tmpSeq.incrementAndGet()}.bak")
        if (target.exists() && !target.renameTo(backup)) {
            throw IOException("Could not stage backup for ${target.name}")
        }
        if (source.renameTo(target)) {
            if (backup.exists()) runCatching { backup.delete() }
            return
        }
        // Roll back backup if replacement failed.
        if (backup.exists()) runCatching { backup.renameTo(target) }
        throw IOException("Atomic rename failed: ${source.name} -> ${target.name}")
    }

    fun fsyncFile(file: File) {
        FileOutputStream(file, true).use { fos ->
            fos.flush()
            fos.fd.sync()
        }
    }

    fun sha256Hex(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(16 * 1024)
        FileInputStream(file).use { fis ->
            while (true) {
                val n = fis.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    fun deleteIfSha256Matches(file: File, expectedSha256: String): Boolean {
        if (!file.exists() || expectedSha256.isBlank()) return false
        val actual = runCatching { sha256Hex(file) }.getOrNull() ?: return false
        return actual.equals(expectedSha256.trim(), ignoreCase = true) && file.delete()
    }

    /**
     * Moves a corrupt [source] file (or persists [rawBytes]) into `<baseDir>/failed_healed/`
     * alongside a paired `*_YYYYMMDD_HHMMSS_diagnostic.txt` file containing failure context.
     * Enforces [maxQuarantineFiles] retention so quarantine cannot exhaust storage.
     */
    fun quarantine(
        baseDir: File,
        artifactPrefix: String,
        reason: String,
        diagnosticDetail: String,
        source: File? = null,
        rawBytes: ByteArray? = null,
        rawExtension: String = "bin",
        maxQuarantineFiles: Int = 60,
    ): File? = runCatching {
        val qDir = File(baseDir, QUARANTINE_DIR_NAME).apply { mkdirs() }
        val stamp = utcTimestamp()
        val safePrefix = artifactPrefix.replace(SAFE_NAME_REGEX, "_").take(48).ifBlank { "artifact" }
        val baseName = "${safePrefix}_${stamp}"

        var quarantinedArtifact: File? = null
        if (source != null && source.exists()) {
            val ext = source.extension.takeIf { it.isNotBlank() }?.let { ".$it" }.orEmpty()
            val dest = File(qDir, "$baseName$ext")
            runCatching { atomicReplace(source, dest) }
                .onFailure {
                    // Fallback copy if source is on a different mount/partition.
                    val bytes = source.readBytes()
                    if (bytes.isNotEmpty()) {
                        writeBytesAtomically(dest, bytes, requireNonZero = false)
                        runCatching { source.delete() }
                    }
                }
            quarantinedArtifact = dest
        } else if (rawBytes != null && rawBytes.isNotEmpty()) {
            val ext = rawExtension.trimStart('.').ifBlank { "bin" }
            val dest = File(qDir, "$baseName.$ext")
            writeBytesAtomically(dest, rawBytes, requireNonZero = false)
            quarantinedArtifact = dest
        }

        val diagFile = File(qDir, "${baseName}_diagnostic.txt")
        val body = buildString {
            appendLine("timestamp_utc=$stamp")
            appendLine("artifact_prefix=$safePrefix")
            appendLine("reason=$reason")
            appendLine("source_path=${source?.absolutePath ?: "(in-memory)"}")
            appendLine("quarantined_path=${quarantinedArtifact?.absolutePath ?: "(none)"}")
            if (quarantinedArtifact != null && quarantinedArtifact.exists()) {
                appendLine("quarantined_bytes=${quarantinedArtifact.length()}")
                runCatching { sha256Hex(quarantinedArtifact) }.getOrNull()?.let {
                    appendLine("quarantined_sha256=$it")
                }
            }
            appendLine("--- diagnostic ---")
            appendLine(diagnosticDetail.ifBlank { "(no detail)" })
        }
        writeTextAtomically(diagFile, body, requireNonZero = true)
        pruneQuarantine(qDir, maxQuarantineFiles)
        diagFile
    }.getOrNull()

    private fun pruneQuarantine(qDir: File, maxFiles: Int) {
        val files = qDir.listFiles()?.filter { it.isFile } ?: return
        if (files.size <= maxFiles) return
        files.sortedBy { it.lastModified() }
            .take(files.size - maxFiles)
            .forEach { runCatching { it.delete() } }
    }

    private fun utcTimestamp(): String {
        val fmt = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("UTC")
        return fmt.format(Date())
    }

    private val SAFE_NAME_REGEX = Regex("[^A-Za-z0-9._-]")
}
