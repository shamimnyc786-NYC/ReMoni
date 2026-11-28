package com.shamim.remotemonitor

import com.shamim.remotemonitor.analysis.AlertCategory
import com.shamim.remotemonitor.analysis.AlertRuleEngine
import com.shamim.remotemonitor.analysis.AmbientDriftEvent
import com.shamim.remotemonitor.analysis.AudioSourceType
import com.shamim.remotemonitor.analysis.DriftFrequencyBand
import com.shamim.remotemonitor.analysis.StructuredTranscriptEvent
import com.shamim.remotemonitor.analysis.ViewerAlertConfig
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AlertRuleEngineTest {

    private fun livePersonEvent(text: String): StructuredTranscriptEvent =
        StructuredTranscriptEvent.fromTranscript(
            cleanedText = text,
            sourceType = AudioSourceType.LIVE_PERSON,
            speaker = "Speaker_1",
            confidence = 0.9f,
            nowUtcMs = 1_700_000_000_000L,
        )

    private fun tvMediaEvent(text: String): StructuredTranscriptEvent =
        StructuredTranscriptEvent.fromTranscript(
            cleanedText = text,
            sourceType = AudioSourceType.TV_MEDIA,
            speaker = "TV",
            confidence = 0.9f,
            nowUtcMs = 1_700_000_000_000L,
        )

    private fun driftEvent(): AmbientDriftEvent = AmbientDriftEvent(
        timestampUtcMs = 1_700_000_000_000L,
        timestampIso = "2026-01-01T00:00:00Z",
        band = DriftFrequencyBand.MID_HIGH,
        baselineDb = -70f,
        currentDb = -60f,
        deltaDb = 10f,
        zScore = 4f,
        acousticClass = "room_movement_or_door_activity",
        confidence = 0.9f,
    )

    @Test
    fun bilingualKeywordMatching() {
        val engine = AlertRuleEngine()
        val keywords = listOf("help", "door", "দরজা", "সাহায্য")

        assertEquals(listOf("দরজা"), engine.matchKeywords("দরজা খোলো please", keywords))
        assertEquals(listOf("help"), engine.matchKeywords("please help", keywords))
        assertEquals(
            listOf("সাহায্য"),
            engine.matchKeywords("আমাকে সাহায্য করো!", keywords),
        )
    }

    @Test
    fun keywordMatcherIgnoresCaseAndPunctuation() {
        val engine = AlertRuleEngine()

        assertEquals(listOf("help"), engine.matchKeywords("HELP!!!", listOf("help")))
        assertEquals(listOf("door"), engine.matchKeywords("...the DOOR, please?", listOf("door")))
        assertEquals(
            listOf("front door"),
            engine.matchKeywords("Someone's at the (front-door)!", listOf("front door")),
        )
    }

    @Test
    fun keywordMatcherAvoidsFalseSubstringHits() {
        val engine = AlertRuleEngine()

        assertTrue(engine.matchKeywords("the outdoor activity", listOf("door")).isEmpty())
        assertTrue(engine.matchKeywords("she was helpful today", listOf("help")).isEmpty())
        assertTrue(engine.matchKeywords("doors are open", listOf("door")).isEmpty())
        assertTrue(engine.matchKeywords("", listOf("help")).isEmpty())
        assertTrue(engine.matchKeywords("please help", emptyList()).isEmpty())
        assertTrue(engine.matchKeywords("please help", listOf("  ")).isEmpty())
    }

    @Test
    fun transcriptKeywordTakesPriorityOverLivePerson() {
        val engine = AlertRuleEngine()
        val config = ViewerAlertConfig()

        val keywordTrigger = engine.evaluateTranscript(
            livePersonEvent("please help me"),
            config,
            nowMs = 10_000L,
        )
        assertNotNull(keywordTrigger)
        assertEquals(AlertCategory.KEYWORD, keywordTrigger.category)
        assertTrue(keywordTrigger.title.contains("help"))
        assertEquals(10_000L, keywordTrigger.timestampMs)

        // A later live-person utterance with no keyword fires LIVE_PERSON (distinct category).
        val liveTrigger = engine.evaluateTranscript(
            livePersonEvent("just chatting about the weather"),
            config,
            nowMs = 11_000L,
        )
        assertNotNull(liveTrigger)
        assertEquals(AlertCategory.LIVE_PERSON, liveTrigger.category)
    }

    @Test
    fun perCategoryCooldownSuppressesRepeatsButAllowsDistinctCategories() {
        val engine = AlertRuleEngine()
        val config = ViewerAlertConfig(cooldownSeconds = 20)

        val first = engine.evaluateTranscript(livePersonEvent("please help"), config, nowMs = 100_000L)
        assertNotNull(first)
        assertEquals(AlertCategory.KEYWORD, first.category)

        // Same category within 20s is suppressed.
        assertNull(
            engine.evaluateTranscript(livePersonEvent("help again"), config, nowMs = 110_000L),
        )

        // Distinct categories fire immediately despite the KEYWORD cooldown.
        val drift = engine.evaluateAmbientDrift(driftEvent(), config, nowMs = 111_000L)
        assertNotNull(drift)
        assertEquals(AlertCategory.AMBIENT_DRIFT, drift.category)

        val battery = engine.evaluateHostBattery(
            batteryPercent = 12,
            isCharging = false,
            config = config,
            nowMs = 112_000L,
        )
        assertNotNull(battery)
        assertEquals(AlertCategory.LOW_BATTERY, battery.category)

        // After the 20s cooldown the category fires again.
        val afterCooldown = engine.evaluateTranscript(
            livePersonEvent("help once more"),
            config,
            nowMs = 120_000L,
        )
        assertNotNull(afterCooldown)
        assertEquals(AlertCategory.KEYWORD, afterCooldown.category)
    }

    @Test
    fun tvMediaNeverTriggers() {
        val engine = AlertRuleEngine()
        val config = ViewerAlertConfig()

        assertNull(engine.evaluateTranscript(tvMediaEvent("please help me"), config, nowMs = 5_000L))
        assertNull(
            engine.evaluateTranscript(
                tvMediaEvent("just chatting about the weather"),
                config,
                nowMs = 6_000L,
            ),
        )
    }

    @Test
    fun livePersonToggleDisablesLivePersonOnly() {
        val engine = AlertRuleEngine()
        val config = ViewerAlertConfig(alertOnLivePerson = false)

        assertNull(
            engine.evaluateTranscript(
                livePersonEvent("just chatting about the weather"),
                config,
                nowMs = 5_000L,
            ),
        )
        // Keywords still fire when the live-person toggle is off.
        val keyword = engine.evaluateTranscript(livePersonEvent("please help"), config, nowMs = 6_000L)
        assertNotNull(keyword)
        assertEquals(AlertCategory.KEYWORD, keyword.category)
    }

    @Test
    fun ambientDriftToggleDisablesDriftAlerts() {
        val engine = AlertRuleEngine()

        assertNull(
            engine.evaluateAmbientDrift(
                driftEvent(),
                ViewerAlertConfig(alertOnAmbientDrift = false),
                nowMs = 5_000L,
            ),
        )
        val enabled = engine.evaluateAmbientDrift(
            driftEvent(),
            ViewerAlertConfig(alertOnAmbientDrift = true),
            nowMs = 6_000L,
        )
        assertNotNull(enabled)
        assertEquals(AlertCategory.AMBIENT_DRIFT, enabled.category)
        assertTrue(enabled.body.contains("+10.0 dB"))
    }

    @Test
    fun lowBatteryFiresAtThresholdOnlyWhenDischarging() {
        val engine = AlertRuleEngine()
        val config = ViewerAlertConfig()

        assertNotNull(
            engine.evaluateHostBattery(15, isCharging = false, config, nowMs = 1_000L),
            "batteryPercent == 15 must fire",
        )
        // Cooldown: use a fresh engine per boundary check below.
        assertNull(
            AlertRuleEngine().evaluateHostBattery(16, isCharging = false, config, nowMs = 1_000L),
            "batteryPercent == 16 must not fire",
        )
        assertNull(
            AlertRuleEngine().evaluateHostBattery(10, isCharging = true, config, nowMs = 1_000L),
            "charging host must not fire",
        )
        assertNull(
            AlertRuleEngine().evaluateHostBattery(
                10,
                isCharging = false,
                config.copy(alertOnLowHostBattery = false),
                nowMs = 1_000L,
            ),
            "disabled toggle must not fire",
        )
    }

    @Test
    fun hostOfflineFiresWithLabelAndCooldown() {
        val engine = AlertRuleEngine()
        val config = ViewerAlertConfig()

        val first = engine.evaluateHostOffline("Galaxy A56", config, nowMs = 50_000L)
        assertNotNull(first)
        assertEquals(AlertCategory.HOST_OFFLINE, first.category)
        assertTrue(first.body.contains("Galaxy A56"))

        assertNull(engine.evaluateHostOffline("Galaxy A56", config, nowMs = 55_000L))

        engine.resetCooldowns()
        assertNotNull(engine.evaluateHostOffline("Galaxy A56", config, nowMs = 55_000L))
    }

    @Test
    fun ambientDriftSuppressesSteadyCricketChirpingAlerts() {
        val engine = AlertRuleEngine()
        val cricketDrift = AmbientDriftEvent(
            timestampUtcMs = 10_000L,
            timestampIso = "2026-11-24T12:00:00Z",
            band = DriftFrequencyBand.HIGH,
            baselineDb = -52f,
            currentDb = -36f,
            deltaDb = 16f,
            zScore = 4.5f,
            acousticClass = "crickets_or_high_tonal_chirp",
            confidence = 0.90f,
        )
        assertNull(
            engine.evaluateAmbientDrift(
                cricketDrift,
                ViewerAlertConfig(alertOnAmbientDrift = true),
                nowMs = 10_000L,
            ),
            "Outdoor cricket chirping must not spam ambient drift alerts",
        )
    }
}
