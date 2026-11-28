package com.shamim.remotemonitor

import com.shamim.remotemonitor.analysis.CalibrationExample
import com.shamim.remotemonitor.analysis.CalibrationPackLoader
import com.shamim.remotemonitor.analysis.DistilledHints
import com.shamim.remotemonitor.analysis.DistilledHintsEngine
import com.shamim.remotemonitor.analysis.FewShotCalibrationPack
import com.shamim.remotemonitor.analysis.PhantomHallucinationFilter
import com.shamim.remotemonitor.analysis.RefinedTranscriptSegment
import com.shamim.remotemonitor.analysis.TranscriptOrigin
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DistilledHintsEngineTest {

    @Test
    fun hintsLoaderSanitizesAndCapsVocabAndNegatives() {
        val tmp = File.createTempFile("distilled_hints_test", ".json").apply { deleteOnExit() }
        // 50 vocab terms (cap 40), 60 negative samples (cap 40), one with control char.
        val vocab = (1..50).map { "বাংলাশব্দ$it" }.joinToString(",") { "\"$it\"" }
        val negatives = (1..60).map { "[negative sample $it]" }.joinToString(",") { "\"$it\"" }
        tmp.writeText("""
            {
              "schema_version": 2,
              "generated_at": "2026-11-22T13:03:22Z",
              "top_bengali_vocab": [$vocab],
              "negative_hallucination_and_bleed_samples": [$negatives],
              "known_speakers": {"Morium": 32, "Parvin": 18},
              "quarantine_reason_counts": {"background_media_bleed": 13}
            }
        """.trimIndent())

        val hints = DistilledHintsEngine.loadHints(tmp.absolutePath)

        assertEquals(2, hints.schemaVersion)
        assertEquals(40, hints.topBengaliVocab.size, "vocab must be capped to 40")
        assertEquals(40, hints.negativeHallucinationSamples.size, "negatives must be capped to 40")
        assertEquals("Morium", hints.knownSpeakers.keys.first())
        assertEquals(13, hints.quarantineReasonCounts["background_media_bleed"])
        assertTrue(hints.topBengaliVocab.all { it.isNotEmpty() })
        assertTrue(hints.topBengaliVocab.none { it.contains("\n") || it.contains("\r") || it.contains("\t") })
        assertTrue(hints.negativeHallucinationSamples.all { it.length <= 120 })
        tmp.delete()
    }

    @Test
    fun hintsLoaderGracefulWhenMissing() {
        val hints = DistilledHintsEngine.loadHints("C:/nonexistent/path/adaptive_hints_export.json")
        assertTrue(hints.topBengaliVocab.isEmpty())
        assertTrue(hints.negativeHallucinationSamples.isEmpty())
        assertEquals(0, hints.schemaVersion)
    }

    @Test
    fun phantomFilterRejectsRepetitionBelowThreshold() {
        val neg = listOf("[crying]", "[barking]")
        // 8 tokens, 1 unique -> ratio 0.125 < 0.45 -> phantom
        val verdict = PhantomHallucinationFilter.verdict("না না না না না না না না", 5.0f, neg)
        assertTrue(verdict.isPhantom)
        assertTrue((verdict.reason ?: "").startsWith("token-repetition ratio"))

        // 4 tokens, 2 unique -> ratio 0.5 >= 0.45 -> not phantom by repetition
        val verdict2 = PhantomHallucinationFilter.verdict("না কি না কি", 5.0f, neg)
        assertFalse(verdict2.isPhantom)
    }

    @Test
    fun phantomFilterRejectsSparseSpanOnlyWhenDurationKnown() {
        val neg = emptyList<String>()
        // duration unknown (infinite) -> sparse-span rule must NOT fire
        val unknownDur = PhantomHallucinationFilter.verdict("হ্যাঁ", Float.POSITIVE_INFINITY, neg)
        assertFalse(unknownDur.isPhantom, "unknown duration must not trigger sparse-span rule")

        // duration >= 8s with 1 token -> phantom
        val sparse = PhantomHallucinationFilter.verdict("হ্যাঁ", 10.0f, neg)
        assertTrue(sparse.isPhantom)
        assertTrue((sparse.reason ?: "").contains("sparse span"))

        // duration >= 8s with 3 tokens -> not phantom by sparse-span
        val notSparse = PhantomHallucinationFilter.verdict("আমি আসছি তো", 10.0f, neg)
        assertFalse(notSparse.isPhantom)
    }

    @Test
    fun phantomFilterRejectsNegativeSampleMatch() {
        val neg = listOf("[crying]", "[barking]")
        val verdict = PhantomHallucinationFilter.verdict("some audio [crying] here", 5.0f, neg)
        assertTrue(verdict.isPhantom)
        assertEquals("matches negative hallucination/bleed sample", verdict.reason)

        // case-insensitive match
        val verdict2 = PhantomHallucinationFilter.verdict("[Crying]", 5.0f, neg)
        assertTrue(verdict2.isPhantom)
    }

    @Test
    fun phantomFilterPassesRealSpeech() {
        val neg = listOf("[crying]", "[barking]")
        val verdict = PhantomHallucinationFilter.verdict("না কি", 5.0f, neg)
        assertFalse(verdict.isPhantom)
        assertNull(verdict.reason)

        val verdict2 = PhantomHallucinationFilter.verdict("এটা দেখছে", 3.0f, neg)
        assertFalse(verdict2.isPhantom)
    }

    @Test
    fun phantomFilterRejectsEmpty() {
        val verdict = PhantomHallucinationFilter.verdict("", 5.0f, emptyList())
        assertTrue(verdict.isPhantom)
    }

    @Test
    fun phantomFilterTokenizesBengaliWithMatrasWithoutShattering() {
        val verdict = PhantomHallucinationFilter.verdict("বাংলাদেশ", 2.0f, emptyList())
        assertFalse(verdict.isPhantom)
    }

    @Test
    fun refinementSchemaAcceptsValidJson() {
        val json = """{"origin":"FOREGROUND_SPEECH","speaker_hint":"UNKNOWN","bn_verbatim":"না কি","en_translation":"what not","confidence":0.92,"ambiguity_note":null}"""
        val seg = DistilledHintsEngine.parseAndValidateRefinement(json)
        assertNotNull(seg)
        val s = seg
        assertEquals(TranscriptOrigin.FOREGROUND_SPEECH, s.origin)
        assertEquals("UNKNOWN", s.speakerHint)
        assertEquals("না কি", s.bnVerbatim)
        assertEquals("what not", s.enTranslation)
        assertEquals(0.92f, s.confidence, 0.001f)
        assertNull(s.ambiguityNote)
    }

    @Test
    fun refinementSchemaAcceptsJsonWithMarkdownFences() {
        val fencedJson = """
            ```json
            {
              "origin": "FOREGROUND_SPEECH",
              "speaker_hint": "speaker_1",
              "bn_verbatim": "হ্যালো",
              "en_translation": "hello",
              "confidence": 0.95,
              "ambiguity_note": null
            }
            ```
        """.trimIndent()
        val seg = DistilledHintsEngine.parseAndValidateRefinement(fencedJson)
        assertNotNull(seg)
        assertEquals("হ্যালো", seg.bnVerbatim)
        assertEquals("hello", seg.enTranslation)
    }

    @Test
    fun refinementSchemaAcceptsSilenceWithNulls() {
        val json = """{"origin":"SILENCE","speaker_hint":"UNKNOWN","bn_verbatim":null,"en_translation":null,"confidence":0.0,"ambiguity_note":null}"""
        val seg = DistilledHintsEngine.parseAndValidateRefinement(json)
        assertNotNull(seg)
        assertEquals(TranscriptOrigin.SILENCE, seg.origin)
        assertNull(seg.bnVerbatim)
        assertNull(seg.enTranslation)
    }

    @Test
    fun refinementSchemaRejectsBadOrigin() {
        val json = """{"origin":"SPEECH","speaker_hint":"UNKNOWN","bn_verbatim":"না কি","en_translation":"what not","confidence":0.9}"""
        assertNull(DistilledHintsEngine.parseAndValidateRefinement(json))
    }

    @Test
    fun refinementSchemaRejectsNonObject() {
        assertNull(DistilledHintsEngine.parseAndValidateRefinement("[1,2,3]"))
        assertNull(DistilledHintsEngine.parseAndValidateRefinement("\"just a string\""))
        assertNull(DistilledHintsEngine.parseAndValidateRefinement("not json at all"))
        assertNull(DistilledHintsEngine.parseAndValidateRefinement(""))
    }

    @Test
    fun refinementSchemaAcceptsMinimalFields() {
        val json = """{"origin":"FOREGROUND_SPEECH"}"""
        val seg = DistilledHintsEngine.parseAndValidateRefinement(json)
        assertNotNull(seg)
        assertEquals("UNKNOWN", seg.speakerHint)
        assertNull(seg.bnVerbatim)
        assertNull(seg.enTranslation)
    }

    @Test
    fun refinementSchemaClampsConfidenceToRange() {
        val json = """{"origin":"FOREGROUND_SPEECH","speaker_hint":"UNKNOWN","bn_verbatim":"না কি","en_translation":"what not","confidence":1.5}"""
        val seg = DistilledHintsEngine.parseAndValidateRefinement(json)
        assertNotNull(seg)
        assertEquals(1.0f, seg.confidence, 0.001f)
    }

    @Test
    fun calibrationPackLoaderParsesRealExamples() {
        val pack = CalibrationPackLoader.loadPack()
        assertTrue(pack.examples.isNotEmpty(), "real calibration pack should parse examples")
        assertTrue(pack.examples.size <= CalibrationPackLoader.MAX_EXAMPLES)
        val first = pack.examples.first()
        assertEquals("Morium", first.speaker)
        assertEquals("কথাটা হচ্ছে", first.bn)
        assertEquals("It's happening", first.en)
        assertTrue(first.startMs < first.endMs)
    }

    @Test
    fun calibrationPackLoaderGracefulWhenMissing() {
        val pack = CalibrationPackLoader.loadPack("C:/nonexistent/few_shot_calibration_pack.md")
        assertTrue(pack.examples.isEmpty())
        assertEquals("C:/nonexistent/few_shot_calibration_pack.md", pack.sourcePath)
    }

    @Test
    fun buildCalibrationContextXmlIsFencedAndSanitized() {
        val hints = DistilledHints(
            schemaVersion = 2,
            generatedAt = "2026-11-22T13:03:22Z",
            topBengaliVocab = listOf("না", "কি"),
            negativeHallucinationSamples = listOf("[crying]"),
            knownSpeakers = mapOf("Morium" to 32),
            quarantineReasonCounts = emptyMap(),
            sourcePath = "test/path.json",
            loadedAtUtcMs = 0L,
        )
        val pack = FewShotCalibrationPack(
            examples = listOf(CalibrationExample(52700, 57700, "Morium", "কথাটা হচ্ছে", "It's happening")),
            sourcePath = "pack.md",
        )
        val xml = DistilledHintsEngine.buildCalibrationContextXml(hints, pack)
        assertTrue(xml.startsWith("<calibration_context>"))
        assertTrue(xml.trimEnd().endsWith("</calibration_context>"))
        assertTrue(xml.contains("top_bengali_vocab"))
        assertTrue(xml.contains("negative_hallucination_and_bleed_samples"))
        assertTrue(xml.contains("few_shot_calibration_examples"))
        assertTrue(xml.contains("কথাটা হচ্ছে"))
        assertTrue(xml.contains("Morium:32"))
        // No raw control characters (other than line separators the builder intentionally emits).
        val badChar = xml.firstOrNull { c -> c <= '\u001f' && c != '\n' && c != '\r' }
        assertNull(badChar, "Unexpected control char U+${badChar?.code?.toString(16)?.uppercase() ?: "none"} in calibration XML")
    }

    @Test
    fun buildWhisperInitialPromptIsBounded() {
        val hints = DistilledHints(
            schemaVersion = 2,
            generatedAt = "2026-11-22T13:03:22Z",
            topBengaliVocab = listOf("না", "কি", "তো"),
            negativeHallucinationSamples = emptyList(),
            knownSpeakers = emptyMap(),
            quarantineReasonCounts = emptyMap(),
            sourcePath = "test/path.json",
            loadedAtUtcMs = 0L,
        )
        val prompt = DistilledHintsEngine.buildWhisperInitialPrompt(hints)
        assertTrue(prompt.startsWith("বাংলা."))
        assertTrue(prompt.contains("না"))
        assertTrue(prompt.contains("কি"))
        assertTrue(prompt.length <= 320)
    }

    @Test
    fun refinedTranscriptSegmentToJsonMatchesSchema() {
        val seg = RefinedTranscriptSegment(
            origin = TranscriptOrigin.BG_MEDIA,
            speakerHint = "UNKNOWN",
            bnVerbatim = null,
            enTranslation = null,
            confidence = 0.0f,
            ambiguityNote = null,
        )
        val json = seg.toJson()
        assertTrue(json.contains("\"origin\":\"BG_MEDIA\""))
        assertTrue(json.contains("\"speaker_hint\":\"UNKNOWN\""))
        assertTrue(json.contains("\"bn_verbatim\":null"))
        assertTrue(json.contains("\"en_translation\":null"))
        assertTrue(json.contains("\"confidence\":0.0000"))
    }

    @Test
    fun loadHintsFromTextHandlesValidBlankAndMalformed() {
        val json = """{"schema_version":1,"generated_at":"2026-01-01","top_bengali_vocab":["শামিম"],"negative_hallucination_and_bleed_samples":["[crying]"]}"""
        val hints = DistilledHintsEngine.loadHintsFromText(json, "custom_source")
        assertEquals(1, hints.schemaVersion)
        assertEquals("শামিম", hints.topBengaliVocab.first())
        assertEquals("[crying]", hints.negativeHallucinationSamples.first())
        assertEquals("custom_source", hints.sourcePath)

        val blankHints = DistilledHintsEngine.loadHintsFromText("   ", "blank_source")
        assertTrue(blankHints.topBengaliVocab.isEmpty())
        assertEquals("blank_source", blankHints.sourcePath)

        val malformedHints = DistilledHintsEngine.loadHintsFromText("not json", "bad_source")
        assertTrue(malformedHints.topBengaliVocab.isEmpty())
        assertEquals("bad_source", malformedHints.sourcePath)
    }

    @Test
    fun loadPackFromTextHandlesValidBlankAndMalformed() {
        val markdown = "- [00:00:01,000 --> 00:00:03,000] (Morium) BN: কথাটা হচ্ছে | EN: It's happening"
        val pack = CalibrationPackLoader.loadPackFromText(markdown, "custom_pack")
        assertEquals(1, pack.examples.size)
        assertEquals("Morium", pack.examples.first().speaker)
        assertEquals("কথাটা হচ্ছে", pack.examples.first().bn)
        assertEquals("It's happening", pack.examples.first().en)
        assertEquals("custom_pack", pack.sourcePath)

        val blankPack = CalibrationPackLoader.loadPackFromText("", "blank_pack")
        assertTrue(blankPack.examples.isEmpty())
        assertEquals("blank_pack", blankPack.sourcePath)
    }
}
