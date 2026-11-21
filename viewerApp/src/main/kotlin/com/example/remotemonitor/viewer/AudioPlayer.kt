package com.example.remotemonitor.viewer

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.example.remotemonitor.analysis.AmbientAudioProcessor
import com.example.remotemonitor.analysis.AmbientBoostMode
import com.example.remotemonitor.analysis.AudioDsp
import com.example.remotemonitor.protocol.MonitorProtocol
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Low-latency live AudioTrack player for Host ambient audio with Motion Logger's
 * bounded ring buffer (prevents latency drift), real-time Ambient Boost + DRC +
 * 115 Hz hum filter, 30-second rolling capture buffer, and optional continuous WAV recording.
 */
class AudioPlayer {
    private val sampleRate = MonitorProtocol.AUDIO_SAMPLE_RATE
    private val processor = AmbientAudioProcessor(sampleRate)
    private val processorLock = Any()
    private val playbackQueue = ArrayBlockingQueue<ShortArray>(MAX_QUEUED_CHUNKS)
    private val running = AtomicBoolean(false)
    private val playbackSeq = AtomicInteger(0)

    // 30-second rolling ring buffer of raw PCM16 samples for instant WAV clip export & transcription
    private val ringCapacity = sampleRate * 30
    private val ringBuffer = ShortArray(ringCapacity)
    private var ringWritePos = 0
    private var ringFilled = 0
    private var totalSamplesWritten = 0L
    private val bufferLock = Any()

    // Continuous WAV recording buffer (bounded to 10 minutes at 16 kHz = ~19 MB)
    private var recordingActive = false
    private val recordingChunks = ArrayList<ShortArray>()
    private var recordingSampleCount = 0

    @Volatile
    private var playbackThread: Thread? = null

    @Volatile
    private var activeTrack: AudioTrack? = null

    @Volatile
    private var lastTrackInitFailureElapsedMs: Long = 0L

    @Volatile
    var speakerMuted: Boolean = false

    @Volatile
    var boostMode: AmbientBoostMode = AmbientBoostMode.BOOST_8DB

    @Volatile
    var compressorEnabled: Boolean = true

    @Volatile
    var humFilterEnabled: Boolean = true

    fun startPlaybackLoop() {
        val now = SystemClock.elapsedRealtime()
        val lastFail = lastTrackInitFailureElapsedMs
        if (lastFail != 0L && now - lastFail < TRACK_INIT_RETRY_BACKOFF_MS) {
            return
        }
        if (!running.compareAndSet(false, true)) return
        val mySeq = playbackSeq.incrementAndGet()
        synchronized(processorLock) {
            processor.reset()
        }
        playbackQueue.clear()
        val thread = Thread({ runTrackLoop(mySeq) }, "RemoteMonitor-AudioPlayer")
        playbackThread = thread
        thread.start()
    }

    /**
     * Stops live speaker playback and flushes the playback queue without erasing the
     * 30-second rolling ring buffer or any in-progress WAV recording.
     */
    fun stopPlayback() {
        playbackSeq.incrementAndGet()
        running.set(false)
        playbackQueue.clear()
        val track = activeTrack
        activeTrack = null
        // Stop/flush active AudioTrack so blocking native write() unblocks immediately.
        runCatching { track?.pause() }
        runCatching { track?.flush() }
        runCatching { track?.stop() }
        playbackThread?.interrupt()
        playbackThread = null
        synchronized(processorLock) {
            processor.reset()
        }
    }

    /**
     * Stops live playback AND clears all rolling/recording audio buffers (used on disconnect/new session).
     */
    fun stopAndReset() {
        stopPlayback()
        lastTrackInitFailureElapsedMs = 0L
        synchronized(bufferLock) {
            ringWritePos = 0
            ringFilled = 0
            totalSamplesWritten = 0L
            recordingActive = false
            recordingChunks.clear()
            recordingSampleCount = 0
        }
    }

    fun enqueuePcmBytes(pcmBytes: ByteArray): Float {
        val rawSamples = AudioDsp.pcm16LeBytesToShorts(pcmBytes)
        if (rawSamples.isEmpty()) return AudioDsp.SILENCE_DB

        val rawDb = AudioDsp.computeRmsDb(rawSamples)
        appendToBuffers(rawSamples)

        if (!running.get()) {
            startPlaybackLoop()
        }

        if (!speakerMuted) {
            val processed = rawSamples.copyOf()
            synchronized(processorLock) {
                processor.processInPlace(
                    samples = processed,
                    boostMode = boostMode,
                    compressorEnabled = compressorEnabled,
                    humFilterEnabled = humFilterEnabled,
                )
            }
            // Bounded queue: drop oldest chunk if audio output fell behind so playback stays live.
            while (!playbackQueue.offer(processed)) {
                playbackQueue.poll()
            }
        }
        return rawDb
    }

    fun currentSampleCursor(): Long = synchronized(bufferLock) {
        totalSamplesWritten
    }

    fun getRecentSamples(seconds: Int): ShortArray {
        val requested = (seconds.coerceIn(1, 30) * sampleRate)
        synchronized(bufferLock) {
            return copyTailLocked(minOf(requested, ringFilled))
        }
    }

    /**
     * Reads all new samples written since [sinceCursor] (plus up to [overlapSamples] of
     * preceding context, bounded by [maxSamples] and the 30s ring capacity) and returns
     * `(samples, newCursor)`. Enables continuous transcription with zero dropped speech
     * during API latency.
     */
    fun getSamplesSince(
        sinceCursor: Long,
        overlapSamples: Int = 0,
        maxSamples: Int = ringCapacity,
    ): Pair<ShortArray, Long> {
        synchronized(bufferLock) {
            val current = totalSamplesWritten
            val newSamples = (current - sinceCursor).coerceAtLeast(0L)
            if (newSamples <= 0L || ringFilled <= 0) {
                return ShortArray(0) to current
            }
            val safeOverlap = overlapSamples.coerceAtLeast(0).toLong()
            val maxCap = maxSamples.coerceIn(1, ringCapacity).toLong()
            val count = (newSamples + safeOverlap)
                .coerceAtMost(maxCap)
                .coerceAtMost(ringFilled.toLong())
                .toInt()
            return copyTailLocked(count) to current
        }
    }

    /**
     * Hum-filtered speech-band RMS (dBFS) over the most recent [tailMs] milliseconds of
     * buffered audio, used to wait for a natural pause before cutting a continuous clip.
     */
    fun recentTailRmsDb(tailMs: Int = 320): Float {
        val tail = synchronized(bufferLock) {
            val requested = ((tailMs.coerceIn(50, 2_000) * sampleRate) / 1000).coerceAtMost(ringFilled)
            copyTailLocked(requested)
        }
        if (tail.isEmpty()) return AudioDsp.SILENCE_DB
        return AudioDsp.computeSpeechBandRmsDb(tail, tail.size)
    }

    /**
     * Noise-floor-adaptive speech activity check over the most recent [tailMs] milliseconds,
     * calibrated against the trailing [baselineMs] window so steady room fan/AC static above
     * -42 dBFS does not falsely trigger continuous boundary holds or overlap on silence.
     */
    fun isTailSpeechActive(
        tailMs: Int = 320,
        baselineMs: Int = 3_000,
    ): Boolean {
        val safeTailMs = tailMs.coerceIn(50, 2_000)
        val safeBaseMs = baselineMs.coerceIn(safeTailMs, 10_000)
        val window = synchronized(bufferLock) {
            val requested = ((safeBaseMs * sampleRate) / 1000).coerceAtMost(ringFilled)
            copyTailLocked(requested)
        }
        if (window.isEmpty()) return false

        val frameSize = ((sampleRate * 20) / 1000).coerceAtLeast(1)
        val frameCount = (window.size + frameSize - 1) / frameSize
        val frameDbs = FloatArray(frameCount)
        var lp1 = window[0] / 32768f
        var lp2 = 0f
        for (f in 0 until frameCount) {
            val start = f * frameSize
            val end = minOf(window.size, start + frameSize)
            val len = (end - start).coerceAtLeast(1)
            var sumSq = 0.0
            for (i in start until end) {
                val x = window[i] / 32768f
                lp1 += 0.044f * (x - lp1)
                val hp1 = x - lp1
                lp2 += 0.044f * (hp1 - lp2)
                val hp2 = hp1 - lp2
                val d = hp2.toDouble()
                sumSq += d * d
            }
            val rms = kotlin.math.sqrt(sumSq / len)
            val db = (20.0 * kotlin.math.log10(maxOf(rms, 0.000015849)))
                .coerceIn(AudioDsp.SILENCE_DB.toDouble(), 0.0)
            frameDbs[f] = db.toFloat()
        }

        val tailFrames = ((safeTailMs + 19) / 20).coerceIn(1, frameCount)
        val tailStart = frameCount - tailFrames
        var tailLinearSum = 0.0
        for (f in tailStart until frameCount) {
            tailLinearSum += Math.pow(10.0, frameDbs[f] / 10.0)
        }
        val tailDb = (10.0 * kotlin.math.log10(maxOf(tailLinearSum / tailFrames, 1e-10))).toFloat()

        val sorted = frameDbs.sortedArray()
        val floorDb = sorted[(sorted.size * 0.10f).toInt().coerceIn(0, sorted.lastIndex)]
        val p90Db = sorted[(sorted.size * 0.90f).toInt().coerceIn(0, sorted.lastIndex)]
        val dynamicRangeDb = p90Db - floorDb

        if (frameCount >= 10 && dynamicRangeDb < 3.5f && tailDb < -22f) {
            return false
        }
        val adaptiveThresholdDb = maxOf(-42f, minOf(-26f, floorDb + 5.5f))
        return tailDb >= adaptiveThresholdDb
    }

    private fun copyTailLocked(count: Int): ShortArray {
        if (count <= 0 || ringFilled <= 0) return ShortArray(0)
        val clamped = minOf(count, ringFilled)
        val out = ShortArray(clamped)
        val start = (ringWritePos - clamped + ringCapacity) % ringCapacity
        val firstPart = minOf(clamped, ringCapacity - start)
        ringBuffer.copyInto(out, 0, start, start + firstPart)
        if (firstPart < clamped) {
            ringBuffer.copyInto(out, firstPart, 0, clamped - firstPart)
        }
        return out
    }

    fun startRecording() {
        synchronized(bufferLock) {
            recordingChunks.clear()
            recordingSampleCount = 0
            recordingActive = true
        }
    }

    fun stopRecordingAndDrain(): ShortArray {
        synchronized(bufferLock) {
            recordingActive = false
            if (recordingSampleCount <= 0) {
                recordingChunks.clear()
                return ShortArray(0)
            }
            val out = ShortArray(recordingSampleCount)
            var offset = 0
            for (chunk in recordingChunks) {
                chunk.copyInto(out, offset)
                offset += chunk.size
            }
            recordingChunks.clear()
            recordingSampleCount = 0
            return out
        }
    }

    fun currentRecordingSeconds(): Int = synchronized(bufferLock) {
        recordingSampleCount / sampleRate
    }

    private fun appendToBuffers(samples: ShortArray) {
        synchronized(bufferLock) {
            var remaining = samples.size
            var srcOffset = 0
            while (remaining > 0) {
                val space = ringCapacity - ringWritePos
                val toCopy = minOf(remaining, space)
                samples.copyInto(ringBuffer, ringWritePos, srcOffset, srcOffset + toCopy)
                ringWritePos = (ringWritePos + toCopy) % ringCapacity
                srcOffset += toCopy
                remaining -= toCopy
            }
            ringFilled = minOf(ringCapacity, ringFilled + samples.size)
            totalSamplesWritten += samples.size.toLong()

            if (recordingActive && recordingSampleCount < MAX_RECORDING_SAMPLES) {
                val copy = samples.copyOf()
                recordingChunks.add(copy)
                recordingSampleCount += copy.size
            }
        }
    }

    private fun runTrackLoop(mySeq: Int) {
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(3200)

        fun isCurrentSession(): Boolean = running.get() && playbackSeq.get() == mySeq

        val track = createAudioTrack(minBuf * 4) ?: run {
            lastTrackInitFailureElapsedMs = SystemClock.elapsedRealtime()
            if (playbackSeq.get() == mySeq) {
                running.set(false)
                if (playbackThread === Thread.currentThread()) {
                    playbackThread = null
                }
            }
            return
        }

        lastTrackInitFailureElapsedMs = 0L
        if (!isCurrentSession()) {
            runCatching { track.release() }
            return
        }
        activeTrack = track

        try {
            track.play()
            var needsJitterPrebuffer = true
            var targetPrebufferChunks = JITTER_PREBUFFER_MIN_CHUNKS
            var cleanChunksSinceUnderrun = 0
            while (isCurrentSession() && !Thread.currentThread().isInterrupted) {
                if (needsJitterPrebuffer && !speakerMuted) {
                    // Adaptive jitter pre-buffer (240ms on Wi-Fi up to 480ms after LTE/VPN underruns)
                    // absorbs cellular Tailscale RTT bursts without chronic AudioTrack restarts.
                    val waitMs = (targetPrebufferChunks * 110L).coerceAtMost(JITTER_PREBUFFER_MAX_WAIT_MS)
                    val prebufferDeadline = SystemClock.elapsedRealtime() + waitMs
                    while (isCurrentSession() &&
                        !Thread.currentThread().isInterrupted &&
                        playbackQueue.size < targetPrebufferChunks &&
                        SystemClock.elapsedRealtime() < prebufferDeadline
                    ) {
                        Thread.sleep(20L)
                    }
                    needsJitterPrebuffer = false
                }
                val chunk = try {
                    playbackQueue.poll(JITTER_UNDERRUN_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    break
                }
                if (chunk == null) {
                    // Network hiccup / underrun: widen jitter cushion up to 480ms before resuming.
                    needsJitterPrebuffer = true
                    cleanChunksSinceUnderrun = 0
                    targetPrebufferChunks = (targetPrebufferChunks + 1).coerceAtMost(JITTER_PREBUFFER_MAX_CHUNKS)
                    continue
                }
                if (speakerMuted || !isCurrentSession()) continue
                track.write(chunk, 0, chunk.size, AudioTrack.WRITE_BLOCKING)
                cleanChunksSinceUnderrun++
                if (cleanChunksSinceUnderrun >= 150 && targetPrebufferChunks > JITTER_PREBUFFER_MIN_CHUNKS) {
                    cleanChunksSinceUnderrun = 0
                    targetPrebufferChunks--
                }
            }
        } catch (t: Throwable) {
            if (isCurrentSession()) {
                Log.w(TAG, "AudioTrack loop ended: ${t.message}")
            }
        } finally {
            if (playbackSeq.get() == mySeq) {
                running.set(false)
                if (activeTrack === track) {
                    activeTrack = null
                }
                if (playbackThread === Thread.currentThread()) {
                    playbackThread = null
                }
            }
            runCatching { track.stop() }
            runCatching { track.release() }
        }
    }

    private fun createAudioTrack(bufferBytes: Int): AudioTrack? {
        return runCatching {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(sampleRate)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build()
            val builder = AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufferBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            }
            builder.build().takeIf { it.state == AudioTrack.STATE_INITIALIZED }
        }.onFailure { e ->
            Log.e(TAG, "Failed to create AudioTrack: ${e.message}", e)
        }.getOrNull()
    }

    private companion object {
        const val TAG = "RemoteMonitorViewer"
        const val MAX_QUEUED_CHUNKS = 20 // ~1.6s bounded buffer for LTE/Tailscale bursts
        const val JITTER_PREBUFFER_MIN_CHUNKS = 3 // 240ms baseline (3 x 80ms)
        const val JITTER_PREBUFFER_MAX_CHUNKS = 6 // 480ms adaptive ceiling on high-jitter LTE
        const val JITTER_PREBUFFER_MAX_WAIT_MS = 360L
        const val JITTER_UNDERRUN_TIMEOUT_MS = 550L
        const val MAX_RECORDING_SAMPLES = 16_000 * 600 // 10 min safety cap
        const val TRACK_INIT_RETRY_BACKOFF_MS = 2_000L
    }
}
