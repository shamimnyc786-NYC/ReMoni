package com.shamim.remotemonitor.family

import com.shamim.remotemonitor.analysis.AdaptiveMemoryEngine
import com.shamim.remotemonitor.analysis.DriftFrequencyBand
import com.shamim.remotemonitor.analysis.SimpleJsonParser
import com.shamim.remotemonitor.analysis.TemporalLabelTracker

/**
 * One-time idempotent migration from `AdaptiveMemoryEngine` v1 JSON on disk
 * into the encrypted database. Mirrors every `restoreFromParsed` invariant
 * (human-label filter, caps, de-dup, baseline ranges), preserves timestamps
 * and counters exactly, and marks completion so re-runs are no-ops. Every
 * write is an upsert or a guarded insert, so an interrupted run can safely
 * retry. Blank or malformed JSON yields an empty (but completed) report.
 */
@Suppress("UNCHECKED_CAST")
suspend fun FamilyInteractionRepository.migrateLegacyJsonIfNeeded(json: String): MigrationReport {
    if (getMeta(FamilyInteractionRepository.META_MIGRATED) == "1") {
        return MigrationReport(
            alreadyMigrated = true,
            migratedRooms = 0,
            migratedStaticObjects = 0,
            migratedAliases = 0,
            migratedVocabulary = 0,
            migratedFalseSamples = 0,
            countersRestored = true,
        )
    }
    var rooms = 0
    var staticObjects = 0
    var aliases = 0
    var vocab = 0
    var samples = 0
    var countersRestored = false

    val root = runCatching { SimpleJsonParser(json).parseValue() }.getOrNull() as? Map<String, Any?>
    if (root != null) {
        val migratedIds = ArrayList<String>()
        val rawRooms = root["rooms"] as? List<*>
        rawRooms?.forEach { item ->
            val obj = item as? Map<*, *> ?: return@forEach
            val id = (obj["roomId"] as? String)?.trim().orEmpty()
            val name = (obj["displayName"] as? String)?.trim().orEmpty()
            if (id.isEmpty() || name.isEmpty()) return@forEach
            val updatedAt = (obj["updatedAtUtcMs"] as? Number)?.toLong() ?: 0L
            val baselines = LinkedHashMap<DriftFrequencyBand, Float>()
            val rawBaselines = obj["acousticBaselineDb"] as? Map<*, *>
            rawBaselines?.forEach { (k, v) ->
                val bandName = k as? String ?: return@forEach
                val band = DriftFrequencyBand.entries.firstOrNull {
                    it.name.equals(bandName, ignoreCase = true) ||
                        it.id.equals(bandName, ignoreCase = true)
                } ?: return@forEach
                val num = (v as? Number)?.toFloat() ?: return@forEach
                if (num.isFinite() && num in -115f..0f) {
                    baselines[band] = num
                }
            }
            if (!upsertRoom(id, name, baselines, updatedAt)) return@forEach
            rooms++
            migratedIds.add(id)

            val seenKeys = HashSet<String>()
            var addedStatics = 0
            val rawStatic = obj["knownStaticBackground"] as? List<*>
            rawStatic?.forEach { s ->
                if (addedStatics >= AdaptiveMemoryEngine.MAX_STATIC_OBJECTS_PER_ROOM) return@forEach
                val clean = (s as? String)?.trim().orEmpty()
                val key = TemporalLabelTracker.normalizeSceneLabelKey(clean)
                if (key.isEmpty() || TemporalLabelTracker.isHumanSceneLabel(key)) return@forEach
                if (!seenKeys.add(key)) return@forEach
                if (addStaticObject(id, clean, updatedAt)) {
                    addedStatics++
                    staticObjects++
                }
            }

            val rawAliases = obj["labelAliases"] as? Map<*, *>
            rawAliases?.forEach { (k, v) ->
                val rawKey = TemporalLabelTracker.normalizeSceneLabelKey((k as? String).orEmpty())
                val aliasValue = (v as? String)?.trim().orEmpty()
                if (rawKey.isEmpty() || aliasValue.isEmpty()) return@forEach
                if (setLabelAlias(id, rawKey, aliasValue, updatedAt)) {
                    aliases++
                }
            }
        }

        val rawVocab = root["vocabulary"] as? List<*>
        rawVocab?.forEach { item ->
            val obj = item as? Map<*, *> ?: return@forEach
            val term = (obj["term"] as? String)?.trim().orEmpty()
            if (term.isEmpty()) return@forEach
            if (addVocabularyEntry(
                    term = term,
                    mistakenAs = (obj["mistakenAs"] as? String).orEmpty(),
                    translationHint = (obj["translationHint"] as? String).orEmpty(),
                    nowMs = (obj["addedAtUtcMs"] as? Number)?.toLong() ?: 0L,
                )
            ) {
                vocab++
            }
        }

        val rawFalse = root["falseSpeechSamples"] as? List<*>
        rawFalse?.forEach { s ->
            val clean = (s as? String)?.trim().orEmpty()
            if (clean.isEmpty()) return@forEach
            if (samples >= AdaptiveMemoryEngine.MAX_FALSE_SPEECH_SAMPLES) return@forEach
            // Counter side effects are overwritten with the JSON values below.
            recordFalseSpeechFeedback(clean, 0L)
            samples++
        }

        setCounter(
            FamilyInteractionRepository.COUNTER_CORROBORATED,
            ((root["corroboratedEventsCount"] as? Number)?.toInt() ?: 0).coerceAtLeast(0),
        )
        setCounter(
            FamilyInteractionRepository.COUNTER_FALSE_SPEECH,
            ((root["falseSpeechFeedbackCount"] as? Number)?.toInt() ?: 0).coerceAtLeast(0),
        )
        setCounter(
            FamilyInteractionRepository.COUNTER_SPEAKER_REFINEMENTS,
            ((root["speakerRefinementsCount"] as? Number)?.toInt() ?: 0).coerceAtLeast(0),
        )
        countersRestored = true

        val savedActive = (root["activeRoomId"] as? String)?.trim().orEmpty()
        val activeId = if (savedActive in migratedIds) {
            savedActive
        } else {
            migratedIds.firstOrNull()
        }
        if (activeId != null) {
            setActiveRoomId(activeId)
        }
    }

    setMeta(FamilyInteractionRepository.META_MIGRATED, "1")
    return MigrationReport(
        alreadyMigrated = false,
        migratedRooms = rooms,
        migratedStaticObjects = staticObjects,
        migratedAliases = aliases,
        migratedVocabulary = vocab,
        migratedFalseSamples = samples,
        countersRestored = countersRestored,
    )
}
