@file:Suppress("warnings")

package com.shamim.remotemonitor.host

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import com.shamim.remotemonitor.analysis.AudioDsp
import com.shamim.remotemonitor.analysis.CapturedEventClip
import com.shamim.remotemonitor.analysis.EdgeAcousticEvent
import com.shamim.remotemonitor.analysis.EdgeAcousticPreFilter
import com.shamim.remotemonitor.analysis.PrePostAudioRingBuffer
import com.shamim.remotemonitor.protocol.MonitorEventType
import com.shamim.remotemonitor.protocol.MonitorProtocol
import com.shamim.remotemonitor.protocol.WireMessage
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Captures live 16 kHz mono 16-bit ambient audio from the Host microphone using
 * UNPROCESSED -> VOICE_RECOGNITION -> MIC fallback so quiet room/ambient sounds
 * are preserved without aggressive OEM noise suppression.
 */
class AudioStreamer(
    context: Context,
    private val onPcmFrame: (pcmBytes: ByteArray, levelDb: Float, active: Boolean) -> Unit,
    private val onSoundEvent: (WireMessage.MonitorEvent) -> Unit,
    private val onStatusChange: (streaming: Boolean, message: String) -> Unit,
    private val onRawArchivePcm: (pcmBytes: ByteArray) -> Unit = {},
    private val onEdgeAcousticEvent: (EdgeAcousticEvent) -> Unit = { (kind, confidence, peakDb, timestampMs, summary) ->
        run { kind; confidence; peakDb; timestampMs; summary }
    },
    private val onCapturedEventClip: (CapturedEventClip) -> Unit = { (event, pcmSamples, sampleRate, preRollMs, postRollMs) ->
        run { event; pcmSamples; sampleRate; preRollMs; postRollMs }
    },
) {
    private val appContext = context.applicationContext
    private val running = AtomicBoolean(false)
    private val sessionSeq = AtomicInteger(0)
    private val edgeAcousticPreFilter = EdgeAcousticPreFilter(
        sampleRate = MonitorProtocol.AUDIO_SAMPLE_RATE,
        cooldownMs = 6_000L,
    )
    private val prePostRingBuffer = PrePostAudioRingBuffer(
        sampleRate = MonitorProtocol.AUDIO_SAMPLE_RATE,
        preRollSeconds = 4,
        postRollSeconds = 4,
    )

    @Volatile
    private var captureThread: Thread? = null

    @Volatile
    private var activeRecord: AudioRecord? = null

    @Volatile
    var isStreaming: Boolean = false
        private set

    @Volatile
    var latestLevelDb: Float = AudioDsp.SILENCE_DB
        private set

    @Volatile
    var isAudioActive: Boolean = false
        private set

    @Volatile
    var lastFrameElapsedMs: Long = 0L
        private set

    @Volatile
    private var activeViewersCount: Int = 0

    fun setActiveViewers(count: Int) {
        activeViewersCount = count.coerceAtLeast(0)
    }

    @Suppress("unused")
    fun snapshotPreRollPcm(): ShortArray = prePostRingBuffer.snapshotPreRoll()

    fun start(): Pair<Boolean, String> {
        try {
            if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                return false to "RECORD_AUDIO permission not granted on host"
            }
        } catch (e: Exception) {
            Log.w(TAG, "Permission check failed: ${e.message}")
            return false to "Permission check failed: ${e.message ?: "error"}"
        }
        if (!running.compareAndSet(false, true)) {
            return true to "Ambient microphone already streaming"
        }

        val mySeq = sessionSeq.incrementAndGet()
        val (record, sourceLabel) = try {
            createBestAudioRecord()
        } catch (e: SecurityException) {
            Log.w(TAG, "AudioRecord SecurityException: ${e.message}")
            if (sessionSeq.get() == mySeq) running.set(false)
            val msg = "Microphone permission denied at OS level"
            onStatusChange(false, msg)
            return false to msg
        } catch (e: Exception) {
            Log.w(TAG, "createBestAudioRecord failed: ${e.message}", e)
            if (sessionSeq.get() == mySeq) running.set(false)
            onStatusChange(false, "Microphone init failed: ${e.message ?: "error"}")
            return false to "Microphone init failed"
        }
        if (record == null) {
            if (sessionSeq.get() == mySeq) {
                running.set(false)
            }
            val msg = "Microphone unavailable (in use by another app or denied by Android)"
            onStatusChange(false, msg)
            return false to msg
        }

        activeRecord = record
        val thread = Thread(
            { captureLoop(mySeq, record, sourceLabel) },
            "RemoteMonitor-AudioStreamer",
        )
        captureThread = thread
        thread.start()
        return true to "Ambient mic live (16 kHz, $sourceLabel)"
    }

    fun stop(notify: Boolean = true) {
        sessionSeq.incrementAndGet()
        val wasRunning = running.getAndSet(false)
        val rec = activeRecord
        activeRecord = null
        // Explicitly stop AudioRecord so blocking native read() unblocks immediately.
        runCatching { rec?.stop() }
        captureThread?.interrupt()
        captureThread = null
        isStreaming = false
        latestLevelDb = AudioDsp.SILENCE_DB
        isAudioActive = false
        if (notify && wasRunning) {
            onStatusChange(false, "Ambient microphone stopped")
        }
    }

    private data class AudioRecordCandidate(val source: Int, val label: String)
    private data class AudioRecordResult(val record: AudioRecord?, val sourceLabel: String)

    @SuppressLint("MissingPermission")
    private fun createBestAudioRecord(): AudioRecordResult {
        val sampleRate = MonitorProtocol.AUDIO_SAMPLE_RATE
        val minBuf = try {
            AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
        } catch (e: Exception) {
            Log.w(TAG, "getMinBufferSize failed: ${e.message}")
            return AudioRecordResult(null, "invalid")
        }
        if ((minBuf <= 0) || (minBuf > 1_000_000)) {
            Log.w(TAG, "Invalid minBuf $minBuf")
            return AudioRecordResult(null, "invalid")
        }
        val bufferBytes = maxOf(minBuf * 2, CHUNK_SAMPLES * 2 * 4)

        val candidates = listOf(
            AudioRecordCandidate(MediaRecorder.AudioSource.UNPROCESSED, "Unprocessed"),
            AudioRecordCandidate(MediaRecorder.AudioSource.VOICE_RECOGNITION, "VoiceRec"),
            AudioRecordCandidate(MediaRecorder.AudioSource.MIC, "Mic"),
        )

        for ((source, label) in candidates) {
            val rec = runCatching {
                AudioRecord(
                    source,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferBytes,
                )
            }.getOrNull()
            if ((rec != null) && (rec.state == AudioRecord.STATE_INITIALIZED)) {
                return AudioRecordResult(rec, label)
            }
            runCatching { rec?.release() }
        }
        return AudioRecordResult(null, "none")
    }

    private fun captureLoop(mySeq: Int, record: AudioRecord, sourceLabel: String) {
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }
        val pcmChunk = ShortArray(CHUNK_SAMPLES)
        var consecutiveActiveChunks = 0
        var lastBurstEventElapsed = 0L
        var readErrorCode: Int? = null

        // Explicitly disable OEM NoiseSuppressor, AutomaticGainControl, and AcousticEchoCanceler
        // on the passive forensic monitoring lane so subtle ambient shifts (crickets, bed rustling,
        // quiet Bengali whispers) are never suppressed by hardware DSP.
        val disabledEffects = disableOemAudioEffects(record.audioSessionId)

        fun isCurrentSession(): Boolean = running.get() && (sessionSeq.get() == mySeq)

        try {
            if (!isCurrentSession()) return
            record.startRecording()
            if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                throw IllegalStateException("AudioRecord failed to enter RECORDING state")
            }
            if (!isCurrentSession()) return
            isStreaming = true
            onStatusChange(true, "Ambient mic streaming (16 kHz, $sourceLabel, raw DSP)")

            var consecutiveZeroReads = 0
            while (isCurrentSession() && !Thread.currentThread().isInterrupted) {
                var filled = 0
                while ((filled < CHUNK_SAMPLES) && isCurrentSession()) {
                    val read = record.read(pcmChunk, filled, CHUNK_SAMPLES - filled)
                    if (read > 0) {
                        filled += read
                        consecutiveZeroReads = 0
                    } else if (read == 0) {
                        consecutiveZeroReads++
                        if (consecutiveZeroReads >= 40) {
                            Log.w(TAG, "AudioRecord.read returned 0 for $consecutiveZeroReads consecutive iterations; restarting capture")
                            readErrorCode = AudioRecord.ERROR_INVALID_OPERATION
                            break
                        }
                        try {
                            Thread.sleep(5L)
                        } catch (_: InterruptedException) {
                            Thread.currentThread().interrupt()
                            break
                        }
                        continue
                    } else {
                        Log.w(TAG, "AudioRecord.read returned $read")
                        readErrorCode = read
                        break
                    }
                }
                if ((readErrorCode != null) || (filled <= 0) || !isCurrentSession()) break

                val nowWallMs = System.currentTimeMillis()
                lastFrameElapsedMs = SystemClock.elapsedRealtime()

                val db = AudioDsp.computeRmsDb(pcmChunk, filled)
                val active = db >= AudioDsp.AMBIENT_ALERT_DB
                latestLevelDb = db
                isAudioActive = active

                // Rolling pre/post-event ring buffer + offline-first edge acoustic event pre-filter.
                val completedClip = prePostRingBuffer.push(pcmChunk, filled)
                if (completedClip != null) {
                    runCatching { onCapturedEventClip(completedClip) }
                }
                val edgeEvent = edgeAcousticPreFilter.processFrame(pcmChunk, filled, nowWallMs)
                if (edgeEvent != null) {
                    prePostRingBuffer.beginCapture(edgeEvent)
                    runCatching { onEdgeAcousticEvent(edgeEvent) }
                    onSoundEvent(
                        WireMessage.MonitorEvent(
                            type = MonitorEventType.SOUND,
                            title = "Edge: ${edgeEvent.kind.label}",
                            detail = edgeEvent.summary,
                            audioLevelDb = edgeEvent.peakDb,
                            timestampMs = edgeEvent.timestampMs,
                        ),
                    )
                }

                val bytes = AudioDsp.shortsToPcm16LeBytes(pcmChunk, filled)
                onRawArchivePcm(bytes)
                onPcmFrame(bytes, db, active)

                // Emit a corroborated ambient sound burst event (throttled every 8.0s and above -30 dBFS noise floor)
                if (active && (db >= -30f)) {
                    consecutiveActiveChunks++
                    val nowElapsed = SystemClock.elapsedRealtime()
                    if ((consecutiveActiveChunks >= 3) && ((nowElapsed - lastBurstEventElapsed) >= SOUND_EVENT_COOLDOWN_MS)) {
                        lastBurstEventElapsed = nowElapsed
                        val levelStr = String.format(Locale.US, "%.1f dBFS", db)
                        val intensity = when {
                            db >= -18f -> "Loud ambient sound"
                            else -> "Clear ambient sound"
                        }
                        onSoundEvent(
                            WireMessage.MonitorEvent(
                                type = MonitorEventType.SOUND,
                                title = intensity,
                                detail = "Host microphone picked up audio at $levelStr",
                                audioLevelDb = db,
                                timestampMs = nowWallMs,
                            ),
                        )
                    }
                } else {
                    consecutiveActiveChunks = 0
                }
            }

            if ((readErrorCode != null) && isCurrentSession()) {
                isStreaming = false
                latestLevelDb = AudioDsp.SILENCE_DB
                isAudioActive = false
                onStatusChange(false, "Ambient mic stopped (AudioRecord error $readErrorCode)")
            }
        } catch (t: Throwable) {
            if (isCurrentSession()) {
                Log.e(TAG, "AudioStreamer capture error: ${t.message}", t)
                isStreaming = false
                latestLevelDb = AudioDsp.SILENCE_DB
                isAudioActive = false
                onStatusChange(false, "Ambient mic stopped: ${t.message ?: "error"}")
            }
        } finally {
            if (sessionSeq.get() == mySeq) {
                running.set(false)
                isStreaming = false
                latestLevelDb = AudioDsp.SILENCE_DB
                isAudioActive = false
                if (activeRecord === record) {
                    activeRecord = null
                }
                if (captureThread === Thread.currentThread()) {
                    captureThread = null
                }
            }
            disabledEffects.forEach { release -> runCatching { release() } }
            runCatching { record.stop() }
            runCatching { record.release() }
        }
    }

    private fun disableOemAudioEffects(audioSessionId: Int): List<() -> Unit> {
        val cleanup = ArrayList<() -> Unit>(3)
        if ((audioSessionId == AudioRecord.ERROR) || (audioSessionId <= 0)) return cleanup
        runCatching {
            if (NoiseSuppressor.isAvailable()) {
                NoiseSuppressor.create(audioSessionId)?.let { ns ->
                    ns.enabled = false
                    cleanup.add { ns.release() }
                }
            }
        }
        runCatching {
            if (AutomaticGainControl.isAvailable()) {
                AutomaticGainControl.create(audioSessionId)?.let { agc ->
                    agc.enabled = false
                    cleanup.add { agc.release() }
                }
            }
        }
        runCatching {
            if (AcousticEchoCanceler.isAvailable()) {
                AcousticEchoCanceler.create(audioSessionId)?.let { aec ->
                    aec.enabled = false
                    cleanup.add { aec.release() }
                }
            }
        }
        return cleanup
    }

    private companion object {
        const val TAG = "RemoteMonitorHost"
        const val CHUNK_SAMPLES = 1280 // 80 ms at 16 kHz (2560 bytes/frame = ~32 KB/s)
        const val SOUND_EVENT_COOLDOWN_MS = 8_000L
    }
}
