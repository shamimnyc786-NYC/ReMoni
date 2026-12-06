package com.shamim.remotemonitor.analysis

import com.shamim.remotemonitor.protocol.MotionSceneSummary
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Room-scoped adaptive memory profile isolating acoustic room-tone baselines,
 * static scene background objects, and user label aliases per monitoring room.
 */
data class RoomMemoryProfile(
    val roomId: String,
    val displayName: String,
    val acousticBaselineDb: Map<DriftFrequencyBand, Float> = emptyMap(),
    val knownStaticBackground: Set<String> = emptySet(),
    val labelAliases: Map<String, String> = emptyMap(),
    val updatedAtUtcMs: Long = 0L,
) {
    val isAcousticBaselineReady: Boolean
        get() = DriftFrequencyBand.entries.all { band ->
            val v = acousticBaselineDb[band]
            (v != null) && v.isFinite()
        }
}

/**
 * Global bilingual vocabulary / phonetic correction entry shared across all rooms.
 */
data class VocabularyEntry(
    val term: String,
    val mistakenAs: String = "",
    val translationHint: String = "",
    val addedAtUtcMs: Long = 0L,
)

/**
 * Cross-modal audio + vision corroboration verdict for a transcript event.
 */
data class CorroborationResult(
    val adjustedConfidence: Float,
    val corroborated: Boolean,
    val downgradedToAmbientMedia: Boolean,
    val tag: String,
)

/**
 * Immutable UI-friendly snapshot of the multi-room adaptive memory state.
 */
data class AdaptiveMemorySnapshot(
    val activeRoomId: String,
    val rooms: List<RoomMemoryProfile>,
    val activeRoom: RoomMemoryProfile,
    val vocabulary: List<VocabularyEntry>,
    val corroboratedEventsCount: Int,
    val falseSpeechFeedbackCount: Int,
    val speakerRefinementsCount: Int,
)

/**
 * Output of a single frame passed through [TemporalLabelTracker].
 */
data class TemporalLabelObservation(
    val confirmedLabels: List<String>,
    val newlyPromotedStatic: Set<String>,
    val stationaryLabels: Set<String>,
)

/**
 * Lightweight pure-Kotlin `2-of-3` frame temporal confirmation hysteresis and stationary-background
 * tracker. Reusable on both Galaxy A56 (`SceneVisionAnalyzer`) and Galaxy S22 Ultra
 * (`AdaptiveMemoryEngine`) with zero disk or LLM overhead.
 *
 * - A label is **confirmed** when seen in at least 2 of the last 3 frames OR when its
 *   single-frame confidence is `>= highConfidenceBypass` (`0.82f`).
 * - A non-human label continuously visible while the scene is calm/stationary for
 *   `>= stationaryPromoteMs` (`25_000 ms`) is promoted to stationary static background so
 *   furniture and fixtures stop flickering as novel objects.
 */
class TemporalLabelTracker(
    private val windowSize: Int = 3,
    private val requiredHits: Int = 2,
    private val highConfidenceBypass: Float = 0.82f,
    private val stationaryPromoteMs: Long = 25_000L,
    private val absenceGraceMs: Long = 4_500L,
) {
    init {
        require(windowSize in 1..64 && requiredHits in 1..windowSize)
        require(highConfidenceBypass in 0f..1f)
        require(stationaryPromoteMs >= 0 && absenceGraceMs >= 0)
    }
    private var lastObservationMs: Long? = null
    private var lastObservation: TemporalLabelObservation? = null
    private val recentFrames = ArrayDeque<Set<String>>(windowSize + 1)
    private val firstSeenStaticMs = HashMap<String, Long>()
    private val lastSeenMs = HashMap<String, Long>()
    private val promotedStatic = LinkedHashSet<String>()

    private fun addPromotedStatic(key: String) {
        if (key in promotedStatic) return
        // Cap the stationary set (insertion-ordered): evict the eldest entry and its
        // timers so the tracker stays bounded on long-running hosts.
        while (promotedStatic.size >= MAX_PROMOTED_STATIC) {
            val eldest = promotedStatic.firstOrNull() ?: break
            promotedStatic.remove(eldest)
            firstSeenStaticMs.remove(eldest)
            lastSeenMs.remove(eldest)
        }
        promotedStatic.add(key)
    }

    @Synchronized
    fun reset() {
        lastObservationMs = null
        lastObservation = null
        recentFrames.clear()
        firstSeenStaticMs.clear()
        lastSeenMs.clear()
        promotedStatic.clear()
    }

    @Synchronized
    fun seedStaticLabels(labels: Collection<String>) {
        labels.forEach { raw ->
            val norm = normalizeSceneLabelKey(raw)
            if (norm.isNotEmpty() && !isHumanSceneLabel(norm)) {
                addPromotedStatic(norm)
            }
        }
    }

    @Synchronized
    fun removeStaticLabel(label: String) {
        val norm = normalizeSceneLabelKey(label)
        promotedStatic.remove(norm)
        firstSeenStaticMs.remove(norm)
    }

    /**
     * Observes a frame's detected labels (`rawLabel -> confidence`).
     * Returns confirmed labels (in descending confidence order), any labels newly promoted to
     * stationary background on this frame, and the full set of stationary keys.
     */
    @Synchronized
    fun observe(
        labelsWithConfidence: Map<String, Float>,
        isMoving: Boolean,
        nowMs: Long,
    ): TemporalLabelObservation {
        if (lastObservationMs?.let { nowMs <= it } == true) {
            return requireNotNull(lastObservation).copy(newlyPromotedStatic = emptySet())
        }
        val normalizedCurrent = LinkedHashMap<String, Pair<String, Float>>()
        for ((raw, conf) in labelsWithConfidence) {
            if (conf !in 0f..1f) continue
            val clean = stripConfidenceSuffix(raw)
            val key = normalizeSceneLabelKey(clean)
            if (key.isEmpty()) continue
            val existing = normalizedCurrent[key]
            if (existing == null || conf > existing.second) {
                normalizedCurrent[key] = clean to conf
            }
        }

        recentFrames.addLast(normalizedCurrent.keys.toSet())
        while (recentFrames.size > windowSize) {
            recentFrames.removeFirst()
        }

        // Expire stationary timers for objects no longer in view beyond grace period
        val expiredKeys = lastSeenMs.entries
            .filter { (k, seenAt) -> k !in normalizedCurrent && (nowMs - seenAt) > absenceGraceMs }
            .map { it.key }
        for (k in expiredKeys) {
            lastSeenMs.remove(k)
            firstSeenStaticMs.remove(k)
        }

        val confirmed = ArrayList<Pair<String, Float>>()
        val newlyPromoted = LinkedHashSet<String>()

        for ((key, pair) in normalizedCurrent) {
            val (display, conf) = pair
            lastSeenMs[key] = nowMs

            var hits = 0
            for (frame in recentFrames) {
                if (key in frame) hits++
            }
            val isConfirmed = hits >= requiredHits || conf >= highConfidenceBypass
            if (isConfirmed) {
                confirmed.add(display to conf)
            }

            // Track stationary persistence for non-human labels when scene is calm or object lingers
            if (!isHumanSceneLabel(key)) {
                if (!isMoving) {
                    val startMs = firstSeenStaticMs.getOrPut(key) { nowMs }
                    if (key !in promotedStatic && (nowMs - startMs) >= stationaryPromoteMs) {
                        addPromotedStatic(key)
                        newlyPromoted.add(display)
                    }
                } else {
                    firstSeenStaticMs.remove(key)
                }
            }
        }

        confirmed.sortByDescending { it.second }
        val observation = TemporalLabelObservation(
            confirmedLabels = confirmed.map { it.first },
            newlyPromotedStatic = newlyPromoted,
            stationaryLabels = promotedStatic.toSet(),
        )
        lastObservationMs = nowMs
        lastObservation = observation
        return observation
    }

    companion object {
        private const val MAX_PROMOTED_STATIC = 64
        private val HUMAN_LABEL_KEYWORDS = setOf(
            "person",
            "face",
            "human",
            "man",
            "woman",
            "child",
            "boy",
            "girl",
            "baby",
            "hand",
            "people",
        )

        // Pre-compiled: these run several times per label on every camera frame.
        private val CONFIDENCE_SUFFIX_REGEX = Regex("\\s+\\d{1,3}%$")
        private val WHITESPACE_REGEX = Regex("\\s+")
        private val NON_ALNUM_REGEX = Regex("[^a-z0-9]+")

        fun stripConfidenceSuffix(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return ""
            return trimmed.replace(CONFIDENCE_SUFFIX_REGEX, "").trim()
        }

        fun normalizeSceneLabelKey(raw: String): String =
            stripConfidenceSuffix(raw)
                .lowercase()
                .replace(WHITESPACE_REGEX, " ")
                .trim()

        fun isHumanSceneLabel(raw: String): Boolean {
            val norm = normalizeSceneLabelKey(raw)
            if (norm.isEmpty()) return false
            if (norm in HUMAN_LABEL_KEYWORDS) return true
            // Multi-word detector labels ("baby sleeping", "man standing", "face (front)")
            // match every keyword on word boundaries. Deliberately NOT a raw substring
            // fallback: "man" would misfire on "german shepherd" and "hand" on "handbag".
            return norm.split(NON_ALNUM_REGEX).any { it in HUMAN_LABEL_KEYWORDS }
        }
    }
}

/**
 * Multi-Room Adaptive Memory Engine for Gold-Standard Audio, Object & Scene Intelligence.
 *
 * Strict separation of **Global Memory** (shared across all rooms: bilingual vocabulary &
 * corrections up to 60 entries, safe speaker centroid refinement counters, cross-modal
 * corroboration stats) and **Room-Scoped Memory** ([RoomMemoryProfile]: 3-band FFT room-tone
 * baseline, known static background objects, and user label aliases).
 *
 * Safety invariant: human labels (`Person`, `Face`, `Baby`, ...) are NEVER stored as or
 * suppressed by static background memory.
 *
 * Pure Kotlin with zero Android or third-party JSON dependencies.
 */
class AdaptiveMemoryEngine {
    private val rooms = LinkedHashMap<String, RoomMemoryProfile>()
    private var activeRoomId: String = DEFAULT_ROOM_BEDROOM

    // Global memory shared across all rooms
    private val vocabulary = LinkedHashMap<String, VocabularyEntry>()
    private val learnedWordSightings = LinkedHashMap<String, Int>()
    private val falseSpeechSamples = ArrayList<String>()
    private var corroboratedEventsCount: Int = 0
    private var falseSpeechFeedbackCount: Int = 0
    private var speakerRefinementsCount: Int = 0

    // Ephemeral temporal tracker scoped to active room (cleared on room switch/reset)
    private val temporalTracker = TemporalLabelTracker()

    init {
        seedDefaultRooms()
    }

    private fun seedDefaultRooms() {
        rooms[DEFAULT_ROOM_BEDROOM] = RoomMemoryProfile(DEFAULT_ROOM_BEDROOM, "Bedroom")
        rooms[DEFAULT_ROOM_LIVING_ROOM] = RoomMemoryProfile(DEFAULT_ROOM_LIVING_ROOM, "Living Room")
        rooms[DEFAULT_ROOM_SHOP] = RoomMemoryProfile(DEFAULT_ROOM_SHOP, "Shop")
        activeRoomId = DEFAULT_ROOM_BEDROOM
    }

    @Synchronized
    fun activeRoom(): RoomMemoryProfile =
        rooms[activeRoomId] ?: rooms.values.first()

    @Synchronized
    fun getRoom(roomId: String): RoomMemoryProfile? = rooms[roomId]

    @Synchronized
    fun allRooms(): List<RoomMemoryProfile> = rooms.values.toList()

    @Synchronized
    fun snapshot(): AdaptiveMemorySnapshot = AdaptiveMemorySnapshot(
        activeRoomId = activeRoomId,
        rooms = rooms.values.toList(),
        activeRoom = activeRoom(),
        vocabulary = vocabulary.values.toList(),
        corroboratedEventsCount = corroboratedEventsCount,
        falseSpeechFeedbackCount = falseSpeechFeedbackCount,
        speakerRefinementsCount = speakerRefinementsCount,
    )

    @Synchronized
    fun switchRoom(roomId: String): Boolean {
        val target = rooms[roomId] ?: return false
        if (activeRoomId == target.roomId) return true
        activeRoomId = target.roomId
        temporalTracker.reset()
        temporalTracker.seedStaticLabels(target.knownStaticBackground)
        return true
    }

    @Synchronized
    fun createRoom(displayName: String, nowMs: Long = System.currentTimeMillis()): RoomMemoryProfile? {
        val cleanName = sanitizeDisplayText(displayName, maxLen = 28)
        if (cleanName.isEmpty()) return null
        val baseSlug = slugifyRoomId(cleanName)
        var slug = baseSlug
        var suffix = 2
        while (slug in rooms) {
            slug = "${baseSlug}_$suffix"
            suffix++
        }
        val created = RoomMemoryProfile(
            roomId = slug,
            displayName = cleanName,
            updatedAtUtcMs = nowMs,
        )
        rooms[slug] = created
        activeRoomId = slug
        temporalTracker.reset()
        return created
    }

    @Synchronized
    fun deleteRoom(roomId: String): Boolean {
        if (rooms.size <= 1) return false
        if (roomId !in rooms) return false
        rooms.remove(roomId)
        if (activeRoomId == roomId) {
            val next = rooms.values.first()
            activeRoomId = next.roomId
            temporalTracker.reset()
            temporalTracker.seedStaticLabels(next.knownStaticBackground)
        }
        return true
    }

    /**
     * Resets ONLY the active room's acoustic baseline, static background objects, and label aliases.
     * Preserves all other rooms and all global memory (bilingual vocabulary, voiceprints, stats).
     */
    @Synchronized
    fun resetActiveRoomMemory(nowMs: Long = System.currentTimeMillis()): RoomMemoryProfile {
        val current = activeRoom()
        val cleared = current.copy(
            acousticBaselineDb = emptyMap(),
            knownStaticBackground = emptySet(),
            labelAliases = emptyMap(),
            updatedAtUtcMs = nowMs,
        )
        rooms[current.roomId] = cleared
        temporalTracker.reset()
        return cleared
    }

    @Synchronized
    fun updateActiveRoomBaseline(
        baselines: Map<DriftFrequencyBand, Float>,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        if (baselines.isEmpty()) return false
        val valid = baselines.filterValues { it.isFinite() && it in -115f..0f }
        if (valid.isEmpty()) return false
        val current = activeRoom()
        val merged = LinkedHashMap<DriftFrequencyBand, Float>(current.acousticBaselineDb)
        merged.putAll(valid)
        rooms[current.roomId] = current.copy(
            acousticBaselineDb = merged,
            updatedAtUtcMs = nowMs,
        )
        return true
    }

    /**
     * Adds [label] to the active room's static background. Human labels are always rejected so
     * a person can never be hidden from the monitor. When the per-room cap is exceeded the
     * oldest entry is evicted from BOTH room memory and the temporal tracker, so it can be
     * re-learned later instead of resurfacing as a permanent "novel" object.
     */
    @Synchronized
    fun ignoreStaticObject(label: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        val clean = TemporalLabelTracker.stripConfidenceSuffix(label)
        val key = TemporalLabelTracker.normalizeSceneLabelKey(clean)
        if (key.isEmpty()) return false
        if (TemporalLabelTracker.isHumanSceneLabel(key)) return false
        val current = activeRoom()
        if (current.knownStaticBackground.any { TemporalLabelTracker.normalizeSceneLabelKey(it) == key }) {
            return false
        }
        val updatedSet = LinkedHashSet(current.knownStaticBackground)
        updatedSet.add(clean)
        while (updatedSet.size > MAX_STATIC_OBJECTS_PER_ROOM) {
            val oldest = updatedSet.firstOrNull() ?: break
            updatedSet.remove(oldest)
            temporalTracker.removeStaticLabel(oldest)
        }
        rooms[current.roomId] = current.copy(
            knownStaticBackground = updatedSet,
            updatedAtUtcMs = nowMs,
        )
        temporalTracker.seedStaticLabels(listOf(clean))
        return true
    }

    @Synchronized
    fun removeStaticObject(label: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        val key = TemporalLabelTracker.normalizeSceneLabelKey(label)
        if (key.isEmpty()) return false
        val current = activeRoom()
        val updatedSet = current.knownStaticBackground
            .filterNot { TemporalLabelTracker.normalizeSceneLabelKey(it) == key }
            .toCollection(LinkedHashSet())
        if (updatedSet.size == current.knownStaticBackground.size) return false
        rooms[current.roomId] = current.copy(
            knownStaticBackground = updatedSet,
            updatedAtUtcMs = nowMs,
        )
        temporalTracker.removeStaticLabel(label)
        return true
    }

    @Synchronized
    fun setLabelAlias(
        rawLabel: String,
        alias: String,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        val rawKey = TemporalLabelTracker.normalizeSceneLabelKey(rawLabel)
        val cleanAlias = sanitizeDisplayText(alias, maxLen = 32)
        if (rawKey.isEmpty() || cleanAlias.isEmpty()) return false
        val current = activeRoom()
        val updatedAliases = LinkedHashMap(current.labelAliases)
        updatedAliases[rawKey] = cleanAlias
        rooms[current.roomId] = current.copy(
            labelAliases = updatedAliases,
            updatedAtUtcMs = nowMs,
        )
        return true
    }

    /**
     * Runs `2-of-3` temporal confirmation and stationary-background promotion (`>= 25s`) for the
     * active room, returning `(confirmedNovelLabels, staticMemoryMutated)`.
     */
    @Synchronized
    fun processActiveRoomSceneLabels(
        labelsWithConfidence: Map<String, Float>,
        isMoving: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ): Pair<List<String>, Boolean> {
        val obs = temporalTracker.observe(labelsWithConfidence, isMoving, nowMs)
        var mutated = false
        for (promoted in obs.newlyPromotedStatic) {
            if (ignoreStaticObject(promoted, nowMs)) {
                mutated = true
            }
        }
        val filtered = filterSceneLabelsForActiveRoom(obs.confirmedLabels)
        return filtered to mutated
    }

    /**
     * Filters scene labels against the active room's [RoomMemoryProfile.knownStaticBackground]
     * and applies [RoomMemoryProfile.labelAliases]. Human labels are never suppressed, and
     * confidence variants of the same label (`"Person 95%"`, `"person 80%"`) are de-duplicated.
     */
    @Synchronized
    fun filterSceneLabelsForActiveRoom(labels: List<String>): List<String> {
        if (labels.isEmpty()) return emptyList()
        val room = activeRoom()
        val staticKeys = room.knownStaticBackground
            .map { TemporalLabelTracker.normalizeSceneLabelKey(it) }
            .toSet()
        val out = ArrayList<String>(labels.size)
        val seen = HashSet<String>()
        for (raw in labels) {
            val base = TemporalLabelTracker.stripConfidenceSuffix(raw)
            val key = TemporalLabelTracker.normalizeSceneLabelKey(base)
            if (key.isEmpty()) continue
            if (key in staticKeys && !TemporalLabelTracker.isHumanSceneLabel(key)) continue
            val mapped = room.labelAliases[key] ?: raw.trim()
            val mappedKey = TemporalLabelTracker.normalizeSceneLabelKey(mapped)
            if (seen.add(mappedKey)) {
                out.add(mapped)
            }
        }
        return out
    }

    /**
     * Adds or updates a global bilingual vocabulary term or phonetic correction (capped at 60).
     */
    @Synchronized
    fun addVocabularyEntry(
        term: String,
        mistakenAs: String = "",
        translationHint: String = "",
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        val cleanTerm = sanitizeDisplayText(term, maxLen = MAX_TERM_LEN)
        if (cleanTerm.isEmpty()) return false
        val cleanMistake = sanitizeDisplayText(mistakenAs, maxLen = MAX_TERM_LEN)
        val cleanHint = sanitizeDisplayText(translationHint, maxLen = MAX_TERM_LEN)
        val key = vocabularyKey(cleanTerm)
        vocabulary.remove(key)
        while (vocabulary.size >= MAX_VOCABULARY_ENTRIES) {
            val oldestKey = vocabulary.keys.firstOrNull() ?: break
            vocabulary.remove(oldestKey)
        }
        vocabulary[key] = VocabularyEntry(
            term = cleanTerm,
            mistakenAs = cleanMistake,
            translationHint = cleanHint,
            addedAtUtcMs = nowMs,
        )
        return true
    }

    /**
     * Removes a vocabulary entry. Uses the same sanitization as [addVocabularyEntry] so terms
     * with collapsed whitespace or truncated length can still be removed by their original text.
     */
    @Synchronized
    fun removeVocabularyEntry(term: String): Boolean {
        val clean = sanitizeDisplayText(term, maxLen = MAX_TERM_LEN)
        return clean.isNotEmpty() && vocabulary.remove(vocabularyKey(clean)) != null
    }

    @Synchronized
    fun getVocabularyEntries(): List<VocabularyEntry> = vocabulary.values.toList()

    /**
     * Grows the vocabulary from spoken data: Bengali words that recur across transcripts
     * (seen at least twice) are auto-enrolled so future Whisper/judge prompts spell them
     * exactly. Returns the newly learned terms.
     */
    @Synchronized
    fun learnVocabularyFromTranscript(text: String, nowMs: Long = System.currentTimeMillis()): List<String> {
        val learned = ArrayList<String>()
        val transcriptWords = TranscriptConsensus.tokenize(text)
            .filter { word -> word.all { it in '\u0980'..'\u09FF' || it == '\u200C' || it == '\u200D' } }
            .map { sanitizeDisplayText(it, maxLen = MAX_TERM_LEN) }
            .filter { it.length >= 2 }
            .distinct()
        for (word in transcriptWords) {
            val key = word.lowercase()
            val count = (learnedWordSightings.remove(key) ?: 0) + 1
            learnedWordSightings[key] = count
            if (count >= 2 && key !in vocabulary) {
                if (addVocabularyEntry(term = word, nowMs = nowMs)) learned.add(word)
            }
            while (learnedWordSightings.size > MAX_LEARNED_WORD_SIGHTINGS) {
                val eldestKey = learnedWordSightings.keys.firstOrNull() ?: break
                learnedWordSightings.remove(eldestKey)
            }
        }
        return learned
    }

    /** Bengali vocabulary terms feed Whisper's static prompt next cycle. */
    @Synchronized
    fun buildWhisperVocabularyTerms(limit: Int = 12): List<String> =
        vocabulary.values.map { it.term }.filter { it.isNotBlank() }.distinct().take(limit)

    @Synchronized
    fun recordFalseSpeechFeedback(transcriptText: String) {
        falseSpeechFeedbackCount++
        val snippet = sanitizeDisplayText(transcriptText, maxLen = 80)
        if (snippet.isNotEmpty()) {
            falseSpeechSamples.removeAll { it.equals(snippet, ignoreCase = true) }
            falseSpeechSamples.add(snippet)
            while (falseSpeechSamples.size > MAX_FALSE_SPEECH_SAMPLES) {
                falseSpeechSamples.removeAt(0)
            }
        }
    }

    @Synchronized
    fun recordSpeakerRefinement() {
        speakerRefinementsCount++
    }

    /**
     * Builds a compact adaptive vocabulary/context hint block for **Gold Fusion Judge** and
     * **Gemini** system prompts ONLY. Never pass this to Whisper's static prompt.
     */
    @Synchronized
    fun buildAdaptiveContextHints(): String {
        if (vocabulary.isEmpty() && falseSpeechSamples.isEmpty()) return ""
        return buildString {
            if (vocabulary.isNotEmpty()) {
                val formattedTerms = vocabulary.values.take(MAX_VOCABULARY_ENTRIES).map { entry ->
                    buildString {
                        append(entry.term)
                        if (entry.mistakenAs.isNotBlank()) {
                            append(" (often misheard as: ").append(entry.mistakenAs).append(')')
                        }
                        if (entry.translationHint.isNotBlank()) {
                            append(" [").append(entry.translationHint).append(']')
                        }
                    }
                }
                append("Known household names & bilingual terms (use ONLY if actually spoken — never invent): ")
                append(formattedTerms.joinToString("; ").take(520))
            }
            if (falseSpeechSamples.isNotEmpty()) {
                if (isNotEmpty()) append('\n')
                append("Recent confirmed TV/background false triggers to avoid mistaking for live speech: ")
                append(falseSpeechSamples.takeLast(5).joinToString(" | ").take(240))
            }
        }.replace('<', '[').replace('>', ']')
    }

    /**
     * Cross-modal Audio + Vision corroboration within a `windowMs` (`5_000 ms`) temporal window.
     *
     * - `LIVE_PERSON` + visible `Person`/`Face` -> boost confidence `+0.12f` (capped at `0.99f`),
     *   increment corroborated counter, tag `"Corroborated (Audio + Visual)"`.
     * - `TV_MEDIA` + fresh vision snapshot showing zero visual human presence and zero active
     *   motion tracks -> downgrade priority to ambient media (`-0.10f`, floored at `0.35f`
     *   but never raised above the incoming confidence, tag `"Ambient Media"`).
     *
     * Non-finite `baseConfidence` values are treated as `0f`.
     */
    @Synchronized
    fun corroborateEvent(
        sourceType: AudioSourceType,
        baseConfidence: Float,
        audioTimestampMs: Long,
        latestMotionSummary: MotionSceneSummary?,
        lastMotionTimestampMs: Long,
        windowMs: Long = CORROBORATION_WINDOW_MS,
        speechProximity: SpeechProximity? = null,
        visiblePersonRestingOrLayingDown: Boolean = false,
    ): CorroborationResult {
        val clampedBase = if (baseConfidence.isFinite()) baseConfidence.coerceIn(0f, 0.99f) else 0f
        val unchanged = CorroborationResult(
            adjustedConfidence = clampedBase,
            corroborated = false,
            downgradedToAmbientMedia = false,
            tag = "",
        )
        if (latestMotionSummary == null || lastMotionTimestampMs <= 0L) return unchanged
        val deltaMs = abs(audioTimestampMs - lastMotionTimestampMs)
        if (deltaMs > windowMs) return unchanged

        val hasVisualHuman = hasVisualHumanPresence(latestMotionSummary)
        val hasVisualMotion = latestMotionSummary.activeTrackCount > 0 || latestMotionSummary.peakScore >= 1.5f
        val subjectResting = visiblePersonRestingOrLayingDown ||
                PostureHeuristic.isSummarySubjectRestingOrLayingDown(latestMotionSummary)

        return when (sourceType) {
            AudioSourceType.LIVE_PERSON if hasVisualHuman -> {
                // Distant speech from another room (or non-near-field voices while the visible
                // on-camera subject is laying down/resting quietly) must NOT be attributed to
                // the resting person on camera as audio-visual corroboration.
                if (speechProximity == SpeechProximity.ANOTHER_ROOM ||
                    (subjectResting && speechProximity != null && speechProximity != SpeechProximity.NEAR_FIELD)
                ) {
                    return CorroborationResult(
                        adjustedConfidence = clampedBase,
                        corroborated = false,
                        downgradedToAmbientMedia = false,
                        tag = "Audio (Another Room)",
                    )
                }
                corroboratedEventsCount++
                val boosted = (clampedBase + 0.12f).coerceIn(0f, 0.99f)
                CorroborationResult(
                    adjustedConfidence = boosted,
                    corroborated = true,
                    downgradedToAmbientMedia = false,
                    tag = "Corroborated (Audio + Visual)",
                )
            }

            AudioSourceType.TV_MEDIA if !hasVisualHuman && !hasVisualMotion -> {
                // Floor at 0.35f, but a downgrade must never RAISE an already-low confidence.
                val lowered = maxOf(clampedBase - 0.10f, minOf(clampedBase, 0.35f))
                CorroborationResult(
                    adjustedConfidence = lowered,
                    corroborated = false,
                    downgradedToAmbientMedia = true,
                    tag = "Ambient Media (No Visual Motion)",
                )
            }

            else -> unchanged
        }
    }

    private fun hasVisualHumanPresence(summary: MotionSceneSummary): Boolean {
        if (summary.regions.any { r ->
                r.kind.equals("person", ignoreCase = true) ||
                    r.kind.equals("face", ignoreCase = true) ||
                    TemporalLabelTracker.isHumanSceneLabel(r.label)
            }
        ) {
            return true
        }
        if (summary.newSceneLabels.any { TemporalLabelTracker.isHumanSceneLabel(it) }) {
            return true
        }
        if (summary.sceneLabels.any { TemporalLabelTracker.isHumanSceneLabel(it) }) {
            return true
        }
        return false
    }

    /**
     * Deterministic pure-Kotlin JSON serialization (schema v1).
     */
    @Synchronized
    fun toJson(): String = buildString {
        append('{')
        append("\"version\":1,")
        append("\"activeRoomId\":\"").append(jsonEscape(activeRoomId)).append("\",")
        append("\"corroboratedEventsCount\":").append(corroboratedEventsCount).append(',')
        append("\"falseSpeechFeedbackCount\":").append(falseSpeechFeedbackCount).append(',')
        append("\"speakerRefinementsCount\":").append(speakerRefinementsCount).append(',')

        append("\"vocabulary\":[")
        vocabulary.values.forEachIndexed { idx, v ->
            if (idx > 0) append(',')
            append('{')
            append("\"term\":\"").append(jsonEscape(v.term)).append("\",")
            append("\"mistakenAs\":\"").append(jsonEscape(v.mistakenAs)).append("\",")
            append("\"translationHint\":\"").append(jsonEscape(v.translationHint)).append("\",")
            append("\"addedAtUtcMs\":").append(v.addedAtUtcMs)
            append('}')
        }
        append("],")

        append("\"falseSpeechSamples\":[")
        falseSpeechSamples.forEachIndexed { idx, s ->
            if (idx > 0) append(',')
            append('"').append(jsonEscape(s)).append('"')
        }
        append("],")

        append("\"rooms\":[")
        rooms.values.forEachIndexed { idx, room ->
            if (idx > 0) append(',')
            append('{')
            append("\"roomId\":\"").append(jsonEscape(room.roomId)).append("\",")
            append("\"displayName\":\"").append(jsonEscape(room.displayName)).append("\",")
            append("\"updatedAtUtcMs\":").append(room.updatedAtUtcMs).append(',')

            append("\"acousticBaselineDb\":{")
            var firstBand = true
            for ((band, db) in room.acousticBaselineDb) {
                if (!db.isFinite()) continue
                if (!firstBand) append(',')
                firstBand = false
                val rounded = ((db * 100f).roundToInt() / 100f)
                append('"').append(jsonEscape(band.name)).append("\":").append(rounded)
            }
            append("},")

            append("\"knownStaticBackground\":[")
            room.knownStaticBackground.forEachIndexed { sIdx, obj ->
                if (sIdx > 0) append(',')
                append('"').append(jsonEscape(obj)).append('"')
            }
            append("],")

            append("\"labelAliases\":{")
            var firstAlias = true
            for ((k, v) in room.labelAliases) {
                if (!firstAlias) append(',')
                firstAlias = false
                append('"').append(jsonEscape(k)).append("\":\"").append(jsonEscape(v)).append('"')
            }
            append('}')

            append('}')
        }
        append(']')
        append('}')
    }

    private fun restoreFromParsed(root: Map<String, Any?>) {
        val parsedRooms = LinkedHashMap<String, RoomMemoryProfile>()
        val rawRooms = root["rooms"] as? List<*>
        rawRooms?.forEach { item ->
            val obj = item as? Map<*, *> ?: return@forEach
            val id = (obj["roomId"] as? String)?.trim().orEmpty()
            val name = (obj["displayName"] as? String)?.trim().orEmpty()
            if (id.isEmpty() || name.isEmpty()) return@forEach

            val baselines = LinkedHashMap<DriftFrequencyBand, Float>()
            val rawBaselines = obj["acousticBaselineDb"] as? Map<*, *>
            rawBaselines?.forEach { (k, v) ->
                val bandName = k as? String ?: return@forEach
                val band = DriftFrequencyBand.entries.firstOrNull {
                    it.name.equals(bandName, ignoreCase = true) || it.id.equals(bandName, ignoreCase = true)
                } ?: return@forEach
                val num = (v as? Number)?.toFloat() ?: return@forEach
                if (num.isFinite() && num in -115f..0f) {
                    baselines[band] = num
                }
            }

            // Mirror runtime invariants: de-dupe by normalized key and never persist humans.
            val staticSet = LinkedHashSet<String>()
            val staticKeys = HashSet<String>()
            val rawStatic = obj["knownStaticBackground"] as? List<*>
            rawStatic?.forEach { s ->
                val clean = (s as? String)?.trim().orEmpty()
                val key = TemporalLabelTracker.normalizeSceneLabelKey(clean)
                if (key.isNotEmpty() &&
                    !TemporalLabelTracker.isHumanSceneLabel(key) &&
                    staticSet.size < MAX_STATIC_OBJECTS_PER_ROOM &&
                    staticKeys.add(key)
                ) {
                    staticSet.add(clean)
                }
            }

            // Alias keys are normalized so they match the runtime lookup in filterSceneLabelsForActiveRoom.
            val aliases = LinkedHashMap<String, String>()
            val rawAliases = obj["labelAliases"] as? Map<*, *>
            rawAliases?.forEach { (k, v) ->
                val rk = TemporalLabelTracker.normalizeSceneLabelKey((k as? String).orEmpty())
                val rv = (v as? String)?.trim().orEmpty()
                if (rk.isNotEmpty() && rv.isNotEmpty()) {
                    aliases[rk] = rv
                }
            }

            val updatedAt = (obj["updatedAtUtcMs"] as? Number)?.toLong() ?: 0L
            parsedRooms[id] = RoomMemoryProfile(
                roomId = id,
                displayName = name,
                acousticBaselineDb = baselines,
                knownStaticBackground = staticSet,
                labelAliases = aliases,
                updatedAtUtcMs = updatedAt,
            )
        }

        if (parsedRooms.isNotEmpty()) {
            rooms.clear()
            rooms.putAll(parsedRooms)
        }

        val savedActive = (root["activeRoomId"] as? String)?.trim().orEmpty()
        activeRoomId = if (savedActive in rooms) savedActive else rooms.keys.first()

        corroboratedEventsCount = ((root["corroboratedEventsCount"] as? Number)?.toInt() ?: 0).coerceAtLeast(0)
        falseSpeechFeedbackCount = ((root["falseSpeechFeedbackCount"] as? Number)?.toInt() ?: 0).coerceAtLeast(0)
        speakerRefinementsCount = ((root["speakerRefinementsCount"] as? Number)?.toInt() ?: 0).coerceAtLeast(0)

        vocabulary.clear()
        val rawVocab = root["vocabulary"] as? List<*>
        rawVocab?.forEach { item ->
            val obj = item as? Map<*, *> ?: return@forEach
            val term = (obj["term"] as? String)?.trim().orEmpty()
            if (term.isEmpty()) return@forEach
            addVocabularyEntry(
                term = term,
                mistakenAs = (obj["mistakenAs"] as? String).orEmpty(),
                translationHint = (obj["translationHint"] as? String).orEmpty(),
                nowMs = (obj["addedAtUtcMs"] as? Number)?.toLong() ?: 0L,
            )
        }

        falseSpeechSamples.clear()
        val rawFalse = root["falseSpeechSamples"] as? List<*>
        rawFalse?.forEach { s ->
            val clean = (s as? String)?.trim().orEmpty()
            if (clean.isNotEmpty() && falseSpeechSamples.size < MAX_FALSE_SPEECH_SAMPLES) {
                falseSpeechSamples.add(clean)
            }
        }

        temporalTracker.reset()
        temporalTracker.seedStaticLabels(activeRoom().knownStaticBackground)
    }

    companion object {
        const val DEFAULT_ROOM_BEDROOM = "bedroom"
        const val DEFAULT_ROOM_LIVING_ROOM = "living_room"
        const val DEFAULT_ROOM_SHOP = "shop"
        const val MAX_VOCABULARY_ENTRIES = 60
        const val MAX_STATIC_OBJECTS_PER_ROOM = 40
        const val MAX_FALSE_SPEECH_SAMPLES = 30
        const val MAX_LEARNED_WORD_SIGHTINGS = 256
        const val CORROBORATION_WINDOW_MS = 5_000L
        private const val MAX_TERM_LEN = 48

        private val CONTROL_WHITESPACE_REGEX = Regex("[\\r\\n\\t]+")
        private val WHITESPACE_RUN_REGEX = Regex("\\s+")
        private val NON_SLUG_REGEX = Regex("[^a-z0-9]+")

        /**
         * Restores an [AdaptiveMemoryEngine] from JSON produced by [toJson].
         * Gracefully returns a default-seeded engine on blank or malformed input.
         */
        fun fromJson(raw: String): AdaptiveMemoryEngine {
            val engine = AdaptiveMemoryEngine()
            if (raw.isBlank()) return engine
            val parsed = runCatching { SimpleJsonParser(raw).parseValue() }.getOrNull()
            @Suppress("UNCHECKED_CAST")
            val root = parsed as? Map<String, Any?> ?: return engine
            engine.restoreFromParsed(root)
            return engine
        }

        private fun vocabularyKey(cleanTerm: String): String = cleanTerm.lowercase()

        private fun sanitizeDisplayText(raw: String, maxLen: Int): String =
            raw.trim()
                .replace('<', '[')
                .replace('>', ']')
                .replace(CONTROL_WHITESPACE_REGEX, " ")
                .replace(WHITESPACE_RUN_REGEX, " ")
                .take(maxLen)
                .trim()

        private fun slugifyRoomId(name: String): String {
            val slug = name.lowercase()
                .replace(NON_SLUG_REGEX, "_")
                .trim('_')
                .take(24)
            return slug.ifEmpty { "room" }
        }
    }
}

/**
 * Minimal, dependency-free recursive-descent JSON parser for pure-Kotlin `:shared` persistence.
 */
internal class SimpleJsonParser(private val src: String) {
    private var pos: Int = 0
    private var depth: Int = 0

    fun parseValue(): Any? {
        require(src.length <= 4 * 1024 * 1024) { "JSON document exceeds 4 MiB character limit" }
        val value = readValue()
        skipWhitespace()
        require(pos == src.length) { "Trailing JSON content at $pos" }
        return value
    }

    private fun readValue(): Any? {
        skipWhitespace()
        require(pos < src.length) { "Missing JSON value at $pos" }
        require(depth < 64) { "JSON nesting exceeds 64" }
        depth++
        try {
            return when (src[pos]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()
                't', 'f' -> parseBoolean()
                'n' -> parseNull()
                else -> parseNumber()
            }
        } finally {
            depth--
        }
    }

    private fun parseObject(): Map<String, Any?> {
        pos++ // '{'
        val map = LinkedHashMap<String, Any?>()
        skipWhitespace()
        if (pos < src.length && src[pos] == '}') {
            pos++
            return map
        }
        while (pos < src.length) {
            skipWhitespace()
            require(pos < src.length && src[pos] == '"') { "Missing JSON object key at $pos" }
            val key = parseString()
            require(!map.containsKey(key)) { "Duplicate JSON key: $key" }
            skipWhitespace()
            require(pos < src.length && src[pos] == ':') { "Missing JSON colon at $pos" }
            pos++ // ':'
            val value = readValue()
            map[key] = value
            skipWhitespace()
            if (pos < src.length && src[pos] == ',') {
                pos++
            } else if (pos < src.length && src[pos] == '}') {
                pos++
                return map
            } else {
                throw IllegalArgumentException("Missing JSON object delimiter at $pos")
            }
        }
        throw IllegalArgumentException("Unterminated JSON object")
    }

    private fun parseArray(): List<Any?> {
        pos++ // '['
        val list = ArrayList<Any?>()
        skipWhitespace()
        if (pos < src.length && src[pos] == ']') {
            pos++
            return list
        }
        while (pos < src.length) {
            list.add(readValue())
            skipWhitespace()
            if (pos < src.length && src[pos] == ',') {
                pos++
            } else if (pos < src.length && src[pos] == ']') {
                pos++
                return list
            } else {
                throw IllegalArgumentException("Missing JSON array delimiter at $pos")
            }
        }
        throw IllegalArgumentException("Unterminated JSON array")
    }

    private fun parseString(): String {
        pos++ // '"'
        val sb = StringBuilder()
        while (pos < src.length) {
            val c = src[pos++]
            if (c == '"') return sb.toString()
            require(c >= ' ') { "Unescaped JSON control character at ${pos - 1}" }
            if (c == '\\' && pos < src.length) {
                when (val esc = src[pos++]) {
                    '"' -> sb.append('"')
                    '\\' -> sb.append('\\')
                    '/' -> sb.append('/')
                    'b' -> sb.append('\b')
                    'f' -> sb.append('\u000C')
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    't' -> sb.append('\t')
                    'u' -> {
                        require(pos + 4 <= src.length) { "Incomplete JSON Unicode escape" }
                        run {
                            val hex = src.substring(pos, pos + 4)
                            val code = hex.toIntOrNull(16)
                            require(code != null && hex.all { it in "0123456789abcdefABCDEF" }) { "Invalid JSON Unicode escape" }
                            sb.append(code.toChar())
                            pos += 4
                        }
                    }
                    else -> throw IllegalArgumentException("Invalid JSON escape: $esc")
                }
            } else {
                sb.append(c)
            }
        }
        throw IllegalArgumentException("Unterminated JSON string")
    }

    private fun parseBoolean(): Boolean {
        return if (src.startsWith("true", pos)) {
            pos += 4
            true
        } else {
            require(src.startsWith("false", pos)) { "Invalid JSON boolean at $pos" }
            pos += 5
            false
        }
    }

    private fun parseNull(): Any? {
        require(src.startsWith("null", pos)) { "Invalid JSON null at $pos" }
        pos += 4
        return null
    }

    private fun parseNumber(): Number {
        val start = pos
        if (pos < src.length && src[pos] == '-') pos++
        while (pos < src.length && src[pos].isDigit()) pos++
        var isFloat = false
        if (pos < src.length && src[pos] == '.') {
            isFloat = true
            pos++
            while (pos < src.length && src[pos].isDigit()) pos++
        }
        if (pos < src.length && (src[pos] == 'e' || src[pos] == 'E')) {
            isFloat = true
            pos++
            if (pos < src.length && (src[pos] == '+' || src[pos] == '-')) pos++
            while (pos < src.length && src[pos].isDigit()) pos++
        }
        val token = src.substring(start, pos)
        require(NUMBER_REGEX.matches(token)) { "Invalid JSON number at $start" }
        val number = token.toDouble()
        require(number.isFinite()) { "JSON number must be finite" }
        return if (isFloat) {
            number
        } else {
            token.toLongOrNull() ?: number
        }
    }

    private fun skipWhitespace() {
        while (pos < src.length && src[pos] in " \t\r\n") pos++
    }

    companion object {
        private val NUMBER_REGEX = Regex("-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?")
    }
}
