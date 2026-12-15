package com.shamim.remotemonitor.protocol

/**
 * Prevents protocol downgrade after both peers have proved SEC_V1 support.
 * Once SEC_V1 is established, all control, sync, forensic, and live media frames
 * must arrive inside authenticated [FrameType.SECURE_ENVELOPE] frames; only
 * zero-payload [FrameType.HEARTBEAT] keepalives are allowed in the clear.
 */
object PayloadSecurityPolicy {
    fun allowsPlainFrame(type: FrameType, securePeerEstablished: Boolean): Boolean =
        (!securePeerEstablished) || (type == FrameType.HEARTBEAT)

    /** Only the pairing handshake may reach a viewer in plaintext before its channel exists. */
    fun isHandshakeMessage(message: WireMessage?): Boolean =
        (message is WireMessage.AuthChallenge) || (message is WireMessage.AuthResult)
}

/**
 * RFC 6479-style 64-slot sliding replay protection window for monotonic packet sequence numbers.
 *
 * - Sequence numbers must be strictly positive (`>= 1`).
 * - Rejects duplicates and packets older than `highestSeq - (windowSize - 1)`.
 * - Allows bounded out-of-order delivery within the window without false drops.
 */
class ReplayWindow(private val windowSize: Int = 64) {
    init {
        require((windowSize in 1..64)) { "windowSize must be in 1..64" }
    }

    private var highestSeq: Long = 0L
    private var bitmap: Long = 0L
    private var acceptedCount: Long = 0L
    private var rejectedCount: Long = 0L

    @Synchronized
    fun highestAcceptedSeq(): Long = highestSeq

    @Synchronized
    fun acceptedCount(): Long = acceptedCount

    @Synchronized
    fun rejectedCount(): Long = rejectedCount

    @Synchronized
    fun reset() {
        highestSeq = 0L
        bitmap = 0L
        acceptedCount = 0L
        rejectedCount = 0L
    }

    /**
     * Checks whether [seq] is fresh and advances the sliding window if accepted.
     * Returns `false` if [seq] is `<= 0`, a duplicate, or older than the window.
     */
    @Synchronized
    fun accept(seq: Long): Boolean {
        if (seq <= 0L) {
            rejectedCount++
            return false
        }
        if (highestSeq == 0L) {
            highestSeq = seq
            bitmap = 1L
            acceptedCount++
            return true
        }
        if (seq > highestSeq) {
            val shift = seq - highestSeq
            bitmap = if (shift >= windowSize) {
                1L
            } else {
                (bitmap shl shift.toInt()) or 1L
            }
            highestSeq = seq
            acceptedCount++
            return true
        }
        val delta = highestSeq - seq
        if (delta >= windowSize) {
            rejectedCount++
            return false
        }
        val mask = 1L shl delta.toInt()
        if ((bitmap and mask) != 0L) {
            rejectedCount++
            return false
        }
        bitmap = bitmap or mask
        acceptedCount++
        return true
    }
}

/**
 * Metadata persisted alongside an in-progress `.wav.part` forensic download so interrupted
 * transfers verify they are resuming the exact same segment (matching SHA-256 and total size).
 */
data class ForensicPartMetadata(
    val segmentId: String,
    val expectedSha256: String,
    val expectedTotalBytes: Long,
) {
    fun encode(): String = "$segmentId|${expectedSha256.lowercase()}|$expectedTotalBytes"

    companion object {
        fun decode(raw: String): ForensicPartMetadata? {
            val parts = raw.trim().split("|")
            if (parts.size < 3) return null
            val id = parts[0].trim()
            val sha = parts[1].trim().lowercase()
            val size = parts[2].trim().toLongOrNull() ?: return null
            if (!ForensicSyncProtocol.isValidSegmentId(id)) return null
            if (!ForensicSyncProtocol.isValidSha256(sha)) return null
            if (size <= 0L) return null
            return ForensicPartMetadata(id, sha, size)
        }
    }
}

/**
 * Action decided by [ForensicResumeValidator] when a forensic chunk arrives.
 */
enum class ForensicChunkDecision {
    /** Chunk starts cleanly at `currentPartBytes` (or overlaps slightly and trims to contiguous). */
    ACCEPT_APPEND,
    /** Chunk was already completely written (duplicate retransmit); safely ignore. */
    IGNORE_DUPLICATE,
    /** Chunk starts beyond `currentPartBytes` (sparse gap!) or exceeds `expectedTotalBytes`; reject & re-fetch from `currentPartBytes`. */
    REJECT_GAP_OR_CORRUPT,
}

/**
 * Pure-Kotlin state validator for resumable forensic WAV transfers.
 * Prevents sparse-hole corruption, mismatched resume targets, and oversize/duplicate writes.
 */
object ForensicResumeValidator {
    /**
     * Decides the safe resume byte offset for a partial file given its persisted [meta]
     * and the target [segment]. Returns `0L` (restart from scratch) if metadata is missing,
     * mismatched, or larger than the target segment.
     */
    fun computeSafeResumeOffset(
        existingPartBytes: Long,
        meta: ForensicPartMetadata?,
        segment: ForensicSegmentInfo,
    ): Long {
        if (existingPartBytes <= 0L) return 0L
        if (meta == null) return 0L
        if (meta.segmentId != segment.segmentId) return 0L
        if (!meta.expectedSha256.equals(segment.sha256, ignoreCase = true)) return 0L
        if (meta.expectedTotalBytes != segment.sizeBytes) return 0L
        if (existingPartBytes > segment.sizeBytes) return 0L
        return existingPartBytes
    }

    /**
     * Validates an incoming [chunk] against the current contiguous local byte count
     * [currentPartBytes] and expected total segment length [expectedTotalBytes].
     *
     * Returns `(decision, sliceStartInChunk)` where `sliceStartInChunk` is the offset inside
     * `chunk.data` to start appending when [ForensicChunkDecision.ACCEPT_APPEND] is returned.
     */
    fun validateChunk(
        chunk: ForensicChunkFrame,
        currentPartBytes: Long,
        expectedTotalBytes: Long,
    ): Pair<ForensicChunkDecision, Int> {
        if (chunk.offsetBytes < 0L || chunk.totalBytes <= 0L) {
            return ForensicChunkDecision.REJECT_GAP_OR_CORRUPT to 0
        }
        if (expectedTotalBytes > 0L && chunk.totalBytes != expectedTotalBytes) {
            return ForensicChunkDecision.REJECT_GAP_OR_CORRUPT to 0
        }
        val chunkEnd = chunk.offsetBytes + chunk.data.size.toLong()
        if (chunkEnd > chunk.totalBytes) {
            return ForensicChunkDecision.REJECT_GAP_OR_CORRUPT to 0
        }
        // Gap ahead of what we currently have -> refusing prevents silent zero-filled holes!
        if (chunk.offsetBytes > currentPartBytes) {
            return ForensicChunkDecision.REJECT_GAP_OR_CORRUPT to 0
        }
        // Entire chunk already written -> idempotent duplicate.
        if (chunkEnd <= currentPartBytes) {
            return ForensicChunkDecision.IGNORE_DUPLICATE to 0
        }
        val overlap = (currentPartBytes - chunk.offsetBytes).toInt()
        return ForensicChunkDecision.ACCEPT_APPEND to overlap
    }
}
