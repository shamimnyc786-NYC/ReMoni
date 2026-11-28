package com.shamim.remotemonitor.sync

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.shamim.remotemonitor.analysis.AudioSourceType
import com.shamim.remotemonitor.family.BiometricModality
import com.shamim.remotemonitor.family.BiometricTemplate
import com.shamim.remotemonitor.family.EnrollmentResult
import com.shamim.remotemonitor.family.FamilyInteractionRepository
import com.shamim.remotemonitor.family.FamilyMember
import com.shamim.remotemonitor.family.MemberRole
import com.shamim.remotemonitor.family.db.FamilyDatabase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class SyncEngineTest {

    private val embA = FloatArray(20) { i -> if (i < 10) 1f else 0f }

    private fun newNode(): Triple<JdbcSqliteDriver, FamilyInteractionRepository, SyncEngine> {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        FamilyDatabase.Schema.create(driver)
        val repo = FamilyInteractionRepository(FamilyDatabase(driver))
        return Triple(driver, repo, SyncEngine(repo))
    }

    @Test
    fun twoWaySync_convergesMembersAndTemplates() = runBlocking {
        val (driverA, repoA, engineA) = newNode()
        val (driverB, repoB, engineB) = newNode()
        try {
            val mom = repoA.createMember("Mom", MemberRole.PARENT, listOf("আম্মু"), nowMs = 1000L)!!
            assertTrue(
                repoA.enrollTemplate(
                    mom.memberId, BiometricModality.VOICE_SPEAKER, embA, 0.9f,
                    AudioSourceType.LIVE_PERSON, 0.95f, 0.9f, nowMs = 2000L,
                ) is EnrollmentResult.Enrolled,
            )
            repoB.createMember("Dad", MemberRole.PARENT, nowMs = 1500L)!!

            val reportB = engineB.applyBatch(engineA.deltasSince(engineB.currentWatermarks()))
            assertTrue(reportB.appliedRows > 0)
            val reportA = engineA.applyBatch(engineB.deltasSince(engineA.currentWatermarks()))
            assertTrue(reportA.appliedRows > 0)

            assertEquals(setOf("Mom", "Dad"), repoA.allMembers().map { it.displayName }.toSet())
            assertEquals(setOf("Mom", "Dad"), repoB.allMembers().map { it.displayName }.toSet())
            assertEquals(1, repoB.countTemplates(mom.memberId, BiometricModality.VOICE_SPEAKER))
            assertEquals(
                listOf("আম্মু"),
                repoB.getMember(mom.memberId)?.aliases,
            )
            assertEquals(1500L, engineA.currentWatermarks()[SyncTable.MEMBERS])
            assertEquals(1000L, engineB.currentWatermarks()[SyncTable.MEMBERS])
            assertEquals(2000L, engineB.currentWatermarks()[SyncTable.TEMPLATES])
            // A applied B's batch containing its own template@2000 echo; applyBatch
            // advances watermarks on seen rows (even skips), so A converges to 2000.
            assertEquals(2000L, engineA.currentWatermarks()[SyncTable.TEMPLATES])
        } finally {
            driverA.close()
            driverB.close()
        }
    }

    @Test
    fun lastWriterWins_onConflict() = runBlocking {
        val (driverA, repoA, engineA) = newNode()
        val (driverB, repoB, engineB) = newNode()
        try {
            val mom = repoA.createMember("Mom", MemberRole.PARENT, nowMs = 1000L)!!
            engineB.applyBatch(engineA.deltasSince(emptyMap()))

            repoA.updateMember(mom.memberId, displayName = "MomA", nowMs = 3000L)
            repoB.updateMember(mom.memberId, displayName = "MomB", nowMs = 4000L)

            engineB.applyBatch(engineA.deltasSince(emptyMap()))
            assertEquals("MomB", repoB.getMember(mom.memberId)?.displayName)
            engineA.applyBatch(engineB.deltasSince(emptyMap()))
            assertEquals("MomB", repoA.getMember(mom.memberId)?.displayName)
        } finally {
            driverA.close()
            driverB.close()
        }
    }

    @Test
    fun deleteBeatsOlderEdit_losesToNewer() = runBlocking {
        // Case 1: delete@2000 beats edit@1500.
        val (dA1, rA1, eA1) = newNode()
        val (dB1, rB1, eB1) = newNode()
        try {
            val m = rA1.createMember("Mom", MemberRole.PARENT, nowMs = 1000L)!!
            eB1.applyBatch(eA1.deltasSince(emptyMap()))
            rB1.deleteMember(m.memberId, nowMs = 2000L)
            rA1.updateMember(m.memberId, displayName = "MomA", nowMs = 1500L)

            eA1.applyBatch(eB1.deltasSince(emptyMap()))
            assertNull(rA1.getMember(m.memberId))
            eB1.applyBatch(eA1.deltasSince(emptyMap()))
            assertNull(rB1.getMember(m.memberId))
            assertTrue(rA1.memberTombstonesSince(0).isNotEmpty())
            assertTrue(rB1.memberTombstonesSince(0).isNotEmpty())
        } finally {
            dA1.close()
            dB1.close()
        }

        // Case 2: edit@3000 beats delete@2000 and resurrects.
        val (dA2, rA2, eA2) = newNode()
        val (dB2, rB2, eB2) = newNode()
        try {
            val m = rA2.createMember("Mom", MemberRole.PARENT, nowMs = 1000L)!!
            eB2.applyBatch(eA2.deltasSince(emptyMap()))
            rA2.updateMember(m.memberId, displayName = "MomA", nowMs = 3000L)
            rB2.deleteMember(m.memberId, nowMs = 2000L)

            eA2.applyBatch(eB2.deltasSince(emptyMap()))
            assertEquals("MomA", rA2.getMember(m.memberId)?.displayName)
            eB2.applyBatch(eA2.deltasSince(emptyMap()))
            assertEquals("MomA", rB2.getMember(m.memberId)?.displayName)
        } finally {
            dA2.close()
            dB2.close()
        }
    }

    @Test
    fun malformedRows_rejectedSafely() = runBlocking {
        val (driver, _, engine) = newNode()
        try {
            val rows = listOf(
                SyncRow(SyncTable.MEMBERS, "", 1000, false, "{}"),
                SyncRow(SyncTable.MEMBERS, "x", -5, false, "{}"),
                SyncRow(SyncTable.MEMBERS, "x", 1000, false, "{oops"),
                SyncRow(SyncTable.MEMBERS, "x", 1000, false, null),
                SyncRow(SyncTable.MEMBERS, "x", 1000, true, null),
                SyncRow(SyncTable.TEMPLATES, "t", 1000, false, "{\"id\":\"y\"}"),
            )
            val report = engine.applyBatch(rows)
            assertEquals(0, report.appliedRows)
            assertEquals(6, report.skippedRows)
        } finally {
            driver.close()
        }
    }

    @Test
    fun tombstonePruning() = runBlocking {
        val (driver, repo, engine) = newNode()
        try {
            val m = repo.createMember("Mom", MemberRole.PARENT, nowMs = 1000L)!!
            repo.deleteMember(m.memberId, nowMs = 2000L)
            assertEquals(1, repo.memberTombstonesSince(0).size)
            assertEquals(0, engine.pruneOldTombstones(nowMs = 2000 + 10 * 86_400_000L))
            assertEquals(1, engine.pruneOldTombstones(nowMs = 2000 + 91 * 86_400_000L))
            assertTrue(repo.memberTombstonesSince(0).isEmpty())
            assertEquals(repo.getNodeId(), repo.getNodeId())
            assertTrue(repo.getNodeId().isNotBlank())
        } finally {
            driver.close()
        }
    }

    @Test
    fun jsonCodecs_roundTrip() {
        val member = FamilyMember("m1", "আম্মু", MemberRole.PARENT, listOf("Ammu", "মা"), 1000, 2000)
        assertEquals(member, SyncJson.memberFromJson(SyncJson.memberToJson(member)))

        val template = BiometricTemplate(
            "t1", "m1", BiometricModality.VOICE_SPEAKER, FloatArray(4) { it * 0.5f },
            0.9f, "bedroom", 0.95f, 1000, 2000,
        )
        assertEquals(template, SyncJson.templateFromJson(SyncJson.templateToJson(template)))
        val nullRoom = template.copy(roomId = null)
        assertEquals(nullRoom, SyncJson.templateFromJson(SyncJson.templateToJson(nullRoom)))

        val row = SyncRow(SyncTable.TEMPLATES, "t1", 2000, false, SyncJson.templateToJson(template))
        assertEquals(row, SyncJson.rowFromJson(SyncJson.rowToJson(row)))
        val tomb = SyncRow(SyncTable.MEMBERS, "m1", 3000, true, null)
        assertEquals(tomb, SyncJson.rowFromJson(SyncJson.rowToJson(tomb)))

        val wm = mapOf(SyncTable.MEMBERS to 100L, SyncTable.TEMPLATES to 200L)
        assertEquals(wm, SyncJson.watermarksFromJson(SyncJson.watermarksToJson(wm)))

        assertNull(SyncJson.memberFromJson("{bad"))
        assertNull(SyncJson.templateFromJson("{\"id\":\"x\"}"))
        assertNull(SyncJson.rowFromJson("[]"))
        assertTrue(SyncJson.rowsFromJson("[]")?.isEmpty() == true)
        assertNull(SyncJson.rowsFromJson("{bad"))
        assertTrue(SyncJson.watermarksFromJson("{bad").isEmpty())
    }

    @Test
    fun applyBatch_withForeignKeysOn_ordersParentBeforeChildAndCleansTemplatesOnMemberDelete() = runBlocking {
        val (driver, repo, engine) = newNode()
        try {
            driver.execute(null, "PRAGMA foreign_keys = ON;", 0)
            val member = FamilyMember("m-fk", "Sister", MemberRole.CHILD, listOf("Apu"), 1000L, 1000L)
            val template = BiometricTemplate(
                templateId = "t-fk",
                memberId = member.memberId,
                modality = BiometricModality.VOICE_SPEAKER,
                embedding = embA,
                qualityScore = 0.9f,
                roomId = null,
                sourceConfidence = 0.95f,
                createdAtMs = 2000L,
                updatedAtMs = 2000L,
            )
            // Deliberately put TEMPLATES before MEMBERS to verify applyBatch sorts parents first.
            val report = engine.applyBatch(
                listOf(
                    SyncRow(SyncTable.TEMPLATES, template.templateId, 2000L, false, SyncJson.templateToJson(template)),
                    SyncRow(SyncTable.MEMBERS, member.memberId, 1000L, false, SyncJson.memberToJson(member)),
                ),
            )
            assertEquals(2, report.appliedRows)
            assertEquals(1, repo.countTemplates(member.memberId, BiometricModality.VOICE_SPEAKER))

            // Remote member delete must also remove child templates.
            val delReport = engine.applyBatch(
                listOf(SyncRow(SyncTable.MEMBER_TOMBSTONES, member.memberId, 3000L, true, null)),
            )
            assertEquals(1, delReport.appliedRows)
            assertNull(repo.getMember(member.memberId))
            assertEquals(0, repo.countTemplates(member.memberId, BiometricModality.VOICE_SPEAKER))
        } finally {
            driver.close()
        }
    }

    @Test
    fun applyBatch_failedRowsDoNotAdvanceWatermarks() = runBlocking {
        val (driver, _, engine) = newNode()
        try {
            val report = engine.applyBatch(
                listOf(
                    SyncRow(SyncTable.MEMBERS, "m-bad", 99_999L, false, "{corrupt-json"),
                ),
            )
            assertEquals(0, report.appliedRows)
            assertEquals(1, report.skippedRows)
            assertEquals(
                0L,
                engine.currentWatermarks()[SyncTable.MEMBERS],
                "Failed/malformed sync rows must not advance sync watermarks",
            )
        } finally {
            driver.close()
        }
    }
}
