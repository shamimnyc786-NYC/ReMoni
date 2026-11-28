package com.shamim.remotemonitor.analysis

import com.shamim.remotemonitor.analysis.DistilledHintsEngine
import com.shamim.remotemonitor.analysis.PhantomHallucinationFilter
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * Demonstrates how motion-logger user data improved RemoteMonitor's Bengali transcript pipeline.
 *
 * The merged data flows through:
 *   * DistilledHintsEngine.buildWhisperInitialPrompt -> Whisper initial_prompt (keeps ASR in Bengali script)
 *   * DistilledHintsEngine.buildCalibrationContextXml -> LLM <calibration_context> (few-shot + vocab)
 *   * PhantomHallucinationFilter.verdict -> rejects hallucinations matching motion-logger negative samples
 *
 * Run: ./gradlew :shared:testAndroid --tests "com.shamim.remotemonitor.analysis.MotionLoggerImprovementDemoTest"
 */
class MotionLoggerImprovementDemoTest {

    @Test
    fun whisperInitialPromptContainsMotionLoggerBengaliVocab() {
        val hints = DistilledHintsEngine.loadHints() // DEFAULT path: .../transcript_distilled/adaptive_hints_export.json
        val prompt = DistilledHintsEngine.buildWhisperInitialPrompt(hints)

        // Motion-logger top Bengali terms should now be present in the Whisper prompt
        assertTrue(prompt.contains("এই"), " erwart: 'এই' (this) from motion-logger vocab in prompt")
        assertTrue(prompt.contains("কি"), " erwart: 'কি' (what) from motion-logger vocab in prompt")
        assertTrue(prompt.contains("না"), " erwart: 'না' (no) from motion-logger vocab in prompt")
        assertTrue(prompt.contains("আমি"), " erwart: 'আমি' (I) from motion-logger vocab in prompt")
        assertTrue(prompt.contains("বাবা"), " erwart: 'বাবা' (father) from motion-logger vocab in prompt")

        // Prompt must stay within the 320-char token budget
        assertTrue(prompt.length <= 320, "prompt must stay within 320-char budget, was ${prompt.length}")
    }

    @Test
    fun phantomFilterRejectsMotionLoggerUnclearMarker() {
        val hints = DistilledHintsEngine.loadHints()
        val negatives = hints.negativeHallucinationSamples

        // "[unclear]" appeared 35 times in motion-logger speech events; it is now a negative sample
        assertTrue(negatives.any { it.contains("[unclear]") },
            "expected '[unclear]' in merged negative samples, got: $negatives")

        // A hypothesis containing [unclear] must be rejected as a phantom hallucination
        val verdict = PhantomHallucinationFilter.verdict("না না [unclear]", 5.0f, negatives)
        assertTrue(verdict.isPhantom, "hypothesis with [unclear] should be phantom: ${verdict.reason}")
        assertEquals("matches negative hallucination/bleed sample", verdict.reason)
    }

    @Test
    fun calibrationPackLoadsMotionLoggerBengaliExamples() {
        val pack = CalibrationPackLoader.loadPack() // DEFAULT path: .../transcript_distilled/few_shot_calibration_pack.md
        assertNotNull(pack)
        assertTrue(pack.examples.isNotEmpty(), "calibration pack should contain examples")

        // At least one Bengali example from motion-logger data should be present
        val bengaliExamples = pack.examples.filter { it.bn.contains(Regex("[\\u0980-\\u09FF]")) }
        assertTrue(bengaliExamples.isNotEmpty(), "expected Bengali examples from motion-logger in calibration pack")

        // Original verified example still first
        assertEquals("Morium", pack.examples.first().speaker)
        assertEquals("কথাটা হচ্ছে", pack.examples.first().bn)
        assertEquals("It's happening", pack.examples.first().en)
    }

    @Test
    fun knownSpeakersIncludeMotionLoggerFaces() {
        val hints = DistilledHintsEngine.loadHints()
        // Face-recognized speakers from motion-logger events merged into known_speakers
        assertTrue(hints.knownSpeakers.containsKey("Resme"), "Resme should be a known speaker from motion-logger faces")
        assertTrue(hints.knownSpeakers.containsKey("Parvin"), "Parvin should be a known speaker from motion-logger faces")
        assertTrue(hints.knownSpeakers.containsKey("Lubna"), "Lubna should be a known speaker from motion-logger faces")
        assertTrue(hints.knownSpeakers.containsKey("Aroush"), "Aroush should be a known speaker from motion-logger faces")
        assertTrue(hints.knownSpeakers.containsKey("Morium"), "Morium should be a known speaker from motion-logger faces")

        // Negative label "creep 2" must NOT be promoted to a known speaker
        // (it was excluded during the merge)
        val creepCount = hints.knownSpeakers["creep 2"]
        if (creepCount != null) {
            // It exists only because it was in the ORIGINAL hints file, not from motion-logger faces.
            // The motion-logger face count for "creep 2" was NOT added.
            assertTrue(creepCount == 1, "creep 2 should keep only its original count (1), not gain motion-logger face weight")
        }
    }
}
