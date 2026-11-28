package com.shamim.remotemonitor.family

import com.shamim.remotemonitor.analysis.SimpleJsonParser
import kotlin.math.sqrt
import kotlin.random.Random

/** UUID v4 without any platform API so common and host-test code share it. */
internal fun newUuidString(random: Random = Random.Default): String {
    val bytes = ByteArray(16).also(random::nextBytes)
    bytes[6] = ((bytes[6].toInt() and 0x0F) or 0x40).toByte()
    bytes[8] = ((bytes[8].toInt() and 0x3F) or 0x80).toByte()
    val hex = bytes.joinToString("") {
        ((it.toInt() and 0xFF) + 0x100).toString(16).substring(1)
    }
    return "${hex.substring(0, 8)}-${hex.substring(8, 12)}-" +
        "${hex.substring(12, 16)}-${hex.substring(16, 20)}-${hex.substring(20)}"
}

/** Little-endian float packing for `embedding_blob`. Bit-exact round-trip. */
internal fun FloatArray.toEmbeddingBytes(): ByteArray {
    val out = ByteArray(size * 4)
    forEachIndexed { i, v ->
        val bits = v.toRawBits()
        out[i * 4] = (bits and 0xFF).toByte()
        out[i * 4 + 1] = ((bits ushr 8) and 0xFF).toByte()
        out[i * 4 + 2] = ((bits ushr 16) and 0xFF).toByte()
        out[i * 4 + 3] = ((bits ushr 24) and 0xFF).toByte()
    }
    return out
}

/** Inverse of [toEmbeddingBytes]. Null when the blob size disagrees with [expectedDim]. */
internal fun ByteArray.toEmbeddingFloats(expectedDim: Int): FloatArray? {
    if (expectedDim <= 0 || size != expectedDim * 4) return null
    return FloatArray(expectedDim) { i ->
        val b0 = this[i * 4].toInt() and 0xFF
        val b1 = this[i * 4 + 1].toInt() and 0xFF
        val b2 = this[i * 4 + 2].toInt() and 0xFF
        val b3 = this[i * 4 + 3].toInt() and 0xFF
        Float.fromBits(b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24))
    }
}

internal fun FloatArray.l2Normalized(): FloatArray {
    var sum = 0.0
    for (v in this) sum += (v * v).toDouble()
    if (sum <= 0.0 || !sum.isFinite()) return copyOf()
    val inv = (1.0 / sqrt(sum)).toFloat()
    if (!inv.isFinite()) return copyOf()
    return FloatArray(size) { this[it] * inv }
}

/**
 * Makes arbitrary user text a safe FTS5 `MATCH` argument: every token is
 * double-quoted (inner quotes doubled) and joined with AND, so operators,
 * colons, and parentheses in the input stay literal. Empty when blank.
 */
internal fun String.toSafeFtsQuery(): String {
    val tokens = split(Regex("\\s+"))
        .map { it.trim().replace("\"", "\"\"") }
        .filter { it.isNotEmpty() }
    if (tokens.isEmpty()) return ""
    return tokens.joinToString(" AND ") { "\"$it\"" }
}

internal fun List<String>.toJsonStringArray(): String = buildString {
    append('[')
    this@toJsonStringArray.forEachIndexed { i, s ->
        if (i > 0) append(',')
        append('"')
        for (c in s) {
            when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (c < ' ') {
                    append("\\u")
                    append(c.code.toString(16).padStart(4, '0'))
                } else {
                    append(c)
                }
            }
        }
        append('"')
    }
    append(']')
}

internal fun String.parseJsonStringArray(): List<String> {
    if (isBlank()) return emptyList()
    val parsed = runCatching { SimpleJsonParser(this).parseValue() }.getOrNull()
    return (parsed as? List<*>)?.mapNotNull { it as? String } ?: emptyList()
}
