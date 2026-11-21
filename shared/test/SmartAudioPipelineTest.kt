package com.example.remotemonitor.analysis

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class SmartAudioPipelineTest {

    private fun generateSine(
        freqHz: Double,
        durationSec: Double,
        amplitude: Double,
        sampleRate: Int = 16_000,
    ): ShortArray {
        val n = (durationSec * sampleRate).toInt()
        return ShortArray(n) { i ->
            val v = amplitude * sin(2.0 * PI * freqHz * i / sampleRate)
            (v * 32767.0).toInt().coerceIn(-32768, 32767).toShort()
        }
    }

    private fun generateVoiceLike(
        f0Hz: Double,
        durationSec: Double,
        amplitude: Double,
        sampleRate: Int = 16_000,
        syllableRateHz: Double = 3.5,
    ): ShortArray {
        val n = (durationSec * sampleRate).toInt()
        return ShortArray(n) { i ->
            val t = i.toDouble() / sampleRate
            // Syllable envelope with natural dynamic modulation (high crest factor)
            val env = maxOf(0.0, sin(2.0 * PI * syllableRateHz * t)).let { it * it }
            // Fundamental + speech formants (F1, F2, F3)
            val wave = 0.45 * sin(2.0 * PI * f0Hz * t) +
                0.35 * sin(2.0 * PI * (f0Hz * 3.0) * t) +
                0.22 * sin(2.0 * PI * (f0Hz * 6.0) * t) +
                0.10 * sin(2.0 * PI * (f0Hz * 11.0) * t)
            (amplitude * env * wave * 32767.0).toInt().coerceIn(-32768, 32767).toShort()
        }
    }

    @Test
    fun pathBConditioning_attenuates80HzRumble_boostsQuietSpeech_andCapsAtMinus3dBFS() {
        // 1. 40 Hz AC rumble must be attenuated sharply (>10 dB) by the 80 Hz Butterworth HPF,
        //    while 600 Hz speech passes through essentially untouched (<1 dB loss).
        val hpfRumble = AudioDsp.BiquadHighPass80Hz(16_000)
        val rumble = generateSine(freqHz = 40.0, durationSec = 1.0, amplitude = 0.35)
        val rumbleOut = ShortArray(rumble.size) { i ->
            (hpfRumble.processSample(rumble[i] / 32768f) * 32767f).toInt().coerceIn(-32768, 32767).toShort()
        }
        val rumbleTailDb = AudioDsp.computeRmsDb(rumbleOut.copyOfRange(8_000, rumbleOut.size))
        val rumbleInDb = AudioDsp.computeRmsDb(rumble)
        assertTrue(
            rumbleTailDb < rumbleInDb - 10f,
            "Expected >10 dB 40Hz rumble attenuation (raw=$rumbleInDb, out=$rumbleTailDb)",
        )

        val hpfSpeech = AudioDsp.BiquadHighPass80Hz(16_000)
        val speech600 = generateSine(freqHz = 600.0, durationSec = 1.0, amplitude = 0.25)
        val speechOut = ShortArray(speech600.size) { i ->
            (hpfSpeech.processSample(speech600[i] / 32768f) * 32767f).toInt().coerceIn(-32768, 32767).toShort()
        }
        val speechTailDb = AudioDsp.computeRmsDb(speechOut.copyOfRange(8_000, speechOut.size))
        val speechInDb = AudioDsp.computeRmsDb(speech600)
        assertTrue(
            abs(speechTailDb - speechInDb) < 1.0f,
            "Expected 600Hz speech passband intact (raw=$speechInDb, out=$speechTailDb)",
        )

        // 2. Quiet speech (~ -48 dBFS) gets boosted cleanly while staying <= -3 dBFS (0.707)
        val quietSpeech = generateVoiceLike(f0Hz = 180.0, durationSec = 1.0, amplitude = 0.015)
        val boosted = AudioDsp.conditionForSpeechPathB(quietSpeech)
        assertTrue(
            AudioDsp.computeRmsDb(boosted) > AudioDsp.computeRmsDb(quietSpeech) + 8f,
            "Expected quiet speech to be boosted",
        )

        // 3. Loud signal must never exceed -3 dBFS ceiling (~23167 int16)
        val loud = generateSine(freqHz = 1000.0, durationSec = 0.5, amplitude = 0.99)
        val limited = AudioDsp.conditionForSpeechPathB(loud)
        val maxAbs = limited.maxOf { abs(it.toInt()) }
        val ceilingSamples = (AudioDsp.PATH_B_PEAK_CEILING_LINEAR * 32768f).toInt() + 8
        assertTrue(maxAbs <= ceilingSamples, "Expected peak <= -3 dBFS ($ceilingSamples), got $maxAbs")

        // 4. WAV encoder emits valid RIFF/WAVE header
        val wav = AudioDsp.encodeSpeechBoostedWav16k(quietSpeech)
        assertEquals("RIFF", String(wav, 0, 4))
        assertEquals("WAVE", String(wav, 8, 4))
    }

    @Test
    fun ambientDriftObserver_detectsHighBandCricketShiftOverBaseline() {
        val observer = AmbientDriftObserver(
            sampleRate = 16_000,
            baselineWindowSeconds = 60,
            minBaselineSeconds = 10,
            zScoreThreshold = 2.5f,
            minDeltaDb = 3.0f,
            alertCooldownMs = 5_000L,
        )

        // Feed 12 seconds of quiet low-level baseline room tone
        var tMs = 1_700_000_000_000L
        for (sec in 0 until 12) {
            val quiet = generateSine(freqHz = 300.0, durationSec = 1.0, amplitude = 0.002 + (sec % 2) * 0.0002)
            val evs = observer.processRawPcm(quiet, quiet.size, tMs)
            assertTrue(evs.isEmpty(), "Baseline should not trigger drift at sec=$sec")
            tMs += 1_000L
        }

        // Inject a 5.2 kHz cricket chirp (+15 dB shift in 4–8 kHz band)
        val cricket = generateSine(freqHz = 5_200.0, durationSec = 1.0, amplitude = 0.08)
        val alerts = observer.processRawPcm(cricket, cricket.size, tMs)
        val highAlert = alerts.firstOrNull { it.band == DriftFrequencyBand.HIGH }
        assertTrue(highAlert != null, "Expected HIGH band (4-8 kHz) ambient drift alert")
        assertTrue(highAlert.deltaDb >= 3.0f)
        assertTrue(highAlert.zScore > 2.5f)
        val json = highAlert.toJson()
        assertTrue(json.contains("\"band\":\"4kHz-8kHz\""))
        assertTrue(json.contains("\"event\":\"ambient_drift\""))
    }

    @Test
    fun hysteresisSpeechVad_segmentsQuietSpeechWithPaddingAndPreservesPause() {
        val vad = HysteresisSpeechVad(
            sampleRate = 16_000,
            startThreshold = 0.32f,
            endThreshold = 0.18f,
            minSpeechDurationMs = 250,
            minSilenceDurationMs = 700,
            speechPadMs = 400,
            maxUtteranceMs = 15_000,
        )

        val silence1s = ShortArray(16_000)
        val quietPhrase1 = generateVoiceLike(f0Hz = 175.0, durationSec = 0.7, amplitude = 0.08)
        val codeSwitchPause = ShortArray(4_800) // 300ms pause (< 700ms minSilence -> kept in same utterance!)
        val quietPhrase2 = generateVoiceLike(f0Hz = 190.0, durationSec = 0.6, amplitude = 0.08)
        val silence1_2s = ShortArray(19_200) // 1200ms silence (> 700ms -> closes utterance)

        val utterances = ArrayList<VadUtterance>()
        var tMs = 1_700_000_000_000L
        listOf(silence1s, quietPhrase1, codeSwitchPause, quietPhrase2, silence1_2s).forEach { block ->
            utterances.addAll(vad.processRawPcm(block, block.size, tMs))
            tMs += (block.size * 1000L) / 16_000L
        }

        assertEquals(1, utterances.size, "Natural 300ms code-switch pause must keep speech in 1 utterance")
        val utt = utterances.first()
        assertTrue(utt.vadPeakProb >= 0.32f)
        assertTrue(utt.durationSeconds >= 1.4f, "Expected pre/post padded duration >= 1.4s, got ${utt.durationSeconds}")
        assertEquals(utt.rawPcmPathA.size, utt.boostedPcmPathB.size)
    }

    @Test
    fun transcriptCleaner_stripsBengaliAndLatinNgramLoops_andRejectsLowVadBoilerplate() {
        // 1. Bengali 2-word n-gram repeated 4 times consecutively -> collapsed to 1
        val bnLoop = "আমি আসছি আমি আসছি আমি আসছি আমি আসছি এখন"
        val cleanedBn = TranscriptCleaner.clean(
            rawText = bnLoop,
            clipRmsDb = -30f,
            languageMode = TranscriptLanguageMode.BENGALI_ENGLISH,
            vadPeakProb = 0.85f,
        )
        assertFalse(cleanedBn.isNoSpeech)
        assertEquals("আমি আসছি এখন", cleanedBn.text)

        // 2. Latin 3-word n-gram repeated 3+ times -> collapsed to 1
        val enLoop = "open the door open the door open the door please"
        val cleanedEn = TranscriptCleaner.clean(
            rawText = enLoop,
            clipRmsDb = -28f,
            languageMode = TranscriptLanguageMode.BENGALI_ENGLISH,
            vadPeakProb = 0.90f,
        )
        assertFalse(cleanedEn.isNoSpeech)
        assertEquals("open the door please", cleanedEn.text)

        // 3. Isolated Bengali "ধন্যবাদ" when VAD peak < 0.45 -> dropped as hallucination
        val lowVadThanksBn = TranscriptCleaner.clean(
            rawText = "ধন্যবাদ (Thank you)",
            clipRmsDb = -34f,
            languageMode = TranscriptLanguageMode.BENGALI_ENGLISH,
            vadPeakProb = 0.38f,
        )
        assertTrue(lowVadThanksBn.isNoSpeech, "Low-VAD isolated ধন্যবাদ must be rejected")

        // 4. Isolated "Thank you" when VAD peak < 0.45 -> dropped
        val lowVadThanksEn = TranscriptCleaner.clean(
            rawText = "Thank you.",
            clipRmsDb = -32f,
            languageMode = TranscriptLanguageMode.BENGALI_ENGLISH,
            vadPeakProb = 0.40f,
        )
        assertTrue(lowVadThanksEn.isNoSpeech, "Low-VAD isolated Thank you must be rejected")

        // 5. Same "ধন্যবাদ" when spoken clearly (high RMS & high VAD peak) is preserved
        val clearThanksBn = TranscriptCleaner.clean(
            rawText = "ধন্যবাদ (Thank you)",
            clipRmsDb = -24f,
            languageMode = TranscriptLanguageMode.BENGALI_ENGLISH,
            vadPeakProb = 0.88f,
        )
        assertFalse(clearThanksBn.isNoSpeech)
    }

    @Test
    fun sourceClassifier_distinguishesLivePersonFromCompressedTvMedia_andClustersSpeakers() {
        // Live person: strong low-end chest resonance (140 Hz) + high syllable dynamic range/crest
        val liveVoice = generateVoiceLike(f0Hz = 140.0, durationSec = 2.0, amplitude = 0.35, syllableRateHz = 3.0)
        val liveCls = AudioSourceClassifier.classify(liveVoice)
        assertEquals(AudioSourceType.LIVE_PERSON, liveCls.sourceType, "Expected LIVE_PERSON, got $liveCls")

        // Compressed TV/media: no <250 Hz bass, flat heavily-compressed continuous harmonic bed
        val n = 32_000
        val tvAudio = ShortArray(n) { i ->
            val t = i.toDouble() / 16_000.0
            val raw = 0.45 * sin(2.0 * PI * 650.0 * t) +
                0.40 * sin(2.0 * PI * 1100.0 * t) +
                0.35 * sin(2.0 * PI * 1850.0 * t)
            // Hard broadcast limiter -> very low crest factor
            val compressed = raw.coerceIn(-0.48, 0.48)
            (compressed * 32767.0).toInt().toShort()
        }
        val tvCls = AudioSourceClassifier.classify(tvAudio)
        assertEquals(AudioSourceType.TV_MEDIA, tvCls.sourceType, "Expected TV_MEDIA, got $tvCls")

        // Speaker clustering & enrollment
        val speakerId = SpeakerIdentifier(similarityThreshold = 0.75f)
        val speakerA1 = generateVoiceLike(f0Hz = 125.0, durationSec = 1.5, amplitude = 0.30)
        val speakerA2 = generateVoiceLike(f0Hz = 128.0, durationSec = 1.5, amplitude = 0.22)
        val speakerB = generateVoiceLike(f0Hz = 270.0, durationSec = 1.5, amplitude = 0.30)

        val match1 = speakerId.identify(speakerA1)
        val match2 = speakerId.identify(speakerA2)
        val match3 = speakerId.identify(speakerB)
        assertEquals("Speaker_1", match1.speakerId)
        assertEquals(match1.speakerId, match2.speakerId, "Same voice at different volume should cluster together")
        assertNotEquals(match1.speakerId, match3.speakerId, "Distinct higher-pitch voice should get a new cluster")

        // Structured JSON serialization
        val event = StructuredTranscriptEvent.fromTranscript(
            cleanedText = "আমি এখন office যাচ্ছি (I am going to the office now)",
            sourceType = AudioSourceType.LIVE_PERSON,
            speaker = "Speaker_1",
            confidence = 0.91f,
            nowUtcMs = 1_775_513_704_000L,
        )
        assertEquals("bn-en", event.langMix)
        val json = event.toJson()
        assertTrue(json.contains("\"source_type\":\"LIVE_PERSON\""))
        assertTrue(json.contains("\"speaker\":\"Speaker_1\""))
        assertTrue(json.contains("\"lang_mix\":\"bn-en\""))
        assertTrue(json.contains("\"original_text\":\"আমি এখন office যাচ্ছি\""))
        assertTrue(json.contains("\"english_text\":\"I am going to the office now\""))
    }

    @Test
    fun speakerIdentifier_promotesRenamesRemovesAndPersistsEnrolledVoiceprints() {
        val speakerId = SpeakerIdentifier(similarityThreshold = 0.75f)
        val momClip1 = generateVoiceLike(f0Hz = 270.0, durationSec = 1.6, amplitude = 0.30)
        val momClip2 = generateVoiceLike(f0Hz = 273.0, durationSec = 1.6, amplitude = 0.24)
        val dadClip = generateVoiceLike(f0Hz = 122.0, durationSec = 1.6, amplitude = 0.30)

        val firstMatch = speakerId.identify(momClip1)
        assertEquals("Speaker_1", firstMatch.speakerId)
        assertEquals(listOf("Speaker_1"), speakerId.sessionClusterNames())

        // Promote session cluster -> enrolled profile
        assertTrue(speakerId.promoteSessionCluster("Speaker_1", "Mom"))
        assertTrue(speakerId.sessionClusterNames().isEmpty())
        assertEquals(listOf("Mom"), speakerId.enrolledNames())

        // Rename enrolled profile
        assertTrue(speakerId.renameEnrolledProfile("Mom", "Amma"))
        assertEquals(listOf("Amma"), speakerId.enrolledNames())

        // Persist and reload into a fresh SpeakerIdentifier instance (simulating app restart)
        val serialized = speakerId.serializeEnrolledProfiles()
        assertTrue(serialized.startsWith("Amma|"))

        val reloaded = SpeakerIdentifier(similarityThreshold = 0.75f)
        assertEquals(1, reloaded.loadEnrolledProfiles(serialized))
        assertEquals(listOf("Amma"), reloaded.enrolledNames())

        // Fresh utterance from same speaker matches persisted profile directly
        val matchedAfterRestart = reloaded.identify(momClip2)
        assertEquals("Amma", matchedAfterRestart.speakerId)
        assertTrue(matchedAfterRestart.isEnrolledProfile)

        // Distinct voice still creates a new session cluster
        val dadMatch = reloaded.identify(dadClip)
        assertEquals("Speaker_1", dadMatch.speakerId)
        assertFalse(dadMatch.isEnrolledProfile)

        // Remove enrolled profile
        assertTrue(reloaded.removeEnrolledProfile("Amma"))
        assertTrue(reloaded.enrolledNames().isEmpty())
    }
}
