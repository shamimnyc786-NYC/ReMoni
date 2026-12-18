package com.shamim.remotemonitor.family

/** Family role. Persisted as `name` in `family_members.role`. */
enum class MemberRole {
    PARENT,
    CHILD,
    ELDER,
    CAREGIVER,
    GUEST,
}

/** Biometric modality. Persisted as `name` in `biometric_templates.modality`. */
enum class BiometricModality {
    FACE_ARCFACE,
    VOICE_SPEAKER,
}

/** How a presence session was recognized. */
enum class RecognitionSource {
    FACE,
    VOICE,
    AUDIO_VISUAL,
}

/** Structured interaction type. */
enum class InteractionType {
    CONVERSATION,
    CO_PRESENCE,
    CAREGIVER_CHECKIN,
    CALL_OUT,
}

/** A member's part in an interaction. */
enum class ParticipantRole {
    SPEAKER,
    LISTENER,
    PRESENT,
}

/** Directed edge between two members in the interaction graph. */
enum class EdgeType {
    SPOKE_TO,
    CO_PRESENT_WITH,
    ROOM_HANDOFF,
    CAREGIVER_RESPONSE,
}

data class FamilyMember(
    val memberId: String,
    val displayName: String,
    val role: MemberRole,
    /** Bilingual name variants. Fed into Gemini/Gold Fusion prompts only, never Whisper. */
    val aliases: List<String>,
    val createdAtMs: Long,
    val updatedAtMs: Long,
)

/**
 * One biometric template. [embedding] is always L2-normalized before storage.
 * Content-based equals/hashCode so round-tripped templates compare by value.
 */
data class BiometricTemplate(
    val templateId: String,
    val memberId: String,
    val modality: BiometricModality,
    val embedding: FloatArray,
    val qualityScore: Float,
    val roomId: String?,
    val sourceConfidence: Float,
    val createdAtMs: Long,
    val updatedAtMs: Long,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is BiometricTemplate) return false
        return templateId == other.templateId &&
            memberId == other.memberId &&
            modality == other.modality &&
            embedding.contentEquals(other.embedding) &&
            qualityScore == other.qualityScore &&
            roomId == other.roomId &&
            sourceConfidence == other.sourceConfidence &&
            createdAtMs == other.createdAtMs &&
            updatedAtMs == other.updatedAtMs
    }

    override fun hashCode(): Int {
        var result = templateId.hashCode()
        result = 31 * result + memberId.hashCode()
        result = 31 * result + modality.hashCode()
        result = 31 * result + embedding.contentHashCode()
        result = 31 * result + qualityScore.hashCode()
        result = 31 * result + roomId.hashCode()
        result = 31 * result + sourceConfidence.hashCode()
        result = 31 * result + createdAtMs.hashCode()
        result = 31 * result + updatedAtMs.hashCode()
        return result
    }
}

data class PresenceSession(
    val sessionId: String,
    val memberId: String,
    val roomId: String?,
    val trackId: String?,
    val enteredAtMs: Long,
    /** Null while the session is still open. */
    val exitedAtMs: Long?,
    val recognitionSource: RecognitionSource,
    val confidence: Float,
) {
    val isOpen: Boolean get() = exitedAtMs == null
}

data class Interaction(
    val interactionId: String,
    val roomId: String?,
    val startedAtMs: Long,
    val endedAtMs: Long?,
    val interactionType: InteractionType,
    val corroborated: Boolean,
    val summaryText: String,
    val transcriptText: String,
    /** Cleared by TTL pruning while structured metadata is retained. */
    val forensicSegmentId: String?,
)

data class InteractionParticipant(
    val interactionId: String,
    val memberId: String,
    val role: ParticipantRole,
    val turnCount: Int,
    val speakingMs: Long,
)

data class InteractionEdge(
    val edgeId: String,
    val fromMemberId: String,
    val toMemberId: String,
    val interactionId: String?,
    val roomId: String?,
    val edgeType: EdgeType,
    val weight: Double,
    val timestampMs: Long,
)

data class TranscriptHit(
    val interactionId: String,
    /** FTS5 rank: more negative is a better match. */
    val rank: Double,
)

data class InteractionMatrixCell(
    val dayStartMs: Long,
    val fromMemberId: String,
    val toMemberId: String,
    val edgeType: EdgeType,
    val totalWeight: Double,
    val edgeCount: Long,
)

data class MigrationReport(
    val alreadyMigrated: Boolean,
    val migratedRooms: Int,
    val migratedStaticObjects: Int,
    val migratedAliases: Int,
    val migratedVocabulary: Int,
    val migratedFalseSamples: Int,
    val countersRestored: Boolean,
)

/** Outcome of a gated biometric enrollment attempt. */
sealed interface EnrollmentResult {
    data class Enrolled(val templateId: String) : EnrollmentResult

    data class Rejected(val reason: String) : EnrollmentResult
}

// ---------------------------------------------------------------------
// Lightweight sync models for full-table delta sync (Phase 3 follow-up).
// Each carries [updatedAtMs] as its watermark so SyncEngine can build
// newer-than-watermark batches. Tombstone tables use [deletedAtMs] instead.
// ---------------------------------------------------------------------

/** A room synced between host, viewer, and future workstation clients. */
data class SyncRoom(
    val roomId: String,
    val displayName: String,
    val updatedAtMs: Long,
)

/** An interaction synced between peers. */
data class SyncInteraction(
    val interactionId: String,
    val roomId: String?,
    val startedAtMs: Long,
    val endedAtMs: Long?,
    val interactionType: String,
    val summaryText: String,
    val transcriptText: String,
    val updatedAtMs: Long,
)

/** A presence session synced between peers. */
data class SyncPresenceSession(
    val sessionId: String,
    val memberId: String,
    val roomId: String?,
    val trackId: String?,
    val enteredAtMs: Long,
    val exitedAtMs: Long?,
    val updatedAtMs: Long,
)

/** An interaction participant synced between peers. */
data class SyncParticipant(
    val interactionId: String,
    val memberId: String,
    val role: String,
    val turnCount: Int,
    val speakingMs: Long,
    val updatedAtMs: Long,
)

/** An interaction graph edge synced between peers. */
data class SyncEdge(
    val edgeId: String,
    val fromMemberId: String,
    val toMemberId: String,
    val interactionId: String?,
    val roomId: String?,
    val edgeType: String,
    val weight: Double,
    val timestampMs: Long,
    val updatedAtMs: Long,
)

/** A vocabulary entry synced between peers. */
data class SyncVocabularyEntry(
    val termKey: String,
    val term: String,
    val mistakenAs: String,
    val translationHint: String,
    val addedAtMs: Long,
    val updatedAtMs: Long,
)

/** A named counter synced between peers. */
data class SyncCounter(
    val key: String,
    val value: Long,
    val updatedAtMs: Long,
)

/** One stored face image linked to a biometric template. */
data class FaceImage(
    val imageId: String,
    val templateId: String,
    val imageBlob: ByteArray,
    val compressionRatio: Float,
    val createdAtMs: Long,
    val updatedAtMs: Long,
)
