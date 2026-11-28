package com.shamim.remotemonitor.neural

import com.shamim.remotemonitor.analysis.AudioSourceType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FusionEngineTest {

    private fun voice(
        memberId: String?,
        startMs: Long,
        sourceType: AudioSourceType = AudioSourceType.LIVE_PERSON,
    ) = VoiceObservation(
        memberId = memberId,
        clusterLabel = "NEURAL_S1",
        similarity = 0.9f,
        sourceType = sourceType,
        sourceConfidence = 0.9f,
        vadPeakProb = 0.9f,
        startMs = startMs,
        endMs = startMs + 1000,
        embedding = FloatArray(0),
        backend = EmbeddingBackend.HEURISTIC,
    )

    @Test
    fun sameMemberFaceVoiceWithin5s_corroboratesEitherOrder() {
        val voiceFirst = IdentityFusionEngine()
        assertTrue(voiceFirst.observeVoice(voice("m1", 10_000L)).isEmpty())
        val events = voiceFirst.observeFace("m1", 12_000L, 0.88f)
        assertEquals(1, events.size)
        val av = events[0] as FusionEvent.AudioVisualCorroborated
        assertEquals("m1", av.memberId)

        val faceFirst = IdentityFusionEngine()
        assertTrue(faceFirst.observeFace("m1", 10_000L, 0.88f).isEmpty())
        val events2 = faceFirst.observeVoice(voice("m1", 12_000L))
        assertEquals(1, events2.size)
        assertEquals("m1", (events2[0] as FusionEvent.AudioVisualCorroborated).memberId)
    }

    @Test
    fun differentMembers_noCorroboration() {
        val engine = IdentityFusionEngine()
        engine.observeVoice(voice("m1", 10_000L))
        assertTrue(engine.observeFace("m2", 11_000L, 0.9f).isEmpty())
    }

    @Test
    fun outsideWindow_noCorroboration() {
        val engine = IdentityFusionEngine()
        engine.observeVoice(voice("m1", 10_000L))
        assertTrue(engine.observeFace("m1", 20_000L, 0.9f).isEmpty())
    }

    @Test
    fun tvMediaVoice_neverCorroborates() {
        val engine = IdentityFusionEngine()
        val events = engine.observeVoice(voice("m1", 10_000L, AudioSourceType.TV_MEDIA))
        assertTrue(events.isEmpty())
        assertTrue(engine.observeFace("m1", 10_500L, 0.95f).isEmpty())
        assertTrue(engine.observeVoice(voice("m1", 11_000L, AudioSourceType.TV_MEDIA)).isEmpty())
    }

    @Test
    fun unmatchedFace_noEvent() {
        val engine = IdentityFusionEngine()
        engine.observeVoice(voice("m1", 10_000L))
        assertTrue(engine.observeFace(null, 10_500L, 0.5f).isEmpty())
    }

    @Test
    fun dedupe_oneEventPerWindowThenRefires() {
        val engine = IdentityFusionEngine()
        engine.observeVoice(voice("m1", 10_000L))
        assertEquals(1, engine.observeFace("m1", 11_000L, 0.9f).size)
        assertTrue(engine.observeFace("m1", 12_000L, 0.9f).isEmpty())
        assertTrue(engine.isRecentlyCorroborated("m1", 12_000L))
        assertTrue(!engine.isRecentlyCorroborated("m1", 30_000L))
        assertTrue(!engine.isRecentlyCorroborated("m2", 12_000L))
        // New window, new voice turn -> fires again.
        engine.observeVoice(voice("m1", 20_000L))
        assertEquals(1, engine.observeFace("m1", 21_000L, 0.9f).size)
    }

    @Test
    fun alternatingTurns_emitConversation() {
        val engine = IdentityFusionEngine()
        assertTrue(engine.observeVoice(voice("m1", 0L)).none { it is FusionEvent.ConversationDetected })
        val events = engine.observeVoice(voice("m2", 2_000L))
        val conv = events.filterIsInstance<FusionEvent.ConversationDetected>()
        assertEquals(1, conv.size)
        assertEquals(setOf("m1", "m2"), conv[0].memberIds.toSet())
        assertEquals(2, conv[0].turnCount)
    }

    @Test
    fun sameMemberTurns_noConversation() {
        val engine = IdentityFusionEngine()
        engine.observeVoice(voice("m1", 0L))
        val events = engine.observeVoice(voice("m1", 2_000L))
        assertTrue(events.none { it is FusionEvent.ConversationDetected })
    }

    @Test
    fun conversationCooldown_suppressesRepeats() {
        val engine = IdentityFusionEngine()
        engine.observeVoice(voice("m1", 0L))
        assertEquals(1, engine.observeVoice(voice("m2", 2_000L))
            .filterIsInstance<FusionEvent.ConversationDetected>().size)
        engine.observeVoice(voice("m1", 5_000L))
        assertTrue(engine.observeVoice(voice("m2", 7_000L))
            .none { it is FusionEvent.ConversationDetected })
    }

    @Test
    fun staleTurns_expire() {
        val engine = IdentityFusionEngine()
        engine.observeVoice(voice("m1", 0L))
        val events = engine.observeVoice(voice("m2", 40_000L))
        assertTrue(events.none { it is FusionEvent.ConversationDetected })
    }

    @Test
    fun reset_clearsAllState() {
        val engine = IdentityFusionEngine()
        engine.observeVoice(voice("m1", 10_000L))
        engine.reset()
        assertTrue(engine.observeFace("m1", 11_000L, 0.9f).isEmpty())
        assertTrue(!engine.isRecentlyCorroborated("m1", 11_000L))
    }
}
