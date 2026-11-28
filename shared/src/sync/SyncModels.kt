package com.shamim.remotemonitor.sync

/** Tables participating in v1 delta sync. */enum class SyncTable(val key: String) {
    MEMBERS("members"),
    TEMPLATES("templates"),
    MEMBER_TOMBSTONES("member_tombstones"),
    TEMPLATE_TOMBSTONES("template_tombstones"),
    ROOMS("rooms"),
    ROOM_TOMBSTONES("room_tombstones"),
    INTERACTIONS("interactions"),
    INTERACTION_TOMBSTONES("interaction_tombstones"),
    PARTICIPANTS("participants"),
    EDGES("edges"),
    PRESENCE_SESSIONS("presence_sessions"),
    VOCABULARY("vocabulary"),
    COUNTERS("counters"),
    ;

    companion object {
        fun fromKey(key: String): SyncTable? = entries.firstOrNull { it.key == key }
    }

    /** Tables that carry versioned rows with an [updatedMs] watermark (non-tombstone). */
    fun isVersioned(): Boolean = this !in listOf(
        MEMBER_TOMBSTONES, TEMPLATE_TOMBSTONES, ROOM_TOMBSTONES, INTERACTION_TOMBSTONES
    )

    /** Parent table that must converge before child rows referencing it. */
    fun parentTable(): SyncTable? = when (this) {
        TEMPLATES -> MEMBERS
        PARTICIPANTS -> INTERACTIONS
        EDGES -> INTERACTIONS
        else -> null
    }
}

/**
 * One versioned row. [updatedMs] drives last-writer-wins ordering;
 * [payloadJson] is null for tombstones (the row id + timestamp suffice).
 */
data class SyncRow(
    val table: SyncTable,
    val rowId: String,
    val updatedMs: Long,
    val deleted: Boolean,
    val payloadJson: String?,
)

data class SyncApplyReport(
    val appliedRows: Int,
    val skippedRows: Int,
    val newWatermarks: Map<SyncTable, Long>,
)
