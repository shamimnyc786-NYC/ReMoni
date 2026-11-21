package com.example.remotemonitor

import com.example.remotemonitor.analysis.AmbientAudioProcessor
import com.example.remotemonitor.analysis.AmbientBoostMode
import com.example.remotemonitor.analysis.AudioDsp
import com.example.remotemonitor.analysis.LowLightEnhancer
import com.example.remotemonitor.analysis.MotionAnalyzer
import com.example.remotemonitor.analysis.SemanticDetection
import com.example.remotemonitor.protocol.CameraBrightnessMode
import com.example.remotemonitor.protocol.CameraLens
import com.example.remotemonitor.protocol.CommandAction
import com.example.remotemonitor.protocol.FrameType
import com.example.remotemonitor.protocol.MonitorEventType
import com.example.remotemonitor.protocol.StreamQuality
import com.example.remotemonitor.protocol.WireCodec
import com.example.remotemonitor.protocol.WireMessage
import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class MotionAndAudioDspTest {

    @Test
    fun audioPcmFrameAndMonitorEventRoundTrip() {
        assertEquals(FrameType.AUDIO_PCM, FrameType.fromCode(5))
        assertEquals(CameraLens.ULTRA_WIDE, CameraLens.fromNameOrDefault("ULTRA_WIDE"))
        assertEquals(CommandAction.START_AUDIO, CommandAction.fromNameOrNull("START_AUDIO"))
        assertEquals(CommandAction.VOLUME_UP, CommandAction.fromNameOrNull("VOLUME_UP"))

        val event = WireMessage.MonitorEvent(
            type = MonitorEventType.SOUND,
            title = "Ambient sound burst",
            detail = "Measured -28.4 dBFS",
            motionScore = 0f,
            audioLevelDb = -28.4f,
            location = "",
            timestampMs = 1730000000000L,
        )
        val decoded = WireCodec.decodeMessage(WireCodec.encodeMessage(event))
        assertEquals(event, decoded)
    }

    @Test
    fun telemetrySnapshotWithAudioAndMotionRoundTrip() {
        val snap = WireMessage.TelemetrySnapshot(
            deviceName = "Galaxy A56",
            manufacturer = "Samsung",
            model = "SM-A566B",
            androidVersion = "16",
            sdkInt = 36,
            batteryPercent = 42,
            isCharging = false,
            batteryTempC = 31.2f,
            ramUsedMb = 4096L,
            ramTotalMb = 8192L,
            storageUsedGb = 44.5f,
            storageTotalGb = 128f,
            networkType = "Wi-Fi (VPN)",
            ipAddress = "100.66.253.120",
            cameraStreaming = true,
            cameraLens = CameraLens.ULTRA_WIDE,
            screenStreaming = false,
            flashlightOn = false,
            timestampMs = 1730000001234L,
            streamQuality = StreamQuality.MEDIUM,
            uptimeMinutes = 240L,
            screenOn = false,
            allAddresses = "100.66.253.120, 192.168.0.232",
            audioStreaming = true,
            audioLevelDb = -34.5f,
            audioActive = true,
            motionTrackingEnabled = true,
            motionDetected = true,
            motionScore = 14.3f,
        )
        val decoded = WireCodec.decodeMessage(WireCodec.encodeMessage(snap))
        assertEquals(snap, decoded)
    }

    @Test
    fun audioDspRmsBoostAndWavEncoding() {
        val silence = ShortArray(1600) { 0 }
        assertEquals(AudioDsp.SILENCE_DB, AudioDsp.computeRmsDb(silence))

        // Generate a quiet 1 kHz sine wave (~-40 dBFS)
        val quietTone = ShortArray(1600) { i ->
            (sin(2.0 * PI * 1000.0 * i / 16000.0) * 400.0).toInt().toShort()
        }
        val rawDb = AudioDsp.computeRmsDb(quietTone)
        assertTrue(rawDb in -45f..-36f, "Expected ~-41 dBFS, got $rawDb")

        val pcmBytes = AudioDsp.shortsToPcm16LeBytes(quietTone)
        val roundTripped = AudioDsp.pcm16LeBytesToShorts(pcmBytes)
        assertEquals(quietTone.toList(), roundTripped.toList())

        val processor = AmbientAudioProcessor(16_000)
        val processed = quietTone.copyOf()
        processor.processInPlace(
            samples = processed,
            boostMode = AmbientBoostMode.BOOST_8DB,
            compressorEnabled = true,
            humFilterEnabled = true,
        )
        val boostedDb = AudioDsp.computeRmsDb(processed)
        assertTrue(boostedDb > rawDb + 3f, "Expected ambient boost to raise level: raw=$rawDb boosted=$boostedDb")

        val wav = AudioDsp.encodeMonoWav16k(quietTone, 16_000, applyAmbientEnhancement = true)
        assertEquals(44 + quietTone.size * 2, wav.size)
        assertEquals("RIFF", wav.copyOfRange(0, 4).decodeToString())
        assertEquals("WAVE", wav.copyOfRange(8, 12).decodeToString())
    }

    @Test
    fun motionAnalyzerIgnoresUniformLightingShiftAndDetectsLocalizedMotion() {
        val analyzer = MotionAnalyzer(sensitivity = 55, startMs = 300L, stopMs = 800L)
        val w = 32
        val h = 24
        val base = ByteArray(w * h) { 80.toByte() }
        val brighter = ByteArray(w * h) { 125.toByte() } // Uniform +45 illumination shift

        val r0 = analyzer.analyzeLumaGrid(base, w, h, 1000L)
        assertTrue(r0.valid)
        assertFalse(r0.moving)

        val rShift = analyzer.analyzeLumaGrid(brighter, w, h, 1200L)
        assertTrue(rShift.valid)
        assertFalse(rShift.moving, "Uniform lighting shift should not trigger motion")
        assertTrue(rShift.score < 1f, "Expected near-zero score on uniform lighting shift, got ${rShift.score}")

        // Now draw a strong change in the upper-right quadrant over two timestamps >= 300ms
        val moved1 = brighter.copyOf()
        for (y in 0 until 8) {
            for (x in 22 until 32) {
                moved1[y * w + x] = 220.toByte()
            }
        }
        val moved2 = moved1.copyOf()
        for (y in 0 until 8) {
            for (x in 22 until 32) {
                moved2[y * w + x] = 30.toByte()
            }
        }

        analyzer.analyzeLumaGrid(moved1, w, h, 1400L)
        val rActive = analyzer.analyzeLumaGrid(moved2, w, h, 1800L)
        assertTrue(rActive.moving, "Expected sustained localized motion to become active")
        assertEquals("near upper-right", rActive.location)
        assertNotNull(rActive.events.firstOrNull { it.phase == "start" })

        // Return to still frames until stop debounce expires
        analyzer.analyzeLumaGrid(moved2, w, h, 2100L)
        val rStop = analyzer.analyzeLumaGrid(moved2, w, h, 3100L)
        assertFalse(rStop.moving)
        assertNotNull(rStop.events.firstOrNull { it.phase == "stop" })
    }

    @Test
    fun speechBandRmsIgnoresLowFrequencyHumAndEnhancedWavBoostsHumBuriedSpeech() {
        val sr = 16_000
        // Pure 60 Hz hum at -16 dBFS: full-band RMS is loud, speech-band RMS should be strongly attenuated
        val humOnly = ShortArray(sr) { i ->
            (sin(2.0 * PI * 60.0 * i / sr) * 7000.0).toInt().toShort()
        }
        val fullDb = AudioDsp.computeRmsDb(humOnly)
        val speechDb = AudioDsp.computeSpeechBandRmsDb(humOnly)
        assertTrue(fullDb > -20f, "Expected loud raw 60 Hz hum, got $fullDb")
        assertTrue(speechDb < fullDb - 10f, "Expected speech-band RMS to attenuate 60 Hz hum: full=$fullDb speech=$speechDb")

        // Loud 60 Hz hum + faint 800 Hz speech tone (-45 dBFS): enhanced WAV should remove hum and boost the 800 Hz tone cleanly
        val humPlusQuietTone = ShortArray(sr) { i ->
            val hum = sin(2.0 * PI * 60.0 * i / sr) * 6000.0
            val tone = sin(2.0 * PI * 800.0 * i / sr) * 260.0
            (hum + tone).toInt().coerceIn(-32767, 32767).toShort()
        }
        val enhancedWav = AudioDsp.encodeMonoWav16k(humPlusQuietTone, sr, applyAmbientEnhancement = true)
        val decoded = AudioDsp.pcm16LeBytesToShorts(enhancedWav.copyOfRange(44, enhancedWav.size))
        val outDb = AudioDsp.computeSpeechBandRmsDb(decoded)
        val inSpeechDb = AudioDsp.computeSpeechBandRmsDb(humPlusQuietTone)
        assertTrue(
            outDb > inSpeechDb + 8f,
            "Enhanced WAV should measure speech band and boost hum-buried quiet speech: in=$inSpeechDb out=$outDb",
        )
        // Soft limiter should keep samples within valid PCM16 bounds without hard-clipping everything to +/-32767
        val hardClippedCount = decoded.count { it == Short.MAX_VALUE || it == Short.MIN_VALUE }
        assertTrue(hardClippedCount == 0, "Soft-knee limiter should avoid hard PCM16 clipping (clipped=$hardClippedCount)")
    }

    @Test
    fun lowLightEnhancerLiftsDarkFramesAndPreservesBrightFrames() {
        // Dark indoor pixel array (RGB ~24)
        val darkAuto = IntArray(64) { (0xFF shl 24) or (24 shl 16) or (24 shl 8) or 24 }
        val darkBright = darkAuto.copyOf()
        val darkNight = darkAuto.copyOf()
        val darkNormal = darkAuto.copyOf()

        val (meanNormal, enhancedNormal) = LowLightEnhancer.enhanceArgbInPlace(darkNormal, CameraBrightnessMode.NORMAL)
        assertFalse(enhancedNormal)
        assertEquals(24f, meanNormal, 1f)

        val (_, enhancedAuto) = LowLightEnhancer.enhanceArgbInPlace(darkAuto, CameraBrightnessMode.AUTO)
        val (_, enhancedBright) = LowLightEnhancer.enhanceArgbInPlace(darkBright, CameraBrightnessMode.BRIGHT)
        val (_, enhancedNight) = LowLightEnhancer.enhanceArgbInPlace(darkNight, CameraBrightnessMode.NIGHT)
        assertTrue(enhancedAuto)
        assertTrue(enhancedBright)
        assertTrue(enhancedNight)

        val lumaAuto = LowLightEnhancer.measureMeanLumaArgb(darkAuto, stride = 1)
        val lumaBright = LowLightEnhancer.measureMeanLumaArgb(darkBright, stride = 1)
        val lumaNight = LowLightEnhancer.measureMeanLumaArgb(darkNight, stride = 1)
        assertTrue(lumaAuto > 55f, "Auto Boost should significantly lift dark frames (got $lumaAuto)")
        assertTrue(lumaBright > lumaAuto, "Bright+ should lift more than Auto Boost ($lumaBright vs $lumaAuto)")
        assertTrue(lumaNight > lumaBright, "Night Max should lift more than Bright+ ($lumaNight vs $lumaBright)")

        // Bright daylight frame should be untouched by AUTO
        val daylight = IntArray(64) { (0xFF shl 24) or (190 shl 16) or (190 shl 8) or 190 }
        val (_, enhancedDay) = LowLightEnhancer.enhanceArgbInPlace(daylight, CameraBrightnessMode.AUTO)
        assertFalse(enhancedDay, "Daylight frame should not be boosted in AUTO mode")
    }

    @Test
    fun motionAnalyzerTracksMovingObjectDirectionAndFusesSemanticDetection() {
        val analyzer = MotionAnalyzer(sensitivity = 65, startMs = 200L, stopMs = 800L)
        val w = 64
        val h = 48

        fun frameWithBlock(x0: Int, y0: Int, bw: Int, bh: Int): ByteArray {
            val grid = ByteArray(w * h) { 50.toByte() }
            for (y in y0 until (y0 + bh).coerceAtMost(h)) {
                for (x in x0 until (x0 + bw).coerceAtMost(w)) {
                    grid[y * w + x] = 220.toByte()
                }
            }
            return grid
        }

        // Baseline still frame
        analyzer.analyzeLumaGrid(ByteArray(w * h) { 50.toByte() }, w, h, 1000L)
        // Object moves steadily left -> right across 3 frames
        analyzer.analyzeLumaGrid(frameWithBlock(8, 16, 12, 16), w, h, 1150L)
        analyzer.analyzeLumaGrid(frameWithBlock(20, 16, 12, 16), w, h, 1300L)
        val faceHint = SemanticDetection(
            id = 42,
            kind = "face",
            label = "Face (looking)",
            confidence = 0.95f,
            left = 30f / w,
            top = 14f / h,
            right = 46f / w,
            bottom = 34f / h,
        )
        val result = analyzer.analyzeLumaGrid(
            currentLuma = frameWithBlock(32, 16, 12, 16),
            width = w,
            height = h,
            nowMs = 1450L,
            semanticDetections = listOf(faceHint),
            sceneLabels = listOf("Person 95%", "Room 80%"),
            newSceneLabels = listOf("Person"),
        )

        assertTrue(result.valid)
        assertTrue(result.moving, "Expected moving target to trigger active motion")
        assertTrue(result.regions.isNotEmpty(), "Expected at least one tracked region")
        assertTrue(
            result.regions.any { it.kind == "face" && it.label.contains("Face") },
            "Expected semantic Face detection to fuse with tracked regions: ${result.regions}",
        )
        assertTrue(
            result.dominantDirection.contains("right", ignoreCase = true),
            "Expected rightward direction, got '${result.dominantDirection}'",
        )
        assertEquals(listOf("Person"), result.summary.newSceneLabels)
        assertTrue(result.zoneHeat.any { it > 0 }, "Expected non-zero spatial zone heatmap")
    }
}
