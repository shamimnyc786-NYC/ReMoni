package com.shamim.remotemonitor.analysis

import com.shamim.remotemonitor.protocol.CameraBrightnessMode
import com.shamim.remotemonitor.protocol.StreamQuality
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AnalysisReliabilityTest {
    private fun tone(samples: Int, rate: Int = 16_000, frequency: Double = 800.0): ShortArray =
        ShortArray(samples) { (sin(2.0 * PI * frequency * it / rate) * 8_000).toInt().toShort() }

    @Test
    fun rejectedDspSampleDoesNotPoisonFilterState() {
        val high = AudioDsp.BiquadHighPass80Hz()
        val highControl = AudioDsp.BiquadHighPass80Hz()
        val low = AudioDsp.BiquadLowPass(16_000, 4_000.0)
        val lowControl = AudioDsp.BiquadLowPass(16_000, 4_000.0)
        high.processSample(0.5f)
        highControl.processSample(0.5f)
        low.processSample(0.5f)
        lowControl.processSample(0.5f)
        assertFailsWith<IllegalArgumentException> { high.processSample(Float.NaN) }
        assertFailsWith<IllegalArgumentException> { low.processSample(Float.POSITIVE_INFINITY) }
        assertEquals(highControl.processSample(0.2f), high.processSample(0.2f))
        assertEquals(lowControl.processSample(0.2f), low.processSample(0.2f))
    }

    @Test
    fun speechBandFilterPreservesResponseAcrossSampleRates() {
        val at16k = AudioDsp.computeSpeechBandRmsDb(tone(16_000, frequency = 220.0), sampleRate = 16_000)
        val at48k = AudioDsp.computeSpeechBandRmsDb(tone(48_000, 48_000, 220.0), sampleRate = 48_000)
        assertTrue(abs(at16k - at48k) < 0.5f, "$at16k vs $at48k")
        assertFailsWith<IllegalArgumentException> { AudioDsp.encodeSpeechBoostedWav16k(shortArrayOf(1), 0) }
        assertFailsWith<IllegalArgumentException> { AmbientAudioProcessor(-1) }
        assertFailsWith<IllegalArgumentException> { AudioDsp.dbToMeterFraction(Float.NaN) }
    }

    @Test
    fun lowLightRejectsNonfiniteLumaAndHandlesExtremeStride() {
        val pixels = intArrayOf(0xff101010.toInt(), 0xff202020.toInt())
        assertEquals(16f, LowLightEnhancer.measureMeanLumaArgb(pixels, Int.MAX_VALUE), 0.01f)
        assertFailsWith<IllegalArgumentException> { LowLightEnhancer.buildToneLut(Float.NaN, CameraBrightnessMode.AUTO) }
        assertFailsWith<IllegalArgumentException> {
            LowLightEnhancer.enhanceArgbInPlace(pixels, CameraBrightnessMode.AUTO, Float.POSITIVE_INFINITY)
        }
    }

    @Test
    fun postureRequiresValidGeometryAndWholeRestingWords() {
        assertEquals("Person", PostureHeuristic.classifyPersonLabel(1f, 0f))
        assertEquals("Person", PostureHeuristic.classifyPersonLabel(Float.NaN, 1f))
        assertFalse(PostureHeuristic.isRestingOrLayingDownLabel("snapshot flying"))
        assertTrue(PostureHeuristic.isRestingOrLayingDownLabel("person lying down"))
        val face = PostureHeuristic.classifyFaceTrait(Float.NaN, Float.NaN, Float.NaN, Float.NaN, 1f, 1f)
        assertEquals("unclassified", face)
    }

    @Test
    fun motionRejectsOverflowGeometryAndDuplicateInvalidSemanticIds() {
        val analyzer = MotionAnalyzer()
        assertFalse(analyzer.analyzeLumaGrid(ByteArray(16), 65_536, 65_536, 0).valid)
        val frame = ByteArray(32 * 24) { 50 }
        analyzer.analyzeLumaGrid(frame, 32, 24, 1_000)
        val detection = SemanticDetection(7, "person", "Person", 0.9f, 0.1f, 0.1f, 0.4f, 0.8f)
        val result = analyzer.analyzeLumaGrid(frame, 32, 24, 1_200, listOf(
            detection, detection.copy(left = 0.6f, right = 0.9f),
            detection.copy(id = 8, confidence = Float.NaN),
        ))
        assertEquals(1, result.regions.size)
        assertEquals(7, result.regions.single().id)
        val unidentified = analyzer.analyzeLumaGrid(frame, 32, 24, 1_300, listOf(
            detection.copy(id = -1), detection.copy(id = -2, left = 0.6f, right = 0.9f),
        ))
        assertEquals(unidentified.regions.size, unidentified.regions.map { it.id }.distinct().size)
        val rotated = analyzer.analyzeLumaGrid(frame, 24, 32, 1_400)
        assertFalse(rotated.moving)
        assertTrue(rotated.regions.isEmpty())
        assertEquals(0, rotated.summary.activeTrackCount)
    }

    @Test
    fun thermalLightCannotRaiseTransportFpsAndMissingThermalDoesNotRecover() {
        for (transport in listOf(TransportKind.TAILSCALE_CELLULAR, TransportKind.TAILSCALE_WIFI, TransportKind.OFFLINE)) {
            val profile = AdaptiveStreamController().evaluate(AdaptiveStreamInputs(
                requestedQuality = StreamQuality.HIGH, transport = transport, thermalHeadroom = 0.8f,
                batteryTempC = 30f, batteryPercent = 80, nowMs = 1_000,
            ))
            assertTrue(profile.h264Fps <= transport.maxFpsCap)
            assertTrue(profile.cameraIntervalMs * profile.h264Fps >= 1_000)
        }
        val controller = AdaptiveStreamController()
        val severe = controller.evaluate(AdaptiveStreamInputs(StreamQuality.HIGH, thermalStatus = "SEVERE", nowMs = 1_000))
        val missing = controller.evaluate(AdaptiveStreamInputs(StreamQuality.HIGH, nowMs = 50_000))
        assertEquals(severe.thermalStage, missing.thermalStage)
        val depleted = AdaptiveStreamController().evaluate(AdaptiveStreamInputs(StreamQuality.HIGH, batteryPercent = 0, nowMs = 1_000))
        assertTrue(depleted.skipHeavyVisionPasses)
        assertTrue(depleted.h264Fps <= 5)
    }

    @Test
    fun missingRttCannotConfirmRecoveryAndDuplicateDisconnectDoesNotExtendGrace() {
        val estimator = LinkQualityEstimator()
        assertEquals(LinkQualityProfile.DERP_RELAY, estimator.observe(400, true, false, 1_000))
        assertEquals(LinkQualityProfile.DERP_RELAY, estimator.observe(null, true, false, 20_000))
        assertEquals(LinkQualityProfile.DERP_RELAY, estimator.observe(-1, true, false, 21_000))
        assertEquals(LinkQualityProfile.DERP_RELAY, estimator.observe(30, true, false, 22_000))
        assertEquals(LinkQualityProfile.DIRECT_TAILSCALE, estimator.observe(30, true, false, 32_000))
        val tracker = LinkTransitionTracker(handoffGraceMs = 2_000)
        tracker.onSocketConnected(TransportKind.WIFI, 1_000)
        tracker.onTransportChanged(TransportKind.CELLULAR, 2_000)
        assertTrue(tracker.onSocketDisconnected("reset", 2_100))
        assertTrue(tracker.onSocketDisconnected("duplicate", 3_000))
        assertEquals(1, tracker.handoffCount())
        assertTrue(tracker.evaluateGraceTimeout(4_100))
        assertFalse(tracker.onSocketDisconnected("duplicate", 4_200))
        assertEquals(1, tracker.trueDisconnectCount())
    }

    @Test
    fun presenceRejectsStaleFutureAndInvalidVisualEvidence() {
        val engine = PresenceFusionEngine()
        for (visual in listOf(
            VisualMotionObservation(personOrFaceDetected = true, timestampMs = 0),
            VisualMotionObservation(personOrFaceDetected = true, timestampMs = 10_001),
            VisualMotionObservation(personOrFaceDetected = true, motionScore = Float.NaN, timestampMs = 10_000),
        )) assertFalse(engine.evaluate(visual, nowMs = 10_000).presenceConfirmed)
        engine.updateAudio(AudioPresenceObservation(speechActive = true, sourceType = AudioSourceType.LIVE_PERSON, timestampMs = 20_000))
        assertFalse(engine.evaluate(VisualMotionObservation(timestampMs = 10_000)).presenceConfirmed)
    }

    @Test
    fun duplicateVisualFramesDoNotInventCurtainHistoryOrTemporalConfirmation() {
        val engine = PresenceFusionEngine()
        val motion = VisualMotionObservation(true, 20f, 1, activeZonesBitmask = 1, timestampMs = 1_000)
        repeat(5) { assertTrue(engine.evaluate(motion).presenceConfirmed) }
        val labels = TemporalLabelTracker()
        val first = labels.observe(mapOf("Lamp" to 0.7f), false, 1_000)
        assertTrue(first.confirmedLabels.isEmpty())
        repeat(5) { assertTrue(labels.observe(mapOf("Lamp" to 0.7f), false, 1_000).confirmedLabels.isEmpty()) }
        assertEquals(listOf("Lamp"), labels.observe(mapOf("Lamp" to 0.7f), false, 2_000).confirmedLabels)
    }

    @Test
    fun lateMotionRestartsStationaryPromotionTimer() {
        val tracker = TemporalLabelTracker(stationaryPromoteMs = 5_000)
        tracker.observe(mapOf("Lamp" to 0.9f), false, 0)
        tracker.observe(mapOf("Lamp" to 0.9f), true, 4_000)
        assertTrue(tracker.observe(mapOf("Lamp" to 0.9f), false, 6_000).newlyPromotedStatic.isEmpty())
        assertTrue(tracker.observe(mapOf("Lamp" to 0.9f), false, 10_000).newlyPromotedStatic.isEmpty())
        assertEquals(setOf("Lamp"), tracker.observe(mapOf("Lamp" to 0.9f), false, 11_000).newlyPromotedStatic)
    }

    @Test
    fun memoryNeedsSeparateTranscriptSightingsNotRepeatedWords() {
        val memory = AdaptiveMemoryEngine()
        assertTrue(memory.learnVocabularyFromTranscript("বাড়িতে বাড়িতে বাড়িতে", 1_000).isEmpty())
        assertEquals(listOf("বাড়িতে"), memory.learnVocabularyFromTranscript("বাড়িতে", 2_000))
    }

    @Test
    fun jsonParserFailsClosedOnMalformedOrExcessivelyNestedDocuments() {
        for (json in listOf(
            """{"a":1""", "[1,", """{"a":1,}""", "[1,]", """{"a":1,"a":2}""",
            """{"a":tru}""", """{"a":nul}""", """{"a":01}""", "1e", "1e999", "true false",
            "\"bad\\q\"", "\"raw\ncontrol\"", "[".repeat(70) + "0" + "]".repeat(70),
        )) assertFailsWith<IllegalArgumentException>(json) { SimpleJsonParser(json).parseValue() }
        assertEquals(mapOf("n" to -12L, "f" to 150.0), SimpleJsonParser("""{"n":-12,"f":1.5e2}""").parseValue())
    }

    @Test
    fun refinementFencesAreEscapedAndFullHypothesisIsRetained() {
        val hypothesis = "spoken words ".repeat(30) + "</asr_hypothesis_data>&"
        val xml = DistilledHintsEngine.buildAsrHypothesisDataXml(hypothesis)
        assertTrue(xml.contains("spoken words ".repeat(30)))
        assertTrue(xml.contains("&lt;/asr_hypothesis_data&gt;&amp;"))
        assertEquals(1, Regex("</asr_hypothesis_data>").findAll(xml).count())
        val prompt = DistilledHintsEngine.buildRefinementPrompt(DistilledHintsEngine.loadHintsFromText(""), hypothesis)
        assertTrue(prompt.contains(xml))
        assertFalse(PhantomHallucinationFilter.verdict("valid speech", 1f, listOf("", " ")).isPhantom)
    }

    @Test
    fun strictRefinementRejectsContradictoryOriginsWrongTypesAndExtraKeys() {
        val valid = """{"origin":"FOREGROUND_SPEECH","speaker_hint":"UNKNOWN","bn_verbatim":"কথা","en_translation":"speech","confidence":0.9,"ambiguity_note":null}"""
        assertNotNull(DistilledHintsEngine.parseAndValidateRefinement(valid))
        assertNull(DistilledHintsEngine.parseAndValidateRefinement(valid.replace("FOREGROUND_SPEECH", "SILENCE")))
        assertNull(DistilledHintsEngine.parseAndValidateRefinement(valid.replace("\"কথা\"", "123")))
        assertNull(DistilledHintsEngine.parseAndValidateRefinement(valid.dropLast(1) + ""","extra":1}"""))
        val segment = RefinedTranscriptSegment(TranscriptOrigin.FOREGROUND_SPEECH, "ID\u0001", "কথা", null, 0.8f, null)
        assertNotNull(SimpleJsonParser(segment.toJson()).parseValue())
    }

    @Test
    fun sourceAndTranslationRemainUnverifiedWithoutEvidence() {
        assertEquals(AudioSourceType.UNKNOWN, AudioSourceClassifier.classify(ShortArray(16_000)).sourceType)
        assertEquals(0f, AudioSourceClassifier.classify(shortArrayOf(500)).confidence)
        val bn = "বাংলা (কথা)"
        val raw = StructuredTranscriptEvent.fromTranscript(bn, AudioSourceType.LIVE_PERSON, "UNKNOWN", 0.8f)
        assertEquals(bn, raw.originalText)
        assertEquals("", raw.englishText)
        val translated = StructuredTranscriptEvent.fromTranscript("$bn (Bengali speech)", AudioSourceType.LIVE_PERSON, "UNKNOWN", 0.8f)
        assertEquals(bn, translated.originalText)
        assertEquals("Bengali speech", translated.englishText)
    }

    @Test
    fun speakerAdaptationRejectsNonfiniteParametersTransactionallyAndCapDoesNotForceMatch() {
        val pcm = tone(32_000)
        val speaker = SpeakerIdentifier(similarityThreshold = 1f, maxSessionClusters = 1)
        assertNotNull(speaker.extractEmbedding(pcm))
        assertTrue(speaker.enrollProfile("Known", pcm))
        val before = speaker.serializeEnrolledProfiles()
        assertFailsWith<IllegalArgumentException> {
            speaker.identifyWithSafeAdaptation(pcm, sourceConfidence = 1f, vadPeakProb = 1f, adaptationAlpha = Float.NaN)
        }
        assertEquals(before, speaker.serializeEnrolledProfiles())
        assertFalse(speaker.enrollProfile("Other", pcm, vadPeakProb = Float.NaN))
        assertTrue(speaker.lastEnrollmentRejectionReason.isNotEmpty())
        val clusters = SpeakerIdentifier(similarityThreshold = 1f, maxSessionClusters = 1)
        clusters.identify(pcm)
        assertEquals("UNKNOWN", clusters.identify(tone(32_000, frequency = 1_900.0)).speakerId)
        assertEquals(0f, SpeakerIdentifier.cosineSimilarity(floatArrayOf(Float.NaN), floatArrayOf(1f)))
    }

    @Test
    fun bilingualKeywordMatchingPreservesCombiningMarksAndSkipsNonSpeechAlerts() {
        assertTrue(EdgeAcousticPreFilter.matchUrgentKeywords("সাহায্যের").isEmpty())
        assertTrue(EdgeAcousticPreFilter.matchUrgentKeywords("সাহায্য").isNotEmpty())
        val engine = AlertRuleEngine()
        assertTrue(engine.matchKeywords("সাহায্যের", listOf("সাহায্য")).isEmpty())
        assertEquals(listOf("সাহায্য"), engine.matchKeywords("সাহায্য", listOf("সাহায্য")))
        assertNull(engine.evaluateHostBattery(-1, false, ViewerAlertConfig(alertOnLowHostBattery = true), 50_000))
        val nonSpeech = StructuredTranscriptEvent.fromTranscript("help", AudioSourceType.LIVE_PERSON, "UNKNOWN", 0.8f, origin = TranscriptOrigin.NON_VERBAL)
        assertNull(AlertRuleEngine().evaluateTranscript(nonSpeech, ViewerAlertConfig(keywords = listOf("help")), 1_000))
        assertFailsWith<IllegalArgumentException> { EdgeAcousticPreFilter(sampleRate = 0) }
        assertFailsWith<IllegalArgumentException> { AudioSpeechGate.analyzeAndTrim(samples = shortArrayOf(1), sampleRate = 0) }
    }

    @Test
    fun roverRejectsUnboundedAlignmentInsteadOfAllocatingQuadraticMatrices() {
        assertFailsWith<IllegalArgumentException> { TranscriptConsensus.roverMerge(List(17) { "speech" }) }
        assertFailsWith<IllegalArgumentException> { TranscriptConsensus.roverMerge(listOf("word ".repeat(513), "speech")) }
        assertTrue(TranscriptConsensus.roverMerge(listOf("one two three", "one three")).first.contains("three"))
    }

    @Test
    fun vadBatchAndChunkTimelinesMatchAndEndAtRetainedAudio() {
        val pcm = ShortArray(8_000) + tone(16_000) + ShortArray(24_000)
        fun run(chunkSize: Int): List<VadUtterance> {
            val vad = HysteresisSpeechVad(speechPadMs = 0)
            val results = mutableListOf<VadUtterance>()
            var pos = 0
            while (pos < pcm.size) {
                val end = minOf(pos + chunkSize, pcm.size)
                results += vad.processRawPcm(pcm.copyOfRange(pos, end), nowUtcMs = 10_000 + end * 1000L / 16_000)
                pos = end
            }
            vad.flush()?.let { results += it }
            return results
        }
        val batched = run(pcm.size)
        val chunks = run(1_024)
        assertEquals(1, batched.size)
        assertEquals(batched.map { it.startUtcMs to it.endUtcMs }, chunks.map { it.startUtcMs to it.endUtcMs })
        assertContentEquals(batched.single().rawPcmPathA, chunks.single().rawPcmPathA)
        for (utterance in batched) {
            assertEquals(utterance.rawPcmPathA.size * 1000L / 16_000, utterance.endUtcMs - utterance.startUtcMs)
        }
    }

    @Test
    fun vadFlushPreservesPartialSpeechAndClearsRejectedResidual() {
        val vad = HysteresisSpeechVad(speechPadMs = 0)
        val pcm = tone(16_123)
        assertTrue(vad.processRawPcm(pcm, nowUtcMs = 20_000).isEmpty())
        val utterance = assertNotNull(vad.flush(30_000))
        assertTrue(utterance.rawPcmPathA.size % 512 != 0)
        assertContentEquals(pcm.takeLast(123).toShortArray(), utterance.rawPcmPathA.takeLast(123).toShortArray())
        assertEquals(utterance.rawPcmPathA.size * 1000L / 16_000, utterance.endUtcMs - utterance.startUtcMs)
        val rejected = HysteresisSpeechVad(speechPadMs = 0)
        rejected.processRawPcm(tone(123), nowUtcMs = 1_000)
        assertNull(rejected.flush())
        assertTrue(rejected.processRawPcm(ShortArray(16_000), nowUtcMs = 2_000).isEmpty())
        assertNull(rejected.flush())
    }

    @Test
    fun vadMinimumDurationUsesActualSamplesNotRoundedFrameCounts() {
        fun flushSamples(count: Int): VadUtterance? {
            val vad = HysteresisSpeechVad(startThreshold = 0f, endThreshold = 0f, speechPadMs = 0)
            vad.processRawPcm(tone(count), nowUtcMs = 10_000)
            return vad.flush()
        }
        assertNull(flushSamples(3_999))
        val accepted = assertNotNull(flushSamples(4_000))
        assertEquals(250L, accepted.endUtcMs - accepted.startUtcMs)
        assertEquals(4_000, accepted.rawPcmPathA.size)
    }

    @Test
    fun ambientBatchUsesDistinctSampleBasedWindowTimes() {
        fun run(chunkSize: Int): List<AmbientDriftEvent> {
            val observer = AmbientDriftObserver(minBaselineSeconds = 1, alertCooldownMs = 1_000)
            observer.seedBaseline(DriftFrequencyBand.entries.associateWith { -100f })
            val pcm = tone(48_000, frequency = 1_000.0)
            val events = mutableListOf<AmbientDriftEvent>()
            var pos = 0
            while (pos < pcm.size) {
                val end = minOf(pos + chunkSize, pcm.size)
                events += observer.processRawPcm(pcm.copyOfRange(pos, end), nowUtcMs = 10_000 + end * 1000L / 16_000)
                pos = end
            }
            return events
        }
        val batched = run(48_000)
        assertTrue(batched.isNotEmpty())
        assertEquals(batched.map { it.timestampUtcMs }, run(1_000).map { it.timestampUtcMs })
        assertTrue(batched.all { it.timestampUtcMs in 11_000L..13_000L })
        assertFailsWith<IllegalArgumentException> { AmbientDriftObserver(sampleRate = 0) }
    }
}
