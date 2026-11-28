package com.shamim.remotemonitor.host

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.core.graphics.get
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.zip.CRC32

/** Atomic, bounded visual memory. Call bitmap methods on a worker, never on the encoder thread. */
class ObjectKnowledgeStore(
    private val file: File,
    private val similarityThreshold: Float = 0.92f,
    private val seenDebounceMs: Long = 2_000L,
) {
    constructor(context: Context) : this(File(context.applicationContext.filesDir, "hud_objects.bin"))

    data class Record(
        val id: String,
        val fingerprint: Long,
        val identification: CloudHudIdentification,
        val source: String,
        val confidence: Float,
        val seenCount: Int,
        val lastSeenMs: Long,
    )

    @Synchronized
    fun remember(fingerprint: Long, identification: CloudHudIdentification, nowMs: Long, source: String = "CLOUD_LIVE"): Record {
        require(source in SOURCES) { "Unsupported HUD knowledge source" }
        require(identification.confidence.isFinite()) { "HUD confidence must be finite" }
        val items = readRecords()?.toMutableList()
            ?: throw IllegalStateException("HUD knowledge store is unreadable; existing file was preserved")
        val matchingIndices = items.indices.filter { similarity(fingerprint, items[it].fingerprint) >= similarityThreshold }
        val taughtIndex = matchingIndices.firstOrNull { items[it].source == "USER_TAUGHT" }
        val idx = taughtIndex ?: matchingIndices.maxByOrNull { similarity(fingerprint, items[it].fingerprint) } ?: -1
        val old = items.getOrNull(idx)
        if (old?.source == "USER_TAUGHT" && source != "USER_TAUGHT") return old
        if (source == "CLOUD_LIVE") {
            require(CloudHudEnrichmentPolicy.canApply(identification)) {
                "Cloud HUD identifications must be specific and at least 0.75 confidence"
            }
        }
        val count = if (old == null) 1 else old.seenCount + if (nowMs - old.lastSeenMs >= seenDebounceMs) 1 else 0
        val next = Record(old?.id ?: UUID.randomUUID().toString(), fingerprint, identification, source,
            if (source == "USER_TAUGHT") 1f else identification.confidence, count, nowMs)
        if (idx >= 0) items[idx] = next else items += next
        writeRecords(items.takeLast(MAX_ENTRIES))
        return next
    }

    @Synchronized
    fun forget(fingerprint: Long): Boolean {
        val records = readRecords() ?: return false
        val remaining = records.filterNot { similarity(fingerprint, it.fingerprint) >= similarityThreshold }
        if (remaining.size == records.size) return false
        writeRecords(remaining)
        return true
    }

    @Synchronized
    fun lookup(fingerprint: Long, nowMs: Long): Record? {
        val records = readRecords() ?: return null
        val matching = records.filter { similarity(fingerprint, it.fingerprint) >= similarityThreshold }
        val best = matching.filter { it.source == "USER_TAUGHT" }
            .maxByOrNull { similarity(fingerprint, it.fingerprint) }
            ?: matching.maxByOrNull { similarity(fingerprint, it.fingerprint) }
            ?: return null
        val countSeen = nowMs >= best.lastSeenMs && nowMs - best.lastSeenMs >= seenDebounceMs
        val updated = if (countSeen) best.copy(seenCount = best.seenCount + 1, lastSeenMs = nowMs) else best
        if (updated != best) writeRecords(records.map { if (it.id == best.id) updated else it })
        return updated
    }

    fun fingerprint(bitmap: Bitmap): Long {
        if (bitmap.width <= 0 || bitmap.height <= 0) return 0L
        val pixels = IntArray(9 * 8)
        for (y in 0 until 8) for (x in 0 until 9) {
            val sx = ((x + .5f) * bitmap.width / 9f).toInt().coerceIn(0, bitmap.width - 1)
            val sy = ((y + .5f) * bitmap.height / 8f).toInt().coerceIn(0, bitmap.height - 1)
            pixels[y * 9 + x] = bitmap[sx, sy]
        }
        var hash = 0L
        var bit = 0
        for (y in 0 until 8) for (x in 0 until 8) {
            if (luma(pixels[y * 9 + x]) > luma(pixels[y * 9 + x + 1])) hash = hash or (1L shl bit)
            bit++
        }
        var color = 0L
        for (y in 0 until 2) for (x in 0 until 2) {
            val c = pixels[(y * 4) * 9 + x * 4]
            val channel = when {
                Color.red(c) >= Color.green(c) && Color.red(c) >= Color.blue(c) -> 0
                Color.green(c) >= Color.blue(c) -> 1
                else -> 2
            }
            color = (color shl 2) or channel.toLong()
        }
        return hash xor (color shl 56)
    }

    private fun similarity(a: Long, b: Long) = 1f - java.lang.Long.bitCount(a xor b) / 64f
    private fun luma(c: Int) = .299f * Color.red(c) + .587f * Color.green(c) + .114f * Color.blue(c)

    private fun readRecords(): List<Record>? {
        if (!file.isFile) return emptyList()
        val bytes = try {
            file.readBytes()
        } catch (error: IOException) {
            android.util.Log.e(TAG, "Unable to read HUD knowledge store (${error.javaClass.simpleName})")
            return null
        }
        if (bytes.isEmpty()) return emptyList()

        return try {
            val input = DataInputStream(ByteArrayInputStream(bytes))
            val count = input.readInt()
            require(count in 0..MAX_ENTRIES) { "Invalid HUD record count" }
            val records = List(count) {
                val id = input.readUTF()
                val hash = input.readLong()
                val label = input.readUTF()
                val category = input.readUTF()
                val n = input.readInt().also { require(it in 0..12) }
                val attrs = List(n) { input.readUTF() }
                val confidence = input.readFloat().also { require(it.isFinite() && it in 0f..1f) }
                val source = input.readUTF().also { require(it in SOURCES) }
                val seen = input.readInt().also { require(it >= 0) }
                val last = input.readLong().also { require(it >= 0L) }
                Record(id, hash, CloudHudIdentification(label, category, attrs, confidence), source, confidence, seen, last)
            }

            when (input.available()) {
                0 -> Unit // Read the legacy format once; the next write migrates it to checksummed format.
                CHECKSUM_BYTES -> {
                    val storedChecksum = input.readInt()
                    val checksum = CRC32().apply { update(bytes, 0, bytes.size - CHECKSUM_BYTES) }.value.toInt()
                    require(storedChecksum == checksum) { "HUD knowledge checksum mismatch" }
                }
                else -> throw IOException("Unexpected trailing bytes in HUD knowledge store")
            }
            records
        } catch (error: Exception) {
            android.util.Log.e(TAG, "Preserving invalid HUD knowledge store (${error.javaClass.simpleName})")
            null
        }
    }

    private fun writeRecords(records: List<Record>) {
        val parent = file.absoluteFile.parentFile
            ?: throw IOException("HUD knowledge store has no parent directory")
        if (!parent.exists() && !parent.mkdirs()) {
            throw IOException("Unable to create HUD knowledge directory")
        }

        val payloadBuffer = ByteArrayOutputStream()
        DataOutputStream(payloadBuffer).use { out ->
            out.writeInt(records.size)
            records.forEach { record ->
                out.writeUTF(record.id.take(80))
                out.writeLong(record.fingerprint)
                out.writeUTF(record.identification.label.take(100))
                out.writeUTF(record.identification.category.take(80))
                val attributes = record.identification.attributes.take(12)
                out.writeInt(attributes.size)
                attributes.forEach { out.writeUTF(it.take(80)) }
                out.writeFloat(record.confidence.coerceIn(0f, 1f))
                out.writeUTF(record.source)
                out.writeInt(record.seenCount.coerceAtLeast(0))
                out.writeLong(record.lastSeenMs.coerceAtLeast(0L))
            }
        }
        val payload = payloadBuffer.toByteArray()
        val checksum = CRC32().apply { update(payload) }.value.toInt()
        val finalBytes = ByteArrayOutputStream(payload.size + CHECKSUM_BYTES).also { output ->
            output.write(payload)
            DataOutputStream(output).use { it.writeInt(checksum) }
        }.toByteArray()

        val temp = File.createTempFile("${file.name}.", ".tmp", parent)
        try {
            FileOutputStream(temp).use { output ->
                output.write(finalBytes)
                output.fd.sync()
            }
            val verified = temp.readBytes()
            require(verified.size == finalBytes.size && verified.contentEquals(finalBytes)) {
                "HUD knowledge temporary snapshot verification failed"
            }
            val verifiedChecksum = CRC32().apply { update(verified, 0, verified.size - CHECKSUM_BYTES) }.value.toInt()
            require(verifiedChecksum == ByteBuffer.wrap(verified, verified.size - CHECKSUM_BYTES, CHECKSUM_BYTES).int) {
                "HUD knowledge temporary checksum verification failed"
            }
            Files.move(
                temp.toPath(),
                file.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    companion object {
        private const val TAG = "ObjectKnowledgeStore"
        private const val MAX_ENTRIES = 256
        private const val CHECKSUM_BYTES = 4
        private val SOURCES = setOf("USER_TAUGHT", "CLOUD_LIVE", "LOCAL")
    }
}
