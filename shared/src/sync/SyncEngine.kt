package com.shamim.remotemonitor.sync

import com.shamim.remotemonitor.family.FamilyInteractionRepository
import kotlin.time.Clock

/**
 * Versioned delta sync over [FamilyInteractionRepository]: builds newer-than-
 * watermark row batches and applies incoming batches with last-writer-wins
 * ordering. Transport-agnostic (host/viewer/future workstation clients move
 * the frames); never touches raw media. Never throws on malformed rows.
 */
class SyncEngine(
    private val repo: FamilyInteractionRepository,
    private val clock: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    suspend fun nodeId(): String = repo.getNodeId()

    suspend fun currentWatermarks(): Map<SyncTable, Long> {
        val out = LinkedHashMap<SyncTable, Long>()
        for (table in SyncTable.entries) {
            out[table] = getWatermark(table)
        }
        return out
    }

    /**
     * Rows newer than [watermarks], members first so template member rows
     * converge before the templates referencing them.
     */
    suspend fun deltasSince(watermarks: Map<SyncTable, Long>): List<SyncRow> {
        val out = ArrayList<SyncRow>()

        // Members first — templates and room aliases reference them.
        repo.membersUpdatedSince(watermarks[SyncTable.MEMBERS] ?: 0L).forEach { m ->
            out.add(SyncRow(SyncTable.MEMBERS, m.memberId, m.updatedAtMs, false, SyncJson.memberToJson(m)))
        }
        repo.templatesUpdatedSince(watermarks[SyncTable.TEMPLATES] ?: 0L).forEach { t ->
            out.add(SyncRow(SyncTable.TEMPLATES, t.templateId, t.updatedAtMs, false, SyncJson.templateToJson(t)))
        }
        repo.roomsUpdatedSince(watermarks[SyncTable.ROOMS] ?: 0L).forEach { r ->
            out.add(SyncRow(SyncTable.ROOMS, r.roomId, r.updatedAtMs, false, SyncJson.roomToJson(r)))
        }
        repo.interactionsUpdatedSince(watermarks[SyncTable.INTERACTIONS] ?: 0L).forEach { i ->
            out.add(SyncRow(SyncTable.INTERACTIONS, i.interactionId, i.updatedAtMs, false, SyncJson.interactionToJson(i)))
        }
        repo.vocabularyUpdatedSince(watermarks[SyncTable.VOCABULARY] ?: 0L).forEach { v ->
            out.add(SyncRow(SyncTable.VOCABULARY, v.termKey, v.updatedAtMs, false, SyncJson.vocabularyEntryToJson(v)))
        }
        repo.countersUpdatedSince().forEach { c ->
            out.add(SyncRow(SyncTable.COUNTERS, c.key, c.updatedAtMs, false, SyncJson.counterToJson(c)))
        }
        repo.presenceSessionsUpdatedSince(watermarks[SyncTable.PRESENCE_SESSIONS] ?: 0L).forEach { s ->
            out.add(SyncRow(SyncTable.PRESENCE_SESSIONS, s.sessionId, s.updatedAtMs, false, SyncJson.presenceSessionToJson(s)))
        }

        // Tombstones last, so deletes don't resurrect recently-applied rows.
        repo.memberTombstonesSince(watermarks[SyncTable.MEMBER_TOMBSTONES] ?: 0L).forEach { (id, ms) ->
            out.add(SyncRow(SyncTable.MEMBER_TOMBSTONES, id, ms, true, null))
        }
        repo.templateTombstonesSince(watermarks[SyncTable.TEMPLATE_TOMBSTONES] ?: 0L).forEach { (id, ms) ->
            out.add(SyncRow(SyncTable.TEMPLATE_TOMBSTONES, id, ms, true, null))
        }
        repo.roomTombstonesSince(watermarks[SyncTable.ROOM_TOMBSTONES] ?: 0L).forEach { (id, ms) ->
            out.add(SyncRow(SyncTable.ROOM_TOMBSTONES, id, ms, true, null))
        }
        repo.interactionTombstonesSince(watermarks[SyncTable.INTERACTION_TOMBSTONES] ?: 0L).forEach { (id, ms) ->
            out.add(SyncRow(SyncTable.INTERACTION_TOMBSTONES, id, ms, true, null))
        }

        return out
    }

    private enum class RowApplyOutcome {
        APPLIED,
        SKIPPED_STALE,
        FAILED,
    }

    suspend fun applyBatch(rows: List<SyncRow>): SyncApplyReport {
        var applied = 0
        var skipped = 0
        val maxSeen = HashMap<SyncTable, Long>()
        val failedTables = HashSet<SyncTable>()
        // Ensure parent members always apply before child templates when FK constraints are active.
        val orderedRows = rows.sortedBy { tableOrder(it.table) }
        for (row in orderedRows) {
            val outcome = runCatching { applyRow(row) }.getOrDefault(RowApplyOutcome.FAILED)
            when (outcome) {
                RowApplyOutcome.APPLIED -> applied++
                RowApplyOutcome.SKIPPED_STALE -> skipped++
                RowApplyOutcome.FAILED -> {
                    skipped++
                    failedTables.add(row.table)
                    continue
                }
            }
            // Watermarks advance only on cleanly processed rows (applied or LWW-skipped),
            // never past a failed/malformed/missing-parent row for that table.
            if (row.table !in failedTables) {
                val prev = maxSeen[row.table]
                if ((prev == null) || (row.updatedMs > prev)) {
                    maxSeen[row.table] = row.updatedMs
                }
            }
        }
        val watermarkUpdates = LinkedHashMap<String, String>()
        for ((table, ms) in maxSeen) {
            if (table in failedTables) continue
            val key = FamilyInteractionRepository.META_SYNC_WM_PREFIX + table.key
            val current = repo.getMeta(key)?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
            if (ms > current) {
                watermarkUpdates[key] = ms.toString()
            }
        }
        if (watermarkUpdates.isNotEmpty()) {
            repo.setMetaBatch(watermarkUpdates)
        }
        return SyncApplyReport(applied, skipped, currentWatermarks())
    }

    suspend fun pruneOldTombstones(nowMs: Long = clock()): Int =
        repo.pruneTombstones(nowMs - TOMBSTONE_TTL_MS)

    private fun tableOrder(table: SyncTable): Int = when (table) {
        SyncTable.MEMBERS -> 0
        SyncTable.TEMPLATES -> 1
        SyncTable.ROOMS -> 2
        SyncTable.INTERACTIONS -> 3
        SyncTable.PARTICIPANTS -> 4
        SyncTable.EDGES -> 5
        SyncTable.VOCABULARY -> 6
        SyncTable.COUNTERS -> 7
        SyncTable.PRESENCE_SESSIONS -> 8
        SyncTable.MEMBER_TOMBSTONES -> 9
        SyncTable.TEMPLATE_TOMBSTONES -> 10
        SyncTable.ROOM_TOMBSTONES -> 11
        SyncTable.INTERACTION_TOMBSTONES -> 12
    }

    private suspend fun applyRow(row: SyncRow): RowApplyOutcome {
        if (row.rowId.isBlank() || row.updatedMs < 0) return RowApplyOutcome.FAILED
        return when (row.table) {
            SyncTable.MEMBERS -> {
                if (row.deleted) return RowApplyOutcome.FAILED
                val payload = row.payloadJson ?: return RowApplyOutcome.FAILED
                val member = SyncJson.memberFromJson(payload) ?: return RowApplyOutcome.FAILED
                if (member.memberId != row.rowId || member.updatedAtMs != row.updatedMs) return RowApplyOutcome.FAILED
                if (repo.applyRemoteMember(member)) RowApplyOutcome.APPLIED else RowApplyOutcome.SKIPPED_STALE
            }
            SyncTable.TEMPLATES -> {
                if (row.deleted) return RowApplyOutcome.FAILED
                val payload = row.payloadJson ?: return RowApplyOutcome.FAILED
                val template = SyncJson.templateFromJson(payload) ?: return RowApplyOutcome.FAILED
                if (template.templateId != row.rowId || template.updatedAtMs != row.updatedMs) return RowApplyOutcome.FAILED
                if (repo.getMember(template.memberId) == null) return RowApplyOutcome.FAILED
                if (repo.applyRemoteTemplate(template)) RowApplyOutcome.APPLIED else RowApplyOutcome.SKIPPED_STALE
            }
            SyncTable.ROOMS -> {
                if (row.deleted) return RowApplyOutcome.FAILED
                val payload = row.payloadJson ?: return RowApplyOutcome.FAILED
                val room = SyncJson.roomFromJson(payload) ?: return RowApplyOutcome.FAILED
                if (room.roomId != row.rowId || room.updatedAtMs != row.updatedMs) return RowApplyOutcome.FAILED
                if (repo.applyRemoteRoom(room)) RowApplyOutcome.APPLIED else RowApplyOutcome.SKIPPED_STALE
            }
            SyncTable.INTERACTIONS -> {
                if (row.deleted) return RowApplyOutcome.FAILED
                val payload = row.payloadJson ?: return RowApplyOutcome.FAILED
                val interaction = SyncJson.interactionFromJson(payload) ?: return RowApplyOutcome.FAILED
                if (interaction.interactionId != row.rowId || interaction.updatedAtMs != row.updatedMs) return RowApplyOutcome.FAILED
                if (repo.applyRemoteInteraction(interaction)) RowApplyOutcome.APPLIED else RowApplyOutcome.SKIPPED_STALE
            }
            SyncTable.PRESENCE_SESSIONS -> {
                if (row.deleted) return RowApplyOutcome.FAILED
                val payload = row.payloadJson ?: return RowApplyOutcome.FAILED
                val session = SyncJson.presenceSessionFromJson(payload) ?: return RowApplyOutcome.FAILED
                if (session.sessionId != row.rowId || session.updatedAtMs != row.updatedMs) return RowApplyOutcome.FAILED
                if (repo.applyRemotePresenceSession(session)) RowApplyOutcome.APPLIED else RowApplyOutcome.SKIPPED_STALE
            }
            SyncTable.VOCABULARY -> {
                if (row.deleted) return RowApplyOutcome.FAILED
                val payload = row.payloadJson ?: return RowApplyOutcome.FAILED
                val entry = SyncJson.vocabularyEntryFromJson(payload) ?: return RowApplyOutcome.FAILED
                if (entry.termKey != row.rowId || entry.updatedAtMs != row.updatedMs) return RowApplyOutcome.FAILED
                if (repo.applyRemoteVocabularyEntry(entry)) RowApplyOutcome.APPLIED else RowApplyOutcome.SKIPPED_STALE
            }
            SyncTable.COUNTERS -> {
                if (row.deleted) return RowApplyOutcome.FAILED
                val payload = row.payloadJson ?: return RowApplyOutcome.FAILED
                val counter = SyncJson.counterFromJson(payload) ?: return RowApplyOutcome.FAILED
                if (counter.key != row.rowId || counter.updatedAtMs != row.updatedMs) return RowApplyOutcome.FAILED
                if (repo.applyRemoteCounter(counter)) RowApplyOutcome.APPLIED else RowApplyOutcome.SKIPPED_STALE
            }
            SyncTable.MEMBER_TOMBSTONES -> {
                if (!row.deleted) return RowApplyOutcome.FAILED
                if (repo.applyRemoteMemberDelete(row.rowId, row.updatedMs)) RowApplyOutcome.APPLIED else RowApplyOutcome.SKIPPED_STALE
            }
            SyncTable.TEMPLATE_TOMBSTONES -> {
                if (!row.deleted) return RowApplyOutcome.FAILED
                if (repo.applyRemoteTemplateDelete(row.rowId, row.updatedMs)) RowApplyOutcome.APPLIED else RowApplyOutcome.SKIPPED_STALE
            }
            SyncTable.ROOM_TOMBSTONES -> {
                if (!row.deleted) return RowApplyOutcome.FAILED
                if (repo.applyRemoteRoomDelete(row.rowId, row.updatedMs)) RowApplyOutcome.APPLIED else RowApplyOutcome.SKIPPED_STALE
            }
            SyncTable.INTERACTION_TOMBSTONES -> {
                if (!row.deleted) return RowApplyOutcome.FAILED
                if (repo.applyRemoteInteractionDelete(row.rowId, row.updatedMs)) RowApplyOutcome.APPLIED else RowApplyOutcome.SKIPPED_STALE
            }
            SyncTable.PARTICIPANTS, SyncTable.EDGES -> {
                // Child tables of interactions: applied implicitly when the parent
                // interaction row converges. Accepted as watermark-advancing no-ops here.
                RowApplyOutcome.SKIPPED_STALE
            }
        }
    }

    private suspend fun getWatermark(table: SyncTable): Long =
        repo.getMeta(FamilyInteractionRepository.META_SYNC_WM_PREFIX + table.key)
            ?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L

    companion object {
        const val TOMBSTONE_TTL_MS = 90L * 24 * 60 * 60 * 1000
    }
}
