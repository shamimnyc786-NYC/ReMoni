package com.shamim.remotemonitor.viewer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.SystemClock
import android.util.Log
import kotlin.math.roundToInt
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.edit
import com.shamim.remotemonitor.analysis.AdaptiveMemoryEngine
import com.shamim.remotemonitor.analysis.HudLayerVisibility
import com.shamim.remotemonitor.analysis.MultimodalAudioState
import com.shamim.remotemonitor.analysis.MultimodalCorrelationCue
import com.shamim.remotemonitor.analysis.MultimodalMotionTrack
import com.shamim.remotemonitor.analysis.NonVerbalVocalizationCategory
import com.shamim.remotemonitor.analysis.NonVerbalVocalizationEvent
import com.shamim.remotemonitor.analysis.TemporalMultimodalCorrelator
import com.shamim.remotemonitor.analysis.UnifiedHudState
import com.shamim.remotemonitor.analysis.AdaptiveMemorySnapshot
import com.shamim.remotemonitor.analysis.AlertCategory
import com.shamim.remotemonitor.analysis.AlertRuleEngine
import com.shamim.remotemonitor.analysis.AlertTrigger
import com.shamim.remotemonitor.analysis.AmbientBoostMode
import com.shamim.remotemonitor.analysis.AmbientDriftEvent
import com.shamim.remotemonitor.analysis.AmbientDriftObserver
import com.shamim.remotemonitor.analysis.AudioDsp
import com.shamim.remotemonitor.analysis.AudioPresenceObservation
import com.shamim.remotemonitor.analysis.AudioProximityClassifier
import com.shamim.remotemonitor.analysis.AudioSourceClassifier
import com.shamim.remotemonitor.analysis.AudioSourceType
import com.shamim.remotemonitor.analysis.EdgeAcousticPreFilter
import com.shamim.remotemonitor.analysis.EnsembleTranscriptionResult
import com.shamim.remotemonitor.analysis.FusionJudgePreference
import com.shamim.remotemonitor.analysis.HysteresisSpeechVad
import com.shamim.remotemonitor.analysis.LinkTransitionTracker
import com.shamim.remotemonitor.analysis.OpenAiAudioTransport
import com.shamim.remotemonitor.analysis.PostureHeuristic
import com.shamim.remotemonitor.analysis.PrePostAudioRingBuffer
import com.shamim.remotemonitor.analysis.PresenceFusionEngine
import com.shamim.remotemonitor.analysis.SpeechProximity
import com.shamim.remotemonitor.analysis.StructuredTranscriptEvent
import com.shamim.remotemonitor.analysis.TemporalLabelTracker
import com.shamim.remotemonitor.analysis.TranscriberProviderId
import com.shamim.remotemonitor.analysis.TranscriptCleaner
import com.shamim.remotemonitor.analysis.TranscriptLanguageMode
import com.shamim.remotemonitor.analysis.TranscriptQualityClassifier
import com.shamim.remotemonitor.analysis.TranscriptQualityFlag
import com.shamim.remotemonitor.analysis.TranscriptionCombineMode
import com.shamim.remotemonitor.analysis.TransportKind
import com.shamim.remotemonitor.analysis.VadUtterance
import com.shamim.remotemonitor.analysis.ViewerAlertConfig
import com.shamim.remotemonitor.analysis.VisualMotionObservation
import com.shamim.remotemonitor.diagnostics.DiagnosticRingBuffer
import com.shamim.remotemonitor.diagnostics.DiagnosticSnapshot
import com.shamim.remotemonitor.diagnostics.HeartbeatLeaseTracker
import com.shamim.remotemonitor.family.BiometricModality
import com.shamim.remotemonitor.family.EnrollmentResult
import com.shamim.remotemonitor.family.FamilyDatabaseDriverFactory
import com.shamim.remotemonitor.family.FamilyInteractionRepository
import com.shamim.remotemonitor.family.FamilyMember
import com.shamim.remotemonitor.family.Interaction
import com.shamim.remotemonitor.family.InteractionMatrixCell
import com.shamim.remotemonitor.family.MemberRole
import com.shamim.remotemonitor.family.PresenceSession
import com.shamim.remotemonitor.family.TranscriptHit
import com.shamim.remotemonitor.family.db.FamilyDatabase
import com.shamim.remotemonitor.network.AuthHandshake
import com.shamim.remotemonitor.network.FrameSocket
import com.shamim.remotemonitor.network.SessionCrypto
import com.shamim.remotemonitor.network.SessionSecurityChannel
import com.shamim.remotemonitor.network.TailscaleTransportMonitor
import com.shamim.remotemonitor.network.WireFrame
import com.shamim.remotemonitor.neural.FaceQualityGate
import com.shamim.remotemonitor.neural.FusionEvent
import com.shamim.remotemonitor.neural.FusionSessionLogger
import com.shamim.remotemonitor.neural.HeuristicSpeakerEmbedding
import com.shamim.remotemonitor.neural.OrtSpeakerBackend
import com.shamim.remotemonitor.neural.SpeakerEmbeddingExtractor
import com.shamim.remotemonitor.neural.VoiceObservationTracker
import com.shamim.remotemonitor.protocol.ActivityLogEntry
import com.shamim.remotemonitor.protocol.AppInfo
import com.shamim.remotemonitor.protocol.CameraLens
import com.shamim.remotemonitor.protocol.CommandAction
import com.shamim.remotemonitor.protocol.DiscoveredHost
import com.shamim.remotemonitor.protocol.ForensicChunkDecision
import com.shamim.remotemonitor.protocol.ForensicChunkFrame
import com.shamim.remotemonitor.protocol.ForensicPartMetadata
import com.shamim.remotemonitor.protocol.ForensicResumeValidator
import com.shamim.remotemonitor.protocol.ForensicSegmentInfo
import com.shamim.remotemonitor.protocol.ForensicSyncProtocol
import com.shamim.remotemonitor.protocol.FrameType
import com.shamim.remotemonitor.protocol.H264AccessUnit
import com.shamim.remotemonitor.protocol.MonitorEventType
import com.shamim.remotemonitor.protocol.MonitorProtocol
import com.shamim.remotemonitor.protocol.MotionSceneSummary
import com.shamim.remotemonitor.protocol.PayloadSecurityPolicy
import com.shamim.remotemonitor.protocol.RtpFrameReassembler
import com.shamim.remotemonitor.protocol.TrackedRegion
import com.shamim.remotemonitor.protocol.WireCodec
import com.shamim.remotemonitor.protocol.WireMessage
import com.shamim.remotemonitor.storage.AtomicFileOps
import com.shamim.remotemonitor.sync.SyncEngine
import com.shamim.remotemonitor.sync.SyncJson
import com.shamim.remotemonitor.sync.SyncTable
import com.shamim.remotemonitor.viewer.widget.QuickStatusWidgetUpdater
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.min
import kotlin.random.Random
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

enum class ConnectionStatus(val label: String) {
    DISCONNECTED("Disconnected"),
    CONNECTING("Connecting..."),
    CONNECTED("Connected"),
}

data class AudioMeterState(val levelDb: Float, val waveform: List<Float>)

data class LiveFaceTrack(
    val trackId: Int,
    val memberId: String,
    val displayName: String,
    val similarity: Float,
    val qualityScore: Float,
    val boxLeft: Float,
    val boxTop: Float,
    val boxRight: Float,
    val boxBottom: Float,
    val receivedAtMs: Long,
)

@androidx.compose.runtime.Immutable
data class TelemetryFreshness(
    val lastUpdatedEpochMs: Long,
    val ageMs: Long,
    val isStale: Boolean,
    val transportModeLabel: String,
    val batteryThermalSummary: String,
) {
    companion object {
        const val DEFAULT_STALE_THRESHOLD_MS: Long = 8_000L
    }
}

data class ViewerUiState(
    val connectionStatus: ConnectionStatus = ConnectionStatus.DISCONNECTED,
    val connectedAddress: String = "",
    val realTimeTransportState: String = "Offline",
    val activePeerIp: String = "",
    val lastDisconnectReason: String = "",
    val hostIpInput: String = "",
    val hostPortInput: String = MonitorProtocol.DEFAULT_PORT.toString(),
    val pairingPinInput: String = "",
    val isScanning: Boolean = false,
    val discoveredHosts: List<DiscoveredHost> = emptyList(),
    val savedHosts: List<SavedHost> = emptyList(),
    val autoReconnectEnabled: Boolean = true,
    val isReconnecting: Boolean = false,
    val hasActiveSession: Boolean = false,
    val reconnectingNote: String = "",
    val telemetry: WireMessage.TelemetrySnapshot? = null,
    val hostHealthTelemetry: WireMessage.HostHealthTelemetry? = null,
    val lastTelemetryReceivedMs: Long = 0L,
    val lastPingMs: Long? = null,
    val cameraFrame: ImageBitmap? = null,
    val cameraFrameCount: Long = 0L,
    val cameraFps: Float = 0f,
    val cameraFrameKb: Int = 0,
    val cameraCodecLabel: String = "H.264 HW",
    val cameraRotationDeg: Int = 0,
    val screenFrame: ImageBitmap? = null,
    val screenFrameCount: Long = 0L,
    val screenFps: Float = 0f,
    val screenFrameKb: Int = 0,
    val audioSpeakerMuted: Boolean = false,
    val audioBoostMode: AmbientBoostMode = AmbientBoostMode.BOOST_8DB,
    val audioCompressorEnabled: Boolean = true,
    val audioHumFilterEnabled: Boolean = true,
    val audioLevelDb: Float = AudioDsp.SILENCE_DB,
    val audioWaveform: List<Float> = List(28) { 0f },
    val audioPacketsReceived: Long = 0L,
    val audioRecording: Boolean = false,
    val audioRecordingSec: Int = 0,
    val vadSpeechActive: Boolean = false,
    val vadProbability: Float = 0f,
    val transcriberConfig: TranscriberConfig = TranscriberConfig(),
    val isTranscribing: Boolean = false,
    val captionQueueDepth: Int = 0,
    val continuousTranscribe: Boolean = false,
    val latestTranscript: String = "",
    val latestStructuredTranscript: StructuredTranscriptEvent? = null,
    val structuredTranscriptLog: List<StructuredTranscriptEvent> = emptyList(),
    val ambientDriftEvents: List<AmbientDriftEvent> = emptyList(),
    val enrolledSpeakers: List<String> = emptyList(),
    val detectedSessionSpeakers: List<String> = emptyList(),
    val voiceEnrollmentStatus: String = "",
    val lastTranscriptionResult: EnsembleTranscriptionResult? = null,
    val testingProvider: TranscriberProviderId? = null,
    val providerTestStatuses: Map<TranscriberProviderId, String> = emptyMap(),
    val monitorEvents: List<WireMessage.MonitorEvent> = emptyList(),
    val logs: List<ActivityLogEntry> = emptyList(),
    val appList: List<AppInfo>? = null,
    val forensicSegments: List<ForensicSegmentInfo> = emptyList(),
    val activeDownloadSegmentId: String? = null,
    val downloadProgress: Float = 0f,
    val verifiedSegmentIds: Set<String> = emptySet(),
    val partialSegmentBytes: Map<String, Long> = emptyMap(),
    val forensicSyncStatus: String = "",
    val deleteHostAfterVerify: Boolean = false,
    val autoSyncForensicEnabled: Boolean = true,
    val adaptiveMemory: AdaptiveMemorySnapshot = AdaptiveMemoryEngine().snapshot(),
    val adaptiveMemoryStatus: String = "",
    val alertConfig: ViewerAlertConfig = ViewerAlertConfig(),
    val watchdogRunning: Boolean = false,
    val familyMembers: List<FamilyMember> = emptyList(),
    val familyTemplateCounts: Map<String, Map<BiometricModality, Int>> = emptyMap(),
    val familyStatus: String = "",
    val unifiedHudState: UnifiedHudState = UnifiedHudState(),
    val familyTimeline: List<Interaction> = emptyList(),
    val familySearchQuery: String = "",
    val familySearchHits: List<TranscriptHit> = emptyList(),
    val familySearchSnippets: Map<String, Interaction> = emptyMap(),
    val familyMatrix: List<InteractionMatrixCell> = emptyList(),
    val familyMatrixDays: Int = 7,
    val familyPresence: List<PresenceSession> = emptyList(),
    val familyPresenceNames: Map<String, String> = emptyMap(),
    val retentionDays: Int = 30,
    val faceSimilarityThreshold: Float = 0.75f,
    val linkHealthSummary: String = "",
    val latestEdgeAcousticSummary: String = "",
    val diagnosticsStatus: String = "",
    val alertsSnoozedUntilMs: Long = 0L,
    val liveFaceTracks: Map<Int, LiveFaceTrack> = emptyMap(),
) {
    fun telemetryFreshness(
        nowEpochMs: Long = System.currentTimeMillis(),
        staleThresholdMs: Long = TelemetryFreshness.DEFAULT_STALE_THRESHOLD_MS,
    ): TelemetryFreshness {
        val lastMs = maxOf(
            lastTelemetryReceivedMs,
            hostHealthTelemetry?.timestampMs ?: 0L,
        )
        val age = if (lastMs > 0L) (nowEpochMs - lastMs).coerceAtLeast(0L) else Long.MAX_VALUE
        val stale = when {
            connectionStatus != ConnectionStatus.CONNECTED -> lastMs > 0L && age > staleThresholdMs
            lastMs <= 0L -> true
            else -> age > staleThresholdMs
        }
        val peerHost = activePeerIp.substringBefore(':').ifBlank { connectedAddress.substringBefore(':') }.trim()
        val transportLabel = when {
            connectionStatus != ConnectionStatus.CONNECTED && !isReconnecting -> "Offline"
            realTimeTransportState.isNotBlank() && !realTimeTransportState.equals("Offline", ignoreCase = true) ->
                realTimeTransportState
            peerHost.startsWith("100.") -> "Tailscale"
            peerHost.startsWith("192.168.") || peerHost.startsWith("10.") || peerHost.startsWith("172.") -> "LAN"
            peerHost == "127.0.0.1" || peerHost == "localhost" -> "Loopback (:5555)"
            else -> if (connectionStatus == ConnectionStatus.CONNECTED) "Connected" else "Offline"
        }
        val healthTel = hostHealthTelemetry
        val legacyTel = telemetry
        val batPct = healthTel?.batteryPercent ?: legacyTel?.batteryPercent
        val charging = healthTel?.isCharging ?: legacyTel?.isCharging
        val tempC = healthTel?.batteryTempC ?: legacyTel?.batteryTempC
        val thermal = healthTel?.thermalStatus
        val batThermal = buildList {
            if (batPct != null && batPct >= 0) {
                add("${batPct}%${if (charging == true) " ⚡" else ""}")
            }
            if (tempC != null && tempC > 0f) {
                add(String.format(Locale.US, "%.1f°C", tempC))
            }
            if (!thermal.isNullOrBlank() && thermal != "NONE") {
                add("Thermal $thermal")
            }
        }.joinToString(" • ").ifBlank { "Health pending" }

        return TelemetryFreshness(
            lastUpdatedEpochMs = lastMs,
            ageMs = if (lastMs > 0L) age else -1L,
            isStale = stale,
            transportModeLabel = transportLabel,
            batteryThermalSummary = batThermal,
        )
    }
}

class ViewerClient private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(
        SupervisorJob() + CoroutineExceptionHandler { _, t ->
            Log.e(TAG, "ViewerClient uncaught: ${t.message}", t)
        } + Dispatchers.IO,
    )
    private val viewerPrefs = appContext.getSharedPreferences(VIEWER_PREFS, Context.MODE_PRIVATE)
    private val savedHostStore = SavedHostStore(appContext)
    private val audioPlayer = AudioPlayer()
    @Volatile
    private var lastDecoderKeyFrameReqElapsedMs: Long = 0L
    private val h264Decoder = H264HardwareDecoder(
        onKeyFrameNeeded = {
            val nowElapsed = SystemClock.elapsedRealtime()
            if (nowElapsed - lastDecoderKeyFrameReqElapsedMs >= 1_000L) {
                lastDecoderKeyFrameReqElapsedMs = nowElapsed
                if (_uiState.value.connectionStatus == ConnectionStatus.CONNECTED && sessionAuthenticated) {
                    sendCommand(CommandAction.REQUEST_KEYFRAME, "", logSend = false, silentAck = true)
                }
            }
        },
    )
    private val transportMonitor = TailscaleTransportMonitor(appContext)

    private val rtpReassembler = RtpFrameReassembler(
        jitterDeadlineMs = 60L,
        onMissingPacketRequestSyncFrame = {
            sendCommand(CommandAction.REQUEST_KEYFRAME, "", logSend = false, silentAck = true)
        },
        onFrameReassembled = { unit ->
            val h264Unit = H264AccessUnit(
                width = unit.width,
                height = unit.height,
                flags = unit.flags,
                ptsUs = unit.ptsUs,
                data = unit.data
            )
            enqueueCameraH264NonBlocking(WireCodec.encodeH264AccessUnit(h264Unit))
        }
    )

    @Volatile
    private var lastHostHealthTelemetryLogMs: Long = 0L
    private val multiTranscriber = MultiProviderTranscriber(appContext)
    private val multimodalCorrelator = TemporalMultimodalCorrelator()
    private val adaptiveMemoryStore = AdaptiveMemoryStore(appContext, scope)
    private var adaptiveMemory: AdaptiveMemoryEngine = AdaptiveMemoryEngine()
    private val _isActivelyStreaming = MutableStateFlow(false)
    val isActivelyStreaming: StateFlow<Boolean> = _isActivelyStreaming.asStateFlow()
    @Volatile
    private var lastVideoFrameReceivedMs: Long = 0L

    // Phase 2: encrypted family DB + neural observation pipeline.
    // Initialized strictly once asynchronously on Dispatchers.IO via CompletableDeferred
    // (never SynchronizedLazyImpl) so Main-thread cold start and ACTION_WIDGET_LIVE_VIEW
    // never stall on SQLCipher / Android Keystore keying or legacy migration contention.
    private val familyRepoDeferred = CompletableDeferred<FamilyInteractionRepository?>()
    @Volatile
    private var cachedFamilyRepo: FamilyInteractionRepository? = null
    private val neuralInitMutex = Mutex()
    @Volatile
    private var cachedSpeakerExtractor: SpeakerEmbeddingExtractor? = null
    @Volatile
    private var speakerExtractorResolved: Boolean = false
    @Volatile
    private var cachedVoiceObservationTracker: VoiceObservationTracker? = null
    @Volatile
    private var voiceTrackerResolved: Boolean = false
    @Volatile
    private var cachedFusionSessionLogger: FusionSessionLogger? = null
    @Volatile
    private var cachedSyncEngine: SyncEngine? = null
    private var syncBroadcastJob: Job? = null

    private suspend fun awaitFamilyRepo(): FamilyInteractionRepository? {
        cachedFamilyRepo?.let { return it }
        return familyRepoDeferred.await()
    }

    private suspend fun awaitSpeakerExtractor(): SpeakerEmbeddingExtractor? {
        if (speakerExtractorResolved) return cachedSpeakerExtractor
        val repo = awaitFamilyRepo() ?: return null
        return neuralInitMutex.withLock {
            if (!speakerExtractorResolved) {
                cachedSpeakerExtractor = withContext(Dispatchers.IO) {
                    OrtSpeakerBackend.createIfAvailable(appContext) ?: HeuristicSpeakerEmbedding()
                }
                speakerExtractorResolved = true
            }
            cachedSpeakerExtractor
        }
    }

    private suspend fun awaitVoiceObservationTracker(): VoiceObservationTracker? {
        if (voiceTrackerResolved) return cachedVoiceObservationTracker
        val repo = awaitFamilyRepo() ?: return null
        val extractor = awaitSpeakerExtractor() ?: return null
        return neuralInitMutex.withLock {
            if (!voiceTrackerResolved) {
                cachedVoiceObservationTracker = VoiceObservationTracker(repo, extractor)
                voiceTrackerResolved = true
            }
            cachedVoiceObservationTracker
        }
    }

    private suspend fun awaitFusionSessionLogger(): FusionSessionLogger? {
        cachedFusionSessionLogger?.let { return it }
        val repo = awaitFamilyRepo() ?: return null
        return neuralInitMutex.withLock {
            cachedFusionSessionLogger ?: FusionSessionLogger(repo).also {
                cachedFusionSessionLogger = it
            }
        }
    }

    private suspend fun awaitSyncEngine(): SyncEngine? {
        cachedSyncEngine?.let { return it }
        val repo = awaitFamilyRepo() ?: return null
        return neuralInitMutex.withLock {
            cachedSyncEngine ?: SyncEngine(repo).also {
                cachedSyncEngine = it
            }
        }
    }

    init {
        transportMonitor.start()
        scope.launch {
            transportMonitor.networkEvents.collect { event ->
                if (event.reason.contains("available") || event.reason.contains("capabilities_changed")) {
                    failoverTransport.resetBackoff()
                }
            }
        }
        scope.launch {
            while (true) {
                delay(1000L)
                val state = _uiState.value
                val connected = state.connectionStatus == ConnectionStatus.CONNECTED
                val hasFrames = state.cameraFrameCount > 0 || state.screenFrameCount > 0
                val recent = lastVideoFrameReceivedMs > 0 && (System.currentTimeMillis() - lastVideoFrameReceivedMs < 20_000L)
                val active = connected && uiInForeground && hasFrames && recent
                if (_isActivelyStreaming.value != active) {
                    _isActivelyStreaming.value = active
                }
            }
        }
    }
    private val ambientDriftObserver = AmbientDriftObserver(sampleRate = MonitorProtocol.AUDIO_SAMPLE_RATE)
    private val edgeAcousticPreFilter = EdgeAcousticPreFilter(sampleRate = MonitorProtocol.AUDIO_SAMPLE_RATE)
    private val edgePrePostRing = PrePostAudioRingBuffer(
        sampleRate = MonitorProtocol.AUDIO_SAMPLE_RATE,
        preRollSeconds = 4,
        postRollSeconds = 4,
    )
    private val presenceFusionEngine = PresenceFusionEngine()
    private val linkTransitionTracker = LinkTransitionTracker()
    private val heartbeatLeaseTracker = HeartbeatLeaseTracker(leaseTimeoutMs = HEARTBEAT_LEASE_TIMEOUT_MS)
    private val diagnosticRingBuffer = DiagnosticRingBuffer(capacity = 180)
    private val edgeClipsDir = File(appContext.filesDir, "edge_clips")
    // Transcription segmentation is deliberately more patient than the shared defaults
    // (700ms/15s, kept for the neural voice tracker): 1200ms end-silence keeps natural
    // Bengali mid-sentence pauses in one utterance, 30s ceiling avoids mid-word cuts.
    private val hysteresisVad = HysteresisSpeechVad(
        sampleRate = MonitorProtocol.AUDIO_SAMPLE_RATE,
        minSilenceDurationMs = 1200,
        maxUtteranceMs = 30_000,
    )
    private val alertRuleEngine = AlertRuleEngine()
    private val alertNotifier = ViewerAlertNotifier(appContext)
    private var lastWatchdogLabel: String = ""
    @Volatile
    private var latestMotionSummary: MotionSceneSummary? = null
    @Volatile
    private var latestMotionSummaryMs: Long = 0L
    @Volatile
    private var lastBaselineSavedMs: Long = 0L
    private val audioAnalysisQueue = Channel<ShortArray>(capacity = 32, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val vadUtteranceQueue = Channel<VadUtterance>(capacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val forensicChunkQueue = Channel<ByteArray>(capacity = 32)
    private val videoDecodeLock = Any()
    private val h264DecodeQueue = H264IngressQueue(MAX_VIDEO_DECODE_QUEUE)
    @Volatile
    private var latestPendingCameraJpeg: ByteArray? = null
    @Volatile
    private var latestPendingScreenJpeg: ByteArray? = null
    private val videoDecodeSignal = Channel<Unit>(capacity = Channel.CONFLATED)
    private val forensicSyncDir = File(appContext.filesDir, "forensic_synced")
    private val downloadingSegmentMeta = ConcurrentHashMap<String, ForensicSegmentInfo>()
    private val forensicAutoRetryCounts = ConcurrentHashMap<String, Int>()
    private val transcriptDigestLock = Any()
    private val recentDirectDigestKeys = LinkedHashMap<String, Long>()

    private fun saveTranscriptDigest(
        tsMs: Long,
        roomId: String?,
        summary: String,
        transcript: String,
        qualityFlag: TranscriptQualityFlag? = null,
        avgDbfs: Float? = null,
        roomSource: String? = null,
        forensicSegmentId: String? = null,
        speaker: String? = null,
        provider: String? = null,
        latencyMs: Long? = null,
        agreementPct: Int? = null,
        confidence: Float? = null,
        corroborated: Boolean? = null,
        corroborationTag: String? = null,
        acousticNotes: String? = null,
        isDirectAsrWrite: Boolean = false,
    ) {
        runCatching {
            val cleanedTranscript = TranscriptCleaner.stripDanglingTagLines(transcript)
                .ifBlank { TranscriptCleaner.stripDanglingTagLines(summary) }
            if (cleanedTranscript.isBlank() || cleanedTranscript.equals("[NO_SPEECH]", ignoreCase = true)) {
                return
            }
            val file = File(appContext.filesDir, "transcripts_digest.jsonl")
            synchronized(transcriptDigestLock) {
                val roomPrefix = "${roomId.orEmpty()}|"
                val dedupKey = "$roomPrefix${cleanedTranscript.lowercase()}"
                val lineKeys = cleanedTranscript.lineSequence()
                    .map { it.trim().lowercase() }
                    .filter { it.isNotEmpty() }
                    .map { "$roomPrefix$it" }
                    .toList()
                // Prune expired dedup entries (> 45s old, covering TRANSCRIPT_ATTACH_WINDOW_MS)
                val cutoffMs = tsMs - 45_000L
                val iter = recentDirectDigestKeys.entries.iterator()
                while (iter.hasNext()) {
                    if (iter.next().value < cutoffMs) iter.remove()
                }
                if (isDirectAsrWrite) {
                    recentDirectDigestKeys[dedupKey] = tsMs
                    for (lk in lineKeys) {
                        recentDirectDigestKeys[lk] = tsMs
                    }
                } else {
                    // Skip callback duplicate when transcribePcmWindow already persisted full acoustic metadata
                    val prevTs = recentDirectDigestKeys[dedupKey]
                    if (prevTs != null && kotlin.math.abs(tsMs - prevTs) <= 45_000L) {
                        return
                    }
                    // Also skip if an appended multi-turn transcript's latest turn(s) were just written directly
                    val lastLineKey = lineKeys.lastOrNull()
                    if (lastLineKey != null) {
                        val prevTurnTs = recentDirectDigestKeys[lastLineKey]
                        if (prevTurnTs != null && kotlin.math.abs(tsMs - prevTurnTs) <= 45_000L) {
                            return
                        }
                    }
                }

                val resolvedFlag = qualityFlag ?: TranscriptQualityClassifier.classify(
                    text = cleanedTranscript,
                    languageMode = _uiState.value.transcriberConfig.languageMode,
                    avgDbfs = avgDbfs ?: _uiState.value.audioLevelDb,
                )
                val resolvedDb = avgDbfs ?: _uiState.value.audioLevelDb
                val resolvedSource = roomSource?.takeIf { it.isNotBlank() }
                    ?: if (isDirectAsrWrite) "MID_ROOM:LIVE_PERSON" else "REMOTE_SYNC"
                val jsonObj = buildTranscriptDigestJson(
                    tsMs = tsMs,
                    roomId = roomId,
                    summary = summary,
                    transcript = cleanedTranscript,
                    qualityFlag = resolvedFlag,
                    avgDbfs = resolvedDb,
                    roomSource = resolvedSource,
                    forensicSegmentId = forensicSegmentId,
                    speaker = speaker,
                    provider = provider,
                    latencyMs = latencyMs,
                    agreementPct = agreementPct,
                    confidence = confidence,
                    corroborated = corroborated,
                    corroborationTag = corroborationTag,
                    acousticNotes = acousticNotes,
                )
                file.appendText(jsonObj.toString() + "\n", Charsets.UTF_8)
                val lines = file.readLines(Charsets.UTF_8).filter { it.isNotBlank() }
                if (lines.size > 500) {
                    // Retain the 500 most recent rows by timestamp so historical sync batches never evict live ASR rows.
                    val trimmed = lines
                        .sortedBy { row -> runCatching { JSONObject(row).optLong("ts", 0L) }.getOrDefault(0L) }
                        .takeLast(500)
                        .joinToString("\n", postfix = "\n")
                    com.shamim.remotemonitor.storage.AtomicFileOps.writeBytesAtomically(
                        file,
                        trimmed.toByteArray(Charsets.UTF_8),
                    )
                }
            }
        }.onFailure { err ->
            Log.e(TAG, "Failed to save transcript digest: ${err.message}", err)
        }
    }

    // ------------------------------------------------------------------
    // Continuous captions self-healing circuit breaker (3-phase: CLOSED -> OPEN -> HALF_OPEN)
    // ------------------------------------------------------------------
    private enum class CcBreakerState { CLOSED, OPEN, HALF_OPEN }
    @Volatile
    private var ccBreakerState: CcBreakerState = CcBreakerState.CLOSED
    @Volatile
    private var ccOpenUntilMs: Long = 0L
    @Volatile
    private var ccConsecutiveFailures: Int = 0
    @Volatile
    private var ccLastCaptionElapsedMs: Long = 0L
    private var ccWatchdogJob: Job? = null

    private val discoveredMap = ConcurrentHashMap<String, DiscoveredHost>()
    private val pendingCommandTimes = ConcurrentHashMap<String, Long>()
    private val pendingCommandAcks =
        ConcurrentHashMap<String, CompletableDeferred<WireMessage.CommandAck>>()
    private val silentPingIds = ConcurrentHashMap.newKeySet<String>()
    private val writeMutex = Mutex()
    private val syncDispatchMutex = Mutex()
    private val forensicStorageLock = Any()
    private val sessionSeq = AtomicLong(0L)
    private val transcribeInFlight = AtomicBoolean(false)
    private val securityRejections = AtomicLong(0L)
    private val watchdogRecoveries = AtomicInteger(0)
    private val fpsLock = Any()

    @Volatile
    private var registeredNetworkCallback: ConnectivityManager.NetworkCallback? = null

    @Volatile
    private var lastRttUpdatedMs: Long = 0L

    @Volatile
    private var lastProbePingSentMs: Long = 0L

    @Volatile
    private var lastLinkHintSentMs: Long = 0L

    @Volatile
    private var lastLinkHintRttMs: Long = 0L

    @Volatile
    private var lastAuthNonce: String = ""

    @Volatile
    private var activeSecurityChannel: SessionSecurityChannel? = null

    @Volatile
    private var securePeerEstablished: Boolean = false

    @Volatile
    private var latestHostDiagnosticJson: String? = null

    @Volatile
    private var latestHostDiagnosticReceivedMs: Long = 0L

    @Volatile
    private var activeSessionId: Long = 0L

    @Volatile
    private var activePairingPin: String = ""

    @Volatile
    private var sessionAuthenticated: Boolean = false

    // Stream recovery state preserved across transient Tailscale/Wi-Fi disconnects
    @Volatile
    private var resumeCameraOnReconnect: Boolean = false

    @Volatile
    private var resumeAudioOnReconnect: Boolean = false

    @Volatile
    private var resumeMotionOnReconnect: Boolean = false

    @Volatile
    private var pendingStreamRecovery: Boolean = false

    @Volatile
    private var appliedInitialAutoStart: Boolean = false

    private var output: DataOutputStream? = null
    private var heartbeatJob: Job? = null
    private var handoffGraceJob: Job? = null
    private var continuousTranscribeJob: Job? = null
    private val trackedNetworks = ConcurrentHashMap.newKeySet<Network>()
    private val trackedCapabilities = ConcurrentHashMap<Network, NetworkCapabilities>()
    private val trackedLinkProperties = ConcurrentHashMap<Network, LinkProperties>()

    private var uiInForeground = false
    private var discoveryRunning = false
    private var loggedFirstTelemetry = false
    @Volatile
    private var userInitiatedDisconnect = false
    @Volatile
    private var currentTarget: Pair<String, Int>? = null
    private var recordedHostLabelForSession = false
    private var lastAudioUiUpdateMs = 0L

    private val cameraTimestamps = ArrayDeque<Long>()
    private val screenTimestamps = ArrayDeque<Long>()
    private val waveformRing = ArrayDeque<Float>(28)

    @Volatile
    private var lastCameraJpeg: ByteArray? = null

    @Volatile
    private var lastCameraBitmap: Bitmap? = null

    @Volatile
    private var lastScreenJpeg: ByteArray? = null

    @Volatile
    private var requestedForensicListForSession: Boolean = false

    private val _uiState = MutableStateFlow(ViewerUiState())
    val uiState: StateFlow<ViewerUiState> = _uiState.asStateFlow()
    val cameraFrameFlow: StateFlow<ImageBitmap?> = _uiState
        .map { it.cameraFrame }
        .stateIn(scope, SharingStarted.Eagerly, null)
    val audioMeterFlow: StateFlow<AudioMeterState> = _uiState
        .map { AudioMeterState(it.audioLevelDb, it.audioWaveform) }
        .stateIn(
            scope,
            SharingStarted.Eagerly,
            AudioMeterState(AudioDsp.SILENCE_DB, List(28) { 0f })
        )

    internal val failoverTransport: ViewerFailoverTransport = ViewerFailoverTransport(
        scope = scope,
        dispatcher = Dispatchers.IO,
        socketFactory = AndroidViewerSocketFactory(),
        fleet = FleetConfig.current,
        lanDiscovery = object : LanDiscovery {
            override fun currentEndpoints(): List<DiscoveredEndpoint> =
                _uiState.value.discoveredHosts.map { host ->
                    DiscoveredEndpoint(
                        host = host.hostAddress,
                        port = host.port,
                        hostId = host.serviceName,
                    )
                }
        },
        routePreference = RoutePreference.PRIMARY_FIRST,
        baseReconnectDelayMs = BASE_RECONNECT_DELAY_MS,
        maxReconnectDelayMs = MAX_RECONNECT_DELAY_MS,
        maxReconnectAttempts = Int.MAX_VALUE,
        connectTimeoutMs = CANDIDATE_CONNECT_TIMEOUT_MS.toInt(),
        heartbeatTimeoutMs = HEARTBEAT_LEASE_TIMEOUT_MS,
        clockMs = { System.currentTimeMillis() },
        shouldAutoReconnect = {
            (!userInitiatedDisconnect) &&
                _uiState.value.autoReconnectEnabled &&
                (currentTarget != null)
        },
        hostIdentityTokensProvider = { primary ->
            resolveHostIdentityTokens(primary.host, primary.port)
        },
        requireLanWhenCold = true,
        onBeforeCandidateAttempt = { candidate, attempt, index, total ->
            handleBeforeCandidateAttempt(candidate, attempt, index, total)
        },
        onCandidateAttemptFailed = { candidate, error ->
            handleCandidateAttemptFailed(candidate, error)
        },
        onConnectedCallback = { socket, endpoint, reconnectAnchor ->
            handleTransportConnected(socket, endpoint, reconnectAnchor)
        },
        onTransportDroppedCallback = { reason, willAutoReconnect ->
            handleTransportDroppedUi(reason, willAutoReconnect)
        },
        onReconnectDelayScheduled = { anchor, delayMs, attemptNumber ->
            val displaySec = ((delayMs + 999L) / 1_000L).coerceAtLeast(1L)
            _uiState.update {
                it.copy(
                    connectionStatus = ConnectionStatus.DISCONNECTED,
                    isReconnecting = true,
                    reconnectingNote = "Reconnecting to ${anchor.host}:${anchor.port} in ${displaySec}s (attempt #$attemptNumber)...",
                )
            }
        },
        onAllCandidatesFailedCallback = { _ ->
            _uiState.update {
                it.copy(
                    connectionStatus = ConnectionStatus.DISCONNECTED,
                    isReconnecting = false,
                    reconnectingNote = "",
                )
            }
            if (uiInForeground && !discoveryRunning) {
                startDiscovery()
            }
        },
        enableBackoffJitter = true,
    )

    var routePreference: RoutePreference
        get() = failoverTransport.routePreference
        set(value) {
            failoverTransport.routePreference = value
        }

    val connectionState: StateFlow<ViewerConnectionState>
        get() = failoverTransport.connectionState

    val activeEndpoint: ConnectionCandidate?
        get() = failoverTransport.activeEndpoint

    internal val candidateJob: Job?
        get() = failoverTransport.candidateJob

    internal val sessionJob: Job?
        get() = failoverTransport.sessionJob

    init {
        repeat(28) { waveformRing.addLast(0f) }
        scope.launch(Dispatchers.IO) {
            registerNetworkCallback()
            // 1. Hydrate lightweight prefs + saved hosts immediately without blocking the main thread
            //    and without clobbering an active widget/deep-link target already passed to connect().
            adaptiveMemory = adaptiveMemoryStore.load()
            val initial = buildInitialUiState()
            _uiState.update { current ->
                val hasExplicitTarget = current.hostIpInput.isNotBlank()
                current.copy(
                    hostIpInput = if (hasExplicitTarget) current.hostIpInput else initial.hostIpInput,
                    hostPortInput = if (hasExplicitTarget) current.hostPortInput else initial.hostPortInput,
                    pairingPinInput = current.pairingPinInput.ifBlank { initial.pairingPinInput },
                    savedHosts = initial.savedHosts,
                    autoReconnectEnabled = initial.autoReconnectEnabled,
                    autoSyncForensicEnabled = initial.autoSyncForensicEnabled,
                    enrolledSpeakers = initial.enrolledSpeakers,
                    detectedSessionSpeakers = initial.detectedSessionSpeakers,
                    transcriberConfig = initial.transcriberConfig,
                    adaptiveMemory = adaptiveMemory.snapshot(),
                    alertConfig = initial.alertConfig,
                    retentionDays = initial.retentionDays,
                )
            }
            // Backfill PIN if ACTION_WIDGET_LIVE_VIEW started connecting before savedHosts loaded.
            if (activePairingPin.isBlank()) {
                val target = currentTarget
                if (target != null) {
                    val savedPin = initial.savedHosts
                        .firstOrNull { (h, p) -> h == target.first && p == target.second }
                        ?.pairingPin?.trim().orEmpty()
                    if (savedPin.isNotEmpty()) {
                        activePairingPin = savedPin
                    }
                }
            }
            hydrateDriftObserverForActiveRoom()

            // 2. Yield briefly so first Compose frames & ACTION_WIDGET_LIVE_VIEW connect run
            //    uncontended before loading libsqlcipher.so + Android Keystore + DB keying.
            delay(300.milliseconds)

            // 3. Open encrypted FamilyDatabase ONCE asynchronously, then migrate & refresh UI.
            val repo = runCatching {
                val driver = FamilyDatabaseDriverFactory(appContext).createDriver()
                FamilyInteractionRepository(FamilyDatabase(driver)).also { created ->
                    created.onIdentityChanged = { scheduleSyncBroadcast() }
                    created.onTranscriptSaved = { tsMs, roomId, summary, transcript ->
                        saveTranscriptDigest(tsMs, roomId, summary, transcript)
                    }
                }
            }.onFailure { err ->
                Log.e(TAG, "Failed to initialize encrypted FamilyDatabase: ${err.message}", err)
            }.getOrNull()
            cachedFamilyRepo = repo
            familyRepoDeferred.complete(repo)

            if (repo != null) {
                adaptiveMemoryStore.migrateLegacyJsonIfNeeded(repo)
                refreshFamilyDirectory()
            }
        }
        scope.launch {
            delay(250.milliseconds)
            logNetworkDiagnostics()
        }
        startBackgroundAudioAnalysisWorker()
        startVideoDecodeWorker()
        startForensicChunkWorker()
        scope.launch(Dispatchers.IO) {
            scanLocalForensicCache()
        }
    }

    private fun hydrateDriftObserverForActiveRoom() {
        val baseline = adaptiveMemory.activeRoom().acousticBaselineDb
        if (baseline.isNotEmpty()) {
            ambientDriftObserver.seedBaseline(baseline)
        } else {
            ambientDriftObserver.reset()
        }
    }

    private fun publishAdaptiveMemoryState(status: String? = null) {
        val snap = adaptiveMemory.snapshot()
        _uiState.update { st ->
            st.copy(
                adaptiveMemory = snap,
                adaptiveMemoryStatus = status ?: st.adaptiveMemoryStatus,
            )
        }
    }

    /**
     * Dedicated background worker processing **Path A (raw untouched PCM)** on Galaxy S22 Ultra
     * for 3-band FFT ambient drift detection and Hysteresis VAD utterance gating so the socket
     * reader thread and Main thread never stall.
     */
    private fun startBackgroundAudioAnalysisWorker() {
        scope.launch(Dispatchers.Default) {
            for (rawSamples in audioAnalysisQueue) {
                val nowMs = System.currentTimeMillis()
                // Path A -> Rolling Pre/Post Ring Buffer + Offline Edge Acoustic Pre-Filter
                val completedClip = runCatching {
                    edgePrePostRing.push(rawSamples, rawSamples.size)
                }.getOrNull()
                if (completedClip != null) {
                    scope.launch(Dispatchers.IO) {
                        saveEdgeEventClip(completedClip)
                    }
                }
                val edgeEvent = runCatching {
                    edgeAcousticPreFilter.processFrame(rawSamples, rawSamples.size, nowMs)
                }.getOrNull()
                if (edgeEvent != null) {
                    val ev = edgeEvent
                    edgePrePostRing.beginCapture(ev)
                    presenceFusionEngine.updateAudio(
                        AudioPresenceObservation(
                            audioActive = true,
                            audioLevelDb = ev.peakDb,
                            speechActive = false,
                            sourceType = null,
                            edgeAcousticEvent = ev.kind,
                            timestampMs = ev.timestampMs,
                        ),
                    )
                    val title = "Edge Acoustic: ${ev.kind.label}"
                    val detail = "${ev.summary} (conf ${(ev.confidence * 100f).toInt()}%)"
                    _uiState.update { it.copy(latestEdgeAcousticSummary = "${ev.kind.label} • ${ev.peakDb.toInt()} dBFS") }
                    appendMonitorEvent(
                        WireMessage.MonitorEvent(
                            type = MonitorEventType.SOUND,
                            title = title,
                            detail = detail,
                            audioLevelDb = ev.peakDb,
                            timestampMs = ev.timestampMs,
                        ),
                    )
                    diagnosticRingBuffer.info("EdgeAcoustic", "$title: $detail", ev.timestampMs)
                    maybeFireAlert(
                        alertRuleEngine.evaluateAcousticEvent(
                            ev,
                            _uiState.value.alertConfig,
                            ev.timestampMs,
                        ),
                    )
                }

                // Path A -> 3-band FFT Ambient Drift Observer
                val driftEvents = runCatching {
                    ambientDriftObserver.processRawPcm(rawSamples, rawSamples.size, nowMs)
                }.getOrElse { emptyList() }
                if (driftEvents.isNotEmpty()) {
                    _uiState.update { st ->
                        st.copy(ambientDriftEvents = (driftEvents + st.ambientDriftEvents).take(40))
                    }
                    driftEvents.forEach { ev ->
                        val title = "Ambient Drift (${ev.band.label})"
                        val detail = "${ev.acousticClass.replace('_', ' ')} • +${"%.1f".format(ev.deltaDb)} dB (z=${"%.1f".format(ev.zScore)})"
                        appendMonitorEvent(
                            WireMessage.MonitorEvent(
                                type = MonitorEventType.SOUND,
                                title = title,
                                detail = detail,
                                audioLevelDb = ev.currentDb,
                                timestampMs = ev.timestampUtcMs,
                            ),
                        )
                        addLog(title, detail)
                        maybeFireAlert(
                            alertRuleEngine.evaluateAmbientDrift(
                                ev,
                                _uiState.value.alertConfig,
                                ev.timestampUtcMs,
                            ),
                        )
                    }
                }
                if (ambientDriftObserver.isCalibrated() && (nowMs - lastBaselineSavedMs) >= 12_000L) {
                    lastBaselineSavedMs = nowMs
                    val calibrated = ambientDriftObserver.calibratedBaselinesDb()
                    if (adaptiveMemory.updateActiveRoomBaseline(calibrated, nowMs)) {
                        adaptiveMemoryStore.scheduleDebouncedSave(adaptiveMemory)
                        publishAdaptiveMemoryState()
                    }
                }

                // Phase 2: named voice observations (always-on utterance pipeline).
                // Skip silently until async DB initialization finishes so audio processing never stalls.
                if (cachedFamilyRepo != null) {
                    runCatching {
                        val tracker = awaitVoiceObservationTracker()
                        val fusion = awaitFusionSessionLogger()
                        if (tracker != null && fusion != null) {
                            tracker.observeChunk(rawSamples, nowMs).forEach { obs ->
                                fusion.onVoiceObservation(obs).forEach { event ->
                                    if (event is FusionEvent.AudioVisualCorroborated) {
                                        emitAudioVisualEvent(event)
                                    }
                                }
                            }
                        }
                    }
                }

                // Path A -> Hysteresis VAD (computes Path B speech-boosted internally for ASR)
                if (_uiState.value.continuousTranscribe) {
                    val utterances = runCatching {
                        hysteresisVad.processRawPcm(rawSamples, rawSamples.size, nowMs)
                    }.getOrDefault(emptyList())
                    val prob = hysteresisVad.lastFrameProbability
                    val active = hysteresisVad.isSpeechActive
                    if (active != _uiState.value.vadSpeechActive || kotlin.math.abs(prob - _uiState.value.vadProbability) >= 0.08f) {
                        _uiState.update { it.copy(vadSpeechActive = active, vadProbability = prob) }
                    }
                    utterances.forEach { utt ->
                        // Gate before queueing so room noise can't evict a real pending utterance.
                        if (LiveCaptionGate.accepts(utt.rawPcmPathA, utt.sampleRate)) {
                            vadUtteranceQueue.trySend(utt)
                            _uiState.update { it.copy(captionQueueDepth = 1) }
                        }
                    }
                }
            }
        }
    }

    private fun saveEdgeEventClip(clip: com.shamim.remotemonitor.analysis.CapturedEventClip) {
        if (clip.pcmSamples.isEmpty()) return
        runCatching {
            edgeClipsDir.mkdirs()
            val wavBytes = AudioDsp.encodeMonoWav16k(
                samples = clip.pcmSamples,
                sampleRate = clip.sampleRate,
                applyAmbientEnhancement = false,
            )
            val safeKind = clip.event.kind.name.lowercase(Locale.US)
            val file = File(edgeClipsDir, "viewer_edge_${safeKind}_${clip.event.timestampMs}.wav")
            AtomicFileOps.writeBytesAtomically(file, wavBytes)
            // Keep at most 10 edge event clips to bound local storage.
            val existing = edgeClipsDir.listFiles()
                ?.filter { it.isFile && it.name.endsWith(".wav") }
                ?.sortedByDescending { it.lastModified() }
                .orEmpty()
            existing.drop(10).forEach { old -> runCatching { old.delete() } }
            diagnosticRingBuffer.info(
                "EdgeClip",
                "Saved ${file.name} (${clip.preRollMs}ms pre + ${clip.postRollMs}ms post)",
                System.currentTimeMillis(),
            )
        }
    }

    private fun buildInitialUiState(): ViewerUiState {
        val saved = savedHostStore.loadHosts()
        val first = saved.firstOrNull()
        return ViewerUiState(
            hostIpInput = first?.host.orEmpty(),
            hostPortInput = (first?.port ?: MonitorProtocol.DEFAULT_PORT).toString(),
            pairingPinInput = first?.pairingPin.orEmpty(),
            savedHosts = saved,
            autoReconnectEnabled = savedHostStore.isAutoReconnectEnabled(),
            autoSyncForensicEnabled = viewerPrefs.getBoolean(KEY_AUTO_SYNC_FORENSIC, true),
            enrolledSpeakers = multiTranscriber.getEnrolledVoiceprintNames(),
            detectedSessionSpeakers = multiTranscriber.getDetectedSessionSpeakerNames(),
            transcriberConfig = multiTranscriber.loadConfig(),
            adaptiveMemory = adaptiveMemory.snapshot(),
            alertConfig = loadAlertConfig(),
            retentionDays = viewerPrefs.getInt("retention_days", 30),
        )
    }

    // -------------------------------------------------------------------------
    // Background watchdog & bilingual push alerts
    // -------------------------------------------------------------------------

    private fun loadAlertConfig(): ViewerAlertConfig {
        val defaults = ViewerAlertConfig()
        // Each pref read is independently guarded: a corrupt prefs file (wrong value
        // type after an upgrade) throws ClassCastException per key, so one bad entry
        // must fall back to its default instead of crashing startup.
        val savedKeywords = runCatching { viewerPrefs.getStringSet(KEY_ALERT_KEYWORDS, null) }
            .getOrNull()
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.distinct()
        fun getFlag(key: String, fallback: Boolean): Boolean =
            runCatching { viewerPrefs.getBoolean(key, fallback) }.getOrDefault(fallback)
        return ViewerAlertConfig(
            watchdogEnabled = getFlag(KEY_WATCHDOG_ENABLED, defaults.watchdogEnabled),
            alertOnLivePerson = getFlag(KEY_ALERT_LIVE_PERSON, defaults.alertOnLivePerson),
            alertOnAmbientDrift = getFlag(KEY_ALERT_AMBIENT_DRIFT, defaults.alertOnAmbientDrift),
            alertOnLowHostBattery = getFlag(KEY_ALERT_LOW_BATTERY, defaults.alertOnLowHostBattery),
            keywords = savedKeywords ?: defaults.keywords,
            cooldownSeconds = runCatching { viewerPrefs.getInt(KEY_ALERT_COOLDOWN, defaults.cooldownSeconds) }
                .getOrDefault(defaults.cooldownSeconds)
                .coerceIn(MIN_ALERT_COOLDOWN_SEC, MAX_ALERT_COOLDOWN_SEC),
        )
    }

    private fun persistAlertConfig(config: ViewerAlertConfig) {
        viewerPrefs.edit {
            putBoolean(KEY_WATCHDOG_ENABLED, config.watchdogEnabled)
            putBoolean(KEY_ALERT_LIVE_PERSON, config.alertOnLivePerson)
            putBoolean(KEY_ALERT_AMBIENT_DRIFT, config.alertOnAmbientDrift)
            putBoolean(KEY_ALERT_LOW_BATTERY, config.alertOnLowHostBattery)
            putStringSet(KEY_ALERT_KEYWORDS, config.keywords.toSet())
            putInt(KEY_ALERT_COOLDOWN, config.cooldownSeconds)
        }
    }

    fun setWatchdogEnabled(enabled: Boolean) {
        val next = _uiState.value.alertConfig.copy(watchdogEnabled = enabled)
        persistAlertConfig(next)
        _uiState.update { it.copy(alertConfig = next, watchdogRunning = enabled) }
        if (enabled) {
            lastWatchdogLabel = currentHostLabel()
            ViewerWatchdogService.start(appContext, lastWatchdogLabel)
            addLog("Watchdog", "Background watchdog started (linked to $lastWatchdogLabel)")
        } else {
            ViewerWatchdogService.stop(appContext)
            alertRuleEngine.resetCooldowns()
            lastWatchdogLabel = ""
            addLog("Watchdog", "Background watchdog stopped")
        }
    }

    fun updateAlertConfig(config: ViewerAlertConfig) {
        val sanitized = config.copy(
            keywords = config.keywords.map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .take(MAX_ALERT_KEYWORDS),
            cooldownSeconds = config.cooldownSeconds
                .coerceIn(MIN_ALERT_COOLDOWN_SEC, MAX_ALERT_COOLDOWN_SEC),
        )
        persistAlertConfig(sanitized)
        _uiState.update { it.copy(alertConfig = sanitized) }
    }

    fun addAlertKeyword(keyword: String): Pair<Boolean, String> {
        val trimmed = keyword.trim()
        if (trimmed.isEmpty()) return false to "Keyword is empty"
        if (trimmed.length > MAX_ALERT_KEYWORD_CHARS) {
            return false to "Keyword too long (max $MAX_ALERT_KEYWORD_CHARS chars)"
        }
        val current = _uiState.value.alertConfig.keywords
        if (current.any { it.equals(trimmed, ignoreCase = true) }) {
            return false to "Keyword already watched"
        }
        if (current.size >= MAX_ALERT_KEYWORDS) {
            return false to "Keyword limit reached ($MAX_ALERT_KEYWORDS)"
        }
        updateAlertConfig(_uiState.value.alertConfig.copy(keywords = current + trimmed))
        return true to "Watching \"$trimmed\""
    }

    fun removeAlertKeyword(keyword: String): Pair<Boolean, String> {
        val current = _uiState.value.alertConfig.keywords
        val next = current.filterNot { it.equals(keyword.trim(), ignoreCase = true) }
        if (next.size == current.size) return false to "Keyword not found"
        updateAlertConfig(_uiState.value.alertConfig.copy(keywords = next))
        return true to "Removed \"$keyword\""
    }

    private fun currentHostLabel(): String {
        val state = _uiState.value
        val device = state.telemetry?.deviceName?.trim().orEmpty()
        if (device.isNotEmpty()) return device
        val address = state.connectedAddress.trim()
        if (address.isNotEmpty()) return address
        return currentTarget?.first ?: "Host"
    }

    private var lastWidgetSyncElapsedMs: Long = 0L

    fun syncQuickStatusWidget(force: Boolean = false) {
        val nowElapsed = SystemClock.elapsedRealtime()
        if (!force && (nowElapsed - lastWidgetSyncElapsedMs) < 10_000L) return
        lastWidgetSyncElapsedMs = nowElapsed
        val snapshot = _uiState.value
        scope.launch(Dispatchers.IO) {
            runCatching { QuickStatusWidgetUpdater.pushState(appContext, snapshot) }
        }
    }

    fun clearMonitorEvents() {
        _uiState.update { it.copy(monitorEvents = emptyList()) }
        addLog("Alerts", "Cleared motion & speech alert log")
        syncQuickStatusWidget(force = true)
    }

    fun snoozeAlertsForMinutes(minutes: Int) {
        val untilMs = System.currentTimeMillis() + (minutes.coerceAtLeast(1) * 60_000L)
        _uiState.update { it.copy(alertsSnoozedUntilMs = untilMs) }
        alertNotifier.cancelAll()
        addLog("Alerts", "Watchdog alerts snoozed for ${minutes}m")
    }

    fun forceLanFailover(): Pair<Boolean, String> {
        return false to "LAN failover and port 8766 are disabled. Use Tailscale IP port 8765."
    }

    private fun maybeFireAlert(trigger: AlertTrigger?) {
        if (trigger == null) return
        val snoozedUntil = _uiState.value.alertsSnoozedUntilMs
        if (snoozedUntil > System.currentTimeMillis()) {
            addLog("Alert Snoozed", "${trigger.title} suppressed during snooze")
            return
        }
        addLog("Alert (${trigger.category.name})", "${trigger.title} — ${trigger.body}".take(160))
        if ((!uiInForeground) ||
            trigger.category == AlertCategory.KEYWORD ||
            trigger.category == AlertCategory.LOW_BATTERY ||
            trigger.category == AlertCategory.ACOUSTIC_EVENT
        ) {
            alertNotifier.notify(trigger)
        }
    }

    private fun registerNetworkCallback() {
        val cm = appContext.getSystemService(ConnectivityManager::class.java)
            ?: return
        unregisterNetworkCallback()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                trackedNetworks.add(network)
                val caps = cm.getNetworkCapabilities(network)
                if (caps != null) trackedCapabilities[network] = caps
                val nowMs = System.currentTimeMillis()
                linkTransitionTracker.onTransportChanged(detectActiveTransportKind(), nowMs, "network available")?.let { ev ->
                    diagnosticRingBuffer.info("Link", ev.detail, nowMs)
                    updateLinkHealthSummary(nowMs)
                }
                failoverTransport.resetBackoff()
                val (targetHost, targetPort) = currentTarget ?: return
                if ((!userInitiatedDisconnect) &&
                    _uiState.value.autoReconnectEnabled &&
                    (_uiState.value.connectionStatus == ConnectionStatus.DISCONNECTED || failoverTransport.isReconnectPending())
                ) {
                    addLog("Network Restored", "Fast-path probing $targetHost:$targetPort...")
                    scheduleAutoReconnectWithDelay(delayOverrideMs = 0L)
                }
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                trackedNetworks.add(network)
                trackedCapabilities[network] = networkCapabilities
                val nowMs = System.currentTimeMillis()
                linkTransitionTracker.onTransportChanged(detectActiveTransportKind(), nowMs, "capabilities changed")?.let { ev ->
                    diagnosticRingBuffer.info("Link", ev.detail, nowMs)
                    updateLinkHealthSummary(nowMs)
                }
                val hasVpn = networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                if (hasVpn) {
                    failoverTransport.resetBackoff()
                    val (targetHost, targetPort) = currentTarget ?: return
                    if ((!userInitiatedDisconnect) &&
                        _uiState.value.autoReconnectEnabled &&
                        (_uiState.value.connectionStatus == ConnectionStatus.DISCONNECTED || failoverTransport.isReconnectPending())
                    ) {
                        scheduleAutoReconnectWithDelay(delayOverrideMs = 0L)
                    }
                }
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                trackedNetworks.add(network)
                trackedLinkProperties[network] = linkProperties
            }

            override fun onLost(network: Network) {
                trackedNetworks.remove(network)
                trackedCapabilities.remove(network)
                trackedLinkProperties.remove(network)
                runCatching { cm.bindProcessToNetwork(null) }
                val nowMs = System.currentTimeMillis()
                linkTransitionTracker.onTransportChanged(detectActiveTransportKind(), nowMs, "network lost")?.let { ev ->
                    diagnosticRingBuffer.warn("Link", ev.detail, nowMs)
                    updateLinkHealthSummary(nowMs)
                }
            }
        }
        val request = NetworkRequest.Builder()
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        runCatching {
            cm.registerNetworkCallback(request, cb)
            registeredNetworkCallback = cb
        }
    }

    fun unregisterNetworkCallback() {
        val cb = registeredNetworkCallback ?: return
        registeredNetworkCallback = null
        val cm = appContext.getSystemService(ConnectivityManager::class.java) ?: return
        runCatching { cm.unregisterNetworkCallback(cb) }.onFailure {
            Log.d(TAG, "Unregister network callback ignored: ${it.message}")
        }
    }

    private fun detectHasVpnCapability(): Boolean {
        val cm = appContext.getSystemService(ConnectivityManager::class.java) ?: return false
        val nets = snapshotKnownNetworks(cm)
        for (net in nets) {
            val caps = networkCapabilitiesFor(cm, net) ?: continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return true
        }
        return false
    }

    private fun detectActiveTransportKind(): TransportKind {
        val cm = appContext.getSystemService(ConnectivityManager::class.java)
            ?: return TransportKind.UNKNOWN
        val nets = snapshotKnownNetworks(cm)
        if (nets.isEmpty()) return TransportKind.OFFLINE
        var hasWifi = false
        var hasCell = false
        var hasEth = false
        var hasVpn = false
        for (net in nets) {
            val caps = networkCapabilitiesFor(cm, net) ?: continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) hasVpn = true
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) hasWifi = true
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) hasCell = true
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) hasEth = true
        }
        val targetIsTailscale = currentTarget?.first?.let { isTailscaleCgnatIp(it) } == true
        return when {
            (hasVpn || targetIsTailscale) && hasWifi -> TransportKind.TAILSCALE_WIFI
            (hasVpn || targetIsTailscale) && hasCell -> TransportKind.TAILSCALE_CELLULAR
            hasVpn || targetIsTailscale -> TransportKind.TAILSCALE_WIFI
            hasEth -> TransportKind.ETHERNET
            hasWifi -> TransportKind.WIFI
            hasCell -> TransportKind.CELLULAR
            else -> TransportKind.UNKNOWN
        }
    }

    private fun updateLinkHealthSummary(nowMs: Long = System.currentTimeMillis()) {
        val stats = heartbeatLeaseTracker.stats(nowMs)
        val linkState = linkTransitionTracker.currentState()
        val transport = linkTransitionTracker.currentTransport().takeIf { it != TransportKind.UNKNOWN }
            ?: detectActiveTransportKind()
        val secLabel = if (activeSecurityChannel != null) "AES-GCM" else "Plain"
        val rttPart = when {
            stats.lastRttMs != null && stats.p95RttMs != null ->
                "RTT ${stats.lastRttMs}ms (p95 ${stats.p95RttMs}ms)"
            stats.lastRttMs != null -> "RTT ${stats.lastRttMs}ms"
            else -> "RTT --"
        }
        val summary = "${linkState.label} • ${transport.label} • $rttPart • $secLabel"
        _uiState.update { it.copy(linkHealthSummary = summary) }
    }

    private fun snapshotKnownNetworks(cm: ConnectivityManager): List<Network> {
        val networks = LinkedHashSet<Network>(trackedNetworks)
        cm.activeNetwork?.let { networks.add(it) }
        return networks.toList()
    }

    private fun networkCapabilitiesFor(cm: ConnectivityManager, network: Network): NetworkCapabilities? =
        trackedCapabilities[network] ?: cm.getNetworkCapabilities(network)

    private fun linkPropertiesFor(cm: ConnectivityManager, network: Network): LinkProperties? =
        trackedLinkProperties[network] ?: cm.getLinkProperties(network)

    private fun logNetworkDiagnostics() {
        val ifaces = runCatching { FrameSocket.getLocalInterfaceIps() }.getOrDefault(emptyList())
            .joinToString { (interfaceName, ipAddress) -> "$interfaceName=$ipAddress" }
            .ifBlank { "none" }
        Log.i(TAG, "Viewer local interfaces: $ifaces")

        val cm = appContext.getSystemService(ConnectivityManager::class.java)
            ?: return
        val active = cm.activeNetwork
        Log.i(TAG, "Active network: $active")
        for (net in snapshotKnownNetworks(cm)) {
            val caps = networkCapabilitiesFor(cm, net)
            val lp = linkPropertiesFor(cm, net)
            val transports = buildList {
                if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) add("WIFI")
                if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true) add("CELL")
                if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) add("VPN")
                if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true) add("ETH")
            }.joinToString("+").ifBlank { "OTHER" }
            val addrs = lp?.linkAddresses?.joinToString().orEmpty()
            Log.i(TAG, "Network $net [$transports] iface=${lp?.interfaceName} addrs=[$addrs]")
        }
    }

    private fun findTailscaleVpnNetwork(): Network? {
        val cm = appContext.getSystemService(ConnectivityManager::class.java)
            ?: return null
        val vpnNetworks = snapshotKnownNetworks(cm).filter { net ->
            networkCapabilitiesFor(cm, net)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        }
        return vpnNetworks.firstOrNull { net ->
            val lp = linkPropertiesFor(cm, net)
            val ifaceName = lp?.interfaceName?.lowercase().orEmpty()
            val hasCgnatIp = lp?.linkAddresses?.any { linkAddr ->
                val addr = linkAddr.address
                (addr is Inet4Address) && isTailscaleCgnatIp(addr.hostAddress.orEmpty())
            } == true
            hasCgnatIp || ifaceName.contains("tailscale")
        }
    }

    private fun findWifiNetwork(): Network? {
        val cm = appContext.getSystemService(ConnectivityManager::class.java)
            ?: return null
        return snapshotKnownNetworks(cm).firstOrNull { net ->
            val caps = networkCapabilitiesFor(cm, net)
            (caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) &&
                (!caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN))
        }
    }

    private fun isTailscaleCgnatIp(host: String): Boolean =
        AddressClassifier.classify(host) == AddressClass.TAILSCALE

    private fun isPrivateLanIp(host: String): Boolean =
        AddressClassifier.classify(host) == AddressClass.LAN

    private fun publishDiscoveredHosts() {
        val sorted = discoveredMap.values.sortedWith(
            compareBy(DiscoveredHost::serviceName, DiscoveredHost::hostAddress),
        )
        _uiState.update { it.copy(discoveredHosts = sorted) }
    }

    fun setUiForeground(inForeground: Boolean) {
        uiInForeground = inForeground
        if (inForeground) {
            // Backgrounding unregisters this; without re-registering there is no network-restored fast path.
            registerNetworkCallback()
            resumeAutoReconnectIfIdle()
            if (_uiState.value.alertConfig.watchdogEnabled && !_uiState.value.watchdogRunning) {
                lastWatchdogLabel = currentHostLabel()
                _uiState.update { it.copy(watchdogRunning = true) }
                ViewerWatchdogService.start(appContext, lastWatchdogLabel)
            }
            if ((_uiState.value.connectionStatus == ConnectionStatus.DISCONNECTED) && (!discoveryRunning)) {
                startDiscovery()
            }
        } else {
            stopDiscovery()
            // Unregister the ConnectivityManager.NetworkCallback on backgrounding so the
            // callback (which holds a reference to this ViewerClient singleton) is not
            // leaked while the app is backgrounded. Re-registered on next foreground via
            // registerNetworkCallback()'s internal unregister-then-register guard.
            unregisterNetworkCallback()
            lastVideoFrameReceivedMs = 0L
            _isActivelyStreaming.value = false
            if (!_uiState.value.audioRecording && _uiState.value.connectionStatus != ConnectionStatus.CONNECTED) {
                ViewerWatchdogService.stop(appContext)
            }
        }
    }

    /**
     * After a process restart there is no currentTarget, and nothing else dials the saved host,
     * so the app would sit on "Host unavailable" with Auto-Reconnect on.
     */
    private fun resumeAutoReconnectIfIdle() {
        val state = _uiState.value
        if (userInitiatedDisconnect || !state.autoReconnectEnabled) return
        if (state.connectionStatus != ConnectionStatus.DISCONNECTED || failoverTransport.isReconnectPending()) return
        val target = currentTarget
        if (target != null) {
            scheduleAutoReconnectWithDelay(delayOverrideMs = 0L)
        } else {
            val saved = state.savedHosts.firstOrNull() ?: return
            connect(saved.host, saved.port)
        }
    }

    fun startDiscovery() {
        discoveryRunning = true
        discoveredMap.clear()
        publishDiscoveredHosts()
    }

    fun stopDiscovery() {
        discoveryRunning = false
    }

    fun updateHostIp(value: String) {
        _uiState.update { it.copy(hostIpInput = value) }
    }

    fun updateHostPort(value: String) {
        _uiState.update { it.copy(hostPortInput = value.filter { ch -> ch.isDigit() }) }
    }

    fun updatePairingPin(value: String) {
        _uiState.update { it.copy(pairingPinInput = value.filter { ch -> ch.isDigit() }.take(12)) }
    }

    fun removeSavedHost(host: String, port: Int) {
        val updated = savedHostStore.removeHost(host, port)
        _uiState.update { it.copy(savedHosts = updated) }
    }

    fun setAutoReconnect(enabled: Boolean) {
        savedHostStore.setAutoReconnectEnabled(enabled)
        _uiState.update { it.copy(autoReconnectEnabled = enabled) }
        if (!enabled) cancelAutoReconnect()
    }

    fun cancelAutoReconnect() {
        failoverTransport.cancelPendingReconnect()
        val wasConnected = _uiState.value.connectionStatus == ConnectionStatus.CONNECTED
        if (!wasConnected) {
            closeActiveSessionResourcesOnly()
        }
        _uiState.update { state ->
            state.copy(
                connectionStatus = if (state.connectionStatus == ConnectionStatus.CONNECTED) {
                    ConnectionStatus.CONNECTED
                } else {
                    ConnectionStatus.DISCONNECTED
                },
                isReconnecting = false,
                reconnectingNote = "",
            )
        }
    }

    /** Shut down the ViewerClient cleanly: unregister network callbacks, cancel all jobs, close the socket. */
    fun shutdown() {
        userInitiatedDisconnect = true
        activeSessionId = sessionSeq.incrementAndGet()
        failoverTransport.disconnect()
        unregisterNetworkCallback()
        stopDiscovery()
        heartbeatJob?.cancel()
        heartbeatJob = null
        continuousTranscribeJob?.cancel()
        continuousTranscribeJob = null
        ccWatchdogJob?.cancel()
        ccWatchdogJob = null
        handoffGraceJob?.cancel()
        handoffGraceJob = null
        closeActiveSessionResourcesOnly()
        scope.cancel()
    }

    fun rotateCameraQuarterTurn() {
        _uiState.update { it.copy(cameraRotationDeg = (it.cameraRotationDeg + 90) % 360) }
    }

    fun setHudLayerVisibility(visibility: HudLayerVisibility) {
        val updated = _uiState.value.unifiedHudState.copy(hudLayerVisibility = visibility)
        _uiState.update { it.copy(unifiedHudState = updated) }
    }

    fun setHudPaused(paused: Boolean) {
        val updated = _uiState.value.unifiedHudState.copy(isPaused = paused)
        _uiState.update { it.copy(unifiedHudState = updated) }
    }

    fun setAudioSpeakerMuted(muted: Boolean) {
        audioPlayer.speakerMuted = muted
        _uiState.update { it.copy(audioSpeakerMuted = muted) }
    }

    fun setAudioBoostMode(mode: AmbientBoostMode) {
        audioPlayer.boostMode = mode
        _uiState.update { it.copy(audioBoostMode = mode) }
    }

    fun setAudioCompressorEnabled(enabled: Boolean) {
        audioPlayer.compressorEnabled = enabled
        _uiState.update { it.copy(audioCompressorEnabled = enabled) }
    }

    fun setAudioHumFilterEnabled(enabled: Boolean) {
        audioPlayer.humFilterEnabled = enabled
        _uiState.update { it.copy(audioHumFilterEnabled = enabled) }
    }

    fun toggleHostAmbientMic() {
        val streaming = _uiState.value.telemetry?.audioStreaming == true
        if (streaming) {
            sendCommand(CommandAction.STOP_AUDIO, "")
        } else {
            setAudioSpeakerMuted(muted = false)
            sendCommand(CommandAction.START_AUDIO, "")
        }
    }

    suspend fun saveRecentAudioClip(seconds: Int = 15): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val pcm = audioPlayer.getRecentSamples(seconds)
        val result = MotionAndAudioExport.saveWavClip(appContext, pcm, prefix = "ambient_${seconds}s")
        addLog("Audio Clip", result.second, isError = !result.first)
        result
    }

    suspend fun toggleAudioRecording(): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        if (!_uiState.value.audioRecording) {
            audioPlayer.startRecording()
            _uiState.update { it.copy(audioRecording = true, audioRecordingSec = 0) }
            addLog("Audio Recorder", "Recording live ambient WAV...")
            true to "Started recording ambient audio"
        } else {
            val samples = audioPlayer.stopRecordingAndDrain()
            _uiState.update { it.copy(audioRecording = false, audioRecordingSec = 0) }
            val result = MotionAndAudioExport.saveWavClip(appContext, samples, prefix = "recording")
            addLog("Audio Recorder", result.second, isError = !result.first)
            result
        }
    }

    private fun updateTranscriberConfig(transform: (TranscriberConfig) -> TranscriberConfig) {
        val updated = transform(_uiState.value.transcriberConfig)
        multiTranscriber.saveConfig(updated)
        _uiState.update { it.copy(transcriberConfig = updated) }
    }

    fun setCombineMode(mode: TranscriptionCombineMode) {
        updateTranscriberConfig { it.copy(combineMode = mode) }
    }

    fun setPrimaryProvider(id: TranscriberProviderId) {
        updateTranscriberConfig { cfg ->
            val current = cfg.provider(id)
            cfg.copy(
                primaryProvider = id,
                providers = cfg.providers + (id to current.copy(enabled = true)),
            )
        }
    }

    fun toggleProviderChip(id: TranscriberProviderId) {
        updateTranscriberConfig { cfg ->
            val current = cfg.provider(id)
            if (cfg.combineMode == TranscriptionCombineMode.SINGLE) {
                // In Single mode, tapping a provider chip switches directly to it
                cfg.copy(
                    primaryProvider = id,
                    providers = cfg.providers + (id to current.copy(enabled = true)),
                )
            } else {
                val nowEnabled = !current.enabled
                val nextProviders = cfg.providers + (id to current.copy(enabled = nowEnabled))
                val nextPrimary = if (nowEnabled && (!cfg.provider(cfg.primaryProvider).enabled)) {
                    id
                } else {
                    cfg.primaryProvider
                }
                cfg.copy(
                    primaryProvider = nextPrimary,
                    providers = nextProviders,
                )
            }
        }
    }

    fun setFusionJudge(pref: FusionJudgePreference) {
        updateTranscriberConfig { it.copy(fusionJudge = pref) }
    }

    fun setTranscriptLanguageMode(mode: TranscriptLanguageMode) {
        updateTranscriberConfig { it.copy(languageMode = mode) }
    }

    fun setTranscriptClipSeconds(seconds: Int) {
        updateTranscriberConfig { it.copy(clipSeconds = seconds.coerceIn(6, 20)) }
    }

    fun setTranscriptVadTrim(enabled: Boolean) {
        updateTranscriberConfig { it.copy(vadTrimEnabled = enabled) }
    }

    fun setTranscriptContextCarryover(enabled: Boolean) {
        if (!enabled) multiTranscriber.clearContextHistory()
        updateTranscriberConfig { it.copy(contextCarryoverEnabled = enabled) }
    }

    /**
     * Records a user correction (original ASR text → corrected text) into the local
     * Room database on the host device for on-device learning.
     */
    suspend fun recordTranscriptCorrection(
        originalText: String,
        correctedText: String,
        sourceRecordId: Long? = null
    ) {
        multiTranscriber.recordCorrection(originalText, correctedText, sourceRecordId)
        addLog(
            "Transcript correction learned",
            "original='$originalText' → corrected='$correctedText'"
        )
    }

    /**
     * Returns the top Bengali vocabulary terms learned from user corrections,
     * suitable for display in the transcription settings UI.
     */
    suspend fun getLearnedBengaliVocabulary(limit: Int = 40): List<String> {
        return multiTranscriber.adaptationEngine.getLearnedBengaliVocabulary(limit)
    }

    /**
     * Returns the count of stored user corrections (for UI telemetry).
     */
    suspend fun getCorrectionCount(): Int = multiTranscriber.adaptationEngine.correctionCount()

    /**
     * Runs the on-device LiteRT corrector on a transcript (fall-soft to original).
     */
    suspend fun correctTranscriptLocally(text: String): String {
        return multiTranscriber.adaptationEngine.correctLocally(text)
    }

    fun updateProviderApiKey(id: TranscriberProviderId, apiKey: String) {
        updateTranscriberConfig { cfg ->
            val cur = cfg.provider(id)
            val autoEnable = cur.enabled || (apiKey.isNotBlank() && cur.apiKey.isBlank())
            cfg.copy(providers = cfg.providers + (id to cur.copy(apiKey = apiKey, enabled = autoEnable)))
        }
    }

    fun updateProviderBaseUrl(id: TranscriberProviderId, baseUrl: String) {
        updateTranscriberConfig { cfg ->
            val cur = cfg.provider(id)
            cfg.copy(providers = cfg.providers + (id to cur.copy(baseUrl = baseUrl)))
        }
    }

    fun updateProviderModel(id: TranscriberProviderId, model: String) {
        updateTranscriberConfig { cfg ->
            val cur = cfg.provider(id)
            cfg.copy(providers = cfg.providers + (id to cur.copy(model = model)))
        }
    }

    fun updateProviderTransport(id: TranscriberProviderId, transport: OpenAiAudioTransport) {
        updateTranscriberConfig { cfg ->
            val cur = cfg.provider(id)
            cfg.copy(providers = cfg.providers + (id to cur.copy(transport = transport)))
        }
    }

    fun setProviderEnabled(id: TranscriberProviderId, enabled: Boolean) {
        updateTranscriberConfig { cfg ->
            val cur = cfg.provider(id)
            cfg.copy(providers = cfg.providers + (id to cur.copy(enabled = enabled)))
        }
    }

    suspend fun testTranscriberProvider(id: TranscriberProviderId): Pair<Boolean, String> {
        _uiState.update { it.copy(testingProvider = id) }
        return try {
            val result = multiTranscriber.testProvider(_uiState.value.transcriberConfig, id)
            _uiState.update { state ->
                state.copy(providerTestStatuses = state.providerTestStatuses + (id to result.second))
            }
            addLog("Test ${id.shortLabel}", result.second, isError = !result.first)
            result
        } finally {
            _uiState.update { it.copy(testingProvider = null) }
        }
    }

    suspend fun transcribeRecentAudio(seconds: Int = _uiState.value.transcriberConfig.clipSeconds): Pair<Boolean, String> {
        val pcm = audioPlayer.getRecentSamples(seconds)
        if (pcm.isEmpty()) {
            return false to "Start Ambient Mic first to buffer audio"
        }
        return transcribePcmWindow(
            pcm = pcm,
            windowSeconds = seconds,
            suppressShortBufferError = false,
        )
    }

    private suspend fun transcribePcmWindow(
        pcm: ShortArray,
        windowSeconds: Int,
        suppressShortBufferError: Boolean,
        vadPeakProb: Float? = null,
        rawPathASamples: ShortArray? = null,
        onAcquired: () -> Unit = {},
        liveCaption: Boolean = false,
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        if (!transcribeInFlight.compareAndSet(false, true)) {
            return@withContext false to "Transcription already in progress"
        }
        onAcquired()
        try {
            val transcriberConfig = _uiState.value.transcriberConfig
            if (pcm.size < (MonitorProtocol.AUDIO_SAMPLE_RATE / 2)) {
                return@withContext if (suppressShortBufferError) {
                    true to "Buffering ambient audio..."
                } else {
                    false to "Not enough ambient audio buffered yet"
                }
            }
            _uiState.update { it.copy(isTranscribing = true) }
            val preState = _uiState.value
            val preNowMs = System.currentTimeMillis()
            val proximityEstimate = AudioProximityClassifier.classify(
                rawSamplesPathA = rawPathASamples ?: pcm,
                sampleRate = MonitorProtocol.AUDIO_SAMPLE_RATE,
            )
            val preMotionFresh =
                latestMotionSummary != null && (preNowMs - latestMotionSummaryMs) in 0L..12_000L
            val preSubjectResting = preMotionFresh &&
                    PostureHeuristic.isSummarySubjectRestingOrLayingDown(latestMotionSummary)
            val steadyCricketsActive =
                ambientDriftObserver.isSteadyCricketBackgroundActive() || proximityEstimate.cricketsDetected
            val adaptiveHints = buildLiveTranscriptionContextHints(
                baseHints = adaptiveMemory.buildAdaptiveContextHints(),
                telemetry = preState.telemetry,
                familyMembers = preState.familyMembers,
                liveFaceTracks = preState.liveFaceTracks,
                latestMotionSummary = latestMotionSummary,
                lastMotionTimestampMs = latestMotionSummaryMs,
                ambientDriftEvents = preState.ambientDriftEvents,
                nowMs = preNowMs,
                steadyCricketsActive = steadyCricketsActive,
                subjectRestingOrLayingDown = preSubjectResting,
            )
            val vocabularyKeywords = adaptiveMemory.getVocabularyEntries()
                .map { it.term.trim() }
                .filter { it.isNotBlank() }
                .distinct()
                .take(25)
            val res = multiTranscriber.transcribePcm(
                // Live CC: one provider's answer at a time (primary first, next only on error).
                config = if (liveCaption) {
                    transcriberConfig.copy(combineMode = TranscriptionCombineMode.FAILOVER)
                } else {
                    transcriberConfig
                },
                allowLanguageFailover = !liveCaption,
                pcmSamples = pcm,
                vadPeakProb = vadPeakProb,
                rawPathASamples = rawPathASamples,
                adaptiveHints = adaptiveHints,
                vocabularyKeywords = vocabularyKeywords,
                onSpeakerCentroidAdapted = {
                    adaptiveMemory.recordSpeakerRefinement()
                    adaptiveMemoryStore.scheduleDebouncedSave(adaptiveMemory)
                    publishAdaptiveMemoryState()
                },
            )
            val acousticSuffix =
                if (res.acousticNotes.isNotBlank()) "\n\n[Acoustic environment: ${res.acousticNotes}]" else ""
            if (res.ok) {
                if (res.isNoSpeech || res.finalText.contains("[NO_SPEECH]", ignoreCase = true)) {
                    val note = if (res.acousticNotes.isNotBlank()) {
                        "(No speech detected in last ${windowSeconds}s — acoustic: ${res.acousticNotes})"
                    } else {
                        "(No speech detected in last ${windowSeconds}s)"
                    }
                    _uiState.update {
                        it.copy(
                            latestTranscript = note,
                            lastTranscriptionResult = res,
                            unifiedHudState = multimodalCorrelator.updateAudio(captionSnippet = note, nowMs = System.currentTimeMillis()),
                        )
                    }
                    true to res.summary.ifBlank { "No speech detected in clip" }
                } else {
                    val nowMs = System.currentTimeMillis()
                    val db = AudioDsp.computeSpeechBandRmsDb(
                        pcm,
                        pcm.size,
                        MonitorProtocol.AUDIO_SAMPLE_RATE
                    )
                    val motionFreshNow =
                        latestMotionSummary != null && (nowMs - latestMotionSummaryMs) in 0L..12_000L
                    val subjectRestingNow = (motionFreshNow &&
                            PostureHeuristic.isSummarySubjectRestingOrLayingDown(latestMotionSummary)) ||
                            preSubjectResting
                    val rawStructured = res.structuredEvent
                    val corroboration = if (rawStructured != null) {
                        adaptiveMemory.corroborateEvent(
                            sourceType = rawStructured.sourceType,
                            baseConfidence = rawStructured.confidence,
                            audioTimestampMs = nowMs,
                            latestMotionSummary = latestMotionSummary,
                            lastMotionTimestampMs = latestMotionSummaryMs,
                            speechProximity = proximityEstimate.proximity,
                            visiblePersonRestingOrLayingDown = subjectRestingNow,
                        )
                    } else {
                        null
                    }
                    val currentSnapshot = _uiState.value
                    val isFrontCamera = isFrontCameraActive(currentSnapshot.telemetry)
                    val visibleFaceLabels = collectVisibleFaceLabels(
                        liveFaceTracks = currentSnapshot.liveFaceTracks,
                        latestMotionSummary = latestMotionSummary,
                        lastMotionTimestampMs = latestMotionSummaryMs,
                        nowMs = nowMs,
                    )
                    val structured = if (rawStructured != null) {
                        val spatialSpeaker = resolveSpatialSpeakerLabel(
                            baseSpeaker = rawStructured.speaker,
                            sourceType = rawStructured.sourceType,
                            levelDb = db,
                            corroboratedVisual = corroboration?.corroborated == true,
                            isFrontCamera = isFrontCamera,
                            visibleFaceLabels = visibleFaceLabels,
                            speechProximity = proximityEstimate.proximity,
                            frontCameraSubjectResting = subjectRestingNow,
                        )
                        rawStructured.copy(
                            speaker = spatialSpeaker,
                            confidence = corroboration?.adjustedConfidence
                                ?: rawStructured.confidence,
                        )
                    } else {
                        null
                    }
                    if (corroboration?.corroborated == true) {
                        adaptiveMemoryStore.scheduleDebouncedSave(adaptiveMemory)
                    }
                    val sourcePrefix = when {
                        corroboration?.downgradedToAmbientMedia == true -> "[Ambient Media] "
                        structured?.sourceType == AudioSourceType.TV_MEDIA -> "[TV/Media] "
                        structured?.sourceType == AudioSourceType.LIVE_PERSON -> "[${structured.speaker}] "
                        else -> ""
                    }
                    val baseTitleTag = if (res.providerResults.size > 1) {
                        "${sourcePrefix}${res.modeUsed.label} (${res.agreementPercent}%)"
                    } else {
                        "${sourcePrefix}${res.judgeLabel.ifBlank { res.modeUsed.label }} (${windowSeconds}s)"
                    }
                    val titleTag = if (corroboration != null && corroboration.tag.isNotBlank()) {
                        "$baseTitleTag • ${corroboration.tag}"
                    } else {
                        baseTitleTag
                    }
                    val ev = WireMessage.MonitorEvent(
                        type = MonitorEventType.SPEECH,
                        title = titleTag,
                        detail = res.finalText,
                        audioLevelDb = db,
                        timestampMs = nowMs,
                    )
                    appendMonitorEvent(ev)
                    val activeRoomId = adaptiveMemory.activeRoom().roomId
                    val resolvedRoomSource = if (corroboration?.downgradedToAmbientMedia == true) {
                        "${proximityEstimate.proximity.wireValue}:${AudioSourceType.TV_MEDIA.wireValue}"
                    } else {
                        "${proximityEstimate.proximity.wireValue}:${structured?.sourceType?.wireValue ?: AudioSourceType.LIVE_PERSON.wireValue}"
                    }
                    val successPR = res.providerResults.firstOrNull { it.ok && !it.isNoSpeech }
                        ?: res.providerResults.firstOrNull { it.ok }
                    val providerSummary = when {
                        res.judgeLabel.isNotBlank() && res.providerResults.count { it.ok } > 1 ->
                            "${res.modeUsed.label} (${res.judgeLabel})"
                        successPR != null && successPR.model.isNotBlank() ->
                            "${successPR.provider.shortLabel} (${successPR.model})"
                        successPR != null -> successPR.provider.shortLabel
                        else -> res.modeUsed.label
                    }

                    saveTranscriptDigest(
                        tsMs = nowMs,
                        roomId = activeRoomId,
                        summary = res.summary.ifBlank { res.finalText.take(120) },
                        transcript = res.finalText,
                        qualityFlag = res.qualityFlag,
                        avgDbfs = db,
                        roomSource = resolvedRoomSource,
                        speaker = structured?.speaker?.takeIf { it.isNotBlank() },
                        provider = providerSummary,
                        latencyMs = res.totalLatencyMs.takeIf { it > 0L },
                        agreementPct = res.agreementPercent,
                        confidence = structured?.confidence,
                        corroborated = corroboration?.corroborated,
                        corroborationTag = corroboration?.tag?.takeIf { it.isNotBlank() },
                        acousticNotes = res.acousticNotes.takeIf { it.isNotBlank() },
                        isDirectAsrWrite = true,
                    )
                    // Index spoken transcript in FamilyDatabase FTS5 so Family tab search returns hits.
                    awaitFusionSessionLogger()?.recordSpokenTranscript(
                        transcriptText = res.finalText,
                        roomId = activeRoomId,
                        timestampMs = nowMs,
                    )
                    // Grow vocabulary from spoken Bengali so the next cycle spells it exactly.
                    val learnedTerms = adaptiveMemory.learnVocabularyFromTranscript(res.finalText, nowMs)
                    if (learnedTerms.isNotEmpty()) {
                        adaptiveMemoryStore.scheduleDebouncedSave(adaptiveMemory)
                    }
                    _uiState.update { state ->
                        val nextLog: List<StructuredTranscriptEvent> = if (structured != null) {
                            (listOf(structured) + state.structuredTranscriptLog).take(60)
                        } else {
                            state.structuredTranscriptLog
                        }
                        state.copy(
                            latestTranscript = res.finalText + acousticSuffix,
                            latestStructuredTranscript = structured ?: state.latestStructuredTranscript,
                            structuredTranscriptLog = nextLog,
                            enrolledSpeakers = multiTranscriber.getEnrolledVoiceprintNames(),
                            detectedSessionSpeakers = multiTranscriber.getDetectedSessionSpeakerNames(),
                            adaptiveMemory = adaptiveMemory.snapshot(),
                            lastTranscriptionResult = res,
                              unifiedHudState = multimodalCorrelator.updateAudio(levelDb = db, vadActive = true, activeSpeaker = structured?.speaker, captionSnippet = res.finalText, nowMs = nowMs),
                        )
                    }
                    addLog("Transcript (${res.summary})", "$sourcePrefix${res.finalText}".take(120))
                    presenceFusionEngine.updateAudio(
                        AudioPresenceObservation(
                            audioActive = true,
                            audioLevelDb = db,
                            speechActive = true,
                            sourceType = structured?.sourceType,
                            edgeAcousticEvent = null,
                            timestampMs = nowMs,
                        ),
                    )
                    var firedTranscriptAlert = false
                    if (structured != null) {
                        val trigger = alertRuleEngine.evaluateTranscript(
                            structured,
                            _uiState.value.alertConfig,
                            nowMs,
                        )
                        if (trigger != null) {
                            firedTranscriptAlert = true
                            maybeFireAlert(trigger)
                        }
                    }
                    if (!firedTranscriptAlert) {
                        val urgentHits = EdgeAcousticPreFilter.matchUrgentKeywords(
                            text = res.finalText,
                            customKeywords = _uiState.value.alertConfig.keywords,
                        )
                        val firstUrgent = urgentHits.firstOrNull { it.isBuiltInEmergency }
                        if (firstUrgent != null) {
                            val emergencyTrigger = AlertTrigger(
                                category = AlertCategory.KEYWORD,
                                title = "Urgent keyword: \"${firstUrgent.keyword}\"",
                                body = firstUrgent.matchedSnippet,
                                timestampMs = nowMs,
                            )
                            maybeFireAlert(emergencyTrigger)
                        }
                    }
                    true to res.summary.ifBlank { "Transcribed last ${windowSeconds}s" }
                }
            } else {
                // Quarantine failed speech clip with diagnostic context for offline inspection.
                runCatching {
                    val wavBytes = AudioDsp.encodeMonoWav16k(
                        samples = rawPathASamples ?: pcm,
                        sampleRate = MonitorProtocol.AUDIO_SAMPLE_RATE,
                        applyAmbientEnhancement = false,
                    )
                    AtomicFileOps.quarantine(
                        baseDir = appContext.filesDir,
                        artifactPrefix = "failed_transcript",
                        reason = res.error.ifBlank { res.summary }.ifBlank { "Transcription failed" },
                        diagnosticDetail = "mode=${res.modeUsed.name}, windowSec=$windowSeconds, vadPeakProb=$vadPeakProb, summary=${res.summary}, error=${res.error}",
                        rawBytes = wavBytes,
                        rawExtension = "wav",
                    )
                }
                _uiState.update {
                    it.copy(
                        latestTranscript = "(No transcription: ${res.error.ifBlank { res.summary }})",
                        lastTranscriptionResult = res,
                        unifiedHudState = multimodalCorrelator.updateAudio(captionSnippet = res.error, nowMs = System.currentTimeMillis()),
                    )
                }
                addLog("Transcriber", res.error, isError = true)
                false to res.error
            }
        } finally {
            transcribeInFlight.set(false)
            _uiState.update { it.copy(isTranscribing = false) }
        }
    }

    fun setContinuousTranscribe(enabled: Boolean) {
        continuousTranscribeJob?.cancel()
        continuousTranscribeJob = null
        ccWatchdogJob?.cancel()
        ccWatchdogJob = null
        hysteresisVad.reset()
        while (vadUtteranceQueue.tryReceive().isSuccess) {
            // drain stale queued utterances
        }
        _uiState.update { it.copy(captionQueueDepth = 0) }
        // Reset breaker state when toggling so a prior outage doesn't persist across sessions.
        ccBreakerState = CcBreakerState.CLOSED
        ccOpenUntilMs = 0L
        ccConsecutiveFailures = 0
        ccLastCaptionElapsedMs = 0L
        _uiState.update {
            it.copy(
                continuousTranscribe = enabled,
                vadSpeechActive = false,
                vadProbability = 0f,
            )
        }
        if (!enabled) return

        continuousTranscribeJob = scope.launch {
            // Utterance-gated transcription driven by HysteresisSpeechVad (0.32 start / 0.18 end,
            // 250ms min speech, 1200ms min silence, 400ms pre/post pad, 30s max utterance).
            // Never permanently stops: failures open a 3-phase circuit breaker that auto-probes
            // on cooldown instead of disabling captions.
            for (utterance in vadUtteranceQueue) {
                if (!isActive || !_uiState.value.continuousTranscribe) break
                _uiState.update { it.copy(captionQueueDepth = 0) }
                if (LiveCaptionGate.isStale(utterance.endUtcMs, System.currentTimeMillis())) continue
                // A manual "Now" run holding the lock is not a provider failure; skip this one.
                if (transcribeInFlight.get()) continue

                val now = SystemClock.elapsedRealtime()

                // 3-phase circuit breaker: OPEN pauses retries until cooldown, HALF_OPEN allows
                // one probe utterance, CLOSED transcribes normally.
                when (ccBreakerState) {
                    CcBreakerState.OPEN -> {
                        if (now < ccOpenUntilMs) {
                            delay(1_000L)
                            continue
                        }
                        ccBreakerState = CcBreakerState.HALF_OPEN
                    }
                    CcBreakerState.HALF_OPEN -> {
                        // This utterance is the probe; tentatively close the breaker.
                        ccBreakerState = CcBreakerState.CLOSED
                    }
                    CcBreakerState.CLOSED -> Unit
                }

                // Auto-start the host mic when captions are on but the host isn't streaming audio,
                // so captions don't stall waiting for audio that was never requested.
                val state = _uiState.value
                if (state.connectionStatus == ConnectionStatus.CONNECTED &&
                    state.telemetry?.audioStreaming != true) {
                    sendCommand(CommandAction.START_AUDIO, "", logSend = false, silentAck = true)
                }

                val canRun = state.run {
                    connectionStatus == ConnectionStatus.CONNECTED &&
                        telemetry?.audioStreaming == true &&
                        transcriberConfig.hasAnyReadyProvider()
                }
                if (!canRun) {
                    // Don't drop the utterance — back off briefly and re-check on the next cycle.
                    delay(800L)
                    continue
                }

                val windowSec = utterance.durationSeconds.toInt().coerceAtLeast(1)
                val (ok, detail) = transcribePcmWindow(
                    pcm = utterance.rawPcmPathA,
                    windowSeconds = windowSec,
                    suppressShortBufferError = true,
                    vadPeakProb = utterance.vadPeakProb,
                    rawPathASamples = utterance.rawPcmPathA,
                    liveCaption = true,
                )
                if (ok) {
                    ccConsecutiveFailures = 0
                    ccBreakerState = CcBreakerState.CLOSED
                    ccOpenUntilMs = 0L
                    ccLastCaptionElapsedMs = now
                } else {
                    ccConsecutiveFailures++
                    if (ccConsecutiveFailures >= CC_CIRCUIT_THRESHOLD) {
                        ccBreakerState = CcBreakerState.OPEN
                        val exponent = (ccConsecutiveFailures - CC_CIRCUIT_THRESHOLD).coerceAtMost(3)
                        val cooldownMs = (CC_BASE_COOLDOWN_MS * (1L shl exponent)).coerceAtMost(CC_MAX_COOLDOWN_MS)
                        ccOpenUntilMs = now + cooldownMs
                        addLog("CC Circuit Breaker",
                            "Opened for ${cooldownMs / 1000}s after $ccConsecutiveFailures consecutive failures: $detail",
                            isError = true,
                        )
                    } else {
                        addLog("Transcriber", "Utterance failed ($ccConsecutiveFailures/$CC_CIRCUIT_THRESHOLD): $detail")
                    }
                }
            }
        }

        // Stale-captions watchdog & active-line TTL pruning: if no new caption appears for ~12s,
        // prune/expire stale caption lines so old text does not sit frozen over newer segments.
        ccWatchdogJob = scope.launch {
            while (isActive && _uiState.value.continuousTranscribe) {
                delay(3_000L)
                if (!isActive || !_uiState.value.continuousTranscribe) break
                val st = _uiState.value
                val now = SystemClock.elapsedRealtime()
                if (ccLastCaptionElapsedMs > 0L && (now - ccLastCaptionElapsedMs > 12_000L)) {
                    if (st.latestTranscript.isNotBlank() && !st.latestTranscript.startsWith("(No transcription")) {
                        _uiState.update { it.copy(latestTranscript = "") }
                    }
                }
            }
        }
    }

    /**
     * Convenience entry point for Fullscreen Camera live captions:
     * ensures the Host ambient microphone is streaming and starts continuous AI transcription.
     */
    fun setLiveCaptionsEnabled(enabled: Boolean): Boolean {
        if (!enabled) {
            setContinuousTranscribe(enabled = false)
            return true
        }
        return _uiState.value.run {
            if (!transcriberConfig.hasAnyReadyProvider()) {
                return false
            }
            if ((connectionStatus == ConnectionStatus.CONNECTED) &&
                (telemetry?.audioStreaming != true)
            ) {
                sendCommand(CommandAction.START_AUDIO, "")
            }
            if (!continuousTranscribe) {
                setContinuousTranscribe(enabled = true)
            }
            true
        }
    }

    fun addBookmark(note: String = "") {
        val telemetry = _uiState.value.telemetry
        val audioLevelDb = _uiState.value.audioLevelDb
        val detail = note.trim().ifBlank {
            val dbStr = if (telemetry?.audioStreaming == true) {
                "Mic ${audioLevelDb.toInt()} dBFS"
            } else {
                "Manual checkpoint"
            }
            val motionStr = if ((telemetry != null) && telemetry.motionDetected) {
                " • Motion ${telemetry.motionScore}%"
            } else {
                ""
            }
            "$dbStr$motionStr"
        }
        val ev = WireMessage.MonitorEvent(
            type = MonitorEventType.BOOKMARK,
            title = "Bookmark",
            detail = detail,
            audioLevelDb = audioLevelDb,
            motionScore = telemetry?.motionScore ?: 0f,
            timestampMs = System.currentTimeMillis(),
        )
        appendMonitorEvent(ev)
        addLog("Bookmark", detail)
    }

    suspend fun exportSessionReport(): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val result = _uiState.value.run {
            val hostName = telemetry?.deviceName?.ifBlank { "Host" } ?: "Host"
            MotionAndAudioExport.exportSessionReport(
                context = appContext,
                hostName = hostName,
                hostAddress = connectedAddress,
                events = monitorEvents,
                logs = logs,
                structuredTranscripts = structuredTranscriptLog,
                ambientDriftEvents = ambientDriftEvents,
            )
        }
        addLog("Export Report", result.second, isError = !result.first)
        result
    }

    fun buildDiagnosticSnapshot(nowMs: Long = System.currentTimeMillis()): DiagnosticSnapshot {
        val st = _uiState.value
        val tel = st.telemetry
        val rttStats = heartbeatLeaseTracker.stats(nowMs)
        val secChannel = activeSecurityChannel
        val securitySummary = if (secChannel != null) {
            "AES-256-GCM active (accepted=${secChannel.framesAccepted}, replayRejected=${secChannel.replayRejections}, totalRejected=${securityRejections.get()})"
        } else {
            "Plain framing (rejected=${securityRejections.get()})"
        }
        val transport = linkTransitionTracker.currentTransport().takeIf { it != TransportKind.UNKNOWN }
            ?: detectActiveTransportKind()
        return DiagnosticSnapshot(
            role = "Viewer",
            generatedAtUtcMs = nowMs,
            connectionSummary = "${st.connectionStatus.label} (${st.connectedAddress.ifBlank { "none" }}), link=${linkTransitionTracker.currentState().label}, handoffs=${linkTransitionTracker.handoffCount()}, trueDrops=${linkTransitionTracker.trueDisconnectCount()}",
            transportSummary = "${transport.label} (host=${tel?.networkType ?: "unknown"})",
            codecAndStreamSummary = "cam=${st.cameraCodecLabel} ${"%.1f".format(Locale.US, st.cameraFps)}fps (${st.cameraFrameKb}KB), screen=${"%.1f".format(Locale.US, st.screenFps)}fps, audioPkts=${st.audioPacketsReceived}",
            adaptiveSummary = st.linkHealthSummary.ifBlank { "Pending RTT probe" },
            thermalAndBatterySummary = if (tel != null) {
                "Host battery=${tel.batteryPercent}% (charging=${tel.isCharging}), temp=${"%.1f".format(Locale.US, tel.batteryTempC)}C"
            } else {
                "Host telemetry unavailable"
            },
            backpressureSummary = "audioLevel=${st.audioLevelDb.toInt()}dBFS, vad=${st.vadSpeechActive}, watchdog=${st.watchdogRunning}",
            presenceAndAcousticSummary = "edge=${st.latestEdgeAcousticSummary.ifBlank { "none" }}, preRollSamples=${edgePrePostRing.bufferedSamples}, driftEvents=${st.ambientDriftEvents.size}",
            securitySummary = securitySummary,
            rttStats = rttStats,
            watchdogRecoveries = watchdogRecoveries.get(),
            recentLogs = diagnosticRingBuffer.snapshot(120),
        )
    }

    suspend fun exportDiagnosticsBundle(): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val beforeHostReportMs = latestHostDiagnosticReceivedMs
        if (_uiState.value.connectionStatus == ConnectionStatus.CONNECTED && sessionAuthenticated) {
            sendCommand(CommandAction.REQUEST_DIAGNOSTICS, "", logSend = false, silentAck = true)
            val deadline = System.currentTimeMillis() + 1_200L
            while (System.currentTimeMillis() < deadline && latestHostDiagnosticReceivedMs <= beforeHostReportMs) {
                delay(60.milliseconds)
            }
        }
        val nowMs = System.currentTimeMillis()
        val snapshot = buildDiagnosticSnapshot(nowMs)
        val hostName = _uiState.value.telemetry?.deviceName?.ifBlank { "Host" } ?: "Host"
        val hostJson = latestHostDiagnosticJson
        val result = MotionAndAudioExport.exportDiagnosticBundle(
            context = appContext,
            hostName = hostName,
            viewerSnapshot = snapshot,
            hostSnapshotJson = hostJson,
        )
        diagnosticRingBuffer.info("Diagnostics", result.second, nowMs)
        _uiState.update { it.copy(diagnosticsStatus = result.second) }
        addLog("Diagnostics", result.second, isError = !result.first)
        result
    }

    // ------------------------------------------------------------------
    // Multi-address connection resilience
    // ------------------------------------------------------------------

    private fun telemetryMatchesTargetHost(
        telemetry: WireMessage.TelemetrySnapshot?,
        host: String,
    ): Boolean {
        val trimmed = host.trim()
        if (trimmed.isEmpty()) return false
        if (failoverTransport.latestTelemetryAddressesSnapshot().any { it == trimmed }) return true
        if (telemetry == null) return false
        if (telemetry.ipAddress.trim() == trimmed) return true
        return parseCandidateAddresses(telemetry.allAddresses).any { it == trimmed }
    }

    private fun resolveHostIdentityTokens(host: String, port: Int): List<String> {
        val state = _uiState.value
        val trimmed = host.trim()
        val telemetry = state.telemetry
        val savedLabel = state.savedHosts
            .firstOrNull { it.host.trim() == trimmed && it.port == port }
            ?.label
            ?.trim()
            .orEmpty()
        return buildList {
            telemetry?.model?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it) }
            telemetry?.deviceName?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it) }
            savedLabel.takeIf { it.isNotEmpty() }?.let { add(it) }
        }
    }

    /**
     * Pure explicit `(host, port)` candidate ranking delegated to [failoverTransport].
     * Never reads mutable UI target fields (`hostIpInput`/`currentTarget`).
     */
    fun rankCandidates(
        host: String,
        port: Int,
        telemetryAllAddresses: List<String> = emptyList(),
        preference: RoutePreference = routePreference,
    ): List<ConnectionCandidate> = failoverTransport.rankCandidates(
        host = host,
        port = port,
        telemetryAllAddresses = telemetryAllAddresses,
        preference = preference,
    )

    /**
     * Atomically updates cached `telemetry.allAddresses` for subsequent live reconnects
     * and refreshes heartbeat liveness.
     */
    fun onTelemetryUpdate(allAddresses: List<String>) {
        failoverTransport.onTelemetryUpdate(allAddresses)
        heartbeatLeaseTracker.onInboundActivity(System.currentTimeMillis())
    }

    /**
     * Refreshes heartbeat liveness when keepalive or inbound frames arrive.
     */
    fun onHeartbeatReceived() {
        failoverTransport.onHeartbeatReceived()
        heartbeatLeaseTracker.onInboundActivity(System.currentTimeMillis())
    }

    fun connect(host: String, port: Int, pairingPin: String? = null) {
        val trimmedHost = host.trim()
        if (trimmedHost.isBlank() || (port !in (1..65535))) {
            addLog("Connection", "Enter a valid host IP and port (1-65535)", isError = true)
            return
        }
        val state = _uiState.value
        val resolvedPin = pairingPin?.trim()
            ?: state.savedHosts.firstOrNull { (savedHost, savedPort) ->
                failoverTransport.isSameHostAlias(savedHost, trimmedHost) && (savedPort == port)
            }?.pairingPin
                ?.takeIf { it.isNotBlank() }
            ?: state.pairingPinInput.trim()
        val previousTarget = currentTarget
        val isSameHost = (previousTarget != null && failoverTransport.isSameHostAlias(previousTarget.first, trimmedHost) && previousTarget.second == port) ||
            telemetryMatchesTargetHost(state.telemetry, trimmedHost)

        activePairingPin = AuthHandshake.normalizePin(resolvedPin)
        userInitiatedDisconnect = false
        activeSessionId = sessionSeq.incrementAndGet()
        closeActiveSessionResourcesOnly()
        resetSessionMediaState(preserveActiveSession = false)

        // Explicitly record the user-selected primary target once; background candidate
        // cycling must never clobber currentTarget or hostIpInput/hostPortInput.
        currentTarget = trimmedHost to port
        _uiState.update {
            it.copy(
                hostIpInput = trimmedHost,
                hostPortInput = port.toString(),
                pairingPinInput = resolvedPin,
                reconnectingNote = "",
            )
        }

        val initialTelemetry = if (isSameHost) {
            buildList {
                addAll(failoverTransport.latestTelemetryAddressesSnapshot())
                state.telemetry?.let { snap ->
                    addAll(parseCandidateAddresses(snap.allAddresses.ifBlank { snap.ipAddress }))
                }
            }.distinct()
        } else {
            emptyList()
        }

        failoverTransport.connect(
            host = trimmedHost,
            port = port,
            telemetryAllAddresses = initialTelemetry,
            preference = routePreference,
            isSameHostHint = isSameHost,
        )
    }

    private fun resetSessionMediaState(preserveActiveSession: Boolean) {
        if (!preserveActiveSession) {
            audioPlayer.stopAndReset()
            multiTranscriber.clearContextHistory()
            hydrateDriftObserverForActiveRoom()
            hysteresisVad.reset()
            edgeAcousticPreFilter.reset()
            edgePrePostRing.clear()
            presenceFusionEngine.reset()
            lastCameraJpeg = null
            lastScreenJpeg = null
        } else {
            audioPlayer.stopPlayback()
        }
        synchronized(fpsLock) {
            cameraTimestamps.clear()
            screenTimestamps.clear()
        }
        pendingCommandTimes.clear()
        silentPingIds.clear()
        lastRttUpdatedMs = 0L
        lastProbePingSentMs = 0L
        lastLinkHintSentMs = 0L
        lastLinkHintRttMs = 0L
    }

    private fun handleBeforeCandidateAttempt(
        candidate: ConnectionCandidate,
        attempt: Int,
        candidateIndex: Int,
        totalCandidates: Int,
    ) {
        sessionAuthenticated = false
        appliedInitialAutoStart = false
        runCatching { activeSecurityChannel?.close() }
        activeSecurityChannel = null
        securePeerEstablished = false
        lastAuthNonce = ""
        handoffGraceJob?.cancel()
        handoffGraceJob = null
        heartbeatJob?.cancel()
        heartbeatJob = null
        output = null
        loggedFirstTelemetry = false
        recordedHostLabelForSession = false

        val preserveActiveSession = _uiState.value.hasActiveSession
        if (preserveActiveSession) {
            audioPlayer.stopPlayback()
        }
        synchronized(fpsLock) {
            cameraTimestamps.clear()
            screenTimestamps.clear()
        }
        pendingCommandTimes.clear()
        silentPingIds.clear()
        lastRttUpdatedMs = 0L
        lastProbePingSentMs = 0L
        lastLinkHintSentMs = 0L
        lastLinkHintRttMs = 0L

        _uiState.update { state ->
            state.copy(
                connectionStatus = ConnectionStatus.CONNECTING,
                connectedAddress = "${candidate.host}:${candidate.port}",
                isReconnecting = preserveActiveSession || totalCandidates > 1 || attempt > 1,
                hasActiveSession = preserveActiveSession && state.hasActiveSession,
                reconnectingNote = if (preserveActiveSession) state.reconnectingNote else "",
                lastTelemetryReceivedMs = if (preserveActiveSession) state.lastTelemetryReceivedMs else 0L,
                lastPingMs = null,
                cameraFrame = if (preserveActiveSession) state.cameraFrame else null,
                screenFrame = if (preserveActiveSession) state.screenFrame else null,
                cameraFrameCount = if (preserveActiveSession) state.cameraFrameCount else 0L,
                screenFrameCount = if (preserveActiveSession) state.screenFrameCount else 0L,
                cameraFps = 0f,
                screenFps = 0f,
                cameraFrameKb = if (preserveActiveSession) state.cameraFrameKb else 0,
                screenFrameKb = if (preserveActiveSession) state.screenFrameKb else 0,
                audioLevelDb = AudioDsp.SILENCE_DB,
                audioPacketsReceived = if (preserveActiveSession) state.audioPacketsReceived else 0L,
                audioRecording = preserveActiveSession && state.audioRecording,
                audioRecordingSec = if (preserveActiveSession) state.audioRecordingSec else 0,
            )
        }
        if (totalCandidates > 1) {
            addLog("Connection", "Trying ${candidate.source} -> ${candidate.host}:${candidate.port} ($candidateIndex/$totalCandidates)")
        } else {
            addLog("Connecting", "${candidate.host}:${candidate.port}")
        }
    }

    private fun handleCandidateAttemptFailed(candidate: ConnectionCandidate, error: Throwable) {
        if (userInitiatedDisconnect) return
        val detail = when (error) {
            is SocketTimeoutException ->
                "Connect timed out after ${(CANDIDATE_CONNECT_TIMEOUT_MS / 1000L).coerceAtLeast(1L)}s (Host unreachable or slow VPN)"
            else ->
                "${error.javaClass.simpleName}: ${error.message ?: "unreachable"}"
        }
        addLog("Disconnected", "Connection failed to ${candidate.host}:${candidate.port} ($detail)", isError = true)
    }

    private fun handleTransportConnected(
        socket: ClientSocket,
        endpoint: ConnectionCandidate,
        reconnectAnchor: ConnectionCandidate,
    ) {
        val androidSocket = socket as? AndroidClientSocket ?: return
        output = androidSocket.output
        val connectedAtMs = System.currentTimeMillis()
        handoffGraceJob?.cancel()
        handoffGraceJob = null
        heartbeatLeaseTracker.onConnected(connectedAtMs)
        val linkEv = linkTransitionTracker.onSocketConnected(detectActiveTransportKind(), connectedAtMs)
        diagnosticRingBuffer.info("Link", linkEv.detail, connectedAtMs)

        stopDiscovery()

        val targetForSave = currentTarget ?: (reconnectAnchor.host to reconnectAnchor.port)
        val updatedSaved = savedHostStore.recordHost(
            host = targetForSave.first,
            port = targetForSave.second,
            pairingPin = activePairingPin,
        )
        val realTimeState = resolveRealTimeTransportState(
            connectionStatus = ConnectionStatus.CONNECTED,
            activeEndpointHost = endpoint.host,
            hasVpn = detectHasVpnCapability(),
        )
        _uiState.update {
            it.copy(
                connectionStatus = ConnectionStatus.CONNECTED,
                connectedAddress = "${endpoint.host}:${endpoint.port}",
                realTimeTransportState = realTimeState,
                activePeerIp = endpoint.host,
                savedHosts = updatedSaved,
                isReconnecting = false,
                hasActiveSession = true,
                reconnectingNote = "",
            )
        }
        updateLinkHealthSummary(connectedAtMs)
        val noteSuffix = androidSocket.vpnNote?.let { " ($it)" }.orEmpty()
        addLog(
            "Connected",
            "Linked to ${endpoint.host}:${endpoint.port} via ${androidSocket.rawSocket.localAddress?.hostAddress}$noteSuffix",
        )
        startHeartbeatLoop(androidSocket.sessionId, androidSocket.output, androidSocket)
    }

    private fun refuseUnencryptedSession(sessionId: Long) {
        securityRejections.incrementAndGet()
        userInitiatedDisconnect = true
        handleDisconnect(
            sessionId,
            "Host did not establish an encrypted session. Check the pairing PIN and update KonnectedHost.",
            isError = true,
        )
    }

    private suspend fun dispatchInboundWireFrame(
        sessionId: Long,
        out: DataOutputStream,
        frame: WireFrame,
    ) {
        if (activeSessionId != sessionId) return
        val (type, payload) = frame
        if (type != FrameType.SECURE_ENVELOPE &&
            !PayloadSecurityPolicy.allowsPlainFrame(type, securePeerEstablished)
        ) {
            securityRejections.incrementAndGet()
            diagnosticRingBuffer.warn(
                "Security",
                "Rejected plaintext sensitive $type frame after SEC_V1 negotiation",
                System.currentTimeMillis(),
            )
            return
        }
        if (type != FrameType.SECURE_ENVELOPE && type != FrameType.HEARTBEAT) {
            val message = if (type == FrameType.MESSAGE) {
                runCatching { WireCodec.decodeMessage(payload) }.getOrNull()
            } else {
                null
            }
            if (!PayloadSecurityPolicy.isHandshakeMessage(message)) {
                refuseUnencryptedSession(sessionId)
                return
            }
        }
        onHeartbeatReceived()
        when (type) {
            FrameType.MESSAGE -> handleWireMessage(sessionId, out, payload)
            FrameType.CAMERA_JPEG -> enqueueCameraJpegNonBlocking(payload)
            FrameType.CAMERA_H264 -> enqueueCameraH264NonBlocking(payload)
            FrameType.SCREEN_JPEG -> enqueueScreenJpegNonBlocking(payload)
            FrameType.AUDIO_PCM -> handleAudioFrame(payload)
            FrameType.FORENSIC_CHUNK -> enqueueForensicChunkNonBlocking(payload)
            FrameType.HEARTBEAT -> Unit
            FrameType.SECURE_ENVELOPE -> {
                val decrypted = activeSecurityChannel?.open(payload)
                if (decrypted == null) {
                    securityRejections.incrementAndGet()
                    diagnosticRingBuffer.warn(
                        "Security",
                        "Rejected invalid/replayed SECURE_ENVELOPE from host",
                        System.currentTimeMillis(),
                    )
                } else {
                    securePeerEstablished = true
                    when (decrypted.innerFrameType) {
                        FrameType.MESSAGE -> handleWireMessage(sessionId, out, decrypted.payload)
                        FrameType.FORENSIC_CHUNK -> enqueueForensicChunkNonBlocking(decrypted.payload)
                        FrameType.CAMERA_JPEG -> enqueueCameraJpegNonBlocking(decrypted.payload)
                        FrameType.CAMERA_H264 -> enqueueCameraH264NonBlocking(decrypted.payload)
                        FrameType.SCREEN_JPEG -> enqueueScreenJpegNonBlocking(decrypted.payload)
                        FrameType.AUDIO_PCM -> handleAudioFrame(decrypted.payload)
                        FrameType.HEARTBEAT,
                        FrameType.SECURE_ENVELOPE,
                        -> Unit
                    }
                }
            }
        }
    }

    private inner class AndroidClientSocket(
        val rawSocket: Socket,
        val input: DataInputStream,
        val output: DataOutputStream,
        val vpnNote: String?,
        val sessionId: Long,
    ) : ClientSocket {
        override val isClosed: Boolean
            get() = rawSocket.isClosed

        override suspend fun readFrame(): ByteArray? = withContext(Dispatchers.IO) {
            val frame = FrameSocket.readFrame(input) ?: return@withContext null
            dispatchInboundWireFrame(sessionId, output, frame)
            EMPTY_BYTES
        }

        override fun close() {
            runCatching { rawSocket.close() }
        }
    }

    private inner class AndroidViewerSocketFactory : SocketFactory {
        override suspend fun open(candidate: ConnectionCandidate, timeoutMs: Int): ClientSocket =
            withContext(Dispatchers.IO) {
                val mySessionId = sessionSeq.incrementAndGet()
                activeSessionId = mySessionId
                val (rawSock, vpnNote) = connectSocketWithFallback(
                    sessionId = mySessionId,
                    host = candidate.host,
                    port = candidate.port,
                    connectTimeoutMs = timeoutMs,
                )
                try {
                    currentCoroutineContext().ensureActive()
                    rawSock.tcpNoDelay = true
                    rawSock.keepAlive = true
                    rawSock.soTimeout = READ_TIMEOUT_MS
                    val input = DataInputStream(BufferedInputStream(rawSock.getInputStream()))
                    val out = DataOutputStream(BufferedOutputStream(rawSock.getOutputStream()))
                    AndroidClientSocket(
                        rawSocket = rawSock,
                        input = input,
                        output = out,
                        vpnNote = vpnNote,
                        sessionId = mySessionId,
                    )
                } catch (t: Throwable) {
                    runCatching { rawSock.close() }
                    throw t
                }
            }
    }

    private fun handleAudioFrame(payload: ByteArray) {
        val db = audioPlayer.enqueuePcmBytes(payload)
        // Dispatch untouched Path A PCM16 samples to background FFT drift + Hysteresis VAD worker
        val rawPathA = AudioDsp.pcm16LeBytesToShorts(payload)
        if (rawPathA.isNotEmpty()) {
            audioAnalysisQueue.trySend(rawPathA)
        }
        val now = SystemClock.elapsedRealtime()
        if ((now - lastAudioUiUpdateMs) >= 80L) {
            lastAudioUiUpdateMs = now
            val bar = AudioDsp.dbToMeterFraction(db)
            synchronized(waveformRing) {
                if (waveformRing.size >= 28) waveformRing.removeFirst()
                waveformRing.addLast(bar)
            }
            val waveCopy = synchronized(waveformRing) { waveformRing.toList() }
            val recSec = if (_uiState.value.audioRecording) audioPlayer.currentRecordingSeconds() else 0
            _uiState.update { state ->
                state.copy(
                    audioLevelDb = db,
                    audioWaveform = waveCopy,
                    audioPacketsReceived = state.audioPacketsReceived + 1,
                    audioRecordingSec = recSec,
                      unifiedHudState = multimodalCorrelator.updateAudio(levelDb = db, nowMs = System.currentTimeMillis()),
                )
            }
        } else {
            _uiState.update { it.copy(audioPacketsReceived = it.audioPacketsReceived + 1) }
        }
    }

    private fun startHeartbeatLoop(sessionId: Long, out: DataOutputStream, socket: ClientSocket) {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch(Dispatchers.IO) {
            while (isActive && (activeSessionId == sessionId)) {
                delay(HEARTBEAT_INTERVAL)
                if (activeSessionId != sessionId) break
                try {
                    val now = System.currentTimeMillis()
                    if (heartbeatLeaseTracker.checkLeaseExpired(now)) {
                        watchdogRecoveries.incrementAndGet()
                        diagnosticRingBuffer.warn(
                            "Watchdog",
                            "Heartbeat lease expired (${HEARTBEAT_LEASE_TIMEOUT_MS / 1000}s without host reply); reconnecting",
                            now,
                        )
                        failoverTransport.reportTransportFailure(
                            droppedSocket = socket,
                            reason = "Heartbeat lease expired (no host reply for ${HEARTBEAT_LEASE_TIMEOUT_MS / 1000}s)",
                        )
                        break
                    }
                    writeMutex.withLock {
                        FrameSocket.writeFrame(out, FrameType.HEARTBEAT, EMPTY_BYTES)
                    }
                    if (sessionAuthenticated && _uiState.value.connectionStatus == ConnectionStatus.CONNECTED) {
                        val rttDeferred = (_uiState.value.lastPingMs ?: 0L) > FORENSIC_AUTO_SYNC_MAX_PING_MS
                        val probeIntervalMs = if (rttDeferred) {
                            RTT_PROBE_DEFERRED_INTERVAL_MS
                        } else {
                            RTT_PROBE_NORMAL_INTERVAL_MS
                        }
                        if ((now - lastRttUpdatedMs >= probeIntervalMs) &&
                            (now - lastProbePingSentMs >= probeIntervalMs)
                        ) {
                            lastProbePingSentMs = now
                            heartbeatLeaseTracker.onProbeSent(now)
                            sendCommand(CommandAction.PING, "", logSend = false, silentAck = true)
                        }
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    if (activeSessionId == sessionId) {
                        failoverTransport.reportTransportFailure(
                            droppedSocket = socket,
                            reason = "Heartbeat failed: ${e.message ?: "socket closed"}",
                        )
                    }
                    break
                }
            }
        }
    }

    private suspend fun openRawSocketCancellable(
        host: String,
        port: Int,
        timeoutMs: Int,
        isStillValid: () -> Boolean,
        createSocket: () -> Socket = { Socket() },
    ): Socket {
        currentCoroutineContext().ensureActive()
        if (!isStillValid()) {
            throw CancellationException("Connection attempt superseded before socket creation")
        }
        return suspendCancellableCoroutine { cont ->
            val rawSocket = createSocket().apply {
                // Disable Nagle's algorithm: small control/heartbeat packets send immediately
                // instead of waiting for ACK or more data — critical for low-latency control
                // over a 280ms RTT Tailscale path.
                setTcpNoDelay(true)
                // Larger socket buffers improve H.264 video / PCM audio streaming throughput
                // over a high-latency VPN path (bandwidth-delay product).
                try { setSendBufferSize(256 * 1024) } catch (_: Exception) {}
                try { setReceiveBufferSize(256 * 1024) } catch (_: Exception) {}
                // Aggressive keepalive: detect dead peers faster so reconnect kicks in sooner.
                try { setSoLinger(true, 0) } catch (_: Exception) {}
                try { setSoTimeout(timeoutMs.coerceAtLeast(1)) } catch (_: Exception) {}
            }
            cont.invokeOnCancellation {
                runCatching { rawSocket.close() }
            }
            try {
                if (!isStillValid()) {
                    runCatching { rawSocket.close() }
                    if (cont.isActive) {
                        cont.resumeWithException(CancellationException("Connection attempt superseded before connect"))
                    }
                    return@suspendCancellableCoroutine
                }
                rawSocket.connect(InetSocketAddress(host, port), timeoutMs.coerceAtLeast(1))
                if (cont.isActive && isStillValid()) {
                    cont.resume(rawSocket)
                } else {
                    runCatching { rawSocket.close() }
                    if (cont.isActive) {
                        cont.resumeWithException(CancellationException("Connection attempt superseded after connect"))
                    }
                }
            } catch (t: Throwable) {
                runCatching { rawSocket.close() }
                if (cont.isActive) {
                    cont.resumeWithException(t)
                }
            }
        }
    }

    private suspend fun connectSocketWithFallback(
        sessionId: Long,
        host: String,
        port: Int,
        connectTimeoutMs: Int = CONNECT_TIMEOUT_MS,
    ): Pair<Socket, String?> {
        val totalBudgetMs = connectTimeoutMs.coerceAtLeast(1_000)
        val deadlineNs = System.nanoTime() + (totalBudgetMs.toLong() * 1_000_000L)
        fun isSessionValid(): Boolean = activeSessionId == sessionId && !userInitiatedDisconnect
        fun remainingBudgetMs(): Int = ((deadlineNs - System.nanoTime()) / 1_000_000L).toInt()

        if (isTailscaleCgnatIp(host)) {
            val vpnNet = findTailscaleVpnNetwork()
            if (vpnNet != null) {
                Log.i(TAG, "Binding socket to Tailscale VPN network $vpnNet for $host")
                val vpnBudgetMs = (totalBudgetMs / 2).coerceIn(800, 1_500)
                return try {
                    val sock = openRawSocketCancellable(
                        host = host,
                        port = port,
                        timeoutMs = vpnBudgetMs,
                        isStillValid = ::isSessionValid,
                        createSocket = { vpnNet.socketFactory.createSocket() },
                    )
                    sock to null
                } catch (ce: CancellationException) {
                    throw ce
                } catch (connectErr: Exception) {
                    if (!isSessionValid()) throw CancellationException("Session $sessionId superseded")
                    val isEnoNet = connectErr.message?.contains("ENONET", ignoreCase = true) == true ||
                        connectErr.message?.contains("Binding socket to network", ignoreCase = true) == true
                    if (isEnoNet) {
                        runCatching {
                            val cm = appContext.getSystemService(ConnectivityManager::class.java)
                            cm?.bindProcessToNetwork(null)
                        }
                    }
                    val fallbackBudgetMs = remainingBudgetMs().coerceAtLeast(1_000)
                    val note = when {
                        isEnoNet -> "Stale VPN netId cleared (ENONET fallback)."
                        connectErr.message?.contains("EPERM", ignoreCase = true) == true ->
                            "VPN excluded this app (EPERM). In Tailscale -> App Split Tunneling, allow RemoteMonitor Viewer."
                        else -> "VPN socket fallback used."
                    }
                    Log.w(TAG, "VPN socket connect failed (${connectErr.message}); falling back to default socket routing (${fallbackBudgetMs}ms budget)")
                    try {
                        val fallback = openRawSocketCancellable(
                            host = host,
                            port = port,
                            timeoutMs = fallbackBudgetMs,
                            isStillValid = ::isSessionValid,
                        )
                        fallback to note
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Exception) {
                        if (isEnoNet) {
                            try {
                                val lastResort = openRawSocketCancellable(
                                    host = host,
                                    port = port,
                                    timeoutMs = fallbackBudgetMs,
                                    isStillValid = ::isSessionValid,
                                )
                                return lastResort to "ENONET self-healed via default route."
                            } catch (_: Exception) {}
                        }
                        throw connectErr
                    }
                }
            } else {
                Log.i(TAG, "No Tailscale VPN network interface found for $host; using default socket routing")
                runCatching {
                    val cm = appContext.getSystemService(ConnectivityManager::class.java)
                    cm?.bindProcessToNetwork(null)
                }
                val sock = openRawSocketCancellable(
                    host = host,
                    port = port,
                    timeoutMs = totalBudgetMs,
                    isStillValid = ::isSessionValid,
                )
                return sock to null
            }
        }

        return try {
            val defaultSock = openRawSocketCancellable(
                host = host,
                port = port,
                timeoutMs = totalBudgetMs,
                isStillValid = ::isSessionValid,
            )
            defaultSock to null
        } catch (ce: CancellationException) {
            throw ce
        } catch (firstErr: Exception) {
            if (!isSessionValid()) throw CancellationException("Session $sessionId superseded")
            val fallbackBudgetMs = remainingBudgetMs()
            if (isPrivateLanIp(host) && fallbackBudgetMs >= 500) {
                val wifiNet = findWifiNetwork()
                if (wifiNet != null) {
                    Log.i(TAG, "Default LAN connect failed (${firstErr.message}); retrying via Wi-Fi network $wifiNet")
                    try {
                        val wifiSock = openRawSocketCancellable(
                            host = host,
                            port = port,
                            timeoutMs = fallbackBudgetMs,
                            isStillValid = ::isSessionValid,
                            createSocket = { wifiNet.socketFactory.createSocket() },
                        )
                        return wifiSock to null
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Exception) {
                        // Fall through to report the primary failure.
                    }
                }
            }
            throw firstErr
        }
    }

    private fun startVideoDecodeWorker() {
        val decodeDispatcher = Dispatchers.Default.limitedParallelism(1)
        scope.launch(decodeDispatcher) {
            for (ignored in videoDecodeSignal) {
                while (true) {
                    val nextH264 = h264DecodeQueue.poll()
                    var nextCamJpeg: ByteArray? = null
                    var nextScreenJpeg: ByteArray? = null
                    synchronized(videoDecodeLock) {
                        if (nextH264 != null) {
                            // H.264 first: JPEGs stay pending until the access-unit queue is drained.
                        } else if (latestPendingCameraJpeg != null) {
                            nextCamJpeg = latestPendingCameraJpeg
                            latestPendingCameraJpeg = null
                        } else if (latestPendingScreenJpeg != null) {
                            nextScreenJpeg = latestPendingScreenJpeg
                            latestPendingScreenJpeg = null
                        }
                    }
                    if (nextH264 == null && nextCamJpeg == null && nextScreenJpeg == null) break
                    // One bad frame must not kill the only decode worker and freeze video for good.
                    runCatching {
                        nextH264?.let { handleCameraH264Frame(it) }
                        nextCamJpeg?.let { handleCameraFrame(it) }
                        nextScreenJpeg?.let { handleScreenFrame(it) }
                    }.onFailure { Log.w(TAG, "Video frame handling failed: ${it.message}") }
                }
            }
        }
    }

    private fun clearVideoDecodeQueues() {
        h264DecodeQueue.clear()
        synchronized(videoDecodeLock) {
            latestPendingCameraJpeg = null
            latestPendingScreenJpeg = null
        }
    }

    private fun enqueueCameraJpegNonBlocking(payload: ByteArray) {
        if (payload.isEmpty() || payload.size > MonitorProtocol.MAX_FRAME_BYTES) return
        lastVideoFrameReceivedMs = System.currentTimeMillis()
        synchronized(videoDecodeLock) {
            latestPendingCameraJpeg = payload
        }
        videoDecodeSignal.trySend(Unit)
    }

    private fun enqueueScreenJpegNonBlocking(payload: ByteArray) {
        if (payload.isEmpty() || payload.size > MonitorProtocol.MAX_FRAME_BYTES) return
        lastVideoFrameReceivedMs = System.currentTimeMillis()
        synchronized(videoDecodeLock) {
            latestPendingScreenJpeg = payload
        }
        videoDecodeSignal.trySend(Unit)
    }

    /**
     * Enqueues an inbound H.264/HEVC access unit for off-socket decoding with zero TCP reader
     * blocking and keyframe-aware queue coalescing (< 0.5s max buffer, instant catch-up on IDR).
     */
    private fun enqueueCameraH264NonBlocking(payload: ByteArray) {
        if (payload.isEmpty() || payload.size > MonitorProtocol.MAX_FRAME_BYTES) return
        lastVideoFrameReceivedMs = System.currentTimeMillis()
        val outcome = h264DecodeQueue.offer(payload)
        val requestIdr = outcome == H264IngressQueue.Outcome.OVERFLOW_NEED_KEY ||
            outcome == H264IngressQueue.Outcome.DROPPED_WAITING_KEY

        if (requestIdr) {
            val nowElapsed = SystemClock.elapsedRealtime()
            if (nowElapsed - lastDecoderKeyFrameReqElapsedMs >= 1_000L) {
                lastDecoderKeyFrameReqElapsedMs = nowElapsed
                if (_uiState.value.connectionStatus == ConnectionStatus.CONNECTED && sessionAuthenticated) {
                    sendCommand(CommandAction.REQUEST_KEYFRAME, "", logSend = false, silentAck = true)
                }
            }
        } else {
            videoDecodeSignal.trySend(Unit)
        }
    }

    private fun handleCameraFrame(payload: ByteArray) {
        lastVideoFrameReceivedMs = System.currentTimeMillis()
        if (payload.isEmpty() || (payload.size > MonitorProtocol.MAX_FRAME_BYTES)) {
            Log.w(TAG, "Dropping camera frame with invalid size ${payload.size}")
            return
        }
        lastCameraJpeg = payload
        val bmp = try {
            // Bounds-first decode to avoid OOM on malicious/oversized JPEGs
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(payload, 0, payload.size, opts)
            if ((opts.outWidth <= 0) || (opts.outHeight <= 0) || ((opts.outWidth.toLong() * opts.outHeight.toLong()) > 8_000_000L)) {
                Log.w(TAG, "Camera frame bounds rejected ${opts.outWidth}x${opts.outHeight}")
                return
            }
            BitmapFactory.decodeByteArray(payload, 0, payload.size)
        } catch (oom: OutOfMemoryError) {
            Log.w(TAG, "Camera frame OOM: ${oom.message}")
            null
        } catch (e: Throwable) {
            Log.w(TAG, "Camera frame decode failed: ${e.message}")
            null
        } ?: return
        lastCameraBitmap = bmp
        val fps = recordAndComputeFps(cameraTimestamps)
        val kb = ((payload.size + 512) / 1024).coerceAtLeast(1)
        val bitmap = try {
            bmp.asImageBitmap()
        } catch (e: Throwable) {
            Log.w(TAG, "Camera bitmap conversion failed: ${e.message}")
            return
        }
        _uiState.update { state ->
            state.copy(
                cameraFrame = bitmap,
                cameraFrameCount = state.cameraFrameCount + 1,
                cameraFps = fps,
                cameraFrameKb = kb,
                cameraCodecLabel = "JPEG",
            )
        }
    }

    private fun handleCameraH264Frame(payload: ByteArray) {
        lastVideoFrameReceivedMs = System.currentTimeMillis()
        if (payload.isEmpty() || (payload.size > MonitorProtocol.MAX_FRAME_BYTES)) {
            Log.w(TAG, "Dropping H.264 camera frame with invalid size ${payload.size}")
            return
        }
        val bmp = try {
            h264Decoder.decodePacket(payload)
        } catch (oom: OutOfMemoryError) {
            Log.w(TAG, "H.264 camera frame OOM: ${oom.message}")
            null
        } catch (e: Throwable) {
            Log.w(TAG, "H.264 camera decode failed: ${e.message}")
            null
        } ?: return

        lastCameraJpeg = null
        lastCameraBitmap = bmp
        val fps = recordAndComputeFps(cameraTimestamps)
        val kb = ((payload.size + 512) / 1024).coerceAtLeast(1)
        val bitmap = try {
            bmp.asImageBitmap()
        } catch (e: Throwable) {
            Log.w(TAG, "H.264 bitmap conversion failed: ${e.message}")
            return
        }
        val codecLabel = h264Decoder.activeCodecLabel()
        _uiState.update { state ->
            state.copy(
                cameraFrame = bitmap,
                cameraFrameCount = state.cameraFrameCount + 1,
                cameraFps = fps,
                cameraFrameKb = kb,
                cameraCodecLabel = codecLabel,
            )
        }
    }

    private fun handleScreenFrame(payload: ByteArray) {
        lastVideoFrameReceivedMs = System.currentTimeMillis()
        if (payload.isEmpty() || (payload.size > MonitorProtocol.MAX_FRAME_BYTES)) {
            Log.w(TAG, "Dropping screen frame with invalid size ${payload.size}")
            return
        }
        lastScreenJpeg = payload
        val bmp = try {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(payload, 0, payload.size, opts)
            if ((opts.outWidth <= 0) || (opts.outHeight <= 0) || ((opts.outWidth.toLong() * opts.outHeight.toLong()) > 8_000_000L)) {
                Log.w(TAG, "Screen frame bounds rejected ${opts.outWidth}x${opts.outHeight}")
                return
            }
            BitmapFactory.decodeByteArray(payload, 0, payload.size)
        } catch (oom: OutOfMemoryError) {
            Log.w(TAG, "Screen frame OOM: ${oom.message}")
            null
        } catch (e: Throwable) {
            Log.w(TAG, "Screen frame decode failed: ${e.message}")
            null
        } ?: return
        val fps = recordAndComputeFps(screenTimestamps)
        val kb = ((payload.size + 512) / 1024).coerceAtLeast(1)
        val bitmap = try {
            bmp.asImageBitmap()
        } catch (e: Throwable) {
            Log.w(TAG, "Screen bitmap conversion failed: ${e.message}")
            return
        }
        _uiState.update { state ->
            state.copy(
                screenFrame = bitmap,
                screenFrameCount = state.screenFrameCount + 1,
                screenFps = fps,
                screenFrameKb = kb,
            )
        }
    }

    private fun recordAndComputeFps(window: ArrayDeque<Long>): Float = synchronized(fpsLock) {
        val now = System.currentTimeMillis()
        window.addLast(now)
        val cutoff = now - 2000L
        while (window.isNotEmpty() && (window.first() < cutoff)) {
            window.removeFirst()
        }
        if (window.size < 2) return@synchronized window.size.toFloat()
        val spanMs = (now - window.first()).coerceAtLeast(250L)
        (((window.size - 1) * 1000f) / spanMs).coerceAtMost(60f)
    }

    suspend fun saveSnapshot(isScreen: Boolean): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val bytes = if (isScreen) {
            lastScreenJpeg
        } else {
            lastCameraJpeg ?: lastCameraBitmap?.let { bmp ->
                runCatching {
                    val out = ByteArrayOutputStream(32 * 1024)
                    bmp.compress(Bitmap.CompressFormat.JPEG, 92, out)
                    out.toByteArray()
                }.getOrNull()
            }
        }
        if (bytes == null) {
            val msg = if (isScreen) "No screen frame received yet" else "No camera frame received yet"
            addLog("Snapshot", msg, isError = true)
            return@withContext false to msg
        }
        val prefix = if (isScreen) "screen" else "camera"
        val result = SnapshotSaver.saveJpeg(appContext, bytes, prefix)
        addLog("Snapshot", result.second, isError = !result.first)
        result
    }

    private suspend fun handleWireMessage(sessionId: Long, out: DataOutputStream, payload: ByteArray) {
        val message = runCatching { WireCodec.decodeMessage(payload) }.getOrNull() ?: return
        when (message) {
            is WireMessage.AuthChallenge -> {
                lastAuthNonce = message.nonce
                val pin = activePairingPin.trim().ifBlank {
                    val target = currentTarget
                    if (target != null) {
                        savedHostStore.loadHosts()
                            .firstOrNull { (h, p) -> h == target.first && p == target.second }
                            ?.pairingPin?.trim().orEmpty()
                    } else {
                        ""
                    }
                }
                if (pin.isNotEmpty() && activePairingPin.isBlank()) {
                    activePairingPin = pin
                }
                val response = WireMessage.AuthResponse(
                    hmacHex = if (pin.isNotEmpty()) AuthHandshake.computeHmacHex(pin, message.nonce) else "",
                )
                writeMutex.withLock {
                    FrameSocket.writeMessage(out, response)
                }
            }

            is WireMessage.AuthResult -> {
                if (message.authenticated) {
                    val pin = activePairingPin.trim()
                    if (pin.isNotEmpty() &&
                        lastAuthNonce.isNotEmpty() &&
                        message.detail.contains(SessionCrypto.PROTOCOL_CAPABILITY_TOKEN)
                    ) {
                        val keys = SessionCrypto.deriveDirectionalKeys(pin, lastAuthNonce)
                        try {
                            runCatching { activeSecurityChannel?.close() }
                            activeSecurityChannel = SessionSecurityChannel(
                                txKey = keys.viewerToHostKey,
                                rxKey = keys.hostToViewerKey,
                            )
                            securePeerEstablished = true
                            sessionAuthenticated = true
                        } finally {
                            keys.zeroize()
                        }
                        diagnosticRingBuffer.info(
                            "Security",
                            "AES-256-GCM directional session channel established (${SessionCrypto.PROTOCOL_CAPABILITY_TOKEN})",
                            System.currentTimeMillis(),
                        )
                    } else {
                        runCatching { activeSecurityChannel?.close() }
                        activeSecurityChannel = null
                        securePeerEstablished = false
                        refuseUnencryptedSession(sessionId)
                        return
                    }
                    updateLinkHealthSummary()
                    sendCommand(CommandAction.PING, "", logSend = false, silentAck = true)
                    sendSyncRequest()
                } else {
                    userInitiatedDisconnect = true
                    handleDisconnect(
                        sessionId,
                        "Authentication failed: ${message.detail.ifBlank { "Invalid pairing PIN" }}",
                        isError = true,
                    )
                }
            }

            is WireMessage.TelemetrySnapshot -> {
                val reportedAddresses = parseCandidateAddresses(
                    message.allAddresses.ifBlank { message.ipAddress },
                )
                onTelemetryUpdate(reportedAddresses)
                if (!sessionAuthenticated) {
                    sessionAuthenticated = true
                    sendCommand(CommandAction.PING, "", logSend = false, silentAck = true)
                }
                // Zero-click stream recovery after transient Tailscale/Wi-Fi reconnect:
                // if camera/mic/motion were active prior to drop and host stopped them, restore automatically.
                if (pendingStreamRecovery) {
                    pendingStreamRecovery = false
                    appliedInitialAutoStart = true
                    if (resumeCameraOnReconnect && !message.cameraStreaming) {
                        sendCommand(CommandAction.START_CAMERA, "", logSend = false)
                    }
                    if (resumeAudioOnReconnect && !message.audioStreaming) {
                        sendCommand(CommandAction.START_AUDIO, "", logSend = false)
                    }
                    if (resumeMotionOnReconnect && !message.motionTrackingEnabled) {
                        sendCommand(CommandAction.TOGGLE_MOTION, "on", logSend = false)
                    }
                } else if (!appliedInitialAutoStart) {
                    appliedInitialAutoStart = true
                    // Auto-start ambient audio and motion tracking after auth + SEC_V1 channel setup.
                    if (!message.audioStreaming) {
                        sendCommand(CommandAction.START_AUDIO, "", logSend = false, silentAck = true)
                    }
                    if (!message.motionTrackingEnabled) {
                        sendCommand(CommandAction.TOGGLE_MOTION, "on", logSend = false, silentAck = true)
                    }
                }
                val now = System.currentTimeMillis()
                if (!loggedFirstTelemetry) {
                    loggedFirstTelemetry = true
                    addLog(
                        "Telemetry Active",
                        "${message.deviceName} • ${message.networkType} • Battery ${message.batteryPercent}%",
                    )
                }
                if ((!recordedHostLabelForSession) && message.deviceName.isNotBlank()) {
                    recordedHostLabelForSession = true
                    currentTarget?.let { (host, port) ->
                        val updatedSaved = savedHostStore.recordHost(
                            host = host,
                            port = port,
                            label = message.deviceName,
                            pairingPin = activePairingPin,
                        )
                        _uiState.update { it.copy(savedHosts = updatedSaved) }
                    }
                }
                if (!requestedForensicListForSession && _uiState.value.autoSyncForensicEnabled) {
                    requestedForensicListForSession = true
                    sendCommand(CommandAction.LIST_FORENSIC_SEGMENTS, "", logSend = false)
                }
                if (!message.cameraStreaming) {
                    lastCameraJpeg = null
                    lastCameraBitmap = null
                    h264Decoder.reset()
                    synchronized(fpsLock) { cameraTimestamps.clear() }
                }
                if (!message.screenStreaming) {
                    lastScreenJpeg = null
                    synchronized(fpsLock) { screenTimestamps.clear() }
                }
                if (!message.audioStreaming) {
                    // Stop live speaker playback only; preserve 30s rolling ring buffer & active WAV recordings.
                    audioPlayer.stopPlayback()
                }
                val decodedMotion = MotionSceneSummary.decode(message.motionSummaryEncoded)
                var adaptiveUpdated = false
                if (decodedMotion != null) {
                    latestMotionSummary = decodedMotion
                    latestMotionSummaryMs = now
                    val personOrFace = decodedMotion.faceCount > 0 ||
                        decodedMotion.sceneLabels.any { lbl ->
                            lbl.contains("Person", ignoreCase = true) ||
                                lbl.contains("Human", ignoreCase = true) ||
                                lbl.contains("Face", ignoreCase = true)
                        }
                    if (message.motionDetected || personOrFace) {
                        val assessment = presenceFusionEngine.evaluate(
                            visual = VisualMotionObservation(
                                motionDetected = message.motionDetected,
                                motionScore = message.motionScore,
                                changedZoneCount = if (message.motionDetected) 2 else 0,
                                globalLumaDelta = 0f,
                                personOrFaceDetected = personOrFace,
                                activeZonesBitmask = if (message.motionDetected) 0b000010000 else 0,
                                timestampMs = now,
                            ),
                            nowMs = now,
                        )
                        if (!assessment.presenceConfirmed && assessment.suppressionReason.name != "NONE") {
                            diagnosticRingBuffer.info("Presence", "Suppressed: ${assessment.summary}", now)
                        }
                    }
                    val labelConfMap = parseSceneLabelConfidenceMap(decodedMotion.sceneLabels)
                    if (labelConfMap.isNotEmpty()) {
                        val (_, mutated) = adaptiveMemory.processActiveRoomSceneLabels(
                            labelsWithConfidence = labelConfMap,
                            isMoving = message.motionDetected,
                            nowMs = now,
                        )
                        if (mutated) {
                            adaptiveMemoryStore.scheduleDebouncedSave(adaptiveMemory)
                            adaptiveUpdated = true
                        }
                    }
                }
                _uiState.update { state ->
                    state.copy(
                        telemetry = message,
                          unifiedHudState = multimodalCorrelator.updateMotion(decodedMotion, now),
                        adaptiveMemory = if (adaptiveUpdated) adaptiveMemory.snapshot() else state.adaptiveMemory,
                        lastTelemetryReceivedMs = now,
                        cameraFrame = if (message.cameraStreaming) state.cameraFrame else null,
                        cameraFps = if (message.cameraStreaming) state.cameraFps else 0f,
                        cameraCodecLabel = if (message.cameraStreaming && state.cameraFrame != null) {
                            state.cameraCodecLabel
                        } else {
                            message.videoCodecMode.label
                        },
                        screenFrame = if (message.screenStreaming) state.screenFrame else null,
                        screenFps = if (message.screenStreaming) state.screenFps else 0f,
                        audioLevelDb = if (message.audioStreaming) state.audioLevelDb else AudioDsp.SILENCE_DB,
                    )
                }
                maybeFireAlert(
                    alertRuleEngine.evaluateHostBattery(
                        batteryPercent = message.batteryPercent,
                        isCharging = message.isCharging,
                        config = _uiState.value.alertConfig,
                        nowMs = now,
                    ),
                )
                if (_uiState.value.watchdogRunning) {
                    val watchdogLabel = currentHostLabel()
                    if (watchdogLabel != lastWatchdogLabel) {
                        lastWatchdogLabel = watchdogLabel
                        ViewerWatchdogService.start(appContext, watchdogLabel)
                    }
                }
                val postState = _uiState.value
                syncQuickStatusWidget(force = false)
                if (postState.autoSyncForensicEnabled &&
                    postState.activeDownloadSegmentId == null &&
                    postState.forensicSegments.isNotEmpty()
                ) {
                    maybeTriggerNextForensicAutoSync()
                }
            }

            is WireMessage.CommandAck -> {
                val nowMs = System.currentTimeMillis()
                val sentAt = pendingCommandTimes.remove(message.commandId)
                pendingCommandAcks.remove(message.commandId)?.complete(message)
                val isSilentPing = silentPingIds.remove(message.commandId)
                val rttMs = sentAt?.let { (nowMs - it).coerceAtLeast(1L) }
                if (rttMs != null) {
                    lastRttUpdatedMs = nowMs
                    heartbeatLeaseTracker.onProbeAck(rttMs, nowMs)
                    _uiState.update { it.copy(lastPingMs = rttMs) }
                    updateLinkHealthSummary(nowMs)
                    val shouldPushHint = message.action != CommandAction.UPDATE_LINK_METRICS &&
                        ((nowMs - lastLinkHintSentMs >= 5_000L) || kotlin.math.abs(rttMs - lastLinkHintRttMs) >= 120L)
                    if (shouldPushHint && sessionAuthenticated) {
                        lastLinkHintSentMs = nowMs
                        lastLinkHintRttMs = rttMs
                        val transportLabel = detectActiveTransportKind().label
                        sendCommand(
                            action = CommandAction.UPDATE_LINK_METRICS,
                            message = "$rttMs|$transportLabel",
                            logSend = false,
                            silentAck = true,
                        )
                    }
                }
                if (message.action == CommandAction.ENROLL_FACE_FROM_HOST) {
                    _uiState.update { it.copy(familyStatus = message.detail) }
                    if (message.success) {
                        refreshFamilyDirectory()
                        sendSyncRequest()
                    }
                }
                if (isSilentPing && message.success) {
                    // Keep normal operation quiet: store routine probe stats in ring buffer instead of verbose Logcat.
                    diagnosticRingBuffer.info("RTT", "${message.action.label} ${rttMs ?: -1}ms", nowMs)
                } else {
                    val rttSuffix = rttMs?.let { " (${it}ms)" }.orEmpty()
                    addLog(
                        title = "ACK: ${message.action.label}$rttSuffix",
                        detail = message.detail,
                        isError = !message.success,
                    )
                }
                if (rttMs != null && rttMs <= FORENSIC_AUTO_SYNC_MAX_PING_MS) {
                    val postState = _uiState.value
                    if (postState.autoSyncForensicEnabled &&
                        postState.activeDownloadSegmentId == null &&
                        postState.forensicSegments.isNotEmpty()
                    ) {
                        maybeTriggerNextForensicAutoSync()
                    }
                }
            }

            is WireMessage.HostStatusEvent -> {
                addLog("Host Event", message.message)
            }

            is WireMessage.AppListSnapshot -> {
                _uiState.update { it.copy(appList = message.apps) }
                addLog("App Inventory", "Received ${message.apps.size} installed apps")
            }

            is WireMessage.ForensicSegmentListSnapshot -> {
                if (downloadingSegmentMeta.size > 64) {
                    val activeId = _uiState.value.activeDownloadSegmentId
                    downloadingSegmentMeta.keys.retainAll { it == activeId }
                }
                message.segments.forEach { seg ->
                    downloadingSegmentMeta[seg.segmentId] = seg
                }
                scope.launch(Dispatchers.IO) {
                    scanLocalForensicCache()
                }
                _uiState.update { state ->
                    state.copy(
                        forensicSegments = message.segments,
                        forensicSyncStatus = if (message.segments.isEmpty()) {
                            "No sealed 60s segments on Host yet"
                        } else {
                            "${message.segments.size} sealed segment${if (message.segments.size == 1) "" else "s"} ready on Host"
                        },
                    )
                }
                addLog("Forensic Sync", "Received ${message.segments.size} sealed segments from Host")
                maybeTriggerNextForensicAutoSync()
            }

            is WireMessage.MonitorEvent -> {
                appendMonitorEvent(message)
                addLog(message.type.label, "${message.title}: ${message.detail}")
            }

            is WireMessage.FaceObservationReport -> {
                scope.launch(Dispatchers.IO) {
                    syncDispatchMutex.withLock {
                        runCatching { onFaceObservationReport(message) }
                            .onFailure { Log.w(TAG, "FaceObservationReport handler failed: ${it.message}") }
                    }
                }
            }

            is WireMessage.SyncRequest -> {
                scope.launch(Dispatchers.IO) {
                    syncDispatchMutex.withLock {
                        runCatching { onSyncRequest(message) }
                            .onFailure { Log.w(TAG, "SyncRequest handler failed: ${it.message}") }
                    }
                }
            }

            is WireMessage.SyncBatch -> {
                scope.launch(Dispatchers.IO) {
                    syncDispatchMutex.withLock {
                        runCatching { onSyncBatch(message) }
                            .onFailure { Log.w(TAG, "SyncBatch handler failed: ${it.message}") }
                    }
                }
            }

            is WireMessage.DiagnosticReport -> {
                latestHostDiagnosticJson = message.snapshotJson
                latestHostDiagnosticReceivedMs = System.currentTimeMillis()
                diagnosticRingBuffer.info(
                    "Diagnostics",
                    "Received ${message.role} snapshot (${message.snapshotJson.length} bytes)",
                    latestHostDiagnosticReceivedMs,
                )
            }

            is WireMessage.HostHealthTelemetry -> {
                val nowMs = System.currentTimeMillis()
                val prev = _uiState.value.hostHealthTelemetry
                _uiState.update {
                    it.copy(
                        hostHealthTelemetry = message,
                        lastTelemetryReceivedMs = nowMs,
                    )
                }
                val changed = prev == null ||
                    prev.thermalStatus != message.thermalStatus ||
                    prev.motionState != message.motionState ||
                    prev.proximityNear != message.proximityNear ||
                    prev.isCharging != message.isCharging
                if (changed || (nowMs - lastHostHealthTelemetryLogMs) >= 5_000L) {
                    lastHostHealthTelemetryLogMs = nowMs
                    Log.i(
                        "HostTelemetry",
                        String.format(
                            Locale.US,
                            "hostHealthTelemetry RX: model=%s batteryPercent=%s batteryTempC=%s isCharging=%s chargeSource=%s " +
                                "thermalStatus=%s thermalHeadroom=%s hostServiceUptimeSec=%s deviceBootUptimeSec=%s " +
                                "motionState=%s accelPeakG=%.2f proximityNear=%s proximityCm=%s",
                            message.deviceModel,
                            message.batteryPercent,
                            message.batteryTempC,
                            message.isCharging,
                            message.chargeSource,
                            message.thermalStatus,
                            message.thermalHeadroom,
                            message.hostServiceUptimeSec,
                            message.deviceBootUptimeSec,
                            message.motionState,
                            message.accelPeakG ?: 0f,
                            message.proximityNear,
                            message.proximityCm,
                        ),
                    )
                }
            }

            is WireMessage.RemoteCommand,
            is WireMessage.AuthResponse,
            is WireMessage.TeachHudObject,
            is WireMessage.ForgetHudObject,
            is WireMessage.UpdateVisionProxyConfig,
            is WireMessage.FaceRecognitionConfig,
            -> Unit
        }
    }

    private suspend fun onFaceObservationReport(report: WireMessage.FaceObservationReport) {
        val nowMs = System.currentTimeMillis()
        val resolvedName = report.displayName.ifBlank {
            if (report.memberId.isNotBlank()) {
                _uiState.value.familyMembers
                    .firstOrNull { it.memberId == report.memberId }
                    ?.displayName
                    .orEmpty()
            } else {
                ""
            }
        }
        val track = LiveFaceTrack(
            trackId = report.trackId,
            memberId = report.memberId,
            displayName = resolvedName,
            similarity = report.similarity.coerceIn(0f, 1f),
            qualityScore = report.qualityScore.coerceIn(0f, 1f),
            boxLeft = report.boxLeft.coerceIn(0f, 1f),
            boxTop = report.boxTop.coerceIn(0f, 1f),
            boxRight = report.boxRight.coerceIn(0f, 1f),
            boxBottom = report.boxBottom.coerceIn(0f, 1f),
            receivedAtMs = nowMs,
        )
        _uiState.update { state ->
            val cutoff = nowMs - FACE_TRACK_TTL_MS
            val updated = LinkedHashMap<Int, LiveFaceTrack>()
            for ((k, v) in state.liveFaceTracks) {
                if (v.receivedAtMs >= cutoff) updated[k] = v
            }
            updated[track.trackId] = track
            state.copy(liveFaceTracks = updated)
        }
        val fusion = if (cachedFamilyRepo != null) {
            cachedFusionSessionLogger ?: awaitFusionSessionLogger()
        } else {
            null
        } ?: return
        fusion.onFaceReport(
            memberId = report.memberId.ifBlank { null },
            timestampMs = report.timestampMs,
            similarity = report.similarity.coerceIn(0f, 1f),
        ).forEach { event ->
            if (event is FusionEvent.AudioVisualCorroborated) {
                emitAudioVisualEvent(event)
            }
        }
    }

    private fun emitAudioVisualEvent(event: FusionEvent.AudioVisualCorroborated) {
        val title = "Audiovisual Match"
        val detail = "Face + voice corroborated for an enrolled member"
        appendMonitorEvent(
            WireMessage.MonitorEvent(
                type = MonitorEventType.SOUND,
                title = title,
                detail = detail,
                timestampMs = event.faceTimestampMs,
            ),
        )
        addLog(title, detail)
    }

    // ------------------------------------------------------------------ sync

    /** Returns false without sending when the encrypted channel is not ready; never sends plaintext. */
    private fun writeProtectedMessageLocked(out: DataOutputStream, message: WireMessage): Boolean {
        val channel = activeSecurityChannel
        if (channel == null || !sessionAuthenticated) return false
        val sealed = channel.seal(FrameType.MESSAGE, WireCodec.encodeMessage(message))
        FrameSocket.writeFrame(out, FrameType.SECURE_ENVELOPE, sealed)
        return true
    }

    fun teachHudObject(
        trackId: Int,
        label: String,
        category: String = "",
        attributes: List<String> = emptyList()
    ) {
        if (trackId <= 0 || label.isBlank()) return
        sendSyncMessage(
            WireMessage.TeachHudObject(
                trackId,
                label.trim().take(80),
                category.trim().take(80),
                attributes.take(8)
            )
        )
    }

    fun updateHudLayerVisibility(visibility: HudLayerVisibility) {
        val updated = multimodalCorrelator.updateLayerVisibility(visibility)
        _uiState.update { it.copy(unifiedHudState = updated) }
    }

    fun forgetHudObject(trackId: Int, label: String = "") {
        if (trackId > 0) sendSyncMessage(WireMessage.ForgetHudObject(trackId, label.take(80)))
    }

    fun updateVisionProxyConfig(baseUrl: String, model: String = "", enabled: Boolean = true) {
        sendSyncMessage(
            WireMessage.UpdateVisionProxyConfig(
                baseUrl.trim().take(512),
                model.trim().take(120),
                enabled
            )
        )
    }

    private fun sendSyncMessage(message: WireMessage) {
        scope.launch(Dispatchers.IO) {
            sendSyncMessageAwait(message)
        }
    }

    private suspend fun sendSyncMessageAwait(message: WireMessage): Boolean {
        val out = output
        val sessionId = activeSessionId
        return !((out == null) || (_uiState.value.connectionStatus != ConnectionStatus.CONNECTED)) && withContext(Dispatchers.IO) {
            try {
                writeMutex.withLock {
                    writeProtectedMessageLocked(out, message)
                }
            } catch (e: Exception) {
                handleDisconnect(sessionId, "Send failed: ${e.message ?: "socket closed"}", isError = true)
                false
            }
        }
    }

    private fun sendSyncRequest() {
        scope.launch(Dispatchers.IO) {
            val engine = awaitSyncEngine() ?: return@launch
            val request = runCatching {
                WireMessage.SyncRequest(engine.nodeId(), SyncJson.watermarksToJson(engine.currentWatermarks()))
            }.getOrNull() ?: return@launch
            sendSyncMessage(request)
        }
    }

    private suspend fun onSyncRequest(message: WireMessage.SyncRequest) {
        val engine = awaitSyncEngine() ?: return
        if (message.nodeId.isBlank() || message.nodeId == engine.nodeId()) return
        val rows = engine.deltasSince(SyncJson.watermarksFromJson(message.watermarksJson))
        if (rows.isEmpty()) return
        sendSyncMessage(WireMessage.SyncBatch(engine.nodeId(), SyncJson.rowsToJson(rows)))
    }

    private suspend fun onSyncBatch(message: WireMessage.SyncBatch) {
        val engine = awaitSyncEngine() ?: return
        if (message.nodeId.isBlank() || message.nodeId == engine.nodeId()) return
        val parsed = SyncJson.rowsFromJsonLenient(message.rowsJson)
        if (parsed == null) {
            if (message.rowsJson.isNotBlank()) {
                AtomicFileOps.quarantine(
                    baseDir = appContext.filesDir,
                    artifactPrefix = "sync_batch_${message.nodeId.take(12)}",
                    reason = "Corrupt SyncBatch JSON array from ${message.nodeId}",
                    diagnosticDetail = "rowsJsonLength=${message.rowsJson.length}",
                    rawBytes = message.rowsJson.toByteArray(Charsets.UTF_8),
                    rawExtension = "json",
                )
            }
            return
        }
        val (rows, dropped) = parsed
        if (dropped > 0) {
            Log.w(TAG, "Dropped $dropped malformed sync row(s) from host ${message.nodeId}")
        }
        if (rows.isEmpty()) return
        val report = engine.applyBatch(rows)
        engine.pruneOldTombstones()
        if (report.appliedRows > 0) {
            addLog("Sync", "Applied ${report.appliedRows} identity rows from host")
            refreshFamilyDirectory()
        }
    }

    private fun scheduleSyncBroadcast() {
        syncBroadcastJob?.cancel()
        syncBroadcastJob = scope.launch(Dispatchers.IO) {
            delay(2000.milliseconds)
            runCatching { broadcastLocalDeltas() }
        }
    }

    private suspend fun broadcastLocalDeltas() {
        val engine = awaitSyncEngine() ?: return
        val repo = awaitFamilyRepo() ?: return
        if (_uiState.value.connectionStatus != ConnectionStatus.CONNECTED) return
        val sent = SyncTable.entries.associateWith { table ->
            repo.getMeta(FamilyInteractionRepository.META_SYNC_SENT_PREFIX + table.key)
                ?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
        }
        val rows = engine.deltasSince(sent)
        if (rows.isEmpty()) return
        val written =
            sendSyncMessageAwait(WireMessage.SyncBatch(engine.nodeId(), SyncJson.rowsToJson(rows)))
        if (!written) return
        val maxSent = HashMap<SyncTable, Long>()
        for (row in rows) {
            val prev = maxSent[row.table]
            if (prev == null || row.updatedMs > prev) maxSent[row.table] = row.updatedMs
        }
        for ((table, ms) in maxSent) {
            repo.setMeta(FamilyInteractionRepository.META_SYNC_SENT_PREFIX + table.key, ms.toString())
        }
    }

    // ------------------------------------------------- family & interactions

    fun refreshFamilyDirectory() {
        scope.launch(Dispatchers.IO) {
            val repo = awaitFamilyRepo() ?: return@launch
            val members = runCatching { repo.allMembers() }.getOrDefault(emptyList())
            val counts = HashMap<String, Map<BiometricModality, Int>>()
            for (m in members) {
                val perModality = HashMap<BiometricModality, Int>()
                for (modality in BiometricModality.entries) {
                    perModality[modality] =
                        runCatching { repo.countTemplates(m.memberId, modality) }.getOrDefault(0)
                }
                counts[m.memberId] = perModality
            }
            _uiState.update { it.copy(familyMembers = members, familyTemplateCounts = counts) }
        }
    }

    suspend fun createFamilyMember(
        name: String,
        role: MemberRole,
        aliasesCsv: String,
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val repo = awaitFamilyRepo() ?: return@withContext false to "Family database unavailable"
        val aliases = aliasesCsv.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        val member = repo.createMember(name, role, aliases)
            ?: return@withContext false to "Enter a valid display name"
        refreshFamilyDirectory()
        true to "Added ${member.displayName}"
    }

    suspend fun deleteFamilyMember(memberId: String): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val repo = awaitFamilyRepo() ?: return@withContext false to "Family database unavailable"
        val ok = repo.deleteMember(memberId)
        refreshFamilyDirectory()
        refreshFamilyPresence()
        if (ok) true to "Member deleted" else false to "Member not found"
    }

    suspend fun setMemberAliases(memberId: String, aliasesCsv: String): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val repo = awaitFamilyRepo() ?: return@withContext false to "Family database unavailable"
        val aliases = aliasesCsv.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        val ok = repo.updateMember(memberId, aliases = aliases)
        refreshFamilyDirectory()
        if (ok) true to "Aliases saved" else false to "Member not found"
    }

    suspend fun enrollVoiceForMember(memberId: String, seconds: Int = 8): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val repo = awaitFamilyRepo() ?: return@withContext false to "Family database unavailable"
        val extractor = awaitSpeakerExtractor() ?: return@withContext false to "Voice extractor unavailable"
        val member = repo.getMember(memberId) ?: return@withContext false to "Member not found"
        val pcm = audioPlayer.getRecentSamples(seconds.coerceIn(2, 30))
        if (pcm.size < 16_000) return@withContext false to "Need ${seconds}s of streamed audio first (tap Listen)"
        val cls = AudioSourceClassifier.classify(pcm, MonitorProtocol.AUDIO_SAMPLE_RATE)
        if (cls.sourceType != AudioSourceType.LIVE_PERSON) {
            return@withContext false to "Not live speech (detected ${cls.sourceType.label})"
        }
        val probeVad = HysteresisSpeechVad(sampleRate = MonitorProtocol.AUDIO_SAMPLE_RATE)
        val utterances = runCatching { probeVad.processRawPcm(pcm, pcm.size) }.getOrDefault(emptyList())
        val vadPeak = utterances.maxOfOrNull { it.vadPeakProb } ?: probeVad.lastFrameProbability
        val emb = extractor.extractEmbedding(pcm, MonitorProtocol.AUDIO_SAMPLE_RATE)
            ?: return@withContext false to "Could not extract a voiceprint from that audio"
        when (val result = repo.enrollTemplate(
            memberId = memberId,
            modality = BiometricModality.VOICE_SPEAKER,
            embedding = emb,
            qualityScore = ((vadPeak + cls.confidence) / 2f).coerceIn(0f, 1f),
            sourceType = cls.sourceType,
            sourceConfidence = cls.confidence,
            vadPeakProb = vadPeak,
            nowMs = System.currentTimeMillis(),
        )) {
            is EnrollmentResult.Enrolled -> {
                refreshFamilyDirectory()
                true to "Voice enrolled for ${member.displayName}"
            }
            is EnrollmentResult.Rejected -> false to "Enrollment rejected: ${result.reason}"
        }
    }

    fun requestHostFaceEnrollment(memberId: String, trackId: Int? = null): Pair<Boolean, String> {
        if (_uiState.value.connectionStatus != ConnectionStatus.CONNECTED) {
            return false to "Not connected to a Host"
        }
        val payload = if (trackId != null && trackId > 0) "$memberId|$trackId" else memberId
        scope.launch(Dispatchers.IO) {
            runCatching { broadcastLocalDeltas() }
            sendCommand(CommandAction.ENROLL_FACE_FROM_HOST, payload)
        }
        _uiState.update { it.copy(familyStatus = "Face enrollment requested — point the host camera at the member") }
        return true to "Face enrollment requested on host"
    }

    /**
     * Interactive tap-to-label flow from live/fullscreen video:
     * assigns an existing member OR creates a new one, immediately syncs the identity row
     * to Host over TCP, requests targeted face enrollment for [trackId], and returns Host's ACK.
     */
    suspend fun labelFaceFromVideo(
        trackId: Int?,
        existingMemberId: String? = null,
        newMemberName: String? = null,
        newMemberRole: MemberRole = MemberRole.PARENT,
        aliasesCsv: String = "",
        fallbackBox: TrackedRegion? = null,
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        if (_uiState.value.connectionStatus != ConnectionStatus.CONNECTED) {
            return@withContext false to "Not connected to a Host"
        }
        val repo = awaitFamilyRepo() ?: return@withContext false to "Family database unavailable"
        val member = if (!existingMemberId.isNullOrBlank()) {
            repo.getMember(existingMemberId) ?: return@withContext false to "Member not found"
        } else {
            val cleanName = newMemberName.orEmpty().trim()
            if (cleanName.isEmpty()) return@withContext false to "Enter a name or pick an existing member"
            val aliases = aliasesCsv.split(",").map { it.trim() }.filter { it.isNotEmpty() }
            repo.createMember(cleanName, newMemberRole, aliases)
                ?: return@withContext false to "Enter a valid display name"
        }
        refreshFamilyDirectory()
        // Flush identity deltas synchronously BEFORE the enrollment command so Host knows memberId.
        runCatching { broadcastLocalDeltas() }
        val payload = if (trackId != null && trackId > 0) {
            "${member.memberId}|$trackId"
        } else {
            member.memberId
        }
        val (ok, detail) = sendCommandAwaitAck(
            action = CommandAction.ENROLL_FACE_FROM_HOST,
            message = payload,
            timeoutMs = 5_000L,
        )
        if (ok) {
            val nowMs = System.currentTimeMillis()
            if (trackId != null && trackId > 0) {
                val box = fallbackBox
                _uiState.update { state ->
                    val existing = state.liveFaceTracks[trackId]
                    val updated = LinkedHashMap(state.liveFaceTracks)
                    updated[trackId] = LiveFaceTrack(
                        trackId = trackId,
                        memberId = member.memberId,
                        displayName = member.displayName,
                        similarity = 1f,
                        qualityScore = existing?.qualityScore ?: 0.8f,
                        boxLeft = box?.left ?: existing?.boxLeft ?: 0f,
                        boxTop = box?.top ?: existing?.boxTop ?: 0f,
                        boxRight = box?.right ?: existing?.boxRight ?: 0f,
                        boxBottom = box?.bottom ?: existing?.boxBottom ?: 0f,
                        receivedAtMs = nowMs,
                    )
                    state.copy(
                        liveFaceTracks = updated,
                        familyStatus = detail,
                    )
                }
            } else {
                _uiState.update { it.copy(familyStatus = detail) }
            }
            refreshFamilyDirectory()
        } else {
            _uiState.update { it.copy(familyStatus = detail) }
        }
        ok to detail
    }

    suspend fun wipeMemberBiometrics(memberId: String): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val repo = awaitFamilyRepo() ?: return@withContext false to "Family database unavailable"
        val removed = repo.wipeMemberBiometrics(memberId)
        refreshFamilyDirectory()
        true to "Wiped $removed biometric template(s)"
    }

    fun refreshFamilyTimeline() {
        scope.launch(Dispatchers.IO) {
            val repo = awaitFamilyRepo() ?: return@launch
            val timeline = runCatching { repo.recentInteractions(30) }.getOrDefault(emptyList())
            _uiState.update { it.copy(familyTimeline = timeline) }
        }
    }

    fun setFamilySearchQuery(query: String) {
        _uiState.update { it.copy(familySearchQuery = query) }
    }

    fun runFamilySearch() {
        scope.launch(Dispatchers.IO) {
            val repo = awaitFamilyRepo() ?: return@launch
            val query = _uiState.value.familySearchQuery
            if (query.isBlank()) {
                _uiState.update { it.copy(familySearchHits = emptyList(), familySearchSnippets = emptyMap()) }
                return@launch
            }
            val hits = runCatching { repo.searchTranscripts(query, 20) }.getOrDefault(emptyList())
            val snippets = HashMap<String, Interaction>()
            for (hit in hits) {
                runCatching { repo.getInteraction(hit.interactionId) }.getOrNull()?.let {
                    snippets[hit.interactionId] = it
                }
            }
            _uiState.update { it.copy(familySearchHits = hits, familySearchSnippets = snippets) }
        }
    }

    fun refreshFamilyMatrix(days: Int = _uiState.value.familyMatrixDays) {
        scope.launch(Dispatchers.IO) {
            val repo = awaitFamilyRepo() ?: return@launch
            val rangeDays = days.coerceIn(1, 90)
            val nowMs = System.currentTimeMillis()
            val cells = runCatching {
                repo.interactionMatrix(nowMs - rangeDays * 86_400_000L, nowMs)
            }.getOrDefault(emptyList())
            _uiState.update { it.copy(familyMatrix = cells, familyMatrixDays = rangeDays) }
        }
    }

    fun refreshFamilyPresence() {
        scope.launch(Dispatchers.IO) {
            val repo = awaitFamilyRepo() ?: return@launch
            val members = runCatching { repo.allMembers() }.getOrDefault(emptyList())
            val open = ArrayList<PresenceSession>()
            for (m in members) {
                runCatching { repo.openSessionFor(m.memberId) }.getOrNull()?.let { open.add(it) }
            }
            open.sortByDescending { it.enteredAtMs }
            _uiState.update {
                it.copy(
                    familyPresence = open,
                    familyPresenceNames = members.associate { m -> m.memberId to m.displayName },
                )
            }
        }
    }

    fun setRetentionDays(days: Int) {
        scope.launch(Dispatchers.IO) {
            val clamped = days.coerceIn(1, 365)
            viewerPrefs.edit { putInt("retention_days", clamped) }
            _uiState.update { it.copy(retentionDays = clamped) }
            val repo = awaitFamilyRepo()
            val nowMs = System.currentTimeMillis()
            var note = "Retention set to ${clamped}d"
            if (repo != null) {
                val cutoffMs = nowMs - clamped * 86_400_000L
                val links = runCatching { repo.pruneStaleForensicLinks(clamped, nowMs) }.getOrDefault(0)
                runCatching { repo.closeStaleSessions(cutoffMs, nowMs) }
                runCatching { repo.pruneBoundedHistory() }
                runCatching { repo.pruneTombstones(cutoffMs) }
                var files = 0
                synchronized(forensicStorageLock) {
                    runCatching {
                        val cutoff = nowMs - clamped * 86_400_000L
                        val activeDownloadId = _uiState.value.activeDownloadSegmentId
                        val dirEntries = forensicSyncDir.listFiles().orEmpty()
                        for (f in dirEntries) {
                            if (!f.isFile || f.lastModified() >= cutoff) continue
                            val name = f.name
                            // Never prune in-progress partial downloads or part metadata
                            if (name.endsWith(".wav.part") || name.endsWith(".wav.part.meta")) continue
                            if (activeDownloadId != null && name.startsWith(activeDownloadId)) continue
                            if (name.endsWith(".wav")) {
                                val segId = name.removeSuffix(".wav")
                                val sidecar = File(forensicSyncDir, "$segId.json")
                                val expectedSha = if (sidecar.isFile) {
                                    runCatching { JSONObject(sidecar.readText(Charsets.UTF_8)).optString("sha256", "") }
                                        .getOrDefault("")
                                } else {
                                    ""
                                }
                                val deleted = if (expectedSha.isNotBlank()) {
                                    AtomicFileOps.deleteIfSha256Matches(f, expectedSha)
                                } else {
                                    f.delete()
                                }
                                if (deleted) {
                                    files++
                                    if (sidecar.isFile && sidecar.delete()) files++
                                }
                            } else if (name.endsWith(".json")) {
                                val segId = name.removeSuffix(".json")
                                val pairedWav = File(forensicSyncDir, "$segId.wav")
                                if (!pairedWav.exists() && f.delete()) {
                                    files++
                                }
                            }
                        }
                    }
                }
                scanLocalForensicCache()
                note += " — pruned $links DB links, $files cached files"
            }
            if (_uiState.value.connectionStatus == ConnectionStatus.CONNECTED) {
                sendCommand(CommandAction.SET_RETENTION_TTL_DAYS, clamped.toString(), logSend = false)
                note += " (host notified)"
            }
            _uiState.update { it.copy(familyStatus = note) }
        }
    }

    fun enrollSessionSpeaker(clusterId: String, name: String): Pair<Boolean, String> {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return false to "Enter a speaker name first"
        val ok = multiTranscriber.promoteSessionSpeaker(clusterId, cleanName)
        if (!ok) {
            val msg = "Could not enroll $clusterId — speak again to refresh session voiceprint"
            _uiState.update { it.copy(voiceEnrollmentStatus = msg) }
            return false to msg
        }
        val status = "Enrolled \"$cleanName\" ✓ (saved on S22 Ultra)"
        _uiState.update { state ->
            val renamedLog = state.structuredTranscriptLog.map { entry ->
                if (entry.speaker.equals(clusterId, ignoreCase = true)) {
                    entry.copy(speaker = cleanName)
                } else {
                    entry
                }
            }
            val renamedLatest = state.latestStructuredTranscript?.let { latest ->
                if (latest.speaker.equals(clusterId, ignoreCase = true)) {
                    latest.copy(speaker = cleanName)
                } else {
                    latest
                }
            }
            state.copy(
                enrolledSpeakers = multiTranscriber.getEnrolledVoiceprintNames(),
                detectedSessionSpeakers = multiTranscriber.getDetectedSessionSpeakerNames(),
                structuredTranscriptLog = renamedLog,
                latestStructuredTranscript = renamedLatest,
                voiceEnrollmentStatus = status,
            )
        }
        addLog("Voiceprint", "Named $clusterId -> $cleanName")
        return true to status
    }

    fun enrollLiveVoiceprint(name: String): Pair<Boolean, String> {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return false to "Enter a speaker name first"
        var (ok, msg) = multiTranscriber.enrollLastLiveSpeaker(cleanName)
        if (!ok) {
            val recent = audioPlayer.getRecentSamples(4)
            if (recent.size >= (MonitorProtocol.AUDIO_SAMPLE_RATE * 8 / 10)) {
                val res = multiTranscriber.enrollVoiceprintFromPcm(cleanName, recent)
                ok = res.first
                msg = res.second
            }
        }
        if (!ok) {
            val failMsg = msg.ifBlank { "Not enough live speech buffered yet — listen for 2–4s of speech and try again" }
            _uiState.update { it.copy(voiceEnrollmentStatus = failMsg) }
            return false to failMsg
        }
        val status = "Enrolled live voiceprint \"$cleanName\" ✓"
        _uiState.update {
            it.copy(
                enrolledSpeakers = multiTranscriber.getEnrolledVoiceprintNames(),
                detectedSessionSpeakers = multiTranscriber.getDetectedSessionSpeakerNames(),
                voiceEnrollmentStatus = status,
            )
        }
        addLog("Voiceprint", "Enrolled live voiceprint for $cleanName")
        return true to status
    }

    fun deleteEnrolledSpeaker(name: String): Pair<Boolean, String> {
        val ok = multiTranscriber.removeEnrolledVoiceprint(name)
        val status = if (ok) "Removed voiceprint \"$name\"" else "Voiceprint \"$name\" not found"
        _uiState.update {
            it.copy(
                enrolledSpeakers = multiTranscriber.getEnrolledVoiceprintNames(),
                voiceEnrollmentStatus = status,
            )
        }
        if (ok) addLog("Voiceprint", status)
        return ok to status
    }

    // ---- Face Recognition Config Persistence ----

    /** Save face recognition config and send to host. */
    fun setFaceRecognitionSimilarityThreshold(threshold: Float) {
        scope.launch(Dispatchers.IO) {
            val clamped = threshold.coerceIn(0.5f, 0.95f)
            val config = WireMessage.FaceRecognitionConfig(
                similarityThreshold = clamped,
                minFaceSizePx = FaceQualityGate.currentMinFaceSizePx,
                maxPitchDeg = FaceQualityGate.currentMaxPitchDeg,
                maxYawDeg = FaceQualityGate.currentMaxYawDeg,
                minBlurVariance = FaceQualityGate.currentMinBlurVariance,
            )
            val json = config.toJson()
            viewerPrefs.edit { putString(KEY_FACE_RECOGNITION_CONFIG, json) }
            // Send to host if connected
            if (_uiState.value.connectionStatus == ConnectionStatus.CONNECTED) {
                sendCommand(CommandAction.SET_FACE_RECOGNITION_CONFIG, json, logSend = false)
            }
            addLog("Face Recognition", "Threshold set to ${(clamped * 100).toInt()}%")
        }
    }

    /** Load saved face recognition config from SharedPreferences. */
    fun loadFaceRecognitionConfig(): WireMessage.FaceRecognitionConfig? {
        val savedJson = viewerPrefs.getString(KEY_FACE_RECOGNITION_CONFIG, null) ?: return null
        return runCatching { WireMessage.FaceRecognitionConfig.fromJson(savedJson) }.getOrNull()
    }

    // ---- Multi-Room Adaptive Memory Engine Controls (S22 Ultra) ----

    fun switchRoomProfile(roomId: String): Pair<Boolean, String> {
        val ok = adaptiveMemory.switchRoom(roomId)
        if (!ok) return false to "Room profile not found"
        val room = adaptiveMemory.activeRoom()
        hydrateDriftObserverForActiveRoom()
        lastBaselineSavedMs = 0L
        adaptiveMemoryStore.saveImmediately(adaptiveMemory)
        val baselineNote = if (room.isAcousticBaselineReady) "baseline restored" else "calibrating room tone"
        val status = "Switched to ${room.displayName} ($baselineNote)"
        publishAdaptiveMemoryState(status)
        addLog("Adaptive Memory", status)
        return true to status
    }

    fun createRoomProfile(displayName: String): Pair<Boolean, String> {
        val created = adaptiveMemory.createRoom(displayName)
            ?: return false to "Enter a valid room name"
        hydrateDriftObserverForActiveRoom()
        lastBaselineSavedMs = 0L
        adaptiveMemoryStore.saveImmediately(adaptiveMemory)
        val status = "Created room \"${created.displayName}\" & switched active profile"
        publishAdaptiveMemoryState(status)
        addLog("Adaptive Memory", status)
        return true to status
    }

    fun deleteRoomProfile(roomId: String): Pair<Boolean, String> {
        val targetName = adaptiveMemory.getRoom(roomId)?.displayName ?: roomId
        val ok = adaptiveMemory.deleteRoom(roomId)
        if (!ok) return false to "At least one room profile must remain"
        hydrateDriftObserverForActiveRoom()
        lastBaselineSavedMs = 0L
        adaptiveMemoryStore.saveImmediately(adaptiveMemory)
        val status = "Deleted room \"$targetName\" (active: ${adaptiveMemory.activeRoom().displayName})"
        publishAdaptiveMemoryState(status)
        addLog("Adaptive Memory", status)
        return true to status
    }

    fun markTranscriptAsTvOrNoise(event: WireMessage.MonitorEvent): Pair<Boolean, String> {
        adaptiveMemory.recordFalseSpeechFeedback(event.detail)
        adaptiveMemoryStore.saveImmediately(adaptiveMemory)
        _uiState.update { st ->
            val updatedEvents = st.monitorEvents.map { existing ->
                if (existing.timestampMs == event.timestampMs && existing.detail == event.detail) {
                    val taggedTitle = if (existing.title.contains("Marked TV/Noise", ignoreCase = true)) {
                        existing.title
                    } else {
                        "[Marked TV/Noise] ${existing.title}"
                    }
                    existing.copy(title = taggedTitle)
                } else {
                    existing
                }
            }
            st.copy(
                monitorEvents = updatedEvents,
                adaptiveMemory = adaptiveMemory.snapshot(),
                adaptiveMemoryStatus = "Marked clip as TV/Noise for adaptive suppression",
            )
        }
        addLog("Adaptive Memory", "Marked transcript as TV/Noise: ${event.detail.take(60)}")
        return true to "Marked as TV/Noise — adaptive memory updated"
    }

    fun addVocabularyCorrection(
        term: String,
        mistakenAs: String = "",
        translationHint: String = "",
    ): Pair<Boolean, String> {
        val ok = adaptiveMemory.addVocabularyEntry(term, mistakenAs, translationHint)
        if (!ok) return false to "Enter a bilingual term or household name"
        adaptiveMemoryStore.saveImmediately(adaptiveMemory)
        val status = "Saved adaptive term \"${term.trim()}\""
        publishAdaptiveMemoryState(status)
        addLog("Adaptive Memory", status)
        return true to status
    }

    fun removeVocabularyCorrection(term: String): Pair<Boolean, String> {
        val ok = adaptiveMemory.removeVocabularyEntry(term)
        if (!ok) return false to "Term not found"
        adaptiveMemoryStore.saveImmediately(adaptiveMemory)
        val status = "Removed adaptive term \"$term\""
        publishAdaptiveMemoryState(status)
        return true to status
    }

    fun ignoreStaticSceneObject(label: String): Pair<Boolean, String> {
        val ok = adaptiveMemory.ignoreStaticObject(label)
        if (!ok) return false to "\"$label\" is already suppressed in ${adaptiveMemory.activeRoom().displayName}"
        adaptiveMemoryStore.saveImmediately(adaptiveMemory)
        val status = "Suppressed static object \"$label\" in ${adaptiveMemory.activeRoom().displayName}"
        publishAdaptiveMemoryState(status)
        addLog("Adaptive Memory", status)
        return true to status
    }

    fun removeIgnoredStaticObject(label: String): Pair<Boolean, String> {
        val ok = adaptiveMemory.removeStaticObject(label)
        if (!ok) return false to "Static object not found"
        adaptiveMemoryStore.saveImmediately(adaptiveMemory)
        val status = "Re-enabled \"$label\" in ${adaptiveMemory.activeRoom().displayName}"
        publishAdaptiveMemoryState(status)
        return true to status
    }

    fun resetActiveRoomMemory(): Pair<Boolean, String> {
        val cleared = adaptiveMemory.resetActiveRoomMemory()
        ambientDriftObserver.reset()
        lastBaselineSavedMs = 0L
        adaptiveMemoryStore.saveImmediately(adaptiveMemory)
        val status = "Reset ${cleared.displayName} acoustic & static memory (global terms & voices preserved)"
        publishAdaptiveMemoryState(status)
        addLog("Adaptive Memory", status)
        return true to status
    }

    private fun parseSceneLabelConfidenceMap(sceneLabels: List<String>): Map<String, Float> {
        if (sceneLabels.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, Float>(sceneLabels.size)
        for (raw in sceneLabels) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) continue
            val pctMatch = Regex("(\\d{1,3})%$").find(trimmed)
            val conf = pctMatch?.groupValues?.getOrNull(1)?.toFloatOrNull()?.div(100f)?.coerceIn(0.1f, 1f) ?: 0.70f
            val clean = TemporalLabelTracker.stripConfidenceSuffix(trimmed)
            if (clean.isNotEmpty()) {
                out[clean] = conf
            }
        }
        return out
    }

    fun refreshForensicSegments() {
        if (_uiState.value.connectionStatus != ConnectionStatus.CONNECTED) {
            _uiState.update { it.copy(forensicSyncStatus = "Connect to Host to browse forensic archive") }
            return
        }
        _uiState.update { it.copy(forensicSyncStatus = "Fetching sealed segment catalog from Host...") }
        sendCommand(CommandAction.LIST_FORENSIC_SEGMENTS, "")
    }

    fun setDeleteHostAfterVerify(enabled: Boolean) {
        _uiState.update { it.copy(deleteHostAfterVerify = enabled) }
    }

    fun setAutoSyncForensicEnabled(enabled: Boolean) {
        viewerPrefs.edit { putBoolean(KEY_AUTO_SYNC_FORENSIC, enabled) }
        _uiState.update { it.copy(autoSyncForensicEnabled = enabled) }
        if (enabled && _uiState.value.connectionStatus == ConnectionStatus.CONNECTED) {
            if (_uiState.value.forensicSegments.isEmpty()) {
                requestedForensicListForSession = true
                sendCommand(CommandAction.LIST_FORENSIC_SEGMENTS, "", logSend = false)
            } else {
                maybeTriggerNextForensicAutoSync()
            }
        }
    }

    private fun maybeTriggerNextForensicAutoSync() {
        val state = _uiState.value
        if (!state.autoSyncForensicEnabled ||
            state.connectionStatus != ConnectionStatus.CONNECTED ||
            state.activeDownloadSegmentId != null
        ) {
            return
        }
        val telemetry = state.telemetry
        val hostOnCellular = telemetry?.networkType?.contains("Cellular", ignoreCase = true) == true
        val liveStreamsActive = telemetry?.let {
            it.cameraStreaming || it.audioStreaming || it.screenStreaming
        } == true
        val highLatencyLink = (state.lastPingMs ?: 0L) > FORENSIC_AUTO_SYNC_MAX_PING_MS
        if ((hostOnCellular && liveStreamsActive) || highLatencyLink) {
            val reason = if (hostOnCellular && liveStreamsActive) {
                "Auto-sync paused on Cellular while live stream active (protects live audio/video)"
            } else {
                "Auto-sync deferred (RTT ${state.lastPingMs}ms > ${FORENSIC_AUTO_SYNC_MAX_PING_MS}ms)"
            }
            if (state.forensicSyncStatus != reason) {
                _uiState.update { it.copy(forensicSyncStatus = reason) }
                addLog("Forensic Sync", reason)
            }
            return
        }
        val next = state.forensicSegments.firstOrNull { seg ->
            (seg.segmentId !in state.verifiedSegmentIds) &&
                ((forensicAutoRetryCounts[seg.segmentId] ?: 0) < MAX_FORENSIC_AUTO_RETRIES)
        } ?: return

        scope.launch(Dispatchers.IO) {
            delay(250.milliseconds)
            val current = _uiState.value
            val curTel = current.telemetry
            val stillCellularLive = curTel?.networkType?.contains("Cellular", ignoreCase = true) == true &&
                (curTel.cameraStreaming || curTel.audioStreaming || curTel.screenStreaming)
            val stillHighRtt = (current.lastPingMs ?: 0L) > FORENSIC_AUTO_SYNC_MAX_PING_MS
            if (current.autoSyncForensicEnabled &&
                current.connectionStatus == ConnectionStatus.CONNECTED &&
                current.activeDownloadSegmentId == null &&
                !stillCellularLive &&
                !stillHighRtt &&
                next.segmentId !in current.verifiedSegmentIds
            ) {
                downloadForensicSegment(next.segmentId)
            }
        }
    }

    fun downloadForensicSegment(segmentId: String) {
        if (!ForensicSyncProtocol.isValidSegmentId(segmentId)) {
            _uiState.update { it.copy(forensicSyncStatus = "Invalid segment ID") }
            return
        }
        if (_uiState.value.connectionStatus != ConnectionStatus.CONNECTED) {
            _uiState.update { it.copy(forensicSyncStatus = "Not connected to Host") }
            return
        }
        val info = _uiState.value.forensicSegments.firstOrNull { it.segmentId == segmentId }
            ?: downloadingSegmentMeta[segmentId]
        if (info == null) {
            _uiState.update { it.copy(forensicSyncStatus = "Refresh segment list before downloading $segmentId") }
            return
        }
        if (downloadingSegmentMeta.size > 64) {
            val activeId = _uiState.value.activeDownloadSegmentId
            downloadingSegmentMeta.keys.retainAll { it == activeId || it == segmentId }
        }
        downloadingSegmentMeta[segmentId] = info
        scope.launch(Dispatchers.IO) {
            val offsetBytes = synchronized(forensicStorageLock) {
                forensicSyncDir.mkdirs()
                val partFile = safeForensicFile("$segmentId.wav.part")
                val partMetaFile = safeForensicFile("$segmentId.wav.part.meta")
                if (partFile == null || partMetaFile == null) {
                    _uiState.update { it.copy(forensicSyncStatus = "Invalid local storage path for $segmentId") }
                    return@launch
                }
                val savedMeta = if (partMetaFile.isFile) {
                    runCatching { ForensicPartMetadata.decode(partMetaFile.readText(Charsets.UTF_8)) }.getOrNull()
                } else {
                    null
                }
                val existingBytes = if (partFile.isFile) partFile.length() else 0L
                val safeOffset = ForensicResumeValidator.computeSafeResumeOffset(
                    existingPartBytes = existingBytes,
                    meta = savedMeta,
                    segment = info,
                )
                if (safeOffset == 0L) {
                    if (partFile.exists()) runCatching { partFile.delete() }
                    val expectedMeta = ForensicPartMetadata(
                        segmentId = info.segmentId,
                        expectedSha256 = info.sha256,
                        expectedTotalBytes = info.sizeBytes,
                    )
                    runCatching { AtomicFileOps.writeTextAtomically(partMetaFile, expectedMeta.encode()) }
                        .onFailure { Log.w(TAG, "Failed writing forensic part metadata for $segmentId: ${it.message}") }
                }
                safeOffset
            }
            val initialProgress = if (info.sizeBytes > 0L) {
                (offsetBytes.toFloat() / info.sizeBytes.toFloat()).coerceIn(0f, 1f)
            } else {
                0f
            }
            _uiState.update {
                it.copy(
                    activeDownloadSegmentId = segmentId,
                    downloadProgress = initialProgress,
                    forensicSyncStatus = if (offsetBytes > 0L) {
                        "Resuming $segmentId from ${offsetBytes / 1024} KB (verified meta)..."
                    } else {
                        "Downloading $segmentId (${info.sizeBytes / 1024} KB)..."
                    },
                )
            }
            sendCommand(
                CommandAction.FETCH_FORENSIC_SEGMENT,
                ForensicSyncProtocol.encodeFetchPayload(segmentId, offsetBytes),
            )
        }
    }

    suspend fun exportForensicSegment(segmentId: String): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        if (!ForensicSyncProtocol.isValidSegmentId(segmentId)) {
            return@withContext false to "Invalid forensic segment ID"
        }
        val wavFile = safeForensicFile("$segmentId.wav")
        if (wavFile == null || !wavFile.isFile) {
            return@withContext false to "Download and verify $segmentId before exporting"
        }
        val sidecarFile = safeForensicFile("$segmentId.json")?.takeIf { it.isFile }
        val result = MotionAndAudioExport.exportVerifiedForensicSegment(
            context = appContext,
            wavFile = wavFile,
            sidecarFile = sidecarFile,
        )
        _uiState.update { it.copy(forensicSyncStatus = result.second) }
        addLog("Forensic Export", result.second, isError = !result.first)
        result
    }

    private fun enqueueForensicChunkNonBlocking(payload: ByteArray) {
        if (forensicChunkQueue.trySend(payload).isFailure) {
            scope.launch(Dispatchers.IO) {
                runCatching { forensicChunkQueue.send(payload) }
            }
        }
    }

    private fun startForensicChunkWorker() {
        scope.launch(Dispatchers.IO) {
            for (payload in forensicChunkQueue) {
                val chunk = WireCodec.decodeForensicChunk(payload) ?: continue
                processForensicChunk(chunk)
            }
        }
    }

    private fun processForensicChunk(chunk: ForensicChunkFrame) {
        if (!ForensicSyncProtocol.isValidSegmentId(chunk.segmentId)) return
        val partFile = safeForensicFile("${chunk.segmentId}.wav.part") ?: return
        val expectedMeta = _uiState.value.forensicSegments.firstOrNull { it.segmentId == chunk.segmentId }
            ?: downloadingSegmentMeta[chunk.segmentId]
        val expectedTotal = expectedMeta?.sizeBytes ?: chunk.totalBytes
        var receivedBytes = 0L
        var shouldRetryOffset: Long? = null
        synchronized(forensicStorageLock) {
            forensicSyncDir.mkdirs()
            val currentPartBytes = if (partFile.isFile) partFile.length() else 0L
            val (decision, sliceStart) = ForensicResumeValidator.validateChunk(
                chunk = chunk,
                currentPartBytes = currentPartBytes,
                expectedTotalBytes = expectedTotal,
            )
            when (decision) {
                ForensicChunkDecision.IGNORE_DUPLICATE -> {
                    diagnosticRingBuffer.info(
                        "ForensicSync",
                        "Ignored duplicate chunk for ${chunk.segmentId} @${chunk.offsetBytes}",
                        System.currentTimeMillis(),
                    )
                    return
                }
                ForensicChunkDecision.REJECT_GAP_OR_CORRUPT -> {
                    diagnosticRingBuffer.warn(
                        "ForensicSync",
                        "Rejected out-of-order/gap chunk for ${chunk.segmentId}: offset=${chunk.offsetBytes}, local=$currentPartBytes",
                        System.currentTimeMillis(),
                    )
                    shouldRetryOffset = currentPartBytes
                }
                ForensicChunkDecision.ACCEPT_APPEND -> {
                    try {
                        RandomAccessFile(partFile, "rw").use { raf ->
                            raf.seek(currentPartBytes)
                            val bytesToWrite = chunk.data.size - sliceStart
                            if (bytesToWrite > 0) {
                                raf.write(chunk.data, sliceStart, bytesToWrite)
                            }
                        }
                        receivedBytes = partFile.length().coerceAtMost(chunk.totalBytes)
                    } catch (e: Exception) {
                        _uiState.update {
                            it.copy(
                                activeDownloadSegmentId = null,
                                forensicSyncStatus = "Write failed for ${chunk.segmentId}: ${e.message ?: "I/O error"}",
                            )
                        }
                        addLog("Forensic Sync", "Chunk write failed for ${chunk.segmentId}: ${e.message}", isError = true)
                        return
                    }
                }
            }
        }
        val retryOffset = shouldRetryOffset
        if (retryOffset != null) {
            val retryCount = (forensicAutoRetryCounts[chunk.segmentId] ?: 0) + 1
            forensicAutoRetryCounts[chunk.segmentId] = retryCount
            if (_uiState.value.connectionStatus == ConnectionStatus.CONNECTED && retryCount <= MAX_FORENSIC_AUTO_RETRIES) {
                sendCommand(
                    CommandAction.FETCH_FORENSIC_SEGMENT,
                    ForensicSyncProtocol.encodeFetchPayload(chunk.segmentId, retryOffset),
                    logSend = false,
                )
            }
            return
        }

        val progress = if (chunk.totalBytes > 0L) {
            (receivedBytes.toFloat() / chunk.totalBytes.toFloat()).coerceIn(0f, 1f)
        } else {
            1f
        }
        _uiState.update { state ->
            state.copy(
                activeDownloadSegmentId = chunk.segmentId,
                downloadProgress = progress,
                partialSegmentBytes = state.partialSegmentBytes + (chunk.segmentId to receivedBytes),
            )
        }

        if (chunk.totalBytes > 0L && receivedBytes >= chunk.totalBytes) {
            finalizeDownloadedForensicSegment(chunk.segmentId, partFile)
        }
    }

    private fun finalizeDownloadedForensicSegment(segmentId: String, partFile: File) {
        val meta = _uiState.value.forensicSegments.firstOrNull { it.segmentId == segmentId }
            ?: downloadingSegmentMeta[segmentId]
        val partMetaFile = safeForensicFile("$segmentId.wav.part.meta")
        val expectedSha = meta?.sha256?.trim()?.lowercase(Locale.US).orEmpty()
        val expectedSize = meta?.sizeBytes ?: 0L
        val actualLength = synchronized(forensicStorageLock) { partFile.length() }
        val sizeOk = expectedSize <= 0L || actualLength == expectedSize
        val actualSha = if (sizeOk) runCatching { computeFileSha256(partFile) }.getOrNull().orEmpty() else ""

        if (!sizeOk || expectedSha.isBlank() || !actualSha.equals(expectedSha, ignoreCase = true)) {
            val mismatchCause = if (!sizeOk) "Size mismatch" else "SHA-256 mismatch"
            synchronized(forensicStorageLock) {
                AtomicFileOps.quarantine(
                    baseDir = forensicSyncDir,
                    artifactPrefix = "forensic_bad_$segmentId",
                    reason = mismatchCause,
                    diagnosticDetail = "segmentId=$segmentId expectedSize=$expectedSize actualSize=$actualLength " +
                        "expectedSha=$expectedSha actualSha=$actualSha",
                    source = partFile,
                )
                runCatching { partMetaFile?.delete() }
            }
            scanLocalForensicCache()
            val retryCount = (forensicAutoRetryCounts[segmentId] ?: 0) + 1
            forensicAutoRetryCounts[segmentId] = retryCount
            val willRetry = _uiState.value.autoSyncForensicEnabled && retryCount < MAX_FORENSIC_AUTO_RETRIES
            val detail = if (willRetry) {
                "$mismatchCause on $segmentId (quarantined) — auto-retrying ($retryCount/$MAX_FORENSIC_AUTO_RETRIES)…"
            } else {
                "$mismatchCause on $segmentId — corrupt partial quarantined in failed_healed/; tap Download to retry"
            }
            _uiState.update {
                it.copy(
                    activeDownloadSegmentId = null,
                    downloadProgress = 0f,
                    forensicSyncStatus = detail,
                )
            }
            addLog("Forensic Sync", detail, isError = true)
            if (willRetry) {
                maybeTriggerNextForensicAutoSync()
            }
            return
        }

        val finalWav = safeForensicFile("$segmentId.wav")
        if (finalWav == null) {
            synchronized(forensicStorageLock) {
                runCatching { partFile.delete() }
                runCatching { partMetaFile?.delete() }
            }
            return
        }
        val moved = synchronized(forensicStorageLock) {
            try {
                AtomicFileOps.fsyncFile(partFile)
                AtomicFileOps.atomicReplace(partFile, finalWav)
                runCatching { partMetaFile?.delete() }
                true
            } catch (e: Exception) {
                Log.w(TAG, "Failed finalizing forensic WAV $segmentId: ${e.message}")
                false
            }
        }

        if (!moved) {
            _uiState.update {
                it.copy(
                    activeDownloadSegmentId = null,
                    forensicSyncStatus = "Failed to finalize verified file for $segmentId",
                )
            }
            return
        }

        // Write verified metadata sidecar JSON atomically BEFORE sending ACK_FORENSIC_SEGMENT
        val finalSizeBytes = finalWav.length()
        safeForensicFile("$segmentId.json")?.let { sidecar ->
            val jsonObj = JSONObject().apply {
                put("segment_id", segmentId)
                put("start_utc_ms", meta?.startUtcMs ?: 0L)
                put("end_utc_ms", meta?.endUtcMs ?: 0L)
                put("sha256", actualSha)
                put("camera_id", meta?.cameraId ?: "none")
                put("fps", (meta?.fps ?: 0f).toDouble())
                put("audio_sample_rate", meta?.audioSampleRate ?: MonitorProtocol.AUDIO_SAMPLE_RATE)
                put("size_bytes", finalSizeBytes)
                put("verified_on_viewer", true)
            }
            synchronized(forensicStorageLock) {
                runCatching { AtomicFileOps.writeTextAtomically(sidecar, jsonObj.toString(2) + "\n") }
                    .onFailure { Log.w(TAG, "Failed writing forensic sidecar for $segmentId: ${it.message}") }
            }
        }

        downloadingSegmentMeta.remove(segmentId)
        forensicAutoRetryCounts.remove(segmentId)
        scanLocalForensicCache()
        val deleteAfter = _uiState.value.deleteHostAfterVerify
        _uiState.update {
            it.copy(
                activeDownloadSegmentId = null,
                downloadProgress = 1f,
                forensicSyncStatus = "Verified ✓ $segmentId (${actualSha.take(10)}…)",
            )
        }
        addLog("Forensic Sync", "SHA-256 verified ✓ $segmentId (${finalSizeBytes / 1024} KB)")
        sendCommand(
            CommandAction.ACK_FORENSIC_SEGMENT,
            ForensicSyncProtocol.encodeAckPayload(segmentId, actualSha, deleteAfter),
        )
        if (deleteAfter) {
            scope.launch(Dispatchers.IO) {
                delay(400.milliseconds)
                if (_uiState.value.connectionStatus == ConnectionStatus.CONNECTED) {
                    sendCommand(CommandAction.LIST_FORENSIC_SEGMENTS, "", logSend = false)
                }
            }
        } else {
            maybeTriggerNextForensicAutoSync()
        }
    }

    private fun scanLocalForensicCache() {
        val verified = mutableSetOf<String>()
        val partials = mutableMapOf<String, Long>()
        synchronized(forensicStorageLock) {
            forensicSyncDir.mkdirs()
            val files = forensicSyncDir.listFiles().orEmpty()
            for (file in files) {
                if (!file.isFile) continue
                val name = file.name
                when {
                    name.endsWith(".wav.part") -> {
                        val segId = name.removeSuffix(".wav.part")
                        if (ForensicSyncProtocol.isValidSegmentId(segId) && file.length() > 0L) {
                            partials[segId] = file.length()
                        }
                    }
                    name.endsWith(".wav") -> {
                        val segId = name.removeSuffix(".wav")
                        if (ForensicSyncProtocol.isValidSegmentId(segId) && file.length() > 44L) {
                            verified.add(segId)
                        }
                    }
                }
            }
        }
        _uiState.update { state ->
            state.copy(
                verifiedSegmentIds = verified,
                partialSegmentBytes = partials,
            )
        }
    }

    private fun safeForensicFile(fileName: String): File? {
        val canonicalDir = runCatching { forensicSyncDir.canonicalFile }.getOrNull() ?: return null
        val target = File(forensicSyncDir, fileName)
        val canonicalTarget = runCatching { target.canonicalFile }.getOrNull() ?: return null
        return if (canonicalTarget.parentFile == canonicalDir) target else null
    }

    private fun computeFileSha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(16 * 1024)
        file.inputStream().use { input ->
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                md.update(buf, 0, read)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun appendMonitorEvent(event: WireMessage.MonitorEvent) {
        val now = System.currentTimeMillis()
        val updatedHud = if (event.type == MonitorEventType.SOUND || event.type == MonitorEventType.SPEECH) {
            val cat = if (event.type == MonitorEventType.SOUND) {
                NonVerbalVocalizationCategory.parseFromText(event.detail)
            } else null
            val vocEvent = if (cat != null) {
                NonVerbalVocalizationEvent(
                    id = "voc_${now}",
                    category = cat,
                    label = event.title,
                    confidence = 0.90f,
                    timestampMs = if (event.timestampMs > 0L) event.timestampMs else now,
                    snippet = event.detail.take(80),
                )
            } else null

            multimodalCorrelator.updateAudio(
                levelDb = event.audioLevelDb,
                vadActive = event.type == MonitorEventType.SPEECH,
                captionSnippet = event.detail,
                vocalization = vocEvent,
                nowMs = if (event.timestampMs > 0L) event.timestampMs else now,
            )
        } else {
            _uiState.value.unifiedHudState
        }

        _uiState.update { state ->
            state.copy(
                monitorEvents = (listOf(event) + state.monitorEvents).take(120),
                unifiedHudState = updatedHud,
            )
        }
        if (event.type == MonitorEventType.MOTION || event.type == MonitorEventType.SPEECH) {
            syncQuickStatusWidget(force = true)
        }
    }

    fun sendCommand(
        action: CommandAction,
        message: String = "",
        logSend: Boolean = true,
        silentAck: Boolean = false,
    ) {
        val out = output
        val sessionId = activeSessionId
        if ((out == null) || (_uiState.value.connectionStatus != ConnectionStatus.CONNECTED)) {
            if (!silentAck) {
                addLog("Command", "Not connected to a Host", isError = true)
            }
            return
        }
        val commandId = UUID.randomUUID().toString().take(8)
        val command = WireMessage.RemoteCommand(
            id = commandId,
            action = action,
            message = message,
        )
        if (pendingCommandTimes.size > 64) {
            pendingCommandTimes.clear()
        }
        if (silentPingIds.size > 64) {
            silentPingIds.clear()
        }
        pendingCommandTimes[commandId] = System.currentTimeMillis()
        if (silentAck) {
            silentPingIds.add(commandId)
        }
        if (logSend) {
            addLog("Sent: ${action.label}", message.ifBlank { "Waiting for host ACK..." })
        }
        scope.launch(Dispatchers.IO) {
            try {
                val sent = writeMutex.withLock {
                    writeProtectedMessageLocked(out, command)
                }
                if (!sent) {
                    pendingCommandTimes.remove(commandId)
                    silentPingIds.remove(commandId)
                    if (!silentAck) {
                        addLog("Command", "${action.label} not sent: secure session not ready", isError = true)
                    }
                }
            } catch (e: Exception) {
                handleDisconnect(sessionId, "Send failed: ${e.message ?: "socket closed"}", isError = true)
            }
        }
    }

    private suspend fun sendCommandAwaitAck(
        action: CommandAction,
        message: String,
        timeoutMs: Long = 5_000L,
    ): Pair<Boolean, String> {
        val out = output
        val sessionId = activeSessionId
        if ((out == null) || (_uiState.value.connectionStatus != ConnectionStatus.CONNECTED)) {
            return false to "Not connected to a Host"
        }
        val commandId = UUID.randomUUID().toString().take(8)
        val command = WireMessage.RemoteCommand(
            id = commandId,
            action = action,
            message = message,
        )
        val deferred = CompletableDeferred<WireMessage.CommandAck>()
        pendingCommandTimes[commandId] = System.currentTimeMillis()
        pendingCommandAcks[commandId] = deferred
        addLog("Sent: ${action.label}", message.ifBlank { "Waiting for host ACK..." })
        val written = withContext(Dispatchers.IO) {
            try {
                val sent = writeMutex.withLock {
                    writeProtectedMessageLocked(out, command)
                }
                if (!sent) {
                    pendingCommandAcks.remove(commandId)
                    pendingCommandTimes.remove(commandId)
                }
                sent
            } catch (e: Exception) {
                pendingCommandAcks.remove(commandId)
                pendingCommandTimes.remove(commandId)
                handleDisconnect(
                    sessionId,
                    "Send failed: ${e.message ?: "socket closed"}",
                    isError = true
                )
                false
            }
        }
        if (!written) return false to "Failed to send command to Host"
        val ack = withTimeoutOrNull(timeoutMs) { deferred.await() }
        if (ack == null) {
            pendingCommandAcks.remove(commandId)
            return false to "Timed out waiting for Host response"
        }
        return ack.success to ack.detail.ifBlank { if (ack.success) "Done" else "Failed on Host" }
    }

    fun disconnect(silent: Boolean = false) {
        lastVideoFrameReceivedMs = 0L
        _isActivelyStreaming.value = false
        if (!_uiState.value.audioRecording) {
            ViewerWatchdogService.stop(appContext)
        }
        userInitiatedDisconnect = true
        pendingStreamRecovery = false
        resumeCameraOnReconnect = false
        resumeAudioOnReconnect = false
        resumeMotionOnReconnect = false
        activeSessionId = sessionSeq.incrementAndGet()
        runCatching { activeSecurityChannel?.close() }
        activeSecurityChannel = null
        securePeerEstablished = false
        lastAuthNonce = ""
        handoffGraceJob?.cancel()
        handoffGraceJob = null
        failoverTransport.disconnect()
        setContinuousTranscribe(enabled = false)
        closeActiveSessionResourcesOnly()
        clearVideoDecodeQueues()
        audioPlayer.stopAndReset()
        h264Decoder.release()
        lastCameraJpeg = null
        lastCameraBitmap = null
        requestedForensicListForSession = false
        forensicAutoRetryCounts.clear()
        multiTranscriber.clearContextHistory()
        hydrateDriftObserverForActiveRoom()
        hysteresisVad.reset()
        edgeAcousticPreFilter.reset()
        edgePrePostRing.flushActiveCapture()?.let { clip ->
            scope.launch(Dispatchers.IO) { saveEdgeEventClip(clip) }
        }
        edgePrePostRing.clear()
        presenceFusionEngine.reset()
        cachedVoiceObservationTracker?.reset()
        cachedFusionSessionLogger?.reset()
        latestMotionSummary = null
        latestMotionSummaryMs = 0L
        _uiState.update {
            it.copy(
                connectionStatus = ConnectionStatus.DISCONNECTED,
                connectedAddress = "",
                isReconnecting = false,
                hasActiveSession = false,
                reconnectingNote = "",
                telemetry = null,
                hostHealthTelemetry = null,
                lastTelemetryReceivedMs = 0L,
                lastPingMs = null,
                linkHealthSummary = "",
                cameraFrame = null,
                screenFrame = null,
                cameraFrameCount = 0L,
                screenFrameCount = 0L,
                cameraFps = 0f,
                screenFps = 0f,
                cameraFrameKb = 0,
                screenFrameKb = 0,
                audioLevelDb = AudioDsp.SILENCE_DB,
                audioPacketsReceived = 0L,
                audioRecording = false,
                audioRecordingSec = 0,
                detectedSessionSpeakers = emptyList(),
                activeDownloadSegmentId = null,
                forensicSyncStatus = if (it.activeDownloadSegmentId != null) {
                    "Transfer paused — tap Resume after reconnecting"
                } else {
                    it.forensicSyncStatus
                },
            )
        }
        if (uiInForeground && (!discoveryRunning)) {
            startDiscovery()
        }
        if (!silent) {
            addLog("Disconnected", "Closed viewer session")
        }
    }

    private fun closeActiveSessionResourcesOnly() {
        heartbeatJob?.cancel()
        heartbeatJob = null
        output = null
        runCatching { activeSecurityChannel?.close() }
        activeSecurityChannel = null
        securePeerEstablished = false
    }

    private fun handleDisconnect(sessionId: Long, reason: String, isError: Boolean = false) {
        if (activeSessionId != sessionId) return
        if (userInitiatedDisconnect) {
            activeSessionId = sessionSeq.incrementAndGet()
            failoverTransport.disconnect()
            handleTransportDroppedUi(reason = reason, willAutoReconnect = false, isError = isError)
            return
        }
        failoverTransport.reportActiveSessionFailure(reason = reason)
    }

    private fun handleTransportDroppedUi(
        reason: String,
        willAutoReconnect: Boolean,
        isError: Boolean = true,
    ) {
        activeSessionId = sessionSeq.incrementAndGet()
        closeActiveSessionResourcesOnly()

        val nowMs = System.currentTimeMillis()
        val isTransientHandoff =
            !userInitiatedDisconnect && linkTransitionTracker.onSocketDisconnected(
                reason = reason,
                nowMs = nowMs,
                observedTransport = detectActiveTransportKind(),
            )
        updateLinkHealthSummary(nowMs)

        val prevState = _uiState.value
        if (willAutoReconnect && prevState.hasActiveSession) {
            // Preserve last frame + fullscreen mount during transient Tailscale/Wi-Fi drops
            // and remember which streams were live so reconnect restores them with zero clicks.
            prevState.telemetry?.let { tel ->
                if (!pendingStreamRecovery) {
                    resumeCameraOnReconnect = tel.cameraStreaming
                    resumeAudioOnReconnect = tel.audioStreaming
                    resumeMotionOnReconnect = tel.motionTrackingEnabled
                }
                pendingStreamRecovery = true
            }
            clearVideoDecodeQueues()
            // Speech captured before the drop must not be captioned after the reconnect.
            while (vadUtteranceQueue.tryReceive().isSuccess) { /* discard */ }
            _uiState.update { it.copy(captionQueueDepth = 0) }
            audioPlayer.stopPlayback()
            h264Decoder.reset()
            requestedForensicListForSession = false
            synchronized(fpsLock) {
                cameraTimestamps.clear()
                screenTimestamps.clear()
            }
            _uiState.update { state ->
                state.copy(
                    connectionStatus = ConnectionStatus.DISCONNECTED,
                    realTimeTransportState = "Offline",
                    lastDisconnectReason = reason,
                    isReconnecting = true,
                    hasActiveSession = true,
                    cameraFps = 0f,
                    screenFps = 0f,
                    audioLevelDb = AudioDsp.SILENCE_DB,
                    activeDownloadSegmentId = null,
                    forensicSyncStatus = if (state.activeDownloadSegmentId != null) {
                        "Link dropped — partial file saved; tap Resume after reconnect"
                    } else {
                        state.forensicSyncStatus
                    },
                )
            }
        } else {
            audioPlayer.stopAndReset()
            h264Decoder.reset()
            requestedForensicListForSession = false
            lastCameraJpeg = null
            lastCameraBitmap = null
            lastScreenJpeg = null
            synchronized(fpsLock) {
                cameraTimestamps.clear()
                screenTimestamps.clear()
            }
            _uiState.update {
                it.copy(
                    connectionStatus = ConnectionStatus.DISCONNECTED,
                    connectedAddress = "",
                    realTimeTransportState = "Offline",
                    lastDisconnectReason = reason,
                    isReconnecting = false,
                    hasActiveSession = false,
                    telemetry = null,
                hostHealthTelemetry = null,
                    lastTelemetryReceivedMs = 0L,
                    lastPingMs = null,
                    cameraFrame = null,
                    screenFrame = null,
                    cameraFrameCount = 0L,
                    screenFrameCount = 0L,
                    cameraFps = 0f,
                    screenFps = 0f,
                    cameraFrameKb = 0,
                    screenFrameKb = 0,
                    audioLevelDb = AudioDsp.SILENCE_DB,
                    audioPacketsReceived = 0L,
                    audioRecording = false,
                    audioRecordingSec = 0,
                    liveFaceTracks = emptyMap(),
                )
            }
        }
        val logTitle = if (isTransientHandoff) "Network Handoff" else "Disconnected"
        addLog(logTitle, reason, isError = isError && !isTransientHandoff)
        if ((!userInitiatedDisconnect) && _uiState.value.alertConfig.watchdogEnabled) {
            if (isTransientHandoff) {
                // Suppress immediate false "Host offline" alert during Wi-Fi/Cellular/Tailscale handoff;
                // escalate only if reconnect does not succeed before grace timeout.
                handoffGraceJob?.cancel()
                handoffGraceJob = scope.launch {
                    delay(12_500L)
                    if (!isActive || userInitiatedDisconnect) return@launch
                    val checkMs = System.currentTimeMillis()
                    if (_uiState.value.connectionStatus != ConnectionStatus.CONNECTED &&
                        linkTransitionTracker.evaluateGraceTimeout(checkMs)
                    ) {
                        updateLinkHealthSummary(checkMs)
                        diagnosticRingBuffer.warn("Link", "Handoff grace expired without reconnect", checkMs)
                        maybeFireAlert(
                            alertRuleEngine.evaluateHostOffline(
                                currentHostLabel(),
                                _uiState.value.alertConfig,
                                checkMs,
                            ),
                        )
                    }
                }
            } else {
                maybeFireAlert(
                    alertRuleEngine.evaluateHostOffline(
                        currentHostLabel(),
                        _uiState.value.alertConfig,
                        nowMs,
                    ),
                )
            }
        }
        if (uiInForeground && (!discoveryRunning) && !willAutoReconnect) {
            startDiscovery()
        }
    }

    private fun scheduleAutoReconnectWithDelay(
        delayOverrideMs: Long?,
    ) {
        val (targetHost, targetPort) = currentTarget ?: return
        if (userInitiatedDisconnect || (!_uiState.value.autoReconnectEnabled)) return
        failoverTransport.maybeScheduleAutoReconnect(
            host = targetHost,
            port = targetPort,
            telemetryAllAddresses = null,
            preference = routePreference,
            initialDelayMs = delayOverrideMs ?: BASE_RECONNECT_DELAY_MS,
        )
    }

    private fun addLog(title: String, detail: String, isError: Boolean = false) {
        val nowMs = System.currentTimeMillis()
        if (isError) {
            Log.w(TAG, "$title: $detail")
            diagnosticRingBuffer.warn(title, detail, nowMs)
        } else {
            Log.i(TAG, "$title: $detail")
            diagnosticRingBuffer.info(title, detail, nowMs)
        }
        val entry = ActivityLogEntry(
            timestampMs = nowMs,
            title = title,
            detail = detail,
            isError = isError,
        )
        _uiState.update { state ->
            state.copy(logs = (listOf(entry) + state.logs).take(30))
        }
    }

    companion object {
        private const val TAG = "RemoteMonitorViewer"
        private const val VIEWER_PREFS = "remote_monitor_viewer_prefs"
        private const val KEY_AUTO_SYNC_FORENSIC = "auto_sync_forensic_enabled"
        private const val KEY_WATCHDOG_ENABLED = "watchdog_enabled"
        private const val KEY_ALERT_LIVE_PERSON = "alert_on_live_person"
        private const val KEY_ALERT_AMBIENT_DRIFT = "alert_on_ambient_drift"
        private const val KEY_ALERT_LOW_BATTERY = "alert_on_low_host_battery"
        private const val KEY_ALERT_KEYWORDS = "alert_keywords"
        private const val KEY_ALERT_COOLDOWN = "alert_cooldown_sec"
        private const val KEY_FACE_RECOGNITION_CONFIG = "face_recognition_config_v1"
        private const val MAX_ALERT_KEYWORDS = 50
        private const val MAX_ALERT_KEYWORD_CHARS = 48
        private const val MIN_ALERT_COOLDOWN_SEC = 5
        private const val MAX_ALERT_COOLDOWN_SEC = 300
        private const val MAX_FORENSIC_AUTO_RETRIES = 2
        private const val MAX_CONTINUOUS_TRANSCRIBE_FAILURES = 5
        private const val FORENSIC_AUTO_SYNC_MAX_PING_MS = 1_800L
        private const val RTT_PROBE_NORMAL_INTERVAL_MS = 10_000L
        private const val RTT_PROBE_DEFERRED_INTERVAL_MS = 8_000L
        private const val MAX_VIDEO_DECODE_QUEUE = 10
        internal const val CONNECT_TIMEOUT_MS = 10_000
        internal const val CANDIDATE_CONNECT_TIMEOUT_MS = 10_000L
        private const val BASE_RECONNECT_DELAY_MS = 500L
        private const val MAX_RECONNECT_DELAY_MS = 15_000L
        private const val CC_CIRCUIT_THRESHOLD = 3
        private const val CC_BASE_COOLDOWN_MS = 30_000L
        private const val CC_MAX_COOLDOWN_MS = 300_000L
        private const val READ_TIMEOUT_MS = 20_000
        private const val HEARTBEAT_LEASE_TIMEOUT_MS = 45_000L
        internal const val FACE_TRACK_TTL_MS = 10_000L
        private val HEARTBEAT_INTERVAL = 5.seconds
        private val EMPTY_BYTES = ByteArray(0)

        internal fun buildTranscriptDigestJson(
            tsMs: Long,
            roomId: String?,
            summary: String,
            transcript: String,
            qualityFlag: TranscriptQualityFlag,
            avgDbfs: Float?,
            roomSource: String?,
            forensicSegmentId: String? = null,
            speaker: String? = null,
            provider: String? = null,
            latencyMs: Long? = null,
            agreementPct: Int? = null,
            confidence: Float? = null,
            corroborated: Boolean? = null,
            corroborationTag: String? = null,
            acousticNotes: String? = null,
        ): JSONObject {
            val cleanTranscript = TranscriptCleaner.stripDanglingTagLines(transcript)
            val (bnText, enText) = TranscriptCleaner.splitBilingualDisplay(cleanTranscript)
            val safeDb = avgDbfs?.takeIf { it.isFinite() }?.let {
                ((it.coerceIn(AudioDsp.SILENCE_DB, 0f) * 10f).roundToInt() / 10.0)
            }
            val safeConf = confidence?.takeIf { it.isFinite() }?.let {
                ((it.coerceIn(0f, 1f) * 100f).roundToInt() / 100.0)
            }
            val safeSource = roomSource?.trim()?.takeIf { it.isNotEmpty() } ?: "MID_ROOM:LIVE_PERSON"
            return JSONObject().apply {
                put("ts", tsMs)
                put("room", roomId?.takeIf { it.isNotBlank() } ?: JSONObject.NULL)
                put("summary", summary)
                put("transcript", cleanTranscript)
                if (bnText.isNotEmpty()) put("bnText", bnText)
                if (enText.isNotEmpty()) put("enText", enText)
                put("qualityFlag", qualityFlag.name)
                put("quality_flag", qualityFlag.name)
                put("avgDbfs", safeDb ?: JSONObject.NULL)
                put("avg_dbfs", safeDb ?: JSONObject.NULL)
                put("roomSource", safeSource)
                put("room_source", safeSource)
                if (!speaker.isNullOrBlank()) put("speaker", speaker.trim())
                if (!provider.isNullOrBlank()) put("provider", provider.trim())
                if (latencyMs != null && latencyMs > 0L) put("latencyMs", latencyMs)
                if (agreementPct != null && agreementPct in 0..100) put("agreementPct", agreementPct)
                if (safeConf != null) put("confidence", safeConf)
                if (corroborated != null) put("corroborated", corroborated)
                if (!corroborationTag.isNullOrBlank()) put("corroborationTag", corroborationTag.trim())
                if (!acousticNotes.isNullOrBlank()) put("acousticNotes", acousticNotes.trim())
                if (!forensicSegmentId.isNullOrBlank()) {
                    put("forensicSegmentId", forensicSegmentId)
                    put("forensic_segment_id", forensicSegmentId)
                }
            }
        }

        @Volatile
        private var instance: ViewerClient? = null

        fun getInstance(context: Context): ViewerClient =
            instance ?: synchronized(this) {
                instance ?: ViewerClient(context.applicationContext).also { instance = it }
            }.also {
                // Bundle on-device ML models from assets into filesDir/ml/ at startup.
                // Models already present are not overwritten.
                try {
                    com.shamim.remotemonitor.viewer.ml.ModelBundle.ensureModelsAvailable(it.appContext)
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to bundle ML models: ${e.message}")
                }
            }
    }
}

internal fun isFrontCameraActive(telemetry: WireMessage.TelemetrySnapshot?): Boolean {
    return telemetry != null && (telemetry.cameraLens == CameraLens.FRONT ||
            telemetry.activeCameraLabel.contains("front", ignoreCase = true))
}

internal fun collectVisibleFaceLabels(
    liveFaceTracks: Map<Int, LiveFaceTrack>,
    latestMotionSummary: MotionSceneSummary?,
    lastMotionTimestampMs: Long,
    nowMs: Long = System.currentTimeMillis(),
    maxAgeMs: Long = 6_000L,
): List<String> {
    val labels = LinkedHashSet<String>()
    liveFaceTracks.values
        .filter { (nowMs - it.receivedAtMs) in 0L..maxAgeMs }
        .forEach { track ->
            labels.add(track.displayName.trim().ifBlank { "Face" })
        }
    if (latestMotionSummary != null && (nowMs - lastMotionTimestampMs) in 0L..maxAgeMs) {
        latestMotionSummary.regions
            .filter { it.kind.equals("face", ignoreCase = true) }
            .forEach { region ->
                val clean = region.label.trim()
                if (clean.isNotEmpty()) labels.add(clean) else labels.add("Face")
            }
    }
    return labels.toList()
}

private fun isGenericFaceLabel(label: String): Boolean {
    val trimmed = label.trim()
    return trimmed.isEmpty() || trimmed.equals("Face", ignoreCase = true) ||
            trimmed.startsWith("Face ", ignoreCase = true) ||
            trimmed.startsWith("Face(", ignoreCase = true) ||
            trimmed.startsWith("Face#", ignoreCase = true) ||
            trimmed.equals("Unknown", ignoreCase = true)
}

private fun isGenericSpeakerLabel(label: String): Boolean {
    val trimmed = label.trim()
    if (trimmed.isEmpty()) return true
    val lower = trimmed.lowercase(Locale.US)
    return lower == "unknown" || lower == "live person" || lower == "person" || Regex("""^speaker[\s_#-]?\d+$""", RegexOption.IGNORE_CASE).matches(trimmed)
}

/**
 * Combines persistent [AdaptiveMemoryEngine] hints with live room context:
 * active camera facing, visible faces, known household family members, and any
 * active background cricket/high-band chirp drift so transcription models focus
 * on speech at the front camera and quieter family voices in another room.
 */
internal fun buildLiveTranscriptionContextHints(
    baseHints: String,
    telemetry: WireMessage.TelemetrySnapshot?,
    familyMembers: List<FamilyMember>,
    liveFaceTracks: Map<Int, LiveFaceTrack>,
    latestMotionSummary: MotionSceneSummary?,
    lastMotionTimestampMs: Long,
    ambientDriftEvents: List<AmbientDriftEvent>,
    nowMs: Long = System.currentTimeMillis(),
    steadyCricketsActive: Boolean = false,
    subjectRestingOrLayingDown: Boolean = false,
): String {
    val extraLines = ArrayList<String>()

    val isFrontCam = isFrontCameraActive(telemetry)
    val visibleFaces = collectVisibleFaceLabels(
        liveFaceTracks = liveFaceTracks,
        latestMotionSummary = latestMotionSummary,
        lastMotionTimestampMs = lastMotionTimestampMs,
        nowMs = nowMs,
    )
    val recognizedFaces = visibleFaces.filterNot(::isGenericFaceLabel).distinct()
    val summaryFresh = latestMotionSummary != null && (nowMs - lastMotionTimestampMs) in 0L..12_000L
    val isResting = subjectRestingOrLayingDown ||
            (summaryFresh && PostureHeuristic.isSummarySubjectRestingOrLayingDown(
                latestMotionSummary
            ))
    if (telemetry != null || visibleFaces.isNotEmpty()) {
        val camName = when {
            isFrontCam -> "Front Camera"
            telemetry?.activeCameraLabel?.isNotBlank() == true -> telemetry.activeCameraLabel
            telemetry != null -> "${telemetry.cameraLens.label} Camera"
            else -> "Camera"
        }
        val faceDesc = when {
            recognizedFaces.isNotEmpty() -> "visible face(s): ${recognizedFaces.joinToString(", ")}"
            visibleFaces.isNotEmpty() -> "unlabeled person visible at $camName"
            else -> "no face currently visible on $camName"
        }
        val postureNote = if (isResting) {
            "; posture: laying down/resting quietly — do NOT assume distant or other-room voices belong to this resting person"
        } else {
            ""
        }
        extraLines.add("Live scene: $camName active ($faceDesc$postureNote).")
    }

    if (familyMembers.isNotEmpty()) {
        val memberList = familyMembers.take(10).joinToString(", ") { m ->
            val aliasNote = m.aliases
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .take(3)
                .takeIf { it.isNotEmpty() }
                ?.joinToString("/")
            if (aliasNote != null) {
                "${m.displayName} (${m.role.name}, aka $aliasNote)"
            } else {
                "${m.displayName} (${m.role.name})"
            }
        }
        extraLines.add("Household members: $memberList (voices may be near the camera or speaking from another room).")
    }

    val recentCricketDrift = ambientDriftEvents.any { ev ->
        (nowMs - ev.timestampUtcMs) in 0L..300_000L &&
                (ev.acousticClass.contains(
                    "cricket",
                    ignoreCase = true
                ) || ev.band.id == "4kHz-8kHz")
    }
    if (recentCricketDrift || steadyCricketsActive) {
        extraLines.add(
            "Background noise: continuous high-frequency crickets/insect chirping detected — ignore crickets as non-speech ambient noise and prioritize intelligible speech at the front camera or quieter voices from another room.",
        )
    }

    if (extraLines.isEmpty()) return baseHints
    return buildString {
        if (baseHints.isNotBlank()) {
            appendLine(baseHints.trim())
        }
        extraLines.forEach { appendLine(it) }
    }.trim()
}

/**
 * Enriches a diarized [AudioSourceType.LIVE_PERSON] speaker label with spatial context:
 * - Near-field speech visually corroborated at the Front Camera -> `"<Name> (Front Cam)"` or `"Front Camera"`
 * - Distant/reverberant speech, voices conflicting with the visible recognized face, or speech heard
 *   while the front-camera subject is laying down/resting quietly -> `"<Speaker> (Another Room)"`
 */
internal fun resolveSpatialSpeakerLabel(
    baseSpeaker: String,
    sourceType: AudioSourceType,
    levelDb: Float,
    corroboratedVisual: Boolean,
    isFrontCamera: Boolean,
    visibleFaceLabels: List<String>,
    speechProximity: SpeechProximity? = null,
    frontCameraSubjectResting: Boolean = false,
): String {
    if (sourceType != AudioSourceType.LIVE_PERSON) return baseSpeaker
    val trimmed = baseSpeaker.trim()
    if (
        trimmed.contains("(Front Cam)", ignoreCase = true) ||
        trimmed.equals("Front Camera", ignoreCase = true) ||
        trimmed.contains("(Another Room)", ignoreCase = true)
    ) {
        return trimmed
    }

    val recognizedFaces = visibleFaceLabels.filterNot(::isGenericFaceLabel).distinct()
    val hasVisibleFace = visibleFaceLabels.isNotEmpty()
    val genericSpeaker = isGenericSpeakerLabel(trimmed)
    val speakerConflictsWithVisibleFace = !genericSpeaker &&
            recognizedFaces.isNotEmpty() &&
            recognizedFaces.none { it.equals(trimmed, ignoreCase = true) }

    // 1. Acoustic proximity explicitly places the voice in another room — never attribute to Front Cam
    // even if someone (e.g., Lubna laying down) is visible on camera.
    if (speechProximity == SpeechProximity.ANOTHER_ROOM) {
        val core = trimmed.ifBlank { "Speaker 1" }
        return "$core (Another Room)"
    }

    // 2. Enrolled/recognized voiceprint disagrees with the only visible recognized face(s) on camera
    // (e.g., Mother/Father/Brother speaking while Lubna is visible on the front camera).
    if (speakerConflictsWithVisibleFace) {
        val likelyAnotherRoom = speechProximity == SpeechProximity.MID_ROOM ||
                frontCameraSubjectResting ||
                levelDb <= -34f ||
                !corroboratedVisual
        return if (likelyAnotherRoom) "$trimmed (Another Room)" else trimmed
    }

    // 3. Near-field speaker actively facing the front camera.
    // When the visible subject is laying down/resting, require strong near-field evidence
    // (loud speech-band RMS and NEAR_FIELD proximity) before attributing speech to Front Cam.
    val nearFieldEligible = if (frontCameraSubjectResting) {
        isFrontCamera &&
                levelDb >= -30f &&
                (speechProximity == null || speechProximity == SpeechProximity.NEAR_FIELD) &&
                (corroboratedVisual || hasVisibleFace)
    } else {
        val proximityAllowsFrontCam = speechProximity == null ||
                speechProximity == SpeechProximity.NEAR_FIELD ||
                (speechProximity == SpeechProximity.MID_ROOM && levelDb >= -32f)
        isFrontCamera &&
                levelDb >= -38f &&
                proximityAllowsFrontCam &&
                (corroboratedVisual || (hasVisibleFace && levelDb >= -36f))
    }
    if (nearFieldEligible) {
        return when {
            !genericSpeaker -> "$trimmed (Front Cam)"
            recognizedFaces.size == 1 -> "${recognizedFaces.first()} (Front Cam)"
            else -> "Front Camera"
        }
    }

    // 4. Distant / faint / uncorroborated voice speaking from another room (off-camera)
    val restingAnotherRoom = frontCameraSubjectResting &&
            speechProximity != SpeechProximity.NEAR_FIELD &&
            (levelDb <= -33f || !corroboratedVisual)
    val quietOffCamera = !corroboratedVisual && levelDb <= -38f
    if (restingAnotherRoom || quietOffCamera) {
        val core = trimmed.ifBlank { "Speaker 1" }
        return "$core (Another Room)"
    }

    // 5. Visually corroborated on rear camera with a single named active face
    if (corroboratedVisual && !frontCameraSubjectResting && genericSpeaker && recognizedFaces.size == 1) {
        return recognizedFaces.first()
    }

    return trimmed.ifBlank { "Speaker 1" }
}

// -----------------------------------------------------------------------------
// Explicit (host, port) candidate ranking, leak-free sockets, and failover jobs
// -----------------------------------------------------------------------------

data class ConnectionCandidate(
    val host: String,
    val port: Int,
) {
    var source: String = "primary"
        private set

    constructor(host: String, port: Int, source: String) : this(host, port) {
        this.source = source
    }
}

data class DiscoveredEndpoint(
    val host: String,
    val port: Int,
    val hostId: String? = null,
)

enum class RoutePreference {
    /** Keeps the explicit (host, port) first, then ranks fallback addresses LAN -> Tailscale -> Loopback -> Other. */
    PRIMARY_FIRST,
    /** Prefers RFC1918 LAN addresses first, then Tailscale CGNAT (100.64.0.0/10), Loopback, Other. */
    LAN_FIRST,
    /** Prefers Tailscale CGNAT (100.64.0.0/10) first, then RFC1918 LAN, Loopback, Other. */
    TAILSCALE_FIRST,
}

enum class AddressClass {
    LAN,
    TAILSCALE,
    LOOPBACK,
    OTHER,
}

object AddressClassifier {
    fun classify(rawHost: String): AddressClass {
        val host = rawHost.trim().lowercase()
        if (host == "localhost" || host == "::1") return AddressClass.LOOPBACK
        if (host == "android-device" || host.endsWith(".tailscale.net") || host.contains("tailscale")) return AddressClass.TAILSCALE

        val octets = parseIpv4Octets(host) ?: return AddressClass.OTHER
        val o0 = octets[0]
        val o1 = octets[1]

        return when {
            o0 == 127 -> AddressClass.LOOPBACK
            o0 == 100 && o1 in 64..127 -> AddressClass.TAILSCALE // Tailscale CGNAT 100.64.0.0/10
            o0 == 10 -> AddressClass.LAN
            o0 == 192 && o1 == 168 -> AddressClass.LAN
            o0 == 172 && o1 in 16..31 -> AddressClass.LAN
            else -> AddressClass.OTHER
        }
    }

    internal fun parseIpv4Octets(host: String): IntArray? {
        val parts = host.split('.')
        if (parts.size != 4) return null
        val out = IntArray(4)
        for (i in 0..3) {
            val value = parts[i].toIntOrNull() ?: return null
            if (value !in 0..255) return null
            out[i] = value
        }
        return out
    }
}

internal fun resolveRealTimeTransportState(
    connectionStatus: ConnectionStatus,
    activeEndpointHost: String?,
    hasVpn: Boolean,
): String {
    if (connectionStatus == ConnectionStatus.DISCONNECTED) return "Offline"
    val host = activeEndpointHost?.trim().orEmpty()
    val addressClass = AddressClassifier.classify(host)
    return when {
        addressClass == AddressClass.TAILSCALE -> {
            if (hasVpn) "Tailscale Direct" else "Tailscale DERP/VPN"
        }
        addressClass == AddressClass.LAN -> "LAN Fallback"
        hasVpn -> "Tailscale DERP/VPN"
        host.isNotEmpty() -> "LAN Fallback"
        else -> "Offline"
    }
}

interface ClientSocket : Closeable {
    val isClosed: Boolean

    /**
     * Suspends until the next payload frame arrives.
     * Returns null on clean EOF, or throws on transport failure.
     */
    suspend fun readFrame(): ByteArray?

    override fun close()
}

interface SocketFactory {
    suspend fun open(candidate: ConnectionCandidate, timeoutMs: Int = 3_000): ClientSocket
}

interface LanDiscovery {
    fun currentEndpoints(): List<DiscoveredEndpoint>
}

sealed interface ViewerConnectionState {
    val isConnected: Boolean
        get() = this is ConnectedTailscale || this is FallbackActive || this is Connected
    val isConnecting: Boolean
        get() = this is ProbingPrimary || this is Reconnecting || this is Connecting

    data object Disconnected : ViewerConnectionState
    /** Primary route probing (Tailscale peer 100.x.y.z or specified primary). */
    data class ProbingPrimary(val candidate: ConnectionCandidate, val attempt: Int = 1) : ViewerConnectionState
    /** Connected via active Tailscale peer route. */
    data class ConnectedTailscale(val endpoint: ConnectionCandidate, val latencyMs: Long? = null) : ViewerConnectionState
    /** Connected via LAN or secondary fallback route. */
    data class FallbackActive(val endpoint: ConnectionCandidate, val latencyMs: Long? = null, val reason: String? = null) : ViewerConnectionState
    /** Reconnecting with bounded exponential backoff and jitter. */
    data class Reconnecting(val attempt: Int, val backoffMs: Long, val candidate: ConnectionCandidate? = null) : ViewerConnectionState

    // Legacy compatibility states
    data class Connecting(val candidate: ConnectionCandidate, val attempt: Int) : ViewerConnectionState
    data class Connected(val endpoint: ConnectionCandidate) : ViewerConnectionState
    data class Failed(val lastError: String?) : ViewerConnectionState
}

internal fun parseCandidateAddresses(raw: String): List<String> =
    raw.split(Regex("[,;\\s]+"))
        .map { it.trim() }
        .filter { it.isNotEmpty() && it != "0.0.0.0" }

internal fun isPrivateLanIpv4Address(ip: String): Boolean =
    AddressClassifier.classify(ip) == AddressClass.LAN

private fun priorityForLanFirst(host: String): Int {
    val isIpv4 = AddressClassifier.parseIpv4Octets(host) != null
    return when (AddressClassifier.classify(host)) {
        AddressClass.LAN -> 0
        AddressClass.TAILSCALE -> if (isIpv4) 1 else 2
        AddressClass.LOOPBACK -> 3
        AddressClass.OTHER -> 4
    }
}

private fun priorityForTailscaleFirst(host: String): Int {
    val isIpv4 = AddressClassifier.parseIpv4Octets(host) != null
    return when (AddressClassifier.classify(host)) {
        AddressClass.TAILSCALE -> if (isIpv4) 0 else 1
        AddressClass.LAN -> 2
        AddressClass.LOOPBACK -> 3
        AddressClass.OTHER -> 4
    }
}

private fun applyRoutePreference(
    uniqueList: List<ConnectionCandidate>,
    preference: RoutePreference,
): List<ConnectionCandidate> {
    if (uniqueList.size <= 1) return uniqueList
    return when (preference) {
        RoutePreference.PRIMARY_FIRST -> {
            val head = uniqueList.first()
            val tail = uniqueList.drop(1).sortedBy { priorityForLanFirst(it.host) }
            listOf(head) + tail
        }
        RoutePreference.LAN_FIRST -> {
            uniqueList.sortedBy { priorityForLanFirst(it.host) }
        }
        RoutePreference.TAILSCALE_FIRST -> {
            uniqueList.sortedBy { priorityForTailscaleFirst(it.host) }
        }
    }
}

private fun discoveredMatchesHostIdentity(serviceName: String, identityTokens: List<String>): Boolean {
    val cleanService = serviceName.trim()
    if (cleanService.isEmpty()) return false
    val strippedService = cleanService
        .removePrefix("RemoteMonitor-")
        .removePrefix("RemoteMonitor ")
        .trim()
    return identityTokens.any { rawToken ->
        val token = rawToken.trim()
        if (token.isEmpty()) return@any false
        cleanService.contains(token, ignoreCase = true) ||
            (strippedService.length >= 3 && token.contains(strippedService, ignoreCase = true))
    }
}

/**
 * Builds a deterministic, deduplicated priority-ordered candidate list for the explicit
 * target ([primaryHost], [primaryPort]):
 * 1. Explicit primary target ([primaryHost], [primaryPort])
 * 2. Alternate addresses reported in `telemetry.allAddresses` (or `telemetry.ipAddress` if blank)
 * 3. Matching discovered LAN host(s) on [primaryPort]
 * Then applies [preference] ordering cleanly while preserving deterministic tie-breaking.
 */
internal fun buildConnectionCandidates(
    primaryHost: String,
    primaryPort: Int,
    telemetry: WireMessage.TelemetrySnapshot? = null,
    discoveredHosts: List<DiscoveredHost> = emptyList(),
    expectedHostLabel: String = "",
    preference: RoutePreference = RoutePreference.PRIMARY_FIRST,
): List<ConnectionCandidate> {
    val trimmedPrimary = primaryHost.trim()
    if (trimmedPrimary.isEmpty() || primaryPort !in 1..65535) return emptyList()

    val out = ArrayList<ConnectionCandidate>()
    val seen = HashSet<Pair<String, Int>>()

    fun addCandidate(host: String, port: Int, source: String) {
        val normalized = host.trim()
        if (normalized.isEmpty() || normalized == "0.0.0.0" || port !in 1..65535) return
        if (seen.add(normalized to port)) {
            out.add(ConnectionCandidate(normalized, port, source))
        }
    }

    // 1. Primary target.
    addCandidate(trimmedPrimary, primaryPort, "primary")

    // 2. Host addresses reported via telemetry.allAddresses.
    val telemetryAddresses = telemetry?.let { snap ->
        val raw = snap.allAddresses.ifBlank { snap.ipAddress }
        parseCandidateAddresses(raw)
    }.orEmpty()
    telemetryAddresses.forEach { addr ->
        addCandidate(addr, primaryPort, "telemetry")
    }

    // 3. Matching discovered LAN hosts on the corresponding port.
    val knownAddresses = buildSet {
        add(trimmedPrimary)
        addAll(telemetryAddresses)
        telemetry?.ipAddress?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it) }
    }
    val identityTokens = buildList {
        telemetry?.model?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it) }
        telemetry?.deviceName?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it) }
        expectedHostLabel.trim().takeIf { it.isNotEmpty() }?.let { add(it) }
    }

    val matchingDiscovered = discoveredHosts
        .filter { discovered ->
            discovered.port == primaryPort && discovered.hostAddress.trim().isNotEmpty()
        }
        .filter { discovered ->
            val addr = discovered.hostAddress.trim()
            when {
                addr in knownAddresses -> true
                identityTokens.isNotEmpty() -> discoveredMatchesHostIdentity(discovered.serviceName, identityTokens)
                else -> isPrivateLanIpv4Address(addr)
            }
        }
        .sortedBy { discovered ->
            priorityForLanFirst(discovered.hostAddress.trim())
        }
    matchingDiscovered.forEach { discovered ->
        addCandidate(discovered.hostAddress, discovered.port, "discovered")
    }

    return applyRoutePreference(out, preference)
}

/**
 * Failover, candidate-ranking, live-telemetry reconnect, and leak-free socket lifecycle
 * engine used directly by [ViewerClient] in production and exercised with virtual time
 * and fake sockets in `ViewerClientTest`.
 */
class ViewerFailoverTransport(
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val socketFactory: SocketFactory = JvmSocketFactory(dispatcher),
    private val lanDiscovery: LanDiscovery,
    var routePreference: RoutePreference = RoutePreference.PRIMARY_FIRST,
    private val baseReconnectDelayMs: Long = 1_000L,
    private val maxReconnectDelayMs: Long = 15_000L,
    private val maxReconnectAttempts: Int = 5,
    private val connectTimeoutMs: Int = 3_000,
    private val heartbeatTimeoutMs: Long = 10_000L,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val onFrameReceived: (ByteArray) -> Unit = {},
    private val shouldAutoReconnect: () -> Boolean = { true },
    private val hostIdentityTokensProvider: (ConnectionCandidate) -> List<String> = { emptyList() },
    private val requireLanWhenCold: Boolean = false,
    private val onBeforeCandidateAttempt: (candidate: ConnectionCandidate, attempt: Int, candidateIndex: Int, totalCandidates: Int) -> Unit = { _, _, _, _ -> },
    private val onCandidateAttemptFailed: (candidate: ConnectionCandidate, error: Throwable) -> Unit = { _, _ -> },
    private val onConnectedCallback: (socket: ClientSocket, endpoint: ConnectionCandidate, reconnectAnchor: ConnectionCandidate) -> Unit = { _, _, _ -> },
    private val onTransportDroppedCallback: (reason: String, willAutoReconnect: Boolean) -> Unit = { _, _ -> },
    private val onReconnectDelayScheduled: (anchor: ConnectionCandidate, delayMs: Long, attemptNumber: Int) -> Unit = { _, _, _ -> },
    private val onAllCandidatesFailedCallback: (lastError: String?) -> Unit = {},
    private val enableBackoffJitter: Boolean = false,
    private val fleet: FleetAddresses = FleetAddresses.EMPTY,
) {
    // User/UI-owned target state: never overwritten by background failover cycles.
    var hostIpInput: String = ""
    var currentTarget: ConnectionCandidate? = null

    private val _connectionState = MutableStateFlow<ViewerConnectionState>(ViewerConnectionState.Disconnected)
    val connectionState: StateFlow<ViewerConnectionState> = _connectionState.asStateFlow()

    @Volatile
    var activeEndpoint: ConnectionCandidate? = null
        private set

    @Volatile
    internal var candidateJob: Job? = null
        private set

    @Volatile
    internal var sessionJob: Job? = null
        private set

    private val socketLock = Any()
    private var activeSocket: ClientSocket? = null
    private var inFlightSocket: ClientSocket? = null
    private var activeReconnectAnchor: ConnectionCandidate? = null
    private var activeRoutePreference: RoutePreference = routePreference

    // Latest host addresses learned from telemetry frames for live reconnect failover.
    private val latestTelemetryAddresses = AtomicReference<List<String>>(emptyList())

    @Volatile
    private var lastHeartbeatAtMs: Long = 0L

    @Volatile
    private var isUserDisconnected: Boolean = false

    fun latestTelemetryAddressesSnapshot(): List<String> = latestTelemetryAddresses.get()

    fun isReconnectPending(): Boolean = candidateJob?.isActive == true

    /**
     * Explicit user-initiated connect. Updates target fields, resets stale telemetry
     * if switching hosts, cancels any prior session/candidate sweep, and starts immediate
     * candidate evaluation.
     */
    fun connect(
        host: String,
        port: Int,
        telemetryAllAddresses: List<String> = latestTelemetryAddresses.get(),
        preference: RoutePreference = routePreference,
        isSameHostHint: Boolean? = null,
    ) {
        val normalizedHost = host.trim()
        require(normalizedHost.isNotEmpty()) { "Host must not be blank" }
        require(port in 1..65535) { "Port out of range: $port" }

        val target = ConnectionCandidate(normalizedHost, port)
        val switchingHosts = isSameHostHint?.not() ?: (currentTarget != null && currentTarget != target)
        if (switchingHosts) {
            latestTelemetryAddresses.set(emptyList())
        }

        cancelCandidateJobAndCloseInFlight()
        cancelSessionJob()
        closeActiveSocket()
        activeEndpoint = null

        isUserDisconnected = false
        hostIpInput = normalizedHost
        currentTarget = target

        val sanitizedTelemetry = sanitizeAddresses(telemetryAllAddresses)
        if (sanitizedTelemetry.isNotEmpty()) {
            latestTelemetryAddresses.set(sanitizedTelemetry)
        }

        startCandidateEvaluation(
            host = normalizedHost,
            port = port,
            telemetryAllAddresses = latestTelemetryAddresses.get(),
            preference = preference,
            initialDelayMs = 0L,
            autoRetry = true,
        )
    }

    /**
     * Updates cached telemetry.allAddresses and refreshes the liveness heartbeat timestamp.
     * Subsequent live reconnects automatically fold these addresses into candidate ranking.
     */
    fun onTelemetryUpdate(allAddresses: List<String>) {
        latestTelemetryAddresses.set(sanitizeAddresses(allAddresses))
        lastHeartbeatAtMs = clockMs()
    }

    /**
     * Refreshes heartbeat timestamp when non-telemetry keepalive or media frames arrive.
     */
    fun onHeartbeatReceived() {
        lastHeartbeatAtMs = clockMs()
    }

    internal fun isEmulator(): Boolean {
        val fingerprint = android.os.Build.FINGERPRINT?.lowercase().orEmpty()
        val model = android.os.Build.MODEL?.lowercase().orEmpty()
        val hardware = android.os.Build.HARDWARE?.lowercase().orEmpty()
        val product = android.os.Build.PRODUCT?.lowercase().orEmpty()
        return fingerprint.contains("generic") ||
            fingerprint.contains("emulator") ||
            model.contains("google_sdk") ||
            model.contains("emulator") ||
            model.contains("sdk_gphone64") ||
            hardware.contains("goldfish") ||
            hardware.contains("ranchu") ||
            product.contains("sdk_gphone64")
    }

    internal fun resolveHostAliases(rawHost: String): List<String> {
        val trimmed = rawHost.trim()
        val host = trimmed.lowercase()
        // Fleet addresses come from local config (FleetConfig); blank means unknown.
        val hostIp = fleet.hostIp.lowercase()
        val emuIp = fleet.emulatorIp.lowercase()
        val emuFallback = if (isEmulator()) listOf(emuIp, "10.0.2.2", "127.0.0.1") else emptyList()
        val baseList = when {
            host == FleetAddresses.PRIMARY_HOST_NAME || host == "android-device.tailscale.net" ->
                listOf(hostIp, trimmed)
            hostIp.isNotEmpty() && host == hostIp ->
                listOf(trimmed, FleetAddresses.PRIMARY_HOST_NAME)
            (emuIp.isNotEmpty() && host == emuIp) || host == "127.0.0.1" || host == "localhost" ->
                listOf(trimmed, emuIp, "10.0.2.2", "127.0.0.1")
            host == "10.0.2.2" ->
                listOf(trimmed, "127.0.0.1", emuIp)
            else ->
                listOf(trimmed)
        }
        return (baseList + emuFallback).filter { it.isNotEmpty() }.distinct()
    }

    internal fun isSameHostAlias(host1: String, host2: String): Boolean {
        if (host1.equals(host2, ignoreCase = true)) return true
        val aliases1 = resolveHostAliases(host1)
        val aliases2 = resolveHostAliases(host2)
        return aliases1.any { a1 -> aliases2.any { a2 -> a1.equals(a2, ignoreCase = true) } }
    }

    /**
     * Pure candidate ranking driven strictly by explicit (host, port) inputs and RoutePreference.
     * Deduplicates candidates deterministically while preserving tie-break priority:
     * explicit primary -> telemetry.allAddresses -> matching discovered LAN endpoints.
     */
    fun rankCandidates(
        host: String,
        port: Int,
        telemetryAllAddresses: List<String> = emptyList(),
        preference: RoutePreference = routePreference,
    ): List<ConnectionCandidate> {
        val normalizedHost = host.trim()
        if (normalizedHost.isEmpty() || port !in 1..65535) return emptyList()

        val primary = ConnectionCandidate(normalizedHost, port, "primary")
        val ordered = LinkedHashSet<ConnectionCandidate>()

        val aliases = resolveHostAliases(normalizedHost)
        aliases.forEach { alias ->
            ordered += ConnectionCandidate(alias, port, if (alias == normalizedHost) "primary" else "alias")
        }

        val sanitizedTelemetry = sanitizeAddresses(telemetryAllAddresses)
        sanitizedTelemetry.forEach { address ->
            ordered += ConnectionCandidate(address, port, "telemetry")
        }

        val knownAddresses = buildSet {
            addAll(aliases)
            addAll(sanitizedTelemetry)
        }
        val identityTokens = hostIdentityTokensProvider(primary)

        lanDiscovery.currentEndpoints()
            .asSequence()
            .filter { it.port == port }
            .map { endpoint -> endpoint.host.trim() to endpoint.hostId }
            .filter { (lanHost, _) -> lanHost.isNotEmpty() && lanHost != "0.0.0.0" }
            .filter { (lanHost, hostId) ->
                when {
                    lanHost in knownAddresses -> true
                    identityTokens.isNotEmpty() ->
                        hostId != null && discoveredMatchesHostIdentity(hostId, identityTokens)
                    requireLanWhenCold -> AddressClassifier.classify(lanHost) == AddressClass.LAN
                    else -> true
                }
            }
            .forEach { (lanHost, _) ->
                ordered += ConnectionCandidate(lanHost, port, "discovered")
            }

        return applyRoutePreference(ordered.toList(), preference)
    }

    /**
     * Schedules background candidate cycling for the same host without mutating
     * hostIpInput or currentTarget. Uses explicit telemetryAllAddresses when provided,
     * falling back to the latest live telemetry addresses.
     */
    fun maybeScheduleAutoReconnect(
        host: String,
        port: Int,
        telemetryAllAddresses: List<String>? = null,
        preference: RoutePreference = routePreference,
        initialDelayMs: Long = baseReconnectDelayMs,
    ) {
        if (isUserDisconnected || !shouldAutoReconnect()) return

        val normalizedHost = host.trim()
        if (normalizedHost.isEmpty() || port !in 1..65535) return

        startCandidateEvaluation(
            host = normalizedHost,
            port = port,
            telemetryAllAddresses = telemetryAllAddresses,
            preference = preference,
            initialDelayMs = initialDelayMs,
            autoRetry = true,
        )
    }

    /**
     * Starts a cancellable candidate sweep on candidateJob.
     * Cancels any existing candidateJob and closes in-flight sockets before starting.
     */
    fun startCandidateEvaluation(
        host: String,
        port: Int,
        telemetryAllAddresses: List<String>? = null,
        preference: RoutePreference = routePreference,
        initialDelayMs: Long = 0L,
        autoRetry: Boolean = false,
    ) {
        isUserDisconnected = false
        cancelCandidateJobAndCloseInFlight()

        val normalizedHost = host.trim()
        val anchor = ConnectionCandidate(normalizedHost, port)
        val attemptOffset = if (initialDelayMs > 0L) 1 else 0

        candidateJob = scope.launch(dispatcher) {
            var attempt = 0
            var nextDelayMs = initialDelayMs
            var lastError: String? = null

            try {
                while (!isUserDisconnected) {
                    currentCoroutineContext().ensureActive()

                    if (nextDelayMs > 0L) {
                        onReconnectDelayScheduled(currentTarget ?: anchor, nextDelayMs, attempt + 1)
                        delay(nextDelayMs)
                    }

                    // Merge explicit override (if any) with the latest live telemetry addresses.
                    val effectiveTelemetry = mergeTelemetryAddresses(telemetryAllAddresses)
                    val candidates = rankCandidates(
                        host = normalizedHost,
                        port = port,
                        telemetryAllAddresses = effectiveTelemetry,
                        preference = preference,
                    )
                    if (candidates.isEmpty()) {
                        val reason = "No connection candidates available"
                        _connectionState.value = ViewerConnectionState.Failed(reason)
                        onAllCandidatesFailedCallback(reason)
                        return@launch
                    }

                    attempt++
                    var connected = false

                    candidates.forEachIndexed { index, candidate ->
                        if (connected) return@forEachIndexed
                        currentCoroutineContext().ensureActive()
                        val isTailscale = AddressClassifier.classify(candidate.host) == AddressClass.TAILSCALE
                        _connectionState.value = if (isTailscale || candidate.source == "primary") {
                            ViewerConnectionState.ProbingPrimary(candidate, attempt)
                        } else {
                            ViewerConnectionState.Connecting(candidate, attempt)
                        }
                        onBeforeCandidateAttempt(candidate, attempt, index + 1, candidates.size)

                        val socket = tryOpenCandidate(candidate) { error ->
                            lastError = error.message ?: error::class.simpleName
                            onCandidateAttemptFailed(candidate, error)
                        }

                        if (socket != null) {
                            val promoted = promoteActiveSocketAndStartSession(
                                newSocket = socket,
                                endpoint = candidate,
                                reconnectAnchor = anchor,
                                preference = preference,
                            )
                            if (promoted) {
                                connected = true
                            }
                        }
                    }

                    if (connected || !autoRetry || !shouldAutoReconnect() || attempt >= maxReconnectAttempts) {
                        if (!connected) {
                            _connectionState.value = ViewerConnectionState.Failed(lastError)
                            onAllCandidatesFailedCallback(lastError)
                        }
                        return@launch
                    }

                    nextDelayMs = computeBackoffMs(attempt + attemptOffset)
                }
            } finally {
                withContext(NonCancellable) {
                    closeInFlightSocket()
                }
            }
        }
    }

    /**
     * Reports a failure on a specific socket (e.g., outbound write error or heartbeat lease expiry).
     * Ignored if [droppedSocket] has already been replaced by a newer socket.
     */
    fun reportTransportFailure(droppedSocket: ClientSocket, reason: String) {
        val (anchor, pref) = synchronized(socketLock) {
            if (activeSocket !== droppedSocket) return
            (activeReconnectAnchor ?: currentTarget) to activeRoutePreference
        }
        if (anchor == null) return
        handleTransportDrop(
            droppedSocket = droppedSocket,
            reconnectAnchor = anchor,
            preference = pref,
            reason = reason,
        )
    }

    /**
     * Reports a failure on whichever socket is currently active (used by outbound command writers).
     */
    fun reportActiveSessionFailure(reason: String) {
        val current = synchronized(socketLock) { activeSocket } ?: return
        reportTransportFailure(current, reason)
    }

    /**
     * Cancels any pending reconnect / candidate sweep without disturbing an active session.
     */
    fun cancelPendingReconnect() {
        cancelCandidateJobAndCloseInFlight()
    }

    /**
     * Cancels failover and active session jobs and closes all sockets without erasing
     * the user's saved hostIpInput or currentTarget.
     */
    fun disconnect() {
        isUserDisconnected = true
        cancelCandidateJobAndCloseInFlight()
        cancelSessionJob()
        closeActiveSocket()
        activeEndpoint = null
        _connectionState.value = ViewerConnectionState.Disconnected
    }

    private fun promoteActiveSocketAndStartSession(
        newSocket: ClientSocket,
        endpoint: ConnectionCandidate,
        reconnectAnchor: ConnectionCandidate,
        preference: RoutePreference,
    ): Boolean {
        val previousSocket: ClientSocket?
        val previousSession: Job?
        val accepted = synchronized(socketLock) {
            if (isUserDisconnected) {
                if (inFlightSocket === newSocket) {
                    inFlightSocket = null
                }
                previousSocket = null
                previousSession = null
                false
            } else {
                previousSocket = activeSocket
                previousSession = sessionJob
                activeSocket = newSocket
                if (inFlightSocket === newSocket) {
                    inFlightSocket = null
                }
                activeEndpoint = endpoint
                activeReconnectAnchor = reconnectAnchor
                activeRoutePreference = preference
                lastHeartbeatAtMs = clockMs()
                true
            }
        }

        if (!accepted) {
            newSocket.closeQuietly()
            return false
        }

        previousSession?.cancel()
        if (previousSocket !== newSocket) {
            previousSocket.closeQuietly()
        }

        _connectionState.value = ViewerConnectionState.Connected(endpoint)
        onConnectedCallback(newSocket, endpoint, reconnectAnchor)

        sessionJob = scope.launch(dispatcher) {
            monitorActiveSession(
                socket = newSocket,
                reconnectAnchor = reconnectAnchor,
                preference = preference,
            )
        }
        return true
    }

    private suspend fun monitorActiveSession(
        socket: ClientSocket,
        reconnectAnchor: ConnectionCandidate,
        preference: RoutePreference,
    ) {
        try {
            coroutineScope {
                val watchdog = if (heartbeatTimeoutMs > 0L) {
                    launch {
                        while (isActive) {
                            val remainingMs = (lastHeartbeatAtMs + heartbeatTimeoutMs) - clockMs()
                            if (remainingMs <= 0L) {
                                handleTransportDrop(
                                    droppedSocket = socket,
                                    reconnectAnchor = reconnectAnchor,
                                    preference = preference,
                                    reason = "Heartbeat timeout after ${heartbeatTimeoutMs}ms",
                                )
                                break
                            }
                            delay(remainingMs)
                        }
                    }
                } else {
                    null
                }

                try {
                    while (isActive) {
                        val frame = socket.readFrame()
                        if (frame == null) {
                            handleTransportDrop(
                                droppedSocket = socket,
                                reconnectAnchor = reconnectAnchor,
                                preference = preference,
                                reason = "Socket EOF",
                            )
                            break
                        }
                        lastHeartbeatAtMs = clockMs()
                        onFrameReceived(frame)
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    handleTransportDrop(
                        droppedSocket = socket,
                        reconnectAnchor = reconnectAnchor,
                        preference = preference,
                        reason = t.message ?: t::class.simpleName ?: "Socket error",
                    )
                } finally {
                    watchdog?.cancel()
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        }
    }

    private fun handleTransportDrop(
        droppedSocket: ClientSocket,
        reconnectAnchor: ConnectionCandidate,
        preference: RoutePreference,
        reason: String,
    ) {
        val (wasActive, allowReconnect) = synchronized(socketLock) {
            // Ignore late EOF/errors from an already replaced or closed socket.
            if (activeSocket !== droppedSocket) return@synchronized (false to false)
            activeSocket = null
            activeEndpoint = null
            true to (!isUserDisconnected && shouldAutoReconnect())
        }

        if (!wasActive) return
        droppedSocket.closeQuietly()
        if (isUserDisconnected) return

        _connectionState.value = ViewerConnectionState.Failed(reason)
        onTransportDroppedCallback(reason, allowReconnect)

        if (!allowReconnect) return

        // Anchor reconnects on the saved target (host, port) without mutating hostIpInput/currentTarget.
        val anchor = currentTarget ?: reconnectAnchor
        maybeScheduleAutoReconnect(
            host = anchor.host,
            port = anchor.port,
            telemetryAllAddresses = null, // pull freshest latestTelemetryAddresses on each attempt
            preference = preference,
        )
    }

    private suspend fun tryOpenCandidate(
        candidate: ConnectionCandidate,
        onError: (Throwable) -> Unit,
    ): ClientSocket? {
        var opened: ClientSocket? = null
        return try {
            opened = socketFactory.open(candidate, connectTimeoutMs)
            synchronized(socketLock) {
                inFlightSocket = opened
            }
            currentCoroutineContext().ensureActive()
            opened
        } catch (ce: CancellationException) {
            opened.closeQuietly()
            closeInFlightSocket()
            throw ce
        } catch (t: Throwable) {
            opened.closeQuietly()
            closeInFlightSocket()
            onError(t)
            null
        }
    }

    private fun mergeTelemetryAddresses(explicit: List<String>?): List<String> {
        val merged = LinkedHashSet<String>()
        if (explicit != null) {
            merged += sanitizeAddresses(explicit)
        }
        merged += latestTelemetryAddresses.get()
        return merged.toList()
    }

    private fun sanitizeAddresses(addresses: List<String>): List<String> =
        addresses
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != "0.0.0.0" }
            .distinct()
            .toList()

    private fun cancelCandidateJobAndCloseInFlight() {
        candidateJob?.cancel()
        candidateJob = null
        closeInFlightSocket()
    }

    private fun cancelSessionJob() {
        sessionJob?.cancel()
        sessionJob = null
    }

    private fun closeInFlightSocket() {
        val toClose: ClientSocket?
        synchronized(socketLock) {
            toClose = inFlightSocket
            inFlightSocket = null
        }
        toClose.closeQuietly()
    }

    private fun closeActiveSocket() {
        val toClose: ClientSocket?
        synchronized(socketLock) {
            toClose = activeSocket
            activeSocket = null
            activeReconnectAnchor = null
        }
        toClose.closeQuietly()
    }

    fun resetBackoff() {
        // Clear pending backoff state for fast-path reconnect upon network callback triggers
    }

    private fun computeBackoffMs(step: Int): Long {
        val shift = (step - 1).coerceIn(0, 10)
        val rawBackoff = min(baseReconnectDelayMs shl shift, maxReconnectDelayMs.coerceAtMost(30_000L))
        if (!enableBackoffJitter) return rawBackoff
        val jitterRange = rawBackoff / 5
        val jitter = if (jitterRange > 0) Random.nextLong(-jitterRange, jitterRange + 1) else 0L
        return (rawBackoff + jitter).coerceIn(1_000L, 30_000L)
    }

    private fun ClientSocket?.closeQuietly() {
        try {
            this?.close()
        } catch (_: Throwable) {
            // Suppress close exceptions during teardown
        }
    }
}

class JvmSocketFactory(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : SocketFactory {

    override suspend fun open(candidate: ConnectionCandidate, timeoutMs: Int): ClientSocket =
        withContext(ioDispatcher) {
            suspendCancellableCoroutine { cont ->
                val rawSocket = Socket()
                cont.invokeOnCancellation {
                    runCatching { rawSocket.close() }
                }
                try {
                    rawSocket.connect(InetSocketAddress(candidate.host, candidate.port), timeoutMs)
                    if (cont.isActive) {
                        cont.resume(JvmClientSocket(rawSocket, ioDispatcher))
                    } else {
                        runCatching { rawSocket.close() }
                    }
                } catch (t: Throwable) {
                    runCatching { rawSocket.close() }
                    if (cont.isActive) {
                        cont.resumeWithException(t)
                    }
                }
            }
        }
}

private class JvmClientSocket(
    private val socket: Socket,
    private val ioDispatcher: CoroutineDispatcher,
) : ClientSocket {
    override val isClosed: Boolean
        get() = socket.isClosed

    override suspend fun readFrame(): ByteArray? = withContext(ioDispatcher) {
        val input = socket.getInputStream()
        val buffer = ByteArray(4096)
        val bytesRead = input.read(buffer)
        if (bytesRead < 0) null else buffer.copyOf(bytesRead)
    }

    override fun close() {
        socket.close()
    }
}

/**
 * Rotates [candidates] deterministically for retry attempt [attemptNumber] (1-indexed)
 * so attempt #1 tries the primary first while subsequent retry rounds lead with alternate
 * routes before wrapping back to primary.
 */
internal fun orderedCandidatesForAttempt(
    candidates: List<ConnectionCandidate>,
    attemptNumber: Int,
): List<ConnectionCandidate> {
    if (candidates.size <= 1) return candidates
    val startIndex = ((attemptNumber - 1).coerceAtLeast(0)) % candidates.size
    if (startIndex == 0) return candidates
    return candidates.subList(startIndex, candidates.size) + candidates.subList(0, startIndex)
}

/**
 * Tracks both the active session [Socket] and any in-flight connecting [Socket] so
 * cancellation, failover switches, or disconnect immediately close pending sockets and
 * unblock blocking [Socket.connect] calls without leaking descriptors.
 */
internal class TrackedSocketManager {
    private val lock = Any()
    private var activeSocket: Socket? = null
    private var pendingConnectSocket: Socket? = null

    fun currentActiveSocket(): Socket? = synchronized(lock) { activeSocket }

    fun hasOpenSockets(): Boolean = synchronized(lock) {
        (activeSocket?.isClosed == false) || (pendingConnectSocket?.isClosed == false)
    }

    fun connectSocket(
        host: String,
        port: Int,
        timeoutMs: Int,
        isStillValid: () -> Boolean,
        createSocket: () -> Socket = { Socket() },
    ): Socket {
        if (!isStillValid()) {
            throw CancellationException("Connection attempt superseded before socket creation")
        }
        val sock = createSocket()
        val (previousPending, supersededBeforeConnect) = synchronized(lock) {
            if (!isStillValid()) {
                null to true
            } else {
                val prev = pendingConnectSocket
                pendingConnectSocket = sock
                prev to false
            }
        }
        if (supersededBeforeConnect) {
            runCatching { sock.close() }
            throw CancellationException("Connection attempt superseded before connect")
        }
        if (previousPending != null && previousPending !== sock) {
            runCatching { previousPending.close() }
        }
        return try {
            sock.connect(InetSocketAddress(host, port), timeoutMs.coerceAtLeast(1))
            val validAfterConnect = synchronized(lock) {
                if (pendingConnectSocket === sock) pendingConnectSocket = null
                isStillValid()
            }
            if (!validAfterConnect) {
                runCatching { sock.close() }
                throw CancellationException("Connection attempt superseded after connect")
            }
            sock
        } catch (t: Throwable) {
            synchronized(lock) {
                if (pendingConnectSocket === sock) pendingConnectSocket = null
            }
            runCatching { sock.close() }
            throw t
        }
    }

    fun promoteActiveSocket(sock: Socket, isStillValid: () -> Boolean): Boolean {
        val (previousActive, accepted) = synchronized(lock) {
            if (pendingConnectSocket === sock) pendingConnectSocket = null
            if (!isStillValid()) {
                null to false
            } else {
                val prev = activeSocket
                activeSocket = sock
                prev to true
            }
        }
        if (!accepted) {
            runCatching { sock.close() }
            return false
        }
        if (previousActive != null && previousActive !== sock) {
            runCatching { previousActive.close() }
        }
        return true
    }

    fun closeAll() {
        val (active, pending) = synchronized(lock) {
            val a = activeSocket
            val p = pendingConnectSocket
            activeSocket = null
            pendingConnectSocket = null
            a to p
        }
        runCatching { pending?.close() }
        if (active !== pending) {
            runCatching { active?.close() }
        }
    }
}

/**
 * Coordinates cancellable [candidateJob] failover cycles and [reconnectJob] backoff
 * scheduling so concurrent attempts, target switches, and disconnects never race or leak
 * sockets/coroutines.
 */
internal class ConnectionFailoverCoordinator(
    private val scope: CoroutineScope,
    private val workerDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val candidateTimeoutMs: Long = ViewerClient.CANDIDATE_CONNECT_TIMEOUT_MS,
) {
    private val stateLock = Any()
    private val candidateCycleSeq = AtomicLong(0L)
    private val reconnectCycleSeq = AtomicLong(0L)

    @Volatile
    var candidateJob: Job? = null
        private set

    @Volatile
    var reconnectJob: Job? = null
        private set

    @Volatile
    var candidateIterating: Boolean = false
        private set

    @Volatile
    var reconnectAttempt: Int = 0
        private set

    fun isReconnectScheduled(): Boolean = reconnectJob?.isActive == true

    fun resetReconnectAttempts() {
        synchronized(stateLock) {
            reconnectAttempt = 0
        }
    }

    fun cancelCandidateJob(onCleanup: (() -> Unit)? = null) {
        val jobToCancel = synchronized(stateLock) {
            candidateCycleSeq.incrementAndGet()
            candidateIterating = false
            val job = candidateJob
            candidateJob = null
            job
        }
        jobToCancel?.cancel()
        onCleanup?.invoke()
    }

    fun cancelAutoReconnect(
        cancelActiveCandidates: Boolean = false,
        onCleanup: (() -> Unit)? = null,
    ) {
        val (recJob, candJob) = synchronized(stateLock) {
            reconnectCycleSeq.incrementAndGet()
            reconnectAttempt = 0
            val r = reconnectJob
            reconnectJob = null
            val c = if (cancelActiveCandidates) {
                candidateCycleSeq.incrementAndGet()
                candidateIterating = false
                val existing = candidateJob
                candidateJob = null
                existing
            } else {
                null
            }
            r to c
        }
        recJob?.cancel()
        candJob?.cancel()
        if (cancelActiveCandidates) {
            onCleanup?.invoke()
        }
    }

    fun cancelAll(onCleanup: (() -> Unit)? = null) {
        cancelAutoReconnect(cancelActiveCandidates = true, onCleanup = onCleanup)
    }

    fun launchCandidateCycle(
        candidates: List<ConnectionCandidate>,
        shouldAbort: () -> Boolean,
        onBeforeCandidate: (candidate: ConnectionCandidate, index: Int, total: Int) -> Unit = { _, _, _ -> },
        attemptConnect: suspend (candidate: ConnectionCandidate) -> Boolean,
        onCleanupAttempt: () -> Unit,
        onAllFailed: (triedCount: Int) -> Unit = {},
    ): Job {
        val prevCandidate: Job?
        val myCycle = candidateCycleSeq.incrementAndGet()
        synchronized(stateLock) {
            prevCandidate = candidateJob
            candidateJob = null
            candidateIterating = candidates.isNotEmpty()
        }
        prevCandidate?.cancel()
        onCleanupAttempt()

        val job = scope.launch(workerDispatcher, start = CoroutineStart.LAZY) {
            var connected = false
            var tried = 0
            try {
                for (candidate in candidates) {
                    if (!isActive || shouldAbort() || candidateCycleSeq.get() != myCycle) break
                    tried++
                    onBeforeCandidate(candidate, tried, candidates.size)
                    val succeeded = try {
                        withTimeoutOrNull(candidateTimeoutMs) {
                            attemptConnect(candidate)
                        } == true
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        false
                    }
                    if (succeeded && isActive && !shouldAbort() && candidateCycleSeq.get() == myCycle) {
                        connected = true
                        break
                    }
                    if (candidateCycleSeq.get() == myCycle) {
                        onCleanupAttempt()
                    }
                }
            } finally {
                val stillCurrentCycle = candidateCycleSeq.get() == myCycle
                if (!connected && stillCurrentCycle) {
                    onCleanupAttempt()
                }
                synchronized(stateLock) {
                    if (candidateCycleSeq.get() == myCycle) {
                        candidateIterating = false
                        candidateJob = null
                    }
                }
            }
            if (!connected && isActive && !shouldAbort() && candidateCycleSeq.get() == myCycle) {
                onAllFailed(tried)
            }
        }
        val shouldStart = synchronized(stateLock) {
            if (candidateCycleSeq.get() == myCycle) {
                candidateJob = job
                true
            } else {
                false
            }
        }
        if (shouldStart) {
            job.start()
        } else {
            job.cancel()
        }
        return job
    }

    fun scheduleAutoReconnect(
        incrementAttempt: Boolean = true,
        computeDelayMs: (attemptNumber: Int) -> Long,
        shouldContinue: () -> Boolean,
        onCountdownTick: (displaySec: Long, attemptNumber: Int) -> Unit = { _, _ -> },
        resolveCandidates: () -> List<ConnectionCandidate>,
        onBeforeCandidate: (candidate: ConnectionCandidate, index: Int, total: Int) -> Unit = { _, _, _ -> },
        attemptConnect: suspend (candidate: ConnectionCandidate) -> Boolean,
        onCleanupAttempt: () -> Unit,
        onAllFailed: (triedCount: Int) -> Unit = {},
    ): Job? {
        if (!shouldContinue()) return null
        val attemptNumber: Int
        val prevReconnect: Job?
        val prevCandidate: Job?
        val myReconnectCycle = reconnectCycleSeq.incrementAndGet()
        synchronized(stateLock) {
            if (incrementAttempt || reconnectAttempt == 0) {
                reconnectAttempt += 1
            }
            attemptNumber = reconnectAttempt
            prevReconnect = reconnectJob
            reconnectJob = null
            prevCandidate = candidateJob
            if (prevCandidate != null) {
                candidateCycleSeq.incrementAndGet()
                candidateIterating = false
                candidateJob = null
            }
        }
        prevReconnect?.cancel()
        prevCandidate?.cancel()
        if (prevCandidate != null) {
            onCleanupAttempt()
        }

        val totalDelayMs = computeDelayMs(attemptNumber).coerceAtLeast(0L)
        val job = scope.launch(workerDispatcher, start = CoroutineStart.LAZY) {
            try {
                var remainingMs = totalDelayMs
                while (remainingMs > 0L && isActive && reconnectCycleSeq.get() == myReconnectCycle) {
                    if (!shouldContinue()) return@launch
                    val displaySec = ((remainingMs + 999L) / 1_000L).coerceAtLeast(1L)
                    onCountdownTick(displaySec, attemptNumber)
                    val stepMs = remainingMs.coerceAtMost(1_000L)
                    delay(stepMs)
                    remainingMs -= stepMs
                }
                if (!isActive || !shouldContinue() || reconnectCycleSeq.get() != myReconnectCycle) {
                    return@launch
                }
                val ranked = resolveCandidates()
                if (ranked.isEmpty()) return@launch
                val ordered = orderedCandidatesForAttempt(ranked, attemptNumber)
                launchCandidateCycle(
                    candidates = ordered,
                    shouldAbort = { !shouldContinue() },
                    onBeforeCandidate = onBeforeCandidate,
                    attemptConnect = attemptConnect,
                    onCleanupAttempt = onCleanupAttempt,
                    onAllFailed = onAllFailed,
                )
            } finally {
                synchronized(stateLock) {
                    if (reconnectCycleSeq.get() == myReconnectCycle) {
                        reconnectJob = null
                    }
                }
            }
        }
        val shouldStart = synchronized(stateLock) {
            if (reconnectCycleSeq.get() == myReconnectCycle) {
                reconnectJob = job
                true
            } else {
                false
            }
        }
        if (shouldStart) {
            job.start()
        } else {
            job.cancel()
        }
        return job
    }
}





