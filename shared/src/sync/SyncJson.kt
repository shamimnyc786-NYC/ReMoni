package com.shamim.remotemonitor.sync

import com.shamim.remotemonitor.analysis.SimpleJsonParser
import com.shamim.remotemonitor.family.BiometricModality
import com.shamim.remotemonitor.family.BiometricTemplate
import com.shamim.remotemonitor.family.FamilyMember
import com.shamim.remotemonitor.family.MemberRole
import com.shamim.remotemonitor.family.SyncCounter
import com.shamim.remotemonitor.family.SyncInteraction
import com.shamim.remotemonitor.family.SyncPresenceSession
import com.shamim.remotemonitor.family.SyncRoom
import com.shamim.remotemonitor.family.SyncVocabularyEntry

/**
 * Hand-rolled JSON codecs for sync payloads (dependency-free, deterministic
 * field order). Embeddings travel as float arrays; rows nest the model JSON
 * as an escaped string so each layer parses exactly once.
 */
object SyncJson {
    fun memberToJson(m: FamilyMember): String = buildString {
        append("{\"id\":\"").append(jsonEscape(m.memberId)).append("\",")
        append("\"name\":\"").append(jsonEscape(m.displayName)).append("\",")
        append("\"role\":\"").append(m.role.name).append("\",")
        append("\"aliases\":").append(m.aliases.toJsonArray()).append(",")
        append("\"created\":").append(m.createdAtMs).append(",")
        append("\"updated\":").append(m.updatedAtMs).append("}")
    }

    fun memberFromJson(raw: String): FamilyMember? {
        val o = parseObj(raw) ?: return null
        return memberFromMap(o)
    }

    fun memberFromMap(o: Map<*, *>): FamilyMember? {
        val id = (o["id"] as? String)?.takeIf { it.isNotBlank() } ?: return null
        val name = (o["name"] as? String)?.takeIf { it.isNotBlank() } ?: return null
        val role = runCatching { MemberRole.valueOf((o["role"] as? String).orEmpty()) }
            .getOrNull() ?: return null
        val aliases = (o["aliases"] as? List<*>)?.filterIsInstance<String>() ?: return null
        val created = (o["created"] as? Number)?.toLong() ?: return null
        val updated = (o["updated"] as? Number)?.toLong() ?: return null
        if ((created < 0) || (updated < 0)) return null
        return FamilyMember(id, name, role, aliases, created, updated)
    }

    fun templateToJson(t: BiometricTemplate): String = buildString {
        append("{\"id\":\"").append(jsonEscape(t.templateId)).append("\",")
        append("\"member\":\"").append(jsonEscape(t.memberId)).append("\",")
        append("\"modality\":\"").append(t.modality.name).append("\",")
        append("\"dim\":").append(t.embedding.size).append(",")
        append("\"quality\":").append(if (t.qualityScore.isFinite()) t.qualityScore else 0f).append(",")
        if (t.roomId == null) {
            append("\"room\":null,")
        } else {
            append("\"room\":\"").append(jsonEscape(t.roomId)).append("\",")
        }
        append("\"conf\":").append(if (t.sourceConfidence.isFinite()) t.sourceConfidence else 0f).append(",")
        append("\"created\":").append(t.createdAtMs).append(",")
        append("\"updated\":").append(t.updatedAtMs).append(",")
        append("\"embedding\":[")
        t.embedding.forEachIndexed { i, v ->
            if (i > 0) append(',')
            append(if (v.isFinite()) v else 0f)
        }
        append("]}")
    }

    fun templateFromJson(raw: String): BiometricTemplate? {
        val o = parseObj(raw) ?: return null
        return templateFromMap(o)
    }

    fun templateFromMap(o: Map<*, *>): BiometricTemplate? {
        val id = (o["id"] as? String)?.takeIf { it.isNotBlank() } ?: return null
        val member = (o["member"] as? String)?.takeIf { it.isNotBlank() } ?: return null
        val modality = runCatching { BiometricModality.valueOf((o["modality"] as? String).orEmpty()) }
            .getOrNull() ?: return null
        val dim = (o["dim"] as? Number)?.toInt() ?: return null
        if (dim !in 1..4096) return null
        val quality = (o["quality"] as? Number)?.toFloat()?.takeIf { it.isFinite() } ?: return null
        val room = o["room"] as? String
        val conf = (o["conf"] as? Number)?.toFloat()?.takeIf { it.isFinite() } ?: return null
        val created = (o["created"] as? Number)?.toLong() ?: return null
        val updated = (o["updated"] as? Number)?.toLong() ?: return null
        if ((created < 0) || (updated < 0)) return null
        val rawEmb = o["embedding"] as? List<*> ?: return null
        if (rawEmb.size != dim) return null
        val embedding = FloatArray(dim) { i ->
            (rawEmb[i] as? Number)?.toFloat()?.takeIf { it.isFinite() } ?: return null
        }
        return BiometricTemplate(
            templateId = id,
            memberId = member,
            modality = modality,
            embedding = embedding,
            qualityScore = quality,
            roomId = room,
            sourceConfidence = conf,
            createdAtMs = created,
            updatedAtMs = updated,
        )
    }

    fun rowToJson(row: SyncRow): String = buildString {
        append("{\"table\":\"").append(row.table.key).append("\",")
        append("\"id\":\"").append(jsonEscape(row.rowId)).append("\",")
        append("\"updated\":").append(row.updatedMs).append(",")
        append("\"deleted\":").append(row.deleted).append(",")
        if (row.payloadJson == null) {
            append("\"payload\":null}")
        } else {
            append("\"payload\":\"").append(jsonEscape(row.payloadJson)).append("\"}")
        }
    }

    fun rowFromJson(raw: String): SyncRow? {
        val o = parseObj(raw) ?: return null
        return rowFromMap(o)
    }

    fun rowFromMap(o: Map<*, *>): SyncRow? {
        val table = SyncTable.fromKey((o["table"] as? String).orEmpty()) ?: return null
        val id = (o["id"] as? String)?.takeIf { it.isNotBlank() } ?: return null
        val updated = (o["updated"] as? Number)?.toLong() ?: return null
        if (updated < 0) return null
        val deleted = (o["deleted"] as? Boolean) ?: false
        val payload = o["payload"] as? String
        if (!deleted && payload == null) return null
        return SyncRow(table, id, updated, deleted, payload)
    }

    fun rowsToJson(rows: List<SyncRow>): String =
        rows.joinToString(",", "[", "]") { rowToJson(it) }

    fun rowsFromJson(raw: String): List<SyncRow>? {
        if (raw.isBlank()) return null
        val parsed = runCatching { SimpleJsonParser(raw).parseValue() }.getOrNull()
        val list = parsed as? List<*> ?: return null
        if (list.size > 5000) return null
        return list.map { item ->
            val map = item as? Map<*, *> ?: return null
            rowFromMap(map) ?: return null
        }
    }

    /**
     * Parses a sync batch leniently per row so one malformed item does not drop
     * valid rows. Returns `null` only if the outer JSON payload is not a list
     * or exceeds the 5,000-row cap.
     */
    fun rowsFromJsonLenient(raw: String): Pair<List<SyncRow>, Int>? {
        if (raw.isBlank()) return null
        val parsed = runCatching { SimpleJsonParser(raw).parseValue() }.getOrNull()
        val list = parsed as? List<*> ?: return null
        if (list.size > 5000) return null
        val valid = ArrayList<SyncRow>(list.size)
        var dropped = 0
        for (item in list) {
            val map = item as? Map<*, *>
            val row = if (map != null) rowFromMap(map) else null
            if (row != null) valid.add(row) else dropped++
        }
        return valid to dropped
    }

    fun watermarksToJson(watermarks: Map<SyncTable, Long>): String = buildString {
        append("{")
        watermarks.entries.sortedBy { it.key.key }.forEachIndexed { i, (table, ms) ->
            if (i > 0) append(',')
            append("\"").append(table.key).append("\":").append(ms.coerceAtLeast(0L))
        }
        append("}")
    }

    // ------------------------------------------------------------------
    // Full-table sync codecs (Phase 3 follow-up)
    // ------------------------------------------------------------------

    fun roomToJson(r: SyncRoom): String = buildString {
        append("{\"id\":\"").append(jsonEscape(r.roomId)).append("\",")
        append("\"name\":\"").append(jsonEscape(r.displayName)).append("\",")
        append("\"updated\":").append(r.updatedAtMs).append("}")
    }

    fun roomFromJson(raw: String): SyncRoom? {
        val o = parseObj(raw) ?: return null
        val id = (o["id"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val name = (o["name"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val updated = (o["updated"] as? Number)?.toLong() ?: return null
        if (updated < 0) return null
        return SyncRoom(id, name, updated)
    }

    fun interactionToJson(i: SyncInteraction): String = buildString {
        append("{\"id\":\"").append(jsonEscape(i.interactionId)).append("\",")
        append("\"room\":\"").append(jsonEscape(i.roomId ?: "")).append("\",")
        append("\"started\":").append(i.startedAtMs).append(",")
        append("\"ended\":").append(i.endedAtMs.orElse("null")).append(",")
        append("\"type\":\"").append(jsonEscape(i.interactionType)).append("\",")
        append("\"summary\":\"").append(jsonEscape(i.summaryText)).append("\",")
        append("\"transcript\":\"").append(jsonEscape(i.transcriptText)).append("\",")
        append("\"updated\":").append(i.updatedAtMs).append("}")
    }

    private fun Long?.orElse(default: String): String = this?.toString() ?: default

    fun interactionFromJson(raw: String): SyncInteraction? {
        val o = parseObj(raw) ?: return null
        val id = (o["id"] as? String)?.takeIf { it.isNotBlank() } ?: return null
        val room = o["room"] as? String
        val started = (o["started"] as? Number)?.toLong() ?: return null
        val ended = (o["ended"] as? Number)?.toLong()
        val type = (o["type"] as? String)?.takeIf { it.isNotBlank() } ?: return null
        val summary = (o["summary"] as? String) ?: return null
        val transcript = (o["transcript"] as? String) ?: return null
        val updated = (o["updated"] as? Number)?.toLong() ?: return null
        if ((started < 0) || (updated < 0) || (ended != null && ended < started)) return null
        return SyncInteraction(
            id,
            if (!room.isNullOrEmpty()) room else null,
            started,
            ended,
            type,
            summary,
            transcript,
            updated
        )
    }

    fun presenceSessionToJson(s: SyncPresenceSession): String = buildString {
        append("{\"id\":\"").append(jsonEscape(s.sessionId)).append("\",")
        append("\"member\":\"").append(jsonEscape(s.memberId)).append("\",")
        append("\"room\":\"").append(jsonEscape(s.roomId ?: "")).append("\",")
        append("\"track\":\"").append(jsonEscape(s.trackId ?: "")).append("\",")
        append("\"entered\":").append(s.enteredAtMs).append(",")
        append("\"exited\":").append(s.exitedAtMs.orElse("null")).append(",")
        append("\"updated\":").append(s.updatedAtMs).append("}")
    }

    fun presenceSessionFromJson(raw: String): SyncPresenceSession? {
        val o = parseObj(raw) ?: return null
        val id = (o["id"] as? String)?.takeIf { it.isNotBlank() } ?: return null
        val member = (o["member"] as? String)?.takeIf { it.isNotBlank() } ?: return null
        val room = o["room"] as? String
        val track = o["track"] as? String
        val entered = (o["entered"] as? Number)?.toLong() ?: return null
        val exited = (o["exited"] as? Number)?.toLong()
        val updated = (o["updated"] as? Number)?.toLong() ?: return null
        if (entered < 0 || updated < 0 || (exited != null && exited < entered)) return null
        return SyncPresenceSession(id, member, if (room != null && room.isNotEmpty()) room else null, if (track != null && track.isNotEmpty()) track else null, entered, exited, updated)
    }

    fun vocabularyEntryToJson(e: SyncVocabularyEntry): String = buildString {
        append("{\"key\":\"").append(jsonEscape(e.termKey)).append("\",")
        append("\"term\":\"").append(jsonEscape(e.term)).append("\",")
        append("\"mistaken\":\"").append(jsonEscape(e.mistakenAs)).append("\",")
        append("\"hint\":\"").append(jsonEscape(e.translationHint)).append("\",")
        append("\"added\":").append(e.addedAtMs).append(",")
        append("\"updated\":").append(e.updatedAtMs).append("}")
    }

    fun vocabularyEntryFromJson(raw: String): SyncVocabularyEntry? {
        val o = parseObj(raw) ?: return null
        val key = (o["key"] as? String)?.takeIf { it.isNotBlank() } ?: return null
        val term = (o["term"] as? String)?.takeIf { it.isNotBlank() } ?: return null
        val mistaken = (o["mistaken"] as? String) ?: ""
        val hint = (o["hint"] as? String) ?: ""
        val added = (o["added"] as? Number)?.toLong() ?: return null
        val updated = (o["updated"] as? Number)?.toLong() ?: return null
        if (added < 0 || updated < 0) return null
        return SyncVocabularyEntry(key, term, mistaken, hint, added, updated)
    }

    fun counterToJson(c: SyncCounter): String = buildString {
        append("{\"key\":\"").append(jsonEscape(c.key)).append("\",")
        append("\"value\":").append(c.value).append(",")
        append("\"updated\":").append(c.updatedAtMs).append("}")
    }

    fun counterFromJson(raw: String): SyncCounter? {
        val o = parseObj(raw) ?: return null
        val key = (o["key"] as? String)?.takeIf { it.isNotBlank() } ?: return null
        val value = (o["value"] as? Number)?.toLong() ?: return null
        val updated = (o["updated"] as? Number)?.toLong() ?: return null
        if (value < 0 || updated < 0) return null
        return SyncCounter(key, value, updated)
    }

    /** Lenient: unknown tables and bad values are dropped. */
    fun watermarksFromJson(raw: String): Map<SyncTable, Long> {
        val o = parseObj(raw) ?: return emptyMap()
        val out = LinkedHashMap<SyncTable, Long>()
        for ((k, v) in o) {
            val table = SyncTable.fromKey(k) ?: continue
            val ms = (v as? Number)?.toLong()?.coerceAtLeast(0L) ?: continue
            out[table] = ms
        }
        return out
    }

    private fun parseObj(raw: String): Map<String, Any?>? {
        if (raw.isBlank()) return null
        @Suppress("UNCHECKED_CAST")
        return runCatching { SimpleJsonParser(raw).parseValue() }.getOrNull() as? Map<String, Any?>
    }

    private fun List<String>.toJsonArray(): String =
        joinToString(prefix = "[", postfix = "]", separator = ",") { s ->
            "\"${jsonEscape(s)}\""
        }

    private fun jsonEscape(text: String): String = buildString(text.length + 8) {
        for (ch in text) {
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch.code < 0x20) {
                    append("\\u%04x".format(ch.code))
                } else {
                    append(ch.toString())
                }
            }
        }
    }
}
