package com.shamim.remotemonitor.family

import com.shamim.remotemonitor.analysis.AdaptiveMemoryEngine
import com.shamim.remotemonitor.analysis.AudioSourceType
import com.shamim.remotemonitor.analysis.DriftFrequencyBand
import com.shamim.remotemonitor.analysis.RoomMemoryProfile
import com.shamim.remotemonitor.analysis.SpeakerIdentifier
import com.shamim.remotemonitor.analysis.TemporalLabelTracker
import com.shamim.remotemonitor.analysis.VocabularyEntry
import com.shamim.remotemonitor.analysis.jsonEscape
import com.shamim.remotemonitor.family.db.FamilyDatabase
import kotlin.math.roundToInt
import kotlin.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Encrypted offline-first store for rooms, family biometrics, presence, and the
 * temporal interaction graph. Every public call runs serialized on
 * [Dispatchers.IO] and performs its own transaction; multi-row deletes are done
 * explicitly (never relying on FK enforcement) so behavior is identical on
 * SQLCipher, framework SQLite, and the JDBC test driver.
 *
 * Room/memory/vocabulary semantics mirror [AdaptiveMemoryEngine] exactly
 * (caps, de-dup rules, validation ranges, human-label gate) so JSON migration
 * and JSON export round-trip without loss.
 */
class FamilyInteractionRepository(
    private val db: FamilyDatabase,
    private val vectorIndex: BiometricVectorIndex = CosineBruteForceVectorIndex(),
    private val clock: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    private val dbMutex = Mutex()

    /**
     * Fired after local member/template/tombstone writes (never on sync-apply).
     * Owners use it to trigger debounced delta broadcasts. Must not block.
     */
    var onIdentityChanged: (() -> Unit)? = null

    /**
     * Fired when transcript text or summary text is saved for an interaction.
     */
    var onTranscriptSaved: ((tsMs: Long, roomId: String?, summary: String, transcript: String) -> Unit)? = null

    // ------------------------------------------------------------------ rooms

    suspend fun upsertRoom(
        roomId: String,
        displayName: String,
        baselines: Map<DriftFrequencyBand, Float> = emptyMap(),
        nowMs: Long = clock(),
    ): Boolean = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            val id = roomId.trim()
            val name = displayName.trim()
            if (id.isEmpty() || name.isEmpty()) return@withLock false
            val valid = baselines.filterValues { (it.isFinite()) && (it in BASELINE_DB_MIN..BASELINE_DB_MAX) }
            db.transaction {
                db.roomsQueries.upsertRoom(
                    roomId = id,
                    displayName = name,
                    lowMidDb = valid[DriftFrequencyBand.LOW_MID]?.toDouble(),
                    midHighDb = valid[DriftFrequencyBand.MID_HIGH]?.toDouble(),
                    highDb = valid[DriftFrequencyBand.HIGH]?.toDouble(),
                    updatedAtMs = nowMs,
                )
            }
            true
        }
    }

    suspend fun getRoom(roomId: String): RoomMemoryProfile? = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            val row = db.roomsQueries.selectRoomById(roomId).executeAsOneOrNull()
                ?: return@withLock null
            val staticObjects = db.roomsQueries.selectStaticObjects(roomId).executeAsList().toSet()
            val aliases = db.roomsQueries.selectAliasesForRoom(roomId).executeAsList()
                .associateBy({ it.rawLabel }, { it.alias })
            RoomMemoryProfile(
                roomId = row.roomId,
                displayName = row.displayName,
                acousticBaselineDb = buildMap {
                    row.baselineLowMidDb?.toFloat()?.let { put(DriftFrequencyBand.LOW_MID, it) }
                    row.baselineMidHighDb?.toFloat()?.let { put(DriftFrequencyBand.MID_HIGH, it) }
                    row.baselineHighDb?.toFloat()?.let { put(DriftFrequencyBand.HIGH, it) }
                },
                knownStaticBackground = staticObjects,
                labelAliases = aliases,
                updatedAtUtcMs = row.updatedAtMs,
            )
        }
    }

    suspend fun allRooms(): List<RoomMemoryProfile> = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            db.roomsQueries.selectAllRooms().executeAsList().map { row ->
                val staticObjects = db.roomsQueries.selectStaticObjects(row.roomId).executeAsList().toSet()
                val aliases = db.roomsQueries.selectAliasesForRoom(row.roomId).executeAsList()
                    .associate { it.rawLabel to it.alias }
                RoomMemoryProfile(
                    roomId = row.roomId,
                    displayName = row.displayName,
                    acousticBaselineDb = buildMap {
                        row.baselineLowMidDb?.toFloat()?.let { put(DriftFrequencyBand.LOW_MID, it) }
                        row.baselineMidHighDb?.toFloat()?.let { put(DriftFrequencyBand.MID_HIGH, it) }
                        row.baselineHighDb?.toFloat()?.let { put(DriftFrequencyBand.HIGH, it) }
                    },
                    knownStaticBackground = staticObjects,
                    labelAliases = aliases,
                    updatedAtUtcMs = row.updatedAtMs,
                )
            }
        }
    }

    /** Mirrors the engine: the final room can never be deleted. */
    suspend fun deleteRoom(roomId: String): Boolean = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            if (db.roomsQueries.selectRoomById(roomId).executeAsOneOrNull() == null) {
                return@withLock false
            }
            if (db.roomsQueries.countRooms().executeAsOne() <= 1) return@withLock false
            db.transaction {
                db.roomsQueries.deleteAllStaticObjectsForRoom(roomId)
                db.roomsQueries.deleteAllAliasesForRoom(roomId)
                db.roomsQueries.deleteRoom(roomId)
            }
            true
        }
    }

    /** Merges [baselines] into the stored baseline like the engine does. */
    suspend fun updateBaselines(
        roomId: String,
        baselines: Map<DriftFrequencyBand, Float>,
        nowMs: Long = clock(),
    ): Boolean = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            if (baselines.isEmpty()) return@withLock false
            val valid = baselines.filterValues { it.isFinite() && it in BASELINE_DB_MIN..BASELINE_DB_MAX }
            if (valid.isEmpty()) return@withLock false
            val row = db.roomsQueries.selectRoomById(roomId).executeAsOneOrNull()
                ?: return@withLock false
            val lowMid = valid[DriftFrequencyBand.LOW_MID]?.toDouble() ?: row.baselineLowMidDb
            val midHigh = valid[DriftFrequencyBand.MID_HIGH]?.toDouble() ?: row.baselineMidHighDb
            val high = valid[DriftFrequencyBand.HIGH]?.toDouble() ?: row.baselineHighDb
            db.transaction {
                db.roomsQueries.updateRoomBaselines(
                    roomId = roomId,
                    lowMidDb = lowMid,
                    midHighDb = midHigh,
                    highDb = high,
                    updatedAtMs = nowMs,
                )
            }
            true
        }
    }

    /**
     * Adds a static background label. Human labels are ALWAYS rejected so a
     * person can never be hidden from the monitor (safety invariant).
     */
    suspend fun addStaticObject(
        roomId: String,
        label: String,
        nowMs: Long = clock(),
    ): Boolean = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            if (db.roomsQueries.selectRoomById(roomId).executeAsOneOrNull() == null) {
                return@withLock false
            }
            val clean = TemporalLabelTracker.stripConfidenceSuffix(label)
            val key = TemporalLabelTracker.normalizeSceneLabelKey(clean)
            if (key.isEmpty() || TemporalLabelTracker.isHumanSceneLabel(key)) return@withLock false
            val existing = db.roomsQueries.selectStaticObjects(roomId).executeAsList()
            if (existing.any { TemporalLabelTracker.normalizeSceneLabelKey(it) == key }) {
                return@withLock false
            }
            db.transaction {
                db.roomsQueries.insertStaticObject(roomId, clean, nowMs)
                val count = db.roomsQueries.countStaticObjects(roomId).executeAsOne()
                val overflow = count - AdaptiveMemoryEngine.MAX_STATIC_OBJECTS_PER_ROOM
                if (overflow > 0) {
                    db.roomsQueries.deleteOldestStaticObjects(roomId, overflow)
                }
                db.roomsQueries.touchRoom(updatedAtMs = nowMs, roomId = roomId)
            }
            true
        }
    }

    suspend fun removeStaticObject(
        roomId: String,
        label: String,
        nowMs: Long = clock(),
    ): Boolean = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            val key = TemporalLabelTracker.normalizeSceneLabelKey(label)
            if (key.isEmpty()) return@withLock false
            val existing = db.roomsQueries.selectStaticObjects(roomId).executeAsList()
            val hits = existing.filter { TemporalLabelTracker.normalizeSceneLabelKey(it) == key }
            if (hits.isEmpty()) return@withLock false
            db.transaction {
                hits.forEach { db.roomsQueries.deleteStaticObject(roomId, it) }
                db.roomsQueries.touchRoom(updatedAtMs = nowMs, roomId = roomId)
            }
            true
        }
    }

    suspend fun setLabelAlias(
        roomId: String,
        rawLabel: String,
        alias: String,
        nowMs: Long = clock(),
    ): Boolean = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            if (db.roomsQueries.selectRoomById(roomId).executeAsOneOrNull() == null) {
                return@withLock false
            }
            val rawKey = TemporalLabelTracker.normalizeSceneLabelKey(rawLabel)
            val cleanAlias = sanitizeDisplayText(alias, maxLen = 32)
            if (rawKey.isEmpty() || cleanAlias.isEmpty()) return@withLock false
            db.transaction {
                db.roomsQueries.upsertAlias(roomId, rawKey, cleanAlias)
                db.roomsQueries.touchRoom(updatedAtMs = nowMs, roomId = roomId)
            }
            true
        }
    }

    /** Clears one room's baseline, static objects, and aliases (global memory kept). */
    suspend fun resetRoomMemory(roomId: String, nowMs: Long = clock()): Boolean =
        withContext(Dispatchers.IO) {
            dbMutex.withLock {
                if (db.roomsQueries.selectRoomById(roomId).executeAsOneOrNull() == null) {
                    return@withLock false
                }
                db.transaction {
                    db.roomsQueries.clearRoomMemory(updatedAtMs = nowMs, roomId = roomId)
                    db.roomsQueries.deleteAllStaticObjectsForRoom(roomId)
                    db.roomsQueries.deleteAllAliasesForRoom(roomId)
                }
                true
            }
        }

    // ------------------------------------------------------- global memory

    suspend fun addVocabularyEntry(
        term: String,
        mistakenAs: String = "",
        translationHint: String = "",
        nowMs: Long = clock(),
    ): Boolean = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            val cleanTerm = sanitizeDisplayText(term, maxLen = 48)
            if (cleanTerm.isEmpty()) return@withLock false
            val key = cleanTerm.lowercase()
            db.transaction {
                db.vocabularyQueries.upsertVocabularyEntry(
                    termKey = key,
                    term = cleanTerm,
                    mistakenAs = sanitizeDisplayText(mistakenAs, maxLen = 48),
                    translationHint = sanitizeDisplayText(translationHint, maxLen = 48),
                    addedAtMs = nowMs,
                    updatedAtMs = nowMs,
                )
                val count = db.vocabularyQueries.countVocabulary().executeAsOne()
                val overflow = count - AdaptiveMemoryEngine.MAX_VOCABULARY_ENTRIES
                if (overflow > 0) {
                    db.vocabularyQueries.deleteOldestVocabulary(overflow)
                }
            }
            true
        }
    }

    suspend fun removeVocabularyEntry(term: String): Boolean = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            val clean = sanitizeDisplayText(term, maxLen = 48)
            if (clean.isEmpty()) return@withLock false
            val key = clean.lowercase()
            val exists = db.vocabularyQueries.selectAllVocabulary().executeAsList()
                .any { it.termKey == key }
            if (!exists) return@withLock false
            db.transaction {
                db.vocabularyQueries.deleteVocabularyEntry(key)
            }
            true
        }
    }

    suspend fun getVocabularyEntries(): List<VocabularyEntry> = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            db.vocabularyQueries.selectAllVocabulary().executeAsList().map { row ->
                VocabularyEntry(
                    term = row.term,
                    mistakenAs = row.mistakenAs,
                    translationHint = row.translationHint,
                    addedAtUtcMs = row.addedAtMs,
                )
            }
        }
    }

    /** Mirrors the engine: the counter increments even when the snippet is blank. */
    suspend fun recordFalseSpeechFeedback(transcriptText: String, nowMs: Long = clock()) {
        withContext(Dispatchers.IO) {
            dbMutex.withLock {
                db.transaction {
                    val current = db.roomsQueries.selectCounter(COUNTER_FALSE_SPEECH).executeAsOneOrNull()?.counterValue ?: 0L
                    db.roomsQueries.upsertCounter(COUNTER_FALSE_SPEECH, current + 1, updatedAtMs = nowMs)
                    val snippet = sanitizeDisplayText(transcriptText, maxLen = 80)
                    if (snippet.isNotEmpty()) {
                        db.vocabularyQueries.deleteFalseSpeechSampleText(snippet)
                        db.vocabularyQueries.insertFalseSpeechSample(snippet, nowMs)
                        val count = db.vocabularyQueries.countFalseSpeechSamples().executeAsOne()
                        val overflow = count - AdaptiveMemoryEngine.MAX_FALSE_SPEECH_SAMPLES
                        if (overflow > 0) {
                            db.vocabularyQueries.deleteOldestFalseSpeechSamples(overflow)
                        }
                    }
                }
            }
        }
    }

    suspend fun getFalseSpeechSamples(): List<String> = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            db.vocabularyQueries.selectFalseSpeechSamples().executeAsList()
        }
    }

    suspend fun recordSpeakerRefinement() {
        withContext(Dispatchers.IO) {
            dbMutex.withLock {
                db.transaction {
                    val current = db.roomsQueries.selectCounter(COUNTER_SPEAKER_REFINEMENTS).executeAsOneOrNull()?.counterValue ?: 0L
                    db.roomsQueries.upsertCounter(COUNTER_SPEAKER_REFINEMENTS, current + 1, updatedAtMs = clock())
                }
            }
        }
    }

    suspend fun recordCorroboratedEvent() {
        withContext(Dispatchers.IO) {
            dbMutex.withLock {
                db.transaction {
                    val current = db.roomsQueries.selectCounter(COUNTER_CORROBORATED).executeAsOneOrNull()?.counterValue ?: 0L
                    db.roomsQueries.upsertCounter(COUNTER_CORROBORATED, current + 1, updatedAtMs = clock())
                }
            }
        }
    }

    suspend fun getCounter(key: String): Int = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            db.roomsQueries.selectCounter(key).executeAsOneOrNull()?.counterValue?.toInt() ?: 0
        }
    }

    /** Absolute counter write used by JSON migration. Prefer the record* methods. */
    suspend fun setCounter(key: String, value: Int) {
        withContext(Dispatchers.IO) {
            dbMutex.withLock {
                db.transaction {
                    db.roomsQueries.upsertCounter(key, value.coerceAtLeast(0).toLong(), updatedAtMs = clock())
                }
            }
        }
    }

    suspend fun getActiveRoomId(): String? = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            db.roomsQueries.selectMeta(META_ACTIVE_ROOM).executeAsOneOrNull()
        }
    }

    suspend fun setActiveRoomId(roomId: String) {
        withContext(Dispatchers.IO) {
            dbMutex.withLock {
                db.transaction {
                    db.roomsQueries.upsertMeta(META_ACTIVE_ROOM, roomId)
                }
            }
        }
    }

    suspend fun getMeta(key: String): String? = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            db.roomsQueries.selectMeta(key).executeAsOneOrNull()
        }
    }

    suspend fun setMeta(key: String, value: String) {
        withContext(Dispatchers.IO) {
            dbMutex.withLock {
                db.transaction {
                    db.roomsQueries.upsertMeta(key, value)
                }
            }
        }
    }

    suspend fun setMetaBatch(entries: Map<String, String>) {
        if (entries.isEmpty()) return
        withContext(Dispatchers.IO) {
            dbMutex.withLock {
                db.transaction {
                    for ((key, value) in entries) {
                        db.roomsQueries.upsertMeta(key, value)
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------- family

    suspend fun createMember(
        displayName: String,
        role: MemberRole,
        aliases: List<String> = emptyList(),
        nowMs: Long = clock(),
    ): FamilyMember? = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            val cleanName = sanitizeDisplayText(displayName, maxLen = 48)
            if (cleanName.isEmpty()) return@withLock null
            val cleanAliases = aliases.map { sanitizeDisplayText(it, maxLen = 48) }
                .filter { it.isNotEmpty() }
                .distinct()
            val member = FamilyMember(
                memberId = newUuidString(),
                displayName = cleanName,
                role = role,
                aliases = cleanAliases,
                createdAtMs = nowMs,
                updatedAtMs = nowMs,
            )
            db.transaction {
                db.familyMembersQueries.insertMember(
                    memberId = member.memberId,
                    displayName = member.displayName,
                    role = member.role.name,
                    aliasesJson = member.aliases.toJsonStringArray(),
                    createdAtMs = member.createdAtMs,
                    updatedAtMs = member.updatedAtMs,
                )
            }
            onIdentityChanged?.invoke()
            member
        }
    }

    suspend fun getMember(memberId: String): FamilyMember? = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            val row = db.familyMembersQueries.selectMemberById(memberId).executeAsOneOrNull()
                ?: return@withLock null
            FamilyMember(
                memberId = row.memberId,
                displayName = row.displayName,
                role = runCatching { MemberRole.valueOf(row.role) }.getOrDefault(MemberRole.GUEST),
                aliases = row.aliasesJson.parseJsonStringArray(),
                createdAtMs = row.createdAtMs,
                updatedAtMs = row.updatedAtMs,
            )
        }
    }

    suspend fun allMembers(): List<FamilyMember> = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            db.familyMembersQueries.selectAllMembers().executeAsList().map { row ->
                FamilyMember(
                    memberId = row.memberId,
                    displayName = row.displayName,
                    role = runCatching { MemberRole.valueOf(row.role) }.getOrDefault(MemberRole.GUEST),
                    aliases = row.aliasesJson.parseJsonStringArray(),
                    createdAtMs = row.createdAtMs,
                    updatedAtMs = row.updatedAtMs,
                )
            }
        }
    }

    suspend fun updateMember(
        memberId: String,
        displayName: String? = null,
        role: MemberRole? = null,
        aliases: List<String>? = null,
        nowMs: Long = clock(),
    ): Boolean = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            val row = db.familyMembersQueries.selectMemberById(memberId).executeAsOneOrNull()
                ?: return@withLock false
            val cleanName = displayName?.let { sanitizeDisplayText(it, maxLen = 48) }
                ?: row.displayName
            if (cleanName.isEmpty()) return@withLock false
            val mergedAliases = aliases
                ?.map { sanitizeDisplayText(it, maxLen = 48) }
                ?.filter { it.isNotEmpty() }
                ?.distinct()
                ?.toJsonStringArray()
                ?: row.aliasesJson
            db.transaction {
                db.familyMembersQueries.updateMember(
                    memberId = memberId,
                    displayName = cleanName,
                    role = role?.name ?: row.role,
                    aliasesJson = mergedAliases,
                    updatedAtMs = nowMs,
                )
            }
            onIdentityChanged?.invoke()
            true
        }
    }

    suspend fun deleteMember(memberId: String, nowMs: Long = clock()): Boolean =
        withContext(Dispatchers.IO) {
            dbMutex.withLock {
                if (db.familyMembersQueries.selectMemberById(memberId).executeAsOneOrNull() == null) {
                    return@withLock false
                }
                db.transaction {
                    // Tombstone the member and every template first for sync propagation.
                    BiometricModality.entries.forEach { modality ->
                        db.familyMembersQueries
                            .selectTemplatesForMemberModality(memberId, modality.name)
                            .executeAsList()
                            .forEach { row ->
                                db.familyMembersQueries.insertTemplateTombstone(row.templateId, nowMs)
                            }
                    }
                    db.familyMembersQueries.insertMemberTombstone(memberId, nowMs)
                    db.familyMembersQueries.deleteTemplatesForMember(memberId)
                db.presenceSessionsQueries.deleteSessionsForMember(memberId)
                db.interactionsQueries.deleteParticipantsForMember(memberId)
                db.interactionsQueries.deleteEdgesForMember(memberId)
                db.familyMembersQueries.deleteMember(memberId)
            }
            onIdentityChanged?.invoke()
            true
        }
    }

    /** One-tap privacy wipe: removes biometric templates, keeps the member record. */
    suspend fun wipeMemberBiometrics(memberId: String, nowMs: Long = clock()): Int =
        withContext(Dispatchers.IO) {
            dbMutex.withLock {
                var removed = 0
                db.transaction {
                    BiometricModality.entries.forEach { modality ->
                        val rows = db.familyMembersQueries
                            .selectTemplatesForMemberModality(memberId, modality.name)
                            .executeAsList()
                        removed += rows.size
                        rows.forEach { row ->
                            db.familyMembersQueries.insertTemplateTombstone(row.templateId, nowMs)
                        }
                    }
                    db.familyMembersQueries.deleteTemplatesForMember(memberId)
                }
                if (removed > 0) {
                    onIdentityChanged?.invoke()
                }
                removed
            }
        }

    // ------------------------------------------------------ gated enrollment

    /**
     * Gated enrollment. TV_MEDIA (or any low-confidence detection) can NEVER
     * create or adapt family templates: requires LIVE_PERSON plus the voice
     * pipeline's source/vad gates, plus either high similarity to the member's
     * existing templates, a corroborated AUDIO_VISUAL observation, or a
     * bootstrap (member has no templates of this modality yet).
     *
     * Stored embeddings are L2-normalized; per member+modality the best
     * [MAX_TEMPLATES_PER_MEMBER_MODALITY] templates survive quality-aware
     * eviction.
     *
     * Face enrollments pass [faceQuality] (crop quality 0..1) instead of VAD:
     * TV_MEDIA is still always rejected, and either a corroborated
     * audiovisual observation or high source confidence plus high face
     * quality is required. Voice behavior is unchanged when it is absent.
     */
    suspend fun enrollTemplate(
        memberId: String,
        modality: BiometricModality,
        embedding: FloatArray,
        qualityScore: Float,
        sourceType: AudioSourceType,
        sourceConfidence: Float,
        vadPeakProb: Float,
        corroboratedAudioVisual: Boolean = false,
        roomId: String? = null,
        faceQuality: Float? = null,
        nowMs: Long = clock(),
        manualOverride: Boolean = false,
    ): EnrollmentResult = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            if (embedding.isEmpty()) {
                return@withLock EnrollmentResult.Rejected("empty embedding")
            }
            if (db.familyMembersQueries.selectMemberById(memberId).executeAsOneOrNull() == null) {
                return@withLock EnrollmentResult.Rejected("unknown member")
            }
            if (sourceType == AudioSourceType.TV_MEDIA) {
                return@withLock EnrollmentResult.Rejected("TV_MEDIA must never adapt family templates")
            }
            if (!manualOverride && sourceConfidence < SpeakerIdentifier.SAFE_ADAPTATION_MIN_SOURCE_CONF) {
                return@withLock EnrollmentResult.Rejected("low source confidence")
            }
            if (modality == BiometricModality.FACE_ARCFACE) {
                // Faces carry no voice activity: the crop-quality gate replaces VAD.
                val minFaceQuality =
                    if (manualOverride) MIN_MANUAL_FACE_QUALITY else MIN_FACE_QUALITY
                if ((faceQuality ?: 0f) < minFaceQuality) {
                    return@withLock EnrollmentResult.Rejected("low face quality")
                }
            } else if (!manualOverride && vadPeakProb < SpeakerIdentifier.SAFE_ADAPTATION_MIN_VAD_PROB) {
                return@withLock EnrollmentResult.Rejected("low voice activity")
            }
            val existing = db.familyMembersQueries
                .selectTemplatesForMemberModality(memberId, modality.name)
                .executeAsList()
            if (existing.any { it.dim.toInt() != embedding.size }) {
                return@withLock EnrollmentResult.Rejected("dimension mismatch")
            }
            if (existing.isNotEmpty() && !corroboratedAudioVisual && !manualOverride) {
                var best = 0f
                for (row in existing) {
                    val stored = row.embeddingBlob.toEmbeddingFloats(row.dim.toInt()) ?: continue
                    val sim = SpeakerIdentifier.cosineSimilarity(embedding, stored)
                    if (sim > best) best = sim
                }
                if (best < SpeakerIdentifier.SAFE_ADAPTATION_MIN_SIMILARITY) {
                    return@withLock EnrollmentResult.Rejected("below adaptation similarity")
                }
            }
            val normalized = embedding.l2Normalized()
            val templateId = newUuidString()
            val quality = qualityScore.coerceIn(0f, 1f)
            db.transaction {
                db.familyMembersQueries.insertTemplate(
                    templateId = templateId,
                    memberId = memberId,
                    modality = modality.name,
                    embeddingBlob = normalized.toEmbeddingBytes(),
                    dim = normalized.size.toLong(),
                    qualityScore = quality.toDouble(),
                    roomId = roomId,
                    sourceConfidence = sourceConfidence.coerceIn(0f, 1f).toDouble(),
                    createdAtMs = nowMs,
                    updatedAtMs = nowMs,
                )
                val count = db.familyMembersQueries
                    .countTemplatesForMemberModality(memberId, modality.name)
                    .executeAsOne()
                val overflow = count - MAX_TEMPLATES_PER_MEMBER_MODALITY
                if (overflow > 0) {
                    val evictedIds = db.familyMembersQueries
                        .selectWorstTemplateIdsForMemberModality(memberId, modality.name, overflow)
                        .executeAsList()
                    for (evictedId in evictedIds) {
                        val existingTomb = db.familyMembersQueries
                            .selectTemplateTombstone(evictedId)
                            .executeAsOneOrNull()?.deletedAtMs
                        db.familyMembersQueries.insertTemplateTombstone(
                            evictedId,
                            maxOf(existingTomb ?: 0L, nowMs),
                        )
                    }
                    db.familyMembersQueries.deleteWorstTemplatesForMemberModality(
                        memberId, modality.name, overflow,
                    )
                }
            }
            onIdentityChanged?.invoke()
            EnrollmentResult.Enrolled(templateId)
        }
    }

    suspend fun matchTopK(
        modality: BiometricModality,
        embedding: FloatArray,
        topK: Int = 5,
    ): List<BiometricVectorIndex.Match> = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            if (embedding.isEmpty()) return@withLock emptyList()
            val candidates = db.familyMembersQueries
                .selectTemplatesByModality(modality.name)
                .executeAsList()
                .mapNotNull { row ->
                    val stored = row.embeddingBlob.toEmbeddingFloats(row.dim.toInt())
                        ?: return@mapNotNull null
                    BiometricVectorIndex.Candidate(
                        templateId = row.templateId,
                        memberId = row.memberId,
                        embedding = stored,
                        qualityScore = row.qualityScore.toFloat(),
                    )
                }
            vectorIndex.rank(embedding, candidates, topK)
        }
    }

    suspend fun templatesForMember(
        memberId: String,
        modality: BiometricModality,
    ): List<BiometricTemplate> = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            db.familyMembersQueries
                .selectTemplatesForMemberModality(memberId, modality.name)
                .executeAsList()
                .mapNotNull { row ->
                    val embedding = row.embeddingBlob.toEmbeddingFloats(row.dim.toInt())
                        ?: return@mapNotNull null
                    BiometricTemplate(
                        templateId = row.templateId,
                        memberId = row.memberId,
                        modality = modality,
                        embedding = embedding,
                        qualityScore = row.qualityScore.toFloat(),
                        roomId = row.roomId,
                        sourceConfidence = row.sourceConfidence.toFloat(),
                        createdAtMs = row.createdAtMs,
                        updatedAtMs = row.updatedAtMs,
                    )
                }
        }
    }

    suspend fun countTemplates(memberId: String, modality: BiometricModality): Int =
        withContext(Dispatchers.IO) {
            dbMutex.withLock {
                db.familyMembersQueries
                    .countTemplatesForMemberModality(memberId, modality.name)
                    .executeAsOne().toInt()
            }
        }

    // --------------------------------------------------------------- presence

    /**
     * Opens a presence session, or returns the member's still-open session
     * (extend-by-continuity) so callers never stack duplicate open sessions.
     */
    suspend fun openSession(
        memberId: String,
        roomId: String? = null,
        trackId: String? = null,
        recognitionSource: RecognitionSource = RecognitionSource.FACE,
        confidence: Float = 0f,
        nowMs: Long = clock(),
    ): PresenceSession? = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            if (db.familyMembersQueries.selectMemberById(memberId).executeAsOneOrNull() == null) {
                return@withLock null
            }
            val open = db.presenceSessionsQueries.selectOpenSessionForMember(memberId)
                .executeAsOneOrNull()
            if (open != null) {
                return@withLock PresenceSession(
                    sessionId = open.sessionId,
                    memberId = open.memberId,
                    roomId = open.roomId,
                    trackId = open.trackId,
                    enteredAtMs = open.enteredAtMs,
                    exitedAtMs = open.exitedAtMs,
                    recognitionSource = runCatching {
                        RecognitionSource.valueOf(open.recognitionSource)
                    }.getOrDefault(RecognitionSource.FACE),
                    confidence = open.confidence.toFloat(),
                )
            }
            val session = PresenceSession(
                sessionId = newUuidString(),
                memberId = memberId,
                roomId = roomId,
                trackId = trackId,
                enteredAtMs = nowMs,
                exitedAtMs = null,
                recognitionSource = recognitionSource,
                confidence = confidence.coerceIn(0f, 1f),
            )
            db.transaction {
                db.presenceSessionsQueries.insertSession(
                    sessionId = session.sessionId,
                    memberId = session.memberId,
                    roomId = session.roomId,
                    trackId = session.trackId,
                    enteredAtMs = session.enteredAtMs,
                    exitedAtMs = null,
                    recognitionSource = session.recognitionSource.name,
                    confidence = session.confidence.toDouble(),
                    updatedAtMs = session.enteredAtMs,
                )
            }
            session
        }
    }

    suspend fun closeSession(sessionId: String, exitedMs: Long = clock(), nowMs: Long = clock()): Boolean =
        withContext(Dispatchers.IO) {
            dbMutex.withLock {
                val row = db.presenceSessionsQueries.selectSessionById(sessionId)
                    .executeAsOneOrNull()
                if (row == null || row.exitedAtMs != null) return@withLock false
                db.transaction {
                    db.presenceSessionsQueries.closeSession(exitedAtMs = exitedMs, sessionId = sessionId, updatedAtMs = nowMs)
                }
                true
            }
        }

    /** Closes every session open since before [staleBeforeMs]; returns the count. */
    suspend fun closeStaleSessions(staleBeforeMs: Long, nowMs: Long = clock()): Int =
        withContext(Dispatchers.IO) {
            dbMutex.withLock {
                val stale = db.presenceSessionsQueries.selectStaleOpenSessions(staleBeforeMs)
                    .executeAsList()
                if (stale.isEmpty()) return@withLock 0
                db.transaction {
                    stale.forEach {
                        db.presenceSessionsQueries.closeSession(exitedAtMs = nowMs, sessionId = it.sessionId, updatedAtMs = nowMs)
                    }
                }
                stale.size
            }
        }

    suspend fun openSessionFor(memberId: String): PresenceSession? = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            val row = db.presenceSessionsQueries.selectOpenSessionForMember(memberId)
                .executeAsOneOrNull() ?: return@withLock null
            PresenceSession(
                sessionId = row.sessionId,
                memberId = row.memberId,
                roomId = row.roomId,
                trackId = row.trackId,
                enteredAtMs = row.enteredAtMs,
                exitedAtMs = row.exitedAtMs,
                recognitionSource = runCatching {
                    RecognitionSource.valueOf(row.recognitionSource)
                }.getOrDefault(RecognitionSource.FACE),
                confidence = row.confidence.toFloat(),
            )
        }
    }

    suspend fun sessionsForMember(memberId: String, limit: Int = 50): List<PresenceSession> =
        withContext(Dispatchers.IO) {
            dbMutex.withLock {
                db.presenceSessionsQueries.selectSessionsForMember(memberId, limit.coerceAtLeast(1).toLong())
                    .executeAsList()
                    .map { row ->
                        PresenceSession(
                            sessionId = row.sessionId,
                            memberId = row.memberId,
                            roomId = row.roomId,
                            trackId = row.trackId,
                            enteredAtMs = row.enteredAtMs,
                            exitedAtMs = row.exitedAtMs,
                            recognitionSource = runCatching {
                                RecognitionSource.valueOf(row.recognitionSource)
                            }.getOrDefault(RecognitionSource.FACE),
                            confidence = row.confidence.toFloat(),
                        )
                    }
            }
        }

    // ----------------------------------------------------------- interactions

    suspend fun startInteraction(
        roomId: String? = null,
        interactionType: InteractionType = InteractionType.CONVERSATION,
        forensicSegmentId: String? = null,
        nowMs: Long = clock(),
    ): Interaction = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            val interaction = Interaction(
                interactionId = newUuidString(),
                roomId = roomId,
                startedAtMs = nowMs,
                endedAtMs = null,
                interactionType = interactionType,
                corroborated = false,
                summaryText = "",
                transcriptText = "",
                forensicSegmentId = forensicSegmentId,
            )
            db.transaction {
                db.interactionsQueries.insertInteraction(
                    interactionId = interaction.interactionId,
                    roomId = interaction.roomId,
                    startedAtMs = interaction.startedAtMs,
                    endedAtMs = null,
                    interactionType = interaction.interactionType.name,
                    corroborated = 0,
                    summaryText = "",
                    transcriptText = "",
                    forensicSegmentId = interaction.forensicSegmentId,
                    updatedAtMs = interaction.startedAtMs,
                )
                pruneOverflowInteractionsInTx(MAX_INTERACTIONS_RETAINED)
            }
            interaction
        }
    }

    suspend fun getInteraction(interactionId: String): Interaction? = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            val row = db.interactionsQueries.selectInteractionById(interactionId)
                .executeAsOneOrNull() ?: return@withLock null
            Interaction(
                interactionId = row.interactionId,
                roomId = row.roomId,
                startedAtMs = row.startedAtMs,
                endedAtMs = row.endedAtMs,
                interactionType = runCatching {
                    InteractionType.valueOf(row.interactionType)
                }.getOrDefault(InteractionType.CONVERSATION),
                corroborated = row.corroborated != 0L,
                summaryText = row.summaryText,
                transcriptText = row.transcriptText,
                forensicSegmentId = row.forensicSegmentId,
            )
        }
    }

    suspend fun recentInteractions(limit: Int = 20): List<Interaction> =
        withContext(Dispatchers.IO) {
            dbMutex.withLock {
                db.interactionsQueries.selectRecentInteractions(limit.coerceAtLeast(1).toLong())
                    .executeAsList()
                    .map { row ->
                        Interaction(
                            interactionId = row.interactionId,
                            roomId = row.roomId,
                            startedAtMs = row.startedAtMs,
                            endedAtMs = row.endedAtMs,
                            interactionType = runCatching {
                                InteractionType.valueOf(row.interactionType)
                            }.getOrDefault(InteractionType.CONVERSATION),
                            corroborated = row.corroborated != 0L,
                            summaryText = row.summaryText,
                            transcriptText = row.transcriptText,
                            forensicSegmentId = row.forensicSegmentId,
                        )
                    }
            }
        }

    /** Sets the final text; FTS triggers re-index the row automatically. */
    suspend fun finishInteraction(
        interactionId: String,
        endedMs: Long = clock(),
        summaryText: String = "",
        transcriptText: String = "",
        nowMs: Long = clock(),
    ): Boolean = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            val existing = db.interactionsQueries.selectInteractionById(interactionId).executeAsOneOrNull()
                ?: return@withLock false
            db.transaction {
                db.interactionsQueries.finishInteraction(
                    interactionId = interactionId,
                    endedAtMs = endedMs,
                    summaryText = summaryText,
                    transcriptText = transcriptText,
                    updatedAtMs = nowMs,
                )
            }
            if (transcriptText.isNotBlank() || summaryText.isNotBlank()) {
                onTranscriptSaved?.invoke(nowMs, existing.roomId, summaryText, transcriptText)
            }
            true
        }
    }

    suspend fun setInteractionCorroborated(interactionId: String, corroborated: Boolean): Boolean =
        withContext(Dispatchers.IO) {
            dbMutex.withLock {
                if (db.interactionsQueries.selectInteractionById(interactionId).executeAsOneOrNull() == null) {
                    return@withLock false
                }
                db.transaction {
                    db.interactionsQueries.updateCorroborated(
                        interactionId = interactionId,
                        corroborated = if (corroborated) 1 else 0,
                        updatedAtMs = clock(),
                    )
                }
                true
            }
        }

    /** Adds a participant, accumulating turns/speaking time across repeat calls. */
    suspend fun addParticipant(
        interactionId: String,
        memberId: String,
        role: ParticipantRole,
        turnDelta: Int = 0,
        speakingDeltaMs: Long = 0,
    ): Boolean = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            if (db.interactionsQueries.selectInteractionById(interactionId).executeAsOneOrNull() == null) {
                return@withLock false
            }
            if (db.familyMembersQueries.selectMemberById(memberId).executeAsOneOrNull() == null) {
                return@withLock false
            }
            val existing = db.interactionsQueries.selectParticipant(interactionId, memberId, role.name)
                .executeAsOneOrNull()
            val turns = ((existing?.turnCount ?: 0L) + turnDelta).coerceAtLeast(0L)
            val speaking = ((existing?.speakingMs ?: 0L) + speakingDeltaMs).coerceAtLeast(0L)
            db.transaction {
                db.interactionsQueries.upsertParticipant(
                    interactionId = interactionId,
                    memberId = memberId,
                    role = role.name,
                    turnCount = turns,
                    speakingMs = speaking,
                )
            }
            true
        }
    }

    suspend fun participantsFor(interactionId: String): List<InteractionParticipant> =
        withContext(Dispatchers.IO) {
            dbMutex.withLock {
                db.interactionsQueries.selectParticipantsForInteraction(interactionId)
                    .executeAsList()
                    .mapNotNull { row ->
                        val role = runCatching { ParticipantRole.valueOf(row.role) }.getOrNull()
                            ?: return@mapNotNull null
                        InteractionParticipant(
                            interactionId = row.interactionId,
                            memberId = row.memberId,
                            role = role,
                            turnCount = row.turnCount.toInt(),
                            speakingMs = row.speakingMs,
                        )
                    }
            }
        }

    suspend fun logEdge(
        fromMemberId: String,
        toMemberId: String,
        interactionId: String? = null,
        roomId: String? = null,
        edgeType: EdgeType = EdgeType.SPOKE_TO,
        weight: Double = 1.0,
        timestampMs: Long = clock(),
    ): InteractionEdge? = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            if (db.familyMembersQueries.selectMemberById(fromMemberId).executeAsOneOrNull() == null) {
                return@withLock null
            }
            if (db.familyMembersQueries.selectMemberById(toMemberId).executeAsOneOrNull() == null) {
                return@withLock null
            }
            if (interactionId != null &&
                db.interactionsQueries.selectInteractionById(interactionId).executeAsOneOrNull() == null
            ) {
                return@withLock null
            }
            val edge = InteractionEdge(
                edgeId = newUuidString(),
                fromMemberId = fromMemberId,
                toMemberId = toMemberId,
                interactionId = interactionId,
                roomId = roomId,
                edgeType = edgeType,
                weight = weight.coerceAtLeast(0.0),
                timestampMs = timestampMs,
            )
            db.transaction {
                db.interactionsQueries.insertEdge(
                    edgeId = edge.edgeId,
                    fromMemberId = edge.fromMemberId,
                    toMemberId = edge.toMemberId,
                    interactionId = edge.interactionId,
                    roomId = edge.roomId,
                    edgeType = edge.edgeType.name,
                    weight = edge.weight,
                    timestampMs = edge.timestampMs,
                )
            }
            edge
        }
    }

    suspend fun edgesFor(interactionId: String): List<InteractionEdge> =
        withContext(Dispatchers.IO) {
            dbMutex.withLock {
                db.interactionsQueries.selectEdgesForInteraction(interactionId)
                    .executeAsList()
                    .mapNotNull { row ->
                        val edgeType = runCatching { EdgeType.valueOf(row.edgeType) }.getOrNull()
                            ?: return@mapNotNull null
                        InteractionEdge(
                            edgeId = row.edgeId,
                            fromMemberId = row.fromMemberId,
                            toMemberId = row.toMemberId,
                            interactionId = row.interactionId,
                            roomId = row.roomId,
                            edgeType = edgeType,
                            weight = row.weight,
                            timestampMs = row.timestampMs,
                        )
                    }
            }
        }

    suspend fun deleteInteraction(interactionId: String): Boolean = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            if (db.interactionsQueries.selectInteractionById(interactionId).executeAsOneOrNull() == null) {
                return@withLock false
            }
            db.transaction {
                db.interactionsQueries.deleteParticipantsForInteraction(interactionId)
                db.interactionsQueries.deleteEdgesForInteraction(interactionId)
                db.interactionsQueries.deleteInteraction(interactionId)
            }
            true
        }
    }

    // ------------------------------------------------------------------ fts

    /** Bilingual FTS5 search over summaries + transcripts (unicode61 tokenizer). */
    suspend fun searchTranscripts(query: String, limit: Int = 20): List<TranscriptHit> {
        val safe = query.toSafeFtsQuery()
        if (safe.isEmpty()) return emptyList()
        return withContext(Dispatchers.IO) {
            dbMutex.withLock {
                db.interactionsFtsQueries.searchTranscripts(safe, limit.coerceAtLeast(1).toLong())
                    .executeAsList()
                    .mapNotNull { row ->
                        val id = row.interactionId ?: return@mapNotNull null
                        TranscriptHit(id, row.rank)
                    }
            }
        }
    }

    // --------------------------------------------------------------- matrix

    /** Daily interaction matrix cells for [fromMs] (inclusive) to [toMs] (exclusive). */
    suspend fun interactionMatrix(fromMs: Long, toMs: Long): List<InteractionMatrixCell> =
        withContext(Dispatchers.IO) {
            dbMutex.withLock {
                db.interactionsQueries.interactionMatrix(fromMs, toMs)
                    .executeAsList()
                    .mapNotNull { row ->
                        val edgeType = runCatching { EdgeType.valueOf(row.edgeType) }.getOrNull()
                            ?: return@mapNotNull null
                        InteractionMatrixCell(
                            dayStartMs = row.dayBucket * DAY_MS,
                            fromMemberId = row.fromMemberId,
                            toMemberId = row.toMemberId,
                            edgeType = edgeType,
                            totalWeight = row.totalWeight,
                            edgeCount = row.edgeCount,
                        )
                    }
            }
        }

    // ------------------------------------------------------------------ ttl

    /**
     * TTL retention: clears forensic-media links older than [ttlDays] while
     * keeping every structured row (interactions, participants, edges).
     * Returns the number of links cleared.
     */
    suspend fun pruneStaleForensicLinks(ttlDays: Int, nowMs: Long = clock()): Int =
        withContext(Dispatchers.IO) {
            dbMutex.withLock {
                val cutoff = nowMs - ttlDays.coerceAtLeast(0) * DAY_MS
                val stale = db.interactionsQueries.countStaleForensicLinks(cutoff).executeAsOne()
                if (stale <= 0) return@withLock 0
                db.transaction {
                    db.interactionsQueries.clearStaleForensicLinks(cutoff)
                }
                stale.toInt()
            }
        }

    /**
     * Enforces bounded table caps on `interactions` (cascading cleanly to participants,
     * edges, and FTS5 triggers) and closed `presence_sessions` so multi-week continuous
     * sessions never degrade query latency or bloat storage.
     */
    suspend fun pruneBoundedHistory(
        maxInteractions: Int = MAX_INTERACTIONS_RETAINED,
        maxClosedSessions: Int = MAX_CLOSED_PRESENCE_SESSIONS_RETAINED,
    ): Int = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            val safeMaxInteractions = maxInteractions.coerceAtLeast(1)
            val safeMaxSessions = maxClosedSessions.coerceAtLeast(1)
            var pruned = 0
            db.transaction {
                pruned += pruneOverflowInteractionsInTx(safeMaxInteractions)
                val closedCount = db.presenceSessionsQueries.countClosedSessions().executeAsOne()
                val sessionOverflow = closedCount - safeMaxSessions
                if (sessionOverflow > 0) {
                    db.presenceSessionsQueries.deleteOldestClosedSessions(sessionOverflow)
                    pruned += sessionOverflow.toInt()
                }
            }
            pruned
        }
    }

    private fun pruneOverflowInteractionsInTx(maxInteractions: Int): Int {
        val total = db.interactionsQueries.countInteractions().executeAsOne()
        val overflow = total - maxInteractions
        if (overflow <= 0) return 0
        val oldestIds = db.interactionsQueries.selectOldestInteractionIds(overflow).executeAsList()
        for (oldId in oldestIds) {
            db.interactionsQueries.deleteParticipantsForInteraction(oldId)
            db.interactionsQueries.deleteEdgesForInteraction(oldId)
            db.interactionsQueries.deleteInteraction(oldId)
        }
        return oldestIds.size
    }

    // ---------------------------------------------------------------- export

    /**
     * Rebuilds AdaptiveMemoryEngine v1 JSON from DB rows (same shape as
     * `AdaptiveMemoryEngine.toJson()`) so legacy export/tests keep working
     * through `AdaptiveMemoryEngine.fromJson()`.
     */
    suspend fun exportLegacyJson(): String = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            val rooms = db.roomsQueries.selectAllRooms().executeAsList()
            val vocab = db.vocabularyQueries.selectAllVocabulary().executeAsList()
            val samples = db.vocabularyQueries.selectFalseSpeechSamples().executeAsList()
            val activeRoomId = db.roomsQueries.selectMeta(META_ACTIVE_ROOM).executeAsOneOrNull()
                ?: rooms.firstOrNull()?.roomId.orEmpty()
            fun counter(key: String): Long =
                db.roomsQueries.selectCounter(key).executeAsOneOrNull()?.counterValue ?: 0L
            buildString {
                append('{')
                append("\"version\":1,")
                append("\"activeRoomId\":\"").append(jsonEscape(activeRoomId)).append("\",")
                append("\"corroboratedEventsCount\":").append(counter(COUNTER_CORROBORATED)).append(',')
                append("\"falseSpeechFeedbackCount\":").append(counter(COUNTER_FALSE_SPEECH)).append(',')
                append("\"speakerRefinementsCount\":").append(counter(COUNTER_SPEAKER_REFINEMENTS)).append(',')
                append("\"vocabulary\":[")
                vocab.forEachIndexed { idx, v ->
                    if (idx > 0) append(',')
                    append('{')
                    append("\"term\":\"").append(jsonEscape(v.term)).append("\",")
                    append("\"mistakenAs\":\"").append(jsonEscape(v.mistakenAs)).append("\",")
                    append("\"translationHint\":\"").append(jsonEscape(v.translationHint)).append("\",")
                    append("\"addedAtUtcMs\":").append(v.addedAtMs)
                    append('}')
                }
                append("],")
                append("\"falseSpeechSamples\":[")
                samples.forEachIndexed { idx, s ->
                    if (idx > 0) append(',')
                    append('"').append(jsonEscape(s)).append('"')
                }
                append("],")
                append("\"rooms\":[")
                rooms.forEachIndexed { idx, room ->
                    if (idx > 0) append(',')
                    val staticObjects = db.roomsQueries.selectStaticObjects(room.roomId).executeAsList()
                    val aliases = db.roomsQueries.selectAliasesForRoom(room.roomId).executeAsList()
                    append('{')
                    append("\"roomId\":\"").append(jsonEscape(room.roomId)).append("\",")
                    append("\"displayName\":\"").append(jsonEscape(room.displayName)).append("\",")
                    append("\"updatedAtUtcMs\":").append(room.updatedAtMs).append(',')
                    append("\"acousticBaselineDb\":{")
                    val bands = listOf(
                        DriftFrequencyBand.LOW_MID.name to room.baselineLowMidDb,
                        DriftFrequencyBand.MID_HIGH.name to room.baselineMidHighDb,
                        DriftFrequencyBand.HIGH.name to room.baselineHighDb,
                    )
                    bands.filter { (_, v) -> v != null && v.isFinite() }
                        .forEachIndexed { bIdx, (name, value) ->
                            if (bIdx > 0) append(',')
                            val dbValue = value ?: return@forEachIndexed
                            val rounded = ((dbValue.toFloat() * 100f).roundToInt() / 100f)
                            append('"').append(name).append("\":").append(rounded)
                        }
                    append("},")
                    append("\"knownStaticBackground\":[")
                    staticObjects.forEachIndexed { sIdx, obj ->
                        if (sIdx > 0) append(',')
                        append('"').append(jsonEscape(obj)).append('"')
                    }
                    append("],")
                    append("\"labelAliases\":{")
                    aliases.forEachIndexed { aIdx, a ->
                        if (aIdx > 0) append(',')
                        append('"').append(jsonEscape(a.rawLabel)).append("\":\"")
                            .append(jsonEscape(a.alias)).append('"')
                    }
                    append('}')
                    append('}')
                }
                append(']')
                append('}')
            }
        }
    }

    // ---------------------------------------------------------------- helpers

    // ------------------------------------------------------------------ sync

    suspend fun membersUpdatedSince(sinceMs: Long): List<FamilyMember> =
        withContext(Dispatchers.IO) {
            dbMutex.withLock {
                db.familyMembersQueries.selectMembersUpdatedSince(sinceMs)
                    .executeAsList()
                    .map { row ->
                        FamilyMember(
                            memberId = row.memberId,
                            displayName = row.displayName,
                            role = runCatching { MemberRole.valueOf(row.role) }
                                .getOrDefault(MemberRole.GUEST),
                            aliases = row.aliasesJson.parseJsonStringArray(),
                            createdAtMs = row.createdAtMs,
                            updatedAtMs = row.updatedAtMs,
                        )
                    }
            }
        }

    suspend fun templatesUpdatedSince(sinceMs: Long): List<BiometricTemplate> =
        withContext(Dispatchers.IO) {
            dbMutex.withLock {
                db.familyMembersQueries.selectTemplatesUpdatedSince(sinceMs)
                    .executeAsList()
                    .mapNotNull { row ->
                        val modality = runCatching { BiometricModality.valueOf(row.modality) }
                            .getOrNull() ?: return@mapNotNull null
                        val embedding = row.embeddingBlob.toEmbeddingFloats(row.dim.toInt())
                            ?: return@mapNotNull null
                        BiometricTemplate(
                            templateId = row.templateId,
                            memberId = row.memberId,
                            modality = modality,
                            embedding = embedding,
                            qualityScore = row.qualityScore.toFloat(),
                            roomId = row.roomId,
                            sourceConfidence = row.sourceConfidence.toFloat(),
                            createdAtMs = row.createdAtMs,
                            updatedAtMs = row.updatedAtMs,
                        )
                    }
            }
        }

    suspend fun memberTombstonesSince(sinceMs: Long): List<Pair<String, Long>> =
        withContext(Dispatchers.IO) {
            dbMutex.withLock {
                db.familyMembersQueries.selectMemberTombstonesSince(sinceMs)
                    .executeAsList()
                    .map { it.memberId to it.deletedAtMs }
            }
        }

    suspend fun templateTombstonesSince(sinceMs: Long): List<Pair<String, Long>> =
        withContext(Dispatchers.IO) {
            dbMutex.withLock {
                db.familyMembersQueries.selectTemplateTombstonesSince(sinceMs)
                    .executeAsList()
                    .map { it.templateId to it.deletedAtMs }
            }
        }

    suspend fun clearMemberTombstone(memberId: String) {
        withContext(Dispatchers.IO) {
            dbMutex.withLock {
                db.transaction {
                    db.familyMembersQueries.deleteMemberTombstone(memberId)
                }
            }
        }
    }

    suspend fun clearTemplateTombstone(templateId: String) {
        withContext(Dispatchers.IO) {
            dbMutex.withLock {
                db.transaction {
                    db.familyMembersQueries.deleteTemplateTombstone(templateId)
                }
            }
        }
    }

    suspend fun pruneTombstones(olderThanMs: Long): Int = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            val members = db.familyMembersQueries.selectMemberTombstonesSince(0L)
                .executeAsList()
                .count { it.deletedAtMs < olderThanMs }
            val templates = db.familyMembersQueries.selectTemplateTombstonesSince(0L)
                .executeAsList()
                .count { it.deletedAtMs < olderThanMs }
            val interactions = db.interactionsQueries.selectDeletedInteractionTombstonesSince(0L)
                .executeAsList()
                .count { it.deletedAtMs < olderThanMs }
            val rooms = db.roomsQueries.selectDeletedRoomTombstonesSince(0L)
                .executeAsList()
                .count { it.deletedAtMs < olderThanMs }
            val total = members + templates + interactions + rooms
            if (total > 0) {
                db.transaction {
                    db.familyMembersQueries.pruneMemberTombstones(olderThanMs)
                    db.familyMembersQueries.pruneTemplateTombstones(olderThanMs)
                    db.interactionsQueries.pruneDeletedInteractionTombstones(olderThanMs)
                    db.roomsQueries.pruneDeletedRoomTombstones(olderThanMs)
                }
            }
            total
        }
    }

    /**
     * Applies a remotely edited member with last-writer-wins by updatedMs
     * (ties keep the local row). Returns false when rejected or invalid.
     */
    suspend fun applyRemoteMember(member: FamilyMember): Boolean = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            if (member.memberId.isBlank() || member.displayName.isBlank()) return@withLock false
            if (member.createdAtMs < 0 || member.updatedAtMs < 0) return@withLock false
            val local = db.familyMembersQueries.selectMemberById(member.memberId)
                .executeAsOneOrNull()
            if (local != null && local.updatedAtMs >= member.updatedAtMs) return@withLock false
            val tomb = db.familyMembersQueries.selectMemberTombstone(member.memberId)
                .executeAsOneOrNull()?.deletedAtMs
            if (tomb != null && tomb >= member.updatedAtMs) return@withLock false
            db.transaction {
                if (local == null) {
                    db.familyMembersQueries.insertMember(
                        memberId = member.memberId,
                        displayName = member.displayName,
                        role = member.role.name,
                        aliasesJson = member.aliases.toJsonStringArray(),
                        createdAtMs = member.createdAtMs,
                        updatedAtMs = member.updatedAtMs,
                    )
                } else {
                    db.familyMembersQueries.updateMember(
                        memberId = member.memberId,
                        displayName = member.displayName,
                        role = member.role.name,
                        aliasesJson = member.aliases.toJsonStringArray(),
                        updatedAtMs = member.updatedAtMs,
                    )
                }
                db.familyMembersQueries.deleteMemberTombstone(member.memberId)
            }
            true
        }
    }

    /** Last-writer-wins apply for a remote template. See [applyRemoteMember]. */
    suspend fun applyRemoteTemplate(template: BiometricTemplate): Boolean =
        withContext(Dispatchers.IO) {
            dbMutex.withLock {
                if (template.templateId.isBlank() || template.memberId.isBlank()) return@withLock false
                if (template.embedding.isEmpty()) return@withLock false
                if (template.createdAtMs < 0 || template.updatedAtMs < 0) return@withLock false
                val local = db.familyMembersQueries.selectTemplateById(template.templateId)
                    .executeAsOneOrNull()
                if (local != null && local.updatedAtMs >= template.updatedAtMs) return@withLock false
                val tomb = db.familyMembersQueries.selectTemplateTombstone(template.templateId)
                    .executeAsOneOrNull()?.deletedAtMs
                if (tomb != null && tomb >= template.updatedAtMs) return@withLock false
                // Guard FK integrity: template requires its parent member row to exist first.
                if (db.familyMembersQueries.selectMemberById(template.memberId).executeAsOneOrNull() == null) {
                    return@withLock false
                }
                db.transaction {
                    if (local == null) {
                        db.familyMembersQueries.insertTemplate(
                            templateId = template.templateId,
                            memberId = template.memberId,
                            modality = template.modality.name,
                            embeddingBlob = template.embedding.toEmbeddingBytes(),
                            dim = template.embedding.size.toLong(),
                            qualityScore = template.qualityScore.toDouble(),
                            roomId = template.roomId,
                            sourceConfidence = template.sourceConfidence.toDouble(),
                            createdAtMs = template.createdAtMs,
                            updatedAtMs = template.updatedAtMs,
                        )
                    } else {
                        db.familyMembersQueries.updateTemplate(
                            templateId = template.templateId,
                            memberId = template.memberId,
                            modality = template.modality.name,
                            embeddingBlob = template.embedding.toEmbeddingBytes(),
                            dim = template.embedding.size.toLong(),
                            qualityScore = template.qualityScore.toDouble(),
                            roomId = template.roomId,
                            sourceConfidence = template.sourceConfidence.toDouble(),
                            createdAtMs = template.createdAtMs,
                            updatedAtMs = template.updatedAtMs,
                        )
                    }
                    db.familyMembersQueries.deleteTemplateTombstone(template.templateId)
                }
                true
            }
        }

    /**
     * Applies a remote member delete unless a strictly newer local edit wins.
     * Cascades to the member's local rows (templates, sessions, participants,
     * edges) and records tombstones for propagation.
     */
    suspend fun applyRemoteMemberDelete(memberId: String, deletedAtMs: Long): Boolean =
        withContext(Dispatchers.IO) {
            dbMutex.withLock {
                if (memberId.isBlank() || deletedAtMs < 0) return@withLock false
                val local = db.familyMembersQueries.selectMemberById(memberId)
                    .executeAsOneOrNull()
                if (local != null && local.updatedAtMs > deletedAtMs) return@withLock false
                val existingTomb = db.familyMembersQueries.selectMemberTombstone(memberId)
                    .executeAsOneOrNull()?.deletedAtMs
                val tombMs = maxOf(existingTomb ?: 0L, deletedAtMs)
                db.transaction {
                    if (local != null) {
                        BiometricModality.entries.forEach { modality ->
                            db.familyMembersQueries
                                .selectTemplatesForMemberModality(memberId, modality.name)
                                .executeAsList()
                                .forEach { row ->
                                    val existingTemplateTomb = db.familyMembersQueries
                                        .selectTemplateTombstone(row.templateId)
                                        .executeAsOneOrNull()?.deletedAtMs
                                    db.familyMembersQueries.insertTemplateTombstone(
                                        row.templateId,
                                        maxOf(existingTemplateTomb ?: 0L, tombMs),
                                    )
                                }
                        }
                        db.familyMembersQueries.deleteTemplatesForMember(memberId)
                        db.presenceSessionsQueries.deleteSessionsForMember(memberId)
                        db.interactionsQueries.deleteParticipantsForMember(memberId)
                        db.interactionsQueries.deleteEdgesForMember(memberId)
                        db.familyMembersQueries.deleteMember(memberId)
                    }
                    db.familyMembersQueries.insertMemberTombstone(memberId, tombMs)
                }
                true
            }
        }

    /** Applies a remote template delete unless a strictly newer local edit wins. */
    suspend fun applyRemoteTemplateDelete(templateId: String, deletedAtMs: Long): Boolean =
        withContext(Dispatchers.IO) {
            dbMutex.withLock {
                if (templateId.isBlank() || deletedAtMs < 0) return@withLock false
                val local = db.familyMembersQueries.selectTemplateById(templateId)
                    .executeAsOneOrNull()
                if (local != null && local.updatedAtMs > deletedAtMs) return@withLock false
                val existingTomb = db.familyMembersQueries.selectTemplateTombstone(templateId)
                    .executeAsOneOrNull()?.deletedAtMs
                db.transaction {
                    if (local != null) {
                        db.familyMembersQueries.deleteTemplateById(templateId)
                    }
                    db.familyMembersQueries.insertTemplateTombstone(
                        templateId,
                        maxOf(existingTomb ?: 0L, deletedAtMs),
                    )
                }
                true
            }
        }

    // ------------------------------------------------------------------ full-table sync reads

    suspend fun roomsUpdatedSince(sinceMs: Long): List<SyncRoom> = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            db.roomsQueries.selectRoomsUpdatedSince(sinceMs)
                .executeAsList()
                .map { row ->
                    SyncRoom(
                        roomId = row.roomId,
                        displayName = row.displayName,
                        updatedAtMs = row.updatedAtMs,
                    )
                }
        }
    }

    suspend fun interactionsUpdatedSince(sinceMs: Long): List<SyncInteraction> = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            db.interactionsQueries.selectInteractionsUpdatedSince(sinceMs)
                .executeAsList()
                .map { row ->
                    SyncInteraction(
                        interactionId = row.interactionId,
                        roomId = row.roomId,
                        startedAtMs = row.startedAtMs,
                        endedAtMs = row.endedAtMs,
                        interactionType = row.interactionType,
                        summaryText = row.summaryText,
                        transcriptText = row.transcriptText,
                        updatedAtMs = row.updatedAtMs,
                    )
                }
        }
    }

    suspend fun presenceSessionsUpdatedSince(sinceMs: Long): List<SyncPresenceSession> = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            db.presenceSessionsQueries.selectPresenceSessionsUpdatedSince(sinceMs)
                .executeAsList()
                .map { row ->
                    SyncPresenceSession(
                        sessionId = row.sessionId,
                        memberId = row.memberId,
                        roomId = row.roomId,
                        trackId = row.trackId,
                        enteredAtMs = row.enteredAtMs,
                        exitedAtMs = row.exitedAtMs,
                        updatedAtMs = row.updatedAtMs,
                    )
                }
        }
    }

    suspend fun vocabularyUpdatedSince(sinceMs: Long): List<SyncVocabularyEntry> = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            db.vocabularyQueries.selectVocabularyUpdatedSince(sinceMs)
                .executeAsList()
                .map { row ->
                    SyncVocabularyEntry(
                        termKey = row.termKey,
                        term = row.term,
                        mistakenAs = row.mistakenAs,
                        translationHint = row.translationHint,
                        addedAtMs = row.addedAtMs,
                        updatedAtMs = row.updatedAtMs,
                    )
                }
        }
    }

    suspend fun countersUpdatedSince(nowMs: Long = clock()): List<SyncCounter> = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            db.roomsQueries.selectCountersUpdatedSince(nowMs)
                .executeAsList()
                .map { row ->
                    SyncCounter(
                        key = row.counterKey,
                        value = row.counterValue,
                        updatedAtMs = row.updatedAtMs,
                    )
                }
        }
    }

    suspend fun roomTombstonesSince(sinceMs: Long): List<Pair<String, Long>> = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            db.roomsQueries.selectDeletedRoomTombstonesSince(sinceMs)
                .executeAsList()
                .map { it.roomId to it.deletedAtMs }
        }
    }

    suspend fun interactionTombstonesSince(sinceMs: Long): List<Pair<String, Long>> = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            db.interactionsQueries.selectDeletedInteractionTombstonesSince(sinceMs)
                .executeAsList()
                .map { it.interactionId to it.deletedAtMs }
        }
    }

    suspend fun clearRoomTombstone(roomId: String) {
        withContext(Dispatchers.IO) {
            dbMutex.withLock {
                db.transaction {
                    db.roomsQueries.deleteDeletedRoomTombstone(roomId)
                }
            }
        }
    }

    suspend fun clearInteractionTombstone(interactionId: String) {
        withContext(Dispatchers.IO) {
            dbMutex.withLock {
                db.transaction {
                    db.interactionsQueries.deleteDeletedInteractionTombstone(interactionId)
                }
            }
        }
    }

    // ------------------------------------------------------------------ full-table sync applies

    /** Last-writer-wins apply for a remote room. */
    suspend fun applyRemoteRoom(room: SyncRoom): Boolean = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            if (room.roomId.isBlank() || room.displayName.isBlank()) return@withLock false
            if (room.updatedAtMs < 0) return@withLock false
            val local = db.roomsQueries.selectRoomById(room.roomId).executeAsOneOrNull()
            if (local != null && local.updatedAtMs >= room.updatedAtMs) return@withLock false
            val tomb = db.roomsQueries.selectDeletedRoomTombstone(room.roomId)
                .executeAsOneOrNull()?.deletedAtMs
            if (tomb != null && tomb >= room.updatedAtMs) return@withLock false
            db.transaction {
                if (local == null) {
                    db.roomsQueries.upsertRoom(
                        roomId = room.roomId,
                        displayName = room.displayName,
                        lowMidDb = null,
                        midHighDb = null,
                        highDb = null,
                        updatedAtMs = room.updatedAtMs,
                    )
                } else {
                    db.roomsQueries.touchRoom(roomId = room.roomId, updatedAtMs = room.updatedAtMs)
                    // Note: display_name/baseline updates require the full upsertRoom path;
                    // callers that need baseline sync should use upsertRoom directly.
                }
                db.roomsQueries.deleteDeletedRoomTombstone(room.roomId)
            }
            true
        }
    }

    /** Last-writer-wins apply for a remote interaction. */
    suspend fun applyRemoteInteraction(interaction: SyncInteraction): Boolean = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            if (interaction.interactionId.isBlank()) return@withLock false
            if (interaction.updatedAtMs < 0) return@withLock false
            val local = db.interactionsQueries.selectInteractionById(interaction.interactionId)
                .executeAsOneOrNull()
            if (local != null && local.updatedAtMs >= interaction.updatedAtMs) return@withLock false
            val tomb = db.interactionsQueries.selectDeletedInteractionTombstone(interaction.interactionId)
                .executeAsOneOrNull()?.deletedAtMs
            if (tomb != null && tomb >= interaction.updatedAtMs) return@withLock false
            db.transaction {
                if (local == null) {
                    db.interactionsQueries.insertInteraction(
                        interactionId = interaction.interactionId,
                        roomId = interaction.roomId,
                        startedAtMs = interaction.startedAtMs,
                        endedAtMs = interaction.endedAtMs,
                        interactionType = interaction.interactionType,
                        corroborated = 0,
                        summaryText = interaction.summaryText,
                        transcriptText = interaction.transcriptText,
                        forensicSegmentId = null,
                        updatedAtMs = interaction.updatedAtMs,
                    )
                } else {
                    db.interactionsQueries.finishInteraction(
                        interactionId = interaction.interactionId,
                        endedAtMs = interaction.endedAtMs ?: local.endedAtMs,
                        summaryText = interaction.summaryText,
                        transcriptText = interaction.transcriptText,
                        updatedAtMs = interaction.updatedAtMs,
                    )
                }
                db.interactionsQueries.deleteDeletedInteractionTombstone(interaction.interactionId)
            }
            val summaryText = interaction.summaryText
            val transcriptText = interaction.transcriptText
            val textChanged = local == null ||
                local.transcriptText != transcriptText ||
                local.summaryText != summaryText
            if (textChanged && (transcriptText.isNotBlank() || summaryText.isNotBlank())) {
                val eventTsMs = interaction.endedAtMs?.takeIf { it > 0L }
                    ?: interaction.startedAtMs.takeIf { it > 0L }
                    ?: interaction.updatedAtMs.takeIf { it > 0L }
                    ?: clock()
                val roomId = interaction.roomId
                onTranscriptSaved?.invoke(eventTsMs, roomId, summaryText, transcriptText)
            }
            true
        }
    }

    /** Last-writer-wins apply for a remote presence session. */
    suspend fun applyRemotePresenceSession(session: SyncPresenceSession): Boolean = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            if (session.sessionId.isBlank() || session.memberId.isBlank()) return@withLock false
            if (session.enteredAtMs < 0 || session.updatedAtMs < 0) return@withLock false
            if (session.exitedAtMs != null && session.exitedAtMs < session.enteredAtMs) return@withLock false
            // Guard FK integrity: presence_sessions.member_id references family_members(member_id).
            if (db.familyMembersQueries.selectMemberById(session.memberId).executeAsOneOrNull() == null) {
                return@withLock false
            }
            val local = db.presenceSessionsQueries.selectSessionById(session.sessionId)
                .executeAsOneOrNull()
            if (local != null && local.updatedAtMs >= session.updatedAtMs) return@withLock false
            db.transaction {
                if (local == null) {
                    db.presenceSessionsQueries.insertSession(
                        sessionId = session.sessionId,
                        memberId = session.memberId,
                        roomId = session.roomId,
                        trackId = session.trackId,
                        enteredAtMs = session.enteredAtMs,
                        exitedAtMs = session.exitedAtMs,
                        recognitionSource = "FACE",
                        confidence = 0.0,
                        updatedAtMs = session.updatedAtMs,
                    )
                } else {
                    db.presenceSessionsQueries.closeSession(
                        exitedAtMs = session.exitedAtMs ?: local.exitedAtMs,
                        sessionId = session.sessionId,
                        updatedAtMs = session.updatedAtMs,
                    )
                }
                val closedCount = db.presenceSessionsQueries.countClosedSessions().executeAsOne()
                val overflow = closedCount - MAX_CLOSED_PRESENCE_SESSIONS_RETAINED
                if (overflow > 0) {
                    db.presenceSessionsQueries.deleteOldestClosedSessions(overflow)
                }
            }
            true
        }
    }

    /** Last-writer-wins apply for a remote vocabulary entry. */
    suspend fun applyRemoteVocabularyEntry(entry: SyncVocabularyEntry): Boolean = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            if (entry.termKey.isBlank() || entry.term.isBlank()) return@withLock false
            if (entry.updatedAtMs < 0) return@withLock false
            db.transaction {
                db.vocabularyQueries.upsertVocabularyEntry(
                    termKey = entry.termKey,
                    term = entry.term,
                    mistakenAs = entry.mistakenAs,
                    translationHint = entry.translationHint,
                    addedAtMs = entry.addedAtMs,
                    updatedAtMs = entry.updatedAtMs,
                )
            }
            true
        }
    }

    /** Applies a remote counter value (last-writer-wins by updatedAtMs). */
    suspend fun applyRemoteCounter(counter: SyncCounter): Boolean = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            if (counter.key.isBlank() || counter.updatedAtMs < 0) return@withLock false
            val local = db.roomsQueries.selectCounter(counter.key).executeAsOneOrNull()
            if (local != null && local.updatedAtMs >= counter.updatedAtMs) return@withLock false
            db.transaction {
                db.roomsQueries.upsertCounter(key = counter.key, value = counter.value, updatedAtMs = counter.updatedAtMs)
            }
            true
        }
    }

    /** Applies a remote room delete unless a strictly newer local edit wins. */
    suspend fun applyRemoteRoomDelete(roomId: String, deletedAtMs: Long): Boolean = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            if (roomId.isBlank() || deletedAtMs < 0) return@withLock false
            val local = db.roomsQueries.selectRoomById(roomId).executeAsOneOrNull()
            if (local != null && local.updatedAtMs > deletedAtMs) return@withLock false
            val existingTomb = db.roomsQueries.selectDeletedRoomTombstone(roomId)
                .executeAsOneOrNull()?.deletedAtMs
            val tombMs = maxOf(existingTomb ?: 0L, deletedAtMs)
            db.transaction {
                if (local != null) {
                    db.roomsQueries.deleteRoom(roomId)
                }
                db.roomsQueries.insertDeletedRoomTombstone(roomId, tombMs)
            }
            true
        }
    }

    /** Applies a remote interaction delete unless a strictly newer local edit wins. */
    suspend fun applyRemoteInteractionDelete(interactionId: String, deletedAtMs: Long): Boolean = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            if (interactionId.isBlank() || deletedAtMs < 0) return@withLock false
            val local = db.interactionsQueries.selectInteractionById(interactionId)
                .executeAsOneOrNull()
            if (local != null && local.updatedAtMs > deletedAtMs) return@withLock false
            val existingTomb = db.interactionsQueries.selectDeletedInteractionTombstone(interactionId)
                .executeAsOneOrNull()?.deletedAtMs
            val tombMs = maxOf(existingTomb ?: 0L, deletedAtMs)
            db.transaction {
                if (local != null) {
                    db.interactionsQueries.deleteInteraction(interactionId)
                }
                db.interactionsQueries.insertDeletedInteractionTombstone(interactionId, tombMs)
            }
            true
        }
    }

    /** Stable per-install node id for sync echo suppression. */
    suspend fun getNodeId(): String = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            db.roomsQueries.selectMeta(META_NODE_ID).executeAsOneOrNull()
                ?.takeIf { it.isNotBlank() }
                ?: newUuidString().also { id ->
                    db.transaction {
                        db.roomsQueries.upsertMeta(META_NODE_ID, id)
                    }
                }
        }
    }

    // ------------------------------------------------------------------ auto-enrollment for unknown faces

    /**
     * Auto-enroll an unknown face as a new GUEST member with a template.
     * Used when a face doesn't match any existing member but should still be saved.
     * Returns the new memberId, or null if enrollment failed.
     */
    suspend fun autoEnrollUnknownFace(
        embedding: FloatArray,
        qualityScore: Float,
        sourceConfidence: Float,
        roomId: String? = null,
        faceQuality: Float? = null,
        displayName: String? = null,
        nowMs: Long = clock(),
    ): String? = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            if (embedding.isEmpty()) return@withLock null

            // Create a GUEST member with optional display name (e.g., "Face 1", or auto-generated)
            val cleanName = displayName?.takeIf { it.isNotBlank() }
                ?: "Guest_${System.currentTimeMillis().toString().takeLast(4)}"
            val cleanNameSanitized = sanitizeDisplayText(cleanName, maxLen = 48).takeIf { it.isNotEmpty() }
                ?: "Guest_${nowMs.toString().takeLast(4)}"

            val member = FamilyMember(
                memberId = newUuidString(),
                displayName = cleanNameSanitized,
                role = MemberRole.GUEST,
                aliases = emptyList(),
                createdAtMs = nowMs,
                updatedAtMs = nowMs,
            )
            db.transaction {
                db.familyMembersQueries.insertMember(
                    memberId = member.memberId,
                    displayName = member.displayName,
                    role = member.role.name,
                    aliasesJson = member.aliases.toJsonStringArray(),
                    createdAtMs = member.createdAtMs,
                    updatedAtMs = member.updatedAtMs,
                )
            }

            // Now enroll the template for this new member
            val enrollResult = enrollTemplate(
                memberId = member.memberId,
                modality = BiometricModality.FACE_ARCFACE,
                embedding = embedding,
                qualityScore = qualityScore,
                sourceType = AudioSourceType.LIVE_PERSON,
                sourceConfidence = sourceConfidence,
                vadPeakProb = 0f,
                faceQuality = faceQuality,
                nowMs = nowMs,
                manualOverride = true,
            )

            if (enrollResult is EnrollmentResult.Enrolled) {
                onIdentityChanged?.invoke()
                member.memberId
            } else {
                // Clean up the member if template enrollment failed
                db.familyMembersQueries.deleteMember(member.memberId)
                null
            }
        }
    }

    // ------------------------------------------------------------------ face image storage

    /** Stores a face image for a template. Returns true if successful. */
    suspend fun storeFaceImage(
        templateId: String,
        imageBlob: ByteArray,
        compressionRatio: Float = 1.0f,
        nowMs: Long = clock(),
    ): Boolean = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            if (templateId.isBlank() || imageBlob.isEmpty()) return@withLock false
            // Verify template exists
            if (db.familyMembersQueries.selectTemplateById(templateId)
                    .executeAsOneOrNull() == null) {
                return@withLock false
            }
            val imageId = newUuidString()
            db.transaction {
                db.familyMembersQueries.insertFaceImage(
                    imageId = imageId,
                    templateId = templateId,
                    imageBlob = imageBlob,
                    compressionRatio = compressionRatio.toDouble(),
                    createdAtMs = nowMs,
                    updatedAtMs = nowMs,
                )
            }
            true
        }
    }

    /** Retrieves the face image for a template. Returns null if not found. */
    suspend fun getFaceImageForTemplate(templateId: String): FaceImage? = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            val row = db.familyMembersQueries.selectFaceImageByTemplateId(templateId)
                .executeAsOneOrNull() ?: return@withLock null
            FaceImage(
                imageId = row.imageId,
                templateId = row.templateId,
                imageBlob = row.imageBlob,
                compressionRatio = row.compressionRatio.toFloat(),
                createdAtMs = row.createdAtMs,
                updatedAtMs = row.updatedAtMs,
            )
        }
    }

    /** Deletes face image for a template. */
    suspend fun deleteFaceImage(templateId: String) = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            db.familyMembersQueries.deleteFaceImageByTemplateId(templateId)
        }
    }

    // ------------------------------------------------------------------ template retention

    /**
     * Prunes templates older than the retention period.
     * Returns count of pruned templates.
     */
    suspend fun pruneOldTemplates(
        retentionDays: Int,
        nowMs: Long = clock(),
    ): Int = withContext(Dispatchers.IO) {
        val cutoff = nowMs - retentionDays * DAY_MS
        dbMutex.withLock {
            // Get templates to prune (older than cutoff)
            val oldTemplates = db.familyMembersQueries
                .selectTemplatesOlderThan(cutoff)
                .executeAsList()

            var pruned = 0
            db.transaction {
                for (row in oldTemplates) {
                    db.familyMembersQueries.deleteTemplateById(row.templateId)
                    db.familyMembersQueries.insertTemplateTombstone(row.templateId, nowMs)
                    pruned++
                }
            }
            if (pruned > 0) {
                onIdentityChanged?.invoke()
            }
            pruned
        }
    }

    /** Same sanitization the engine applies to display text and terms. */
    private fun sanitizeDisplayText(raw: String, maxLen: Int): String =
        raw.trim()
            .replace(CONTROL_WHITESPACE_REGEX, " ")
            .replace(WHITESPACE_RUN_REGEX, " ")
            .take(maxLen)
            .trim()

    companion object {
        const val COUNTER_CORROBORATED = "corroborated_events"
        const val COUNTER_FALSE_SPEECH = "false_speech_feedback"
        const val COUNTER_SPEAKER_REFINEMENTS = "speaker_refinements"
        const val META_ACTIVE_ROOM = "active_room_id"
        const val META_MIGRATED = "legacy_json_migrated"
        const val META_NODE_ID = "sync_node_id"
        const val META_SYNC_WM_PREFIX = "sync_wm_"
        const val META_SYNC_SENT_PREFIX = "sync_sent_"
        const val MAX_TEMPLATES_PER_MEMBER_MODALITY = 15
        const val MAX_INTERACTIONS_RETAINED = 5_000
        const val MAX_CLOSED_PRESENCE_SESSIONS_RETAINED = 5_000
        const val MIN_TEMPLATES_TARGET = 5
        const val MIN_FACE_QUALITY = 0.5f
        const val MIN_MANUAL_FACE_QUALITY = 0.15f
        const val BASELINE_DB_MIN = -115f
        const val BASELINE_DB_MAX = 0f
        const val DAY_MS = 86_400_000L

        private val CONTROL_WHITESPACE_REGEX = Regex("[\\r\\n\\t]+")
        private val WHITESPACE_RUN_REGEX = Regex("\\s+")
    }
}
