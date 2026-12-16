@file:Suppress("DataClassContainsArray")

package com.shamim.remotemonitor.host

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.camera.core.SurfaceRequest
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.lifecycle.LifecycleOwner
import com.shamim.remotemonitor.analysis.AdaptiveStreamController
import com.shamim.remotemonitor.analysis.AdaptiveStreamInputs
import com.shamim.remotemonitor.analysis.AudioDsp
import com.shamim.remotemonitor.analysis.AudioPresenceObservation
import com.shamim.remotemonitor.analysis.AudioSourceType
import com.shamim.remotemonitor.analysis.CapturedEventClip
import com.shamim.remotemonitor.analysis.EdgeAcousticEvent
import com.shamim.remotemonitor.analysis.FalseAlarmSuppressionReason
import com.shamim.remotemonitor.analysis.LinkTransitionTracker
import com.shamim.remotemonitor.analysis.PresenceAssessment
import com.shamim.remotemonitor.analysis.PresenceFusionEngine
import com.shamim.remotemonitor.analysis.TransportKind
import com.shamim.remotemonitor.diagnostics.DiagLevel
import com.shamim.remotemonitor.diagnostics.DiagnosticRingBuffer
import com.shamim.remotemonitor.diagnostics.DiagnosticSnapshot
import com.shamim.remotemonitor.family.BiometricModality
import com.shamim.remotemonitor.family.EnrollmentResult
import com.shamim.remotemonitor.family.FamilyDatabaseDriverFactory
import com.shamim.remotemonitor.family.FamilyInteractionRepository
import com.shamim.remotemonitor.family.db.FamilyDatabase
import com.shamim.remotemonitor.network.AuthHandshake
import com.shamim.remotemonitor.network.FrameSocket
import com.shamim.remotemonitor.network.UdpHostAdvertiser
import com.shamim.remotemonitor.neural.DctFaceEmbedding
import com.shamim.remotemonitor.neural.FaceAnalysisFrame
import com.shamim.remotemonitor.neural.FaceEmbeddingExtractor
import com.shamim.remotemonitor.neural.FaceRecognitionPipeline
import com.shamim.remotemonitor.neural.OrtFaceBackend
import com.shamim.remotemonitor.neural.OrtSessionManager
import com.shamim.remotemonitor.protocol.ActivityLogEntry
import com.shamim.remotemonitor.protocol.CameraBrightnessMode
import com.shamim.remotemonitor.protocol.CameraLens
import com.shamim.remotemonitor.protocol.CameraSourceInfo
import com.shamim.remotemonitor.protocol.CommandAction
import com.shamim.remotemonitor.protocol.ForensicChunkFrame
import com.shamim.remotemonitor.protocol.FrameType
import com.shamim.remotemonitor.protocol.MonitorProtocol
import com.shamim.remotemonitor.protocol.MotionSceneSummary
import com.shamim.remotemonitor.protocol.StreamQuality
import com.shamim.remotemonitor.protocol.VideoCodecMode
import com.shamim.remotemonitor.protocol.WireCodec
import com.shamim.remotemonitor.protocol.WireMessage
import com.shamim.remotemonitor.storage.AtomicFileOps
import com.shamim.remotemonitor.sync.SyncEngine
import com.shamim.remotemonitor.sync.SyncJson
import com.shamim.remotemonitor.sync.SyncTable
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

data class HostUiState(
    val serverRunning: Boolean = false,
    val port: Int = MonitorProtocol.DEFAULT_PORT,
    val localIps: List<String> = emptyList(),
    val realTimeTransportState: String = "Offline",
    val activePeerIp: String = "",
    val lastDisconnectReason: String = "",
    val connectedViewers: Int = 0,
    val cameraStreaming: Boolean = false,
    val cameraLens: CameraLens = CameraLens.BACK,
    val activeCameraKey: String = "",
    val activeCameraLabel: String = "",
    val cameraZoomRatio: Float = 1f,
    val cameraBrightnessMode: CameraBrightnessMode = CameraBrightnessMode.AUTO,
    val sceneBrightnessPercent: Int = 0,
    val availableCameras: List<CameraSourceInfo> = emptyList(),
    val screenStreaming: Boolean = false,
    val audioStreaming: Boolean = false,
    val audioLevelDb: Float = AudioDsp.SILENCE_DB,
    val audioActive: Boolean = false,
    val motionTrackingEnabled: Boolean = false,
    val motionSensitivity: Int = 60,
    val motionDetected: Boolean = false,
    val motionScore: Float = 0f,
    val motionLocation: String = "",
    val motionActivitySummary: String = "",
    val motionSummary: MotionSceneSummary = MotionSceneSummary(),
    val flashlightOn: Boolean = false,
    val streamQuality: StreamQuality = StreamQuality.MEDIUM,
    val videoCodecMode: VideoCodecMode = VideoCodecMode.H264,
    val latestTelemetry: WireMessage.TelemetrySnapshot? = null,
    val logs: List<ActivityLogEntry> = emptyList(),
    val pairingPin: String = "",
    val forensicArchive: ForensicArchiveStats = ForensicArchiveStats(),
    val adaptiveStreamSummary: String = "Nominal",
    val lastPresenceSummary: String = "",
    val imuAccelMps2: Float = 0f,
    val imuMoving: Boolean = false,
    val presenceConfidence: Int = 0,
    val survivalProfileActive: Boolean = false,
    val blackoutDimmerEnabled: Boolean = false,
    val droppedVideoFrames: Long = 0L,
    val pendingVideoFrames: Int = 0,
    val effectiveBitrateKbps: Int = 0,
    val effectiveFps: Int = 0,
)

class HostController private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val hostPrefs by lazy {
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }
    private val scope = CoroutineScope(
        SupervisorJob() + CoroutineExceptionHandler { _, t ->
            Log.e(TAG, "HostController uncaught: ${t.message}", t)
        } + Dispatchers.IO,
    )
    private var telemetryJob: Job? = null
    private var forensicTransferJob: Job? = null
    private var cpuWakeLock: PowerManager.WakeLock? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var lastAudioUiUpdateMs: Long = 0L
    private var lastMotionTelemetryPushMs: Long = 0L

    // Pillar 1–5 resilient monitoring engines (pure Kotlin, zero heavy allocations)
    private val adaptiveStreamController = AdaptiveStreamController()
    private val presenceFusionEngine = PresenceFusionEngine()
    private val linkTransitionTracker = LinkTransitionTracker()
    private val diagnosticRingBuffer = DiagnosticRingBuffer(capacity = 160)
    private var lastImuUiUpdateMs: Long = 0L
    private val imuMonitor = HostImuMonitor(appContext) { obs ->
        presenceFusionEngine.updateImu(obs)
        val now = SystemClock.elapsedRealtime()
        if ((now - lastImuUiUpdateMs) >= 1_000L) {
            lastImuUiUpdateMs = now
            val confidence = ((latestPresenceAssessment?.confidence ?: 0f) * 100f).toInt().coerceIn(0, 100)
            _uiState.update {
                it.copy(
                    imuAccelMps2 = obs.linearAccelMps2,
                    imuMoving = obs.isDeviceMoving,
                    presenceConfidence = confidence,
                )
            }
        }
    }

    // Bounded offline event queue so edge acoustic/motion events detected while 0 viewers
    // are connected are replayed cleanly on reconnect.
    private val pendingOfflineEvents = ArrayDeque<WireMessage.MonitorEvent>(24)
    private val savedEdgeClipsCount = AtomicInteger(0)
    private val faceInferenceBusy = AtomicBoolean(false)

    @Volatile
    private var latestViewerRttMs: Long? = null

    @Volatile
    private var latestPresenceAssessment: PresenceAssessment? = null

    @Volatile
    private var desiredAudioStreaming: Boolean = false

    @Volatile
    private var desiredCameraStreaming: Boolean = false

    @Volatile
    private var watchdogRecoveries: Int = 0

    @Volatile
    private var lastAudioRecoveryElapsedMs: Long = 0L

    @Volatile
    private var lastCameraRecoveryElapsedMs: Long = 0L

    private val cameraRequestTracker = CameraRequestTracker()

    @Volatile
    private var lastCameraStartRequestedElapsedMs: Long = 0L

    @Volatile
    private var consecutiveAudioRecoveryFailures: Int = 0

    @Volatile
    private var consecutiveCameraRecoveryFailures: Int = 0

    @Volatile
    private var lastRetentionSweepElapsedMs: Long = 0L

    private val pinIoLock = Any()
    private val pinStateLock = Any()
    private val pinGeneration = AtomicLong(0L)
    private val immediateTelemetryPending = AtomicBoolean(false)
    private val immediateTelemetryRunning = AtomicBoolean(false)

    @Volatile
    private var pairingPin: String = ""

    private val _uiState = MutableStateFlow(HostUiState())
    val uiState: StateFlow<HostUiState> = _uiState.asStateFlow()

    private val _screenSharePromptRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val screenSharePromptRequests: SharedFlow<Unit> = _screenSharePromptRequests.asSharedFlow()

    private val _audioPermissionPromptRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val audioPermissionPromptRequests: SharedFlow<Unit> = _audioPermissionPromptRequests.asSharedFlow()

    private val telemetryCollector = TelemetryCollector(appContext)
    @Volatile
    private var activeHostMonitorService: HostMonitorService? = null

    private val hostTelemetryCollector = HostTelemetryCollector(appContext, scope) { telemetry ->
        cameraStreamer.updateThermalState(
            telemetry.thermalHeadroom,
            telemetry.thermalStatus,
            telemetry.batteryTempC,
        )
        if (hostServer.isRunning.value && (hostServer.connectedClients.value > 0)) {
            hostServer.broadcastMessage(telemetry)
        }
    }
    
    private val udpAdvertiser = UdpHostAdvertiser(appContext)

    private val forensicArchiver: ForensicSegmentArchiver by lazy {
        ForensicSegmentArchiver(
            context = appContext,
            metadataProvider = {
                with(_uiState.value) {
                    val camId = activeCameraKey.ifBlank { cameraLens.name }
                    val fps = if (cameraStreaming && (streamQuality.cameraIntervalMs > 0L)) {
                        1000f / streamQuality.cameraIntervalMs.toFloat()
                    } else {
                        0f
                    }
                    camId to fps
                }
            },
            onSegmentSealed = { (segmentId) ->
                if (hostServer.isRunning.value && (hostServer.connectedClients.value > 0)) {
                    scope.launch(Dispatchers.IO) {
                        val segments = forensicArchiver.listCompletedSegments()
                        hostServer.broadcastMessage(WireMessage.ForensicSegmentListSnapshot(segments))
                        addLog("Forensic Auto-Push", "Notified Viewer of sealed $segmentId (${segments.size} total)")
                    }
                }
            },
        )
    }

    private val audioStreamer: AudioStreamer = AudioStreamer(
        context = appContext,
        onPcmFrame = { pcmBytes, levelDb, active ->
            hostServer.broadcastAudioFrame(pcmBytes)
            presenceFusionEngine.updateAudio(
                AudioPresenceObservation(
                    audioActive = active,
                    audioLevelDb = levelDb,
                    speechActive = false,
                    sourceType = null,
                    edgeAcousticEvent = null,
                    timestampMs = System.currentTimeMillis(),
                ),
            )
            val now = SystemClock.elapsedRealtime()
            if ((now - lastAudioUiUpdateMs) >= 160L) {
                lastAudioUiUpdateMs = now
                _uiState.update { it.copy(audioLevelDb = levelDb, audioActive = active) }
            }
        },
        onSoundEvent = { event ->
            addLog("Ambient Sound", "${event.title} • ${event.detail}")
            broadcastOrQueueMonitorEvent(event)
        },
        onStatusChange = { streaming, message ->
            if (streaming) {
                forensicArchiver.start()
            } else {
                forensicArchiver.stop()
            }
            _uiState.update {
                it.copy(
                    audioStreaming = streaming,
                    audioLevelDb = if (streaming) it.audioLevelDb else AudioDsp.SILENCE_DB,
                    audioActive = streaming && it.audioActive,
                )
            }
            addLog("Ambient Mic", message)
            publishImmediateTelemetry()
            HostMonitorService.refreshForeground(appContext)
        },
        onRawArchivePcm = { pcmBytes ->
            forensicArchiver.offerRawPcmBytes(pcmBytes)
        },
        onEdgeAcousticEvent = { edgeEvent ->
            handleEdgeAcousticEvent(edgeEvent)
        },
        onCapturedEventClip = { clip ->
            saveEdgeContextClipAsync(clip)
        },
    )

    private val appInventoryManager = AppInventoryManager(appContext)

    // Phase 2: encrypted family DB + face recognition (lazy; null when unavailable).
    private val familyRepo: FamilyInteractionRepository? by lazy {
        runCatching {
            val driver = FamilyDatabaseDriverFactory(appContext).createDriver()
            FamilyInteractionRepository(FamilyDatabase(driver)).also { repo ->
                repo.onIdentityChanged = { scheduleSyncBroadcast() }
            }
        }.onFailure { err ->
            Log.e(TAG, "FamilyDatabase initialization failed on Host: ${err.message}", err)
            diagnosticRingBuffer.warn("FamilyDB", "Init failed: ${err.message}", System.currentTimeMillis())
        }.getOrNull()
    }
    private val faceExtractor: FaceEmbeddingExtractor by lazy {
        OrtFaceBackend.createIfAvailable(appContext) ?: DctFaceEmbedding()
    }
    private val faceRecognitionPipeline: FaceRecognitionPipeline? by lazy {
        familyRepo?.let { repo ->
            FaceRecognitionPipeline(
                repo = repo,
                extractor = faceExtractor,
            )
        }
    }
    private val syncEngine: SyncEngine? by lazy {
        familyRepo?.let { SyncEngine(it) }
    }
    private var syncBroadcastJob: Job? = null

    // Phase 3: fresh face embeddings by ByteTrack id for enrollment (includes manual-tap fallback).
    private data class CachedFaceEmbedding(
        val trackId: Int,
        val embedding: FloatArray,
        val qualityScore: Float,
        val boxLeft: Float,
        val boxTop: Float,
        val boxRight: Float,
        val boxBottom: Float,
        val timestampMs: Long,
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            return (other is CachedFaceEmbedding) &&
                    (trackId == other.trackId) &&
                    embedding.contentEquals(other.embedding) &&
                    (qualityScore == other.qualityScore) &&
                    (boxLeft == other.boxLeft) &&
                    (boxTop == other.boxTop) &&
                    (boxRight == other.boxRight) &&
                    (boxBottom == other.boxBottom) &&
                    (timestampMs == other.timestampMs)
        }

        override fun hashCode(): Int {
            var res = trackId
            res = (31 * res) + embedding.contentHashCode()
            res = (31 * res) + qualityScore.hashCode()
            res = (31 * res) + boxLeft.hashCode()
            res = (31 * res) + boxTop.hashCode()
            res = (31 * res) + boxRight.hashCode()
            res = (31 * res) + boxBottom.hashCode()
            res = (31 * res) + timestampMs.hashCode()
            return res
        }
    }
    private val recentFaceEmbeddings = HashMap<Int, CachedFaceEmbedding>()
    private val retentionTtlDaysKey = "retention_ttl_days"

    private val cameraStreamer: CameraStreamer = CameraStreamer(
        context = appContext,
        onFacesAnalyzed = { frame -> onFacesAnalyzedFrame(frame) },
        onVisualPresenceEvaluate = { visualObs ->
            val assessment = presenceFusionEngine.evaluate(visualObs)
            latestPresenceAssessment = assessment
            if ((assessment.suppressionReason != FalseAlarmSuppressionReason.NONE) && visualObs.motionDetected) {
                diagnosticRingBuffer.info("Presence", assessment.summary, System.currentTimeMillis())
            }
            _uiState.update { it.copy(lastPresenceSummary = assessment.summary) }
            assessment
        },
        onFrame = { bytes ->
            hostServer.broadcastMediaFrame(FrameType.CAMERA_JPEG, bytes)
        },
        onH264Frame = { bytes ->
            hostServer.broadcastMediaFrame(FrameType.CAMERA_H264, bytes)
        },
        onMotionState = { result ->
            val rawBrightness = cameraStreamer.getSceneBrightnessPercent()
            _uiState.update {
                it.copy(
                    motionDetected = result.moving,
                    motionScore = result.score,
                    motionLocation = result.location,
                    motionActivitySummary = result.activitySummary,
                    motionSummary = result.summary,
                    sceneBrightnessPercent = rawBrightness.takeIf { p -> p > 0 } ?: result.sceneBrightnessPercent,
                )
            }
            val now = SystemClock.elapsedRealtime()
            if (hostServer.isRunning.value &&
                (_uiState.value.connectedViewers > 0) &&
                (now - lastMotionTelemetryPushMs >= MOTION_TELEMETRY_PUSH_INTERVAL_MS)
            ) {
                lastMotionTelemetryPushMs = now
                publishImmediateTelemetry()
            }
        },
        onMotionEvent = { event ->
            addLog("Motion", "${event.title}: ${event.detail}")
            broadcastOrQueueMonitorEvent(event)
            lastMotionTelemetryPushMs = SystemClock.elapsedRealtime()
            publishImmediateTelemetry()
        },
        onStatusChange = { info ->
            _uiState.update {
                it.copy(
                    cameraStreaming = info.streaming,
                    cameraLens = info.lens,
                    activeCameraKey = info.activeKey,
                    activeCameraLabel = info.activeLabel,
                    cameraZoomRatio = info.zoomRatio,
                    cameraBrightnessMode = info.brightnessMode,
                    sceneBrightnessPercent = info.sceneBrightnessPercent,
                    flashlightOn = info.flashlightOn,
                    availableCameras = info.catalog,
                )
            }
            addLog("Camera", info.message)
            publishImmediateTelemetry()
            HostMonitorService.refreshForeground(appContext)
        },
    )

    val cameraSurfaceRequest: StateFlow<SurfaceRequest?> = cameraStreamer.surfaceRequest

    fun setCameraPreviewConsumerAttached(attached: Boolean) {
        cameraStreamer.setPreviewConsumerAttached(attached)
    }

    private val screenCaptureManager: ScreenCaptureManager = ScreenCaptureManager(
        context = appContext,
        onFrame = { bytes ->
            hostServer.broadcastMediaFrame(FrameType.SCREEN_JPEG, bytes)
        },
        onStopped = { reason ->
            _uiState.update { it.copy(screenStreaming = false) }
            addLog("Screen Share", reason)
            publishImmediateTelemetry()
        },
    )

    private val commandExecutor: CommandExecutor = CommandExecutor(
        context = appContext,
        appInventoryManager = appInventoryManager,
        onSendWireMessage = { hostServer.broadcastMessage(it) },
        onToggleFlashlight = { toggleFlashlight() },
        onStartCamera = {
            startCameraSuspend()
        },
        onStopCamera = {
            stopCamera()
            true to "Camera stopped"
        },
        onSwitchCamera = { switchCameraSuspend() },
        onSelectCameraSource = { target ->
            selectCameraSourceSuspend(target)
        },
        onSetCameraZoom = { zoom -> setCameraZoom(zoom) },
        onSetCameraBrightness = { mode -> setCameraBrightnessMode(mode) },
        onSetMotionSensitivity = { sensitivity -> setMotionSensitivity(sensitivity) },
        onStopScreen = {
            if (screenCaptureManager.isCapturing) {
                HostMonitorService.stopScreenProjection(appContext)
                true to "Screen share stopped"
            } else {
                true to "Screen share already stopped"
            }
        },
        onSetStreamQuality = { quality ->
            setStreamQuality(quality)
            true to "Stream quality set to ${quality.label}"
        },
        onRequestScreenShare = {
            if (screenCaptureManager.isCapturing) {
                true to "Screen share is already active"
            } else {
                val emitted = _screenSharePromptRequests.tryEmit(Unit)
                if (emitted) {
                    addLog("Screen Share", "Viewer requested screen share - awaiting consent on host")
                    true to "Prompted host device to approve screen share"
                } else {
                    false to "Open Host app on screen to approve screen share"
                }
            }
        },
        onStartAudio = { startAudio() },
        onStopAudio = {
            stopAudio()
            true to "Ambient microphone stopped"
        },
        onToggleMotion = { desired ->
            val next = desired ?: !_uiState.value.motionTrackingEnabled
            setMotionTracking(next)
            true to if (next) "Motion tracking enabled" else "Motion tracking disabled"
        },
        onListForensicSegments = {
            scope.launch(Dispatchers.IO) {
                val segments = forensicArchiver.listCompletedSegments()
                hostServer.broadcastMessage(WireMessage.ForensicSegmentListSnapshot(segments))
                addLog("Forensic Sync", "Sent catalog of ${segments.size} sealed segments")
            }
            true to "Sending sealed forensic segments list..."
        },
        onFetchForensicSegment = { segmentId, offsetBytes ->
            startForensicSegmentStream(segmentId, offsetBytes)
        },
        onAckForensicSegment = { segmentId, sha256, deleteAfterVerify ->
            if (deleteAfterVerify) {
                val deleted = withContext(Dispatchers.IO) {
                    forensicArchiver.deleteVerifiedSegment(segmentId, sha256)
                }
                if (deleted) {
                    addLog("Forensic Sync", "Verified & pruned $segmentId on Host")
                    true to "Verified SHA-256 and deleted $segmentId from Host"
                } else {
                    false to "ACK received for $segmentId, but verified prune failed (mismatch or already removed)"
                }
            } else {
                addLog("Forensic Sync", "Viewer verified $segmentId (sha256=${sha256.take(10)}...)")
                true to "Verified ACK recorded for $segmentId"
            }
        },
        onSetVideoCodec = { mode ->
            setVideoCodecMode(mode)
        },
        onEnrollFaceFromHost = { memberId, trackId -> enrollFaceFromHost(memberId, trackId) },
        onSetRetentionTtlDays = { days -> setRetentionTtlDays(days) },
        onUpdateLinkMetrics = { payload -> handleLinkMetricsUpdate(payload) },
        onRequestDiagnostics = { sendDiagnosticSnapshotToViewers() },
    )

    private val hostServer: HostServer = HostServer(
        onClientConnected = { remote ->
            addLog("Viewer Connected", remote)
            cameraStreamer.requestKeyFrame()
            publishImmediateTelemetry()
            flushPendingOfflineEvents()
            sendSyncRequest()
        },
        onClientDisconnected = { remote ->
            addLog("Viewer Disconnected", remote)
        },
        onKeyFrameRequested = {
            cameraStreamer.requestKeyFrame()
        },
        onCommandReceived = { cmd ->
            // Keep routine telemetry/probe commands quiet in normal operation; record compactly in ring buffer.
            if (cmd.action != CommandAction.PING && cmd.action != CommandAction.UPDATE_LINK_METRICS) {
                addLog("Remote Command", "${cmd.action.label}${if (cmd.message.isNotBlank()) ": ${cmd.message}" else ""}")
            } else {
                diagnosticRingBuffer.info("Cmd", "${cmd.action.name} ${cmd.message}".trim(), System.currentTimeMillis())
            }
            val ack = commandExecutor.execute(cmd)
            if (!ack.success) {
                addLog("Command Failed", ack.detail, isError = true)
            }
            ack
        },
        onInitialSnapshot = { collectSnapshot() },
        onSyncMessage = { msg -> onSyncMessageReceived(msg) },
        pairingTokenProvider = { resolvePairingPinBlocking() },
    )

    init {
        hostTelemetryCollector.start()
        val initialCatalog = cameraStreamer.getCatalog()
        _uiState.update {
            it.copy(
                availableCameras = initialCatalog,
                activeCameraKey = cameraStreamer.getActiveKey(),
                activeCameraLabel = cameraStreamer.getActiveLabel(),
                cameraZoomRatio = cameraStreamer.getZoomRatio(),
            )
        }
        scope.launch(Dispatchers.IO) {
            ensurePairingPinLoaded()
        }
        scope.launch {
            hostServer.connectedClients.collect { count ->
                _uiState.update { it.copy(connectedViewers = count) }
                cameraStreamer.updateActiveViewers(count, forensicActive = forensicArchiver.enabled)
                activeHostMonitorService?.updateActiveViewers(count)
                hostTelemetryCollector.setActiveViewers(count)
                audioStreamer.setActiveViewers(count)
            }
        }

        scope.launch(Dispatchers.IO) {
            forensicArchiver.stats.collect { archiveStats ->
                _uiState.update { it.copy(forensicArchive = archiveStats) }
            }
        }
        refreshTelemetryLocal()
    }

    fun setForensicArchiveEnabled(enabled: Boolean) {
        scope.launch(Dispatchers.IO) {
            forensicArchiver.enabled = enabled
            if (enabled && audioStreamer.isStreaming) {
                forensicArchiver.start()
            } else if (!enabled) {
                forensicArchiver.stop()
            }
            addLog("Forensic Archive", if (enabled) "Enabled 60s lossless WAV + SHA-256 ring buffer" else "Paused")
        }
    }

    private fun startForensicSegmentStream(segmentId: String, offsetBytes: Long): Pair<Boolean, String> {
        val wavFile = forensicArchiver.openSegmentForRead(segmentId)
            ?: return false to "Forensic segment unavailable or still recording: $segmentId"
        val totalBytes = wavFile.length()
        if (offsetBytes !in 0L..totalBytes) {
            return false to "Invalid resume offset $offsetBytes for $segmentId ($totalBytes bytes)"
        }
        val previousTransfer = forensicTransferJob
        forensicTransferJob = scope.launch(Dispatchers.IO) {
            // Serialize with the previous transfer: cancel-then-join inside the new job
            // so two transfers never interleave chunks on the wire.
            if (previousTransfer != null) {
                previousTransfer.cancel()
                runCatching { previousTransfer.join() }
            }
            val chunkBuf = ByteArray(MonitorProtocol.FORENSIC_CHUNK_BYTES)
            var currentOffset = offsetBytes
            try {
                RandomAccessFile(wavFile, "r").use { raf ->
                    raf.seek(currentOffset)
                    while (isActive && hostServer.isRunning.value && hostServer.connectedClients.value > 0) {
                        // Yield proactively whenever live audio/video/control queues are busy.
                        while (isActive && hostServer.hasLiveTrafficBacklog()) {
                            delay(FORENSIC_LIVE_YIELD_MS.milliseconds)
                        }
                        val ui = _uiState.value
                        val onCellular = ui.latestTelemetry?.networkType
                            ?.contains("Cellular", ignoreCase = true) == true
                        val liveActive = ui.cameraStreaming || ui.audioStreaming || ui.screenStreaming
                        val chunkPacing = when {
                            onCellular && liveActive -> FORENSIC_CELLULAR_LIVE_CHUNK_BYTES to FORENSIC_CELLULAR_LIVE_PACE_MS
                            onCellular -> FORENSIC_CELLULAR_IDLE_CHUNK_BYTES to FORENSIC_CELLULAR_IDLE_PACE_MS
                            liveActive -> FORENSIC_WIFI_LIVE_CHUNK_BYTES to FORENSIC_WIFI_LIVE_PACE_MS
                            else -> MonitorProtocol.FORENSIC_CHUNK_BYTES to FORENSIC_CHUNK_PACE_MS
                        }
                        val targetChunkBytes = chunkPacing.first
                        val paceMs = chunkPacing.second
                        val maxRead = targetChunkBytes.coerceIn(4 * 1024, chunkBuf.size)
                        val read = raf.read(chunkBuf, 0, maxRead)
                        if (read <= 0) break
                        val payloadBytes = chunkBuf.copyOf(read)
                        val encoded = WireCodec.encodeForensicChunk(
                            ForensicChunkFrame(
                                segmentId = segmentId,
                                offsetBytes = currentOffset,
                                totalBytes = totalBytes,
                                data = payloadBytes,
                            ),
                        )
                        val sent = hostServer.broadcastForensicChunk(encoded)
                        if (!sent) break
                        currentOffset += read.toLong()
                        delay(paceMs.milliseconds)
                    }
                }
                if (currentOffset >= totalBytes) {
                    addLog("Forensic Sync", "Streamed $segmentId (${totalBytes / 1024} KB)")
                } else {
                    addLog("Forensic Sync", "Paused $segmentId at ${currentOffset / 1024}/${totalBytes / 1024} KB")
                }
            } catch (e: Exception) {
                if (isActive) {
                    addLog("Forensic Sync", "Transfer interrupted for $segmentId: ${e.message}", isError = true)
                }
            }
        }
        val offsetKb = offsetBytes / 1024L
        val totalKb = totalBytes / 1024L
        return true to "Streaming $segmentId from $offsetKb KB ($totalKb KB total)"
    }

    fun attachCameraLifecycle(owner: LifecycleOwner?) {
        cameraStreamer.attachLifecycleOwner(owner)
    }

    fun attachServiceLifecycle(owner: LifecycleOwner?, hasCameraFgs: Boolean) {
        val service = owner as? HostMonitorService
        activeHostMonitorService = service
        cameraStreamer.attachServiceLifecycle(owner, hasCameraFgs)
        service?.updateActiveViewers(hostServer.connectedClients.value)
    }

    /** Phase 2: recognize analyzed faces, broadcast reports, adapt on strong re-match. */
    private fun onFacesAnalyzedFrame(frame: FaceAnalysisFrame) {
        val pipeline = faceRecognitionPipeline ?: return
        // Conflate face inference so full-resolution pixel arrays never pile up into OOM.
        if (!faceInferenceBusy.compareAndSet(false, true)) return
        scope.launch(Dispatchers.IO) {
            try {
                val observations = runCatching { pipeline.processFrame(frame) }.getOrDefault(emptyList())
                val nowMs = System.currentTimeMillis()
                val observedTrackIds = HashSet<Int>(observations.size)
                val manualFallbacks = ArrayList<CachedFaceEmbedding>()
                for (obs in observations) {
                    observedTrackIds.add(obs.trackId)
                }
                // Also extract embeddings for visible ML Kit faces that missed the strict
                // auto-recognition quality gate (e.g. smaller or angled faces across the room),
                // purely for explicit user tap-to-label enrollment on the viewer.
                if (frame.width > 0 && frame.height > 0 && frame.pixels.size == frame.width * frame.height) {
                    val fw = frame.width.toFloat()
                    val fh = frame.height.toFloat()
                    for (face in frame.faces) {
                        if (face.trackingId in observedTrackIds) continue
                        val b = face.box
                        if (b.width < 24 || b.height < 24) continue
                        val emb = runCatching {
                            faceExtractor.extractEmbedding(
                                frame.pixels,
                                frame.width,
                                frame.height,
                                b,
                            )
                        }.getOrNull() ?: continue
                        manualFallbacks.add(
                            CachedFaceEmbedding(
                                trackId = face.trackingId,
                                embedding = emb,
                                qualityScore = 0.40f,
                                boxLeft = (b.left / fw).coerceIn(0f, 1f),
                                boxTop = (b.top / fh).coerceIn(0f, 1f),
                                boxRight = ((b.left + b.width) / fw).coerceIn(0f, 1f),
                                boxBottom = ((b.top + b.height) / fh).coerceIn(0f, 1f),
                                timestampMs = frame.timestampMs,
                            ),
                        )
                    }
                }
                synchronized(recentFaceEmbeddings) {
                    val staleCutoff = nowMs - 60_000L
                    val it = recentFaceEmbeddings.entries.iterator()
                    while (it.hasNext()) {
                        if (it.next().value.timestampMs < staleCutoff) it.remove()
                    }
                    for (obs in observations) {
                        recentFaceEmbeddings[obs.trackId] = CachedFaceEmbedding(
                            trackId = obs.trackId,
                            embedding = obs.embedding.copyOf(),
                            qualityScore = obs.qualityScore.coerceAtLeast(0.35f),
                            boxLeft = obs.boxLeft,
                            boxTop = obs.boxTop,
                            boxRight = obs.boxRight,
                            boxBottom = obs.boxBottom,
                            timestampMs = obs.timestampMs,
                        )
                    }
                    for (fb in manualFallbacks) {
                        val existing = recentFaceEmbeddings[fb.trackId]
                        if (existing == null || nowMs - existing.timestampMs > 3_000L || existing.qualityScore < fb.qualityScore) {
                            recentFaceEmbeddings[fb.trackId] = fb
                        }
                    }
                    while (recentFaceEmbeddings.size > MAX_RECENT_FACE_EMBEDDINGS) {
                        val oldestKey = recentFaceEmbeddings.entries.minByOrNull { it.value.timestampMs }?.key ?: break
                        recentFaceEmbeddings.remove(oldestKey)
                    }
                }
                for (obs in observations) {
                    val memberId = obs.memberId
                    if (memberId != null) {
                        runCatching {
                            familyRepo?.enrollTemplate(
                                memberId = memberId,
                                modality = BiometricModality.FACE_ARCFACE,
                                embedding = obs.embedding,
                                qualityScore = obs.qualityScore,
                                sourceType = AudioSourceType.LIVE_PERSON,
                                sourceConfidence = obs.similarity,
                                vadPeakProb = 0f,
                                faceQuality = obs.qualityScore,
                                nowMs = obs.timestampMs,
                            )
                        }
                    }
                    if (!hostServer.isRunning.value) continue
                    val displayName = if (memberId != null) {
                        runCatching { familyRepo?.getMember(memberId)?.displayName }.getOrNull().orEmpty()
                    } else {
                        ""
                    }
                    hostServer.broadcastMessage(
                        WireMessage.FaceObservationReport(
                            trackId = obs.trackId,
                            memberId = memberId.orEmpty(),
                            displayName = displayName,
                            similarity = obs.similarity,
                            qualityScore = obs.qualityScore,
                            boxLeft = obs.boxLeft,
                            boxTop = obs.boxTop,
                            boxRight = obs.boxRight,
                            boxBottom = obs.boxBottom,
                            timestampMs = obs.timestampMs,
                        ),
                    )
                }
            } finally {
                faceInferenceBusy.set(false)
            }
        }
    }

    /** Phase 3: enroll a tapped face track (or freshest quality face) for [memberId]. */
    private suspend fun enrollFaceFromHost(
        memberId: String,
        trackId: Int? = null,
    ): Pair<Boolean, String> {
        val repo = familyRepo ?: return false to "Family database unavailable on host"
        // Allow brief sync settlement when Viewer creates a brand-new member right before labeling.
        var member = repo.getMember(memberId)
        if (member == null) {
            repeat(5) {
                delay(100.milliseconds)
                member = repo.getMember(memberId)
                if (member != null) return@repeat
            }
        }
        val resolvedMember = member ?: return false to "Unknown member (not synced to host yet?)"
        val nowMs = System.currentTimeMillis()
        val best = synchronized(recentFaceEmbeddings) {
            val byTrack = if (trackId != null && trackId > 0) {
                recentFaceEmbeddings[trackId]?.takeIf { nowMs - it.timestampMs <= 30_000L }
            } else {
                null
            }
            byTrack ?: recentFaceEmbeddings.values
                .asSequence()
                .filter { nowMs - it.timestampMs <= 20_000L }
                .maxByOrNull { it.qualityScore }
        } ?: return false to "No face in view (point the camera at the person)"
        return when (val result = repo.enrollTemplate(
            memberId = memberId,
            modality = BiometricModality.FACE_ARCFACE,
            embedding = best.embedding,
            qualityScore = best.qualityScore,
            sourceType = AudioSourceType.LIVE_PERSON,
            // Explicit viewer tap-to-label on live camera: high-trust user confirmation.
            sourceConfidence = 0.95f,
            vadPeakProb = 0f,
            faceQuality = best.qualityScore,
            nowMs = nowMs,
            manualOverride = true,
        )) {
            is EnrollmentResult.Enrolled -> {
                if (hostServer.isRunning.value) {
                    hostServer.broadcastMessage(
                        WireMessage.FaceObservationReport(
                            trackId = best.trackId,
                            memberId = resolvedMember.memberId,
                            displayName = resolvedMember.displayName,
                            similarity = 1f,
                            qualityScore = best.qualityScore,
                            boxLeft = best.boxLeft,
                            boxTop = best.boxTop,
                            boxRight = best.boxRight,
                            boxBottom = best.boxBottom,
                            timestampMs = nowMs,
                        ),
                    )
                }
                runCatching { broadcastLocalDeltas() }
                true to "Labeled ${resolvedMember.displayName} (face enrolled)"
            }
            is EnrollmentResult.Rejected -> false to "Face enrollment rejected: ${result.reason}"
        }
    }

    /** Phase 3: persist TTL and prune forensic archive + DB links older than it. */
    private suspend fun setRetentionTtlDays(days: Int): Pair<Boolean, String> {
        val clamped = days.coerceIn(1, 365)
        withContext(Dispatchers.IO) {
            hostPrefs.edit { putInt(retentionTtlDaysKey, clamped) }
        }
        val repo = familyRepo
        val nowMs = System.currentTimeMillis()
        val cutoff = nowMs - clamped * 86_400_000L
        var files = 0
        runCatching {
            val segments = withContext(Dispatchers.IO) { forensicArchiver.listCompletedSegments() }
            for (seg in segments) {
                if (seg.endUtcMs < cutoff) {
                    if (forensicArchiver.deleteVerifiedSegment(seg.segmentId, seg.sha256)) files++
                }
            }
        }
        val links = runCatching { repo?.pruneStaleForensicLinks(clamped, nowMs) }.getOrNull() ?: 0
        runCatching { repo?.closeStaleSessions(cutoff, nowMs) }
        runCatching { repo?.pruneBoundedHistory() }
        runCatching { repo?.pruneTombstones(cutoff) }
        return true to "Retention ${clamped}d applied: $files archive files, $links DB links pruned"
    }

    // ------------------------------------------------------------------ sync

    private fun sendSyncRequest() {
        scope.launch(Dispatchers.IO) {
            val engine = syncEngine ?: return@launch
            val request = runCatching {
                WireMessage.SyncRequest(engine.nodeId(), SyncJson.watermarksToJson(engine.currentWatermarks()))
            }.getOrNull() ?: return@launch
            if (hostServer.isRunning.value) {
                hostServer.broadcastMessage(request)
            }
        }
    }

    private suspend fun onSyncMessageReceived(message: WireMessage) {
        when (message) {
            is WireMessage.TeachHudObject -> {
                val label = message.label.trim().take(80)
                if (label.isBlank() || !cameraStreamer.teachHudObject(
                        message.trackId,
                        label,
                        message.category.trim().take(80),
                        message.attributes.asSequence().take(8).map { it.trim().take(80) }.toList(),
                    )
                ) {
                    hostServer.broadcastMessage(
                        WireMessage.HostStatusEvent("Teach ignored: object crop is no longer active", System.currentTimeMillis()),
                    )
                    return
                }
                _uiState.update { state ->
                    val updated = state.motionSummary.copy(
                        regions = state.motionSummary.regions.map { region ->
                            if (region.id == message.trackId) {
                                region.copy(
                                    label = label,
                                    labelSource = "USER_TAUGHT",
                                    attributes = message.attributes.asSequence().take(8)
                                        .map { it.trim().take(80) }.toList(),
                                    confidence = 1f,
                                )
                            } else {
                                region
                            }
                        },
                    )
                    state.copy(motionSummary = updated)
                }
                hostServer.broadcastMessage(
                    WireMessage.HostStatusEvent("Object taught: $label", System.currentTimeMillis()),
                )
                publishImmediateTelemetry()
                return
            }

            is WireMessage.ForgetHudObject -> {
                if (!cameraStreamer.forgetHudObject(message.trackId)) {
                    hostServer.broadcastMessage(
                        WireMessage.HostStatusEvent("Forget ignored: object crop is no longer active", System.currentTimeMillis()),
                    )
                    return
                }
                _uiState.update { state ->
                    val updated = state.motionSummary.copy(
                        regions = state.motionSummary.regions.map { region ->
                            if (region.id == message.trackId && region.labelSource != "LOCAL") {
                                region.copy(label = "Object", confidence = 0.55f, labelSource = "LOCAL", attributes = emptyList())
                            } else {
                                region
                            }
                        },
                    )
                    state.copy(motionSummary = updated)
                }
                publishImmediateTelemetry()
                return
            }

            is WireMessage.UpdateVisionProxyConfig -> {
                appContext.getSharedPreferences("hud_knowledge", Context.MODE_PRIVATE).edit {
                    putString("vision_base_url", message.baseUrl.take(512))
                    putString("vision_model", message.model.take(120))
                    putBoolean("vision_enabled", message.enabled)
                }
                return
            }

            else -> Unit
        }
        val engine = syncEngine ?: return
        when (message) {
            is WireMessage.SyncRequest -> {
                if (message.nodeId.isBlank() || message.nodeId == engine.nodeId()) return
                val rows = engine.deltasSince(SyncJson.watermarksFromJson(message.watermarksJson))
                if (rows.isEmpty()) return
                hostServer.broadcastMessage(WireMessage.SyncBatch(engine.nodeId(), SyncJson.rowsToJson(rows)))
            }
            is WireMessage.SyncBatch -> {
                if (message.nodeId.isBlank() || message.nodeId == engine.nodeId()) return
                val syncResult = SyncJson.rowsFromJsonLenient(message.rowsJson) ?: return
                val rows = syncResult.first
                val dropped = syncResult.second
                if (dropped > 0) {
                    Log.w(TAG, "Dropped $dropped malformed sync row(s) from viewer ${message.nodeId}")
                }
                if (rows.isEmpty()) return
                val report = engine.applyBatch(rows)
                engine.pruneOldTombstones()
                if (report.appliedRows > 0) {
                    addLog("Sync", "Applied ${report.appliedRows} identity rows from viewer")
                }
            }
            else -> Unit
        }
    }

    private fun scheduleSyncBroadcast() {
        syncBroadcastJob?.cancel()
        syncBroadcastJob = scope.launch(Dispatchers.IO) {
            delay(2.seconds)
            runCatching { broadcastLocalDeltas() }
        }
    }

    private suspend fun broadcastLocalDeltas() {
        val engine = syncEngine ?: return
        val repo = familyRepo ?: return
        if (!hostServer.isRunning.value || hostServer.connectedClients.value <= 0) return
        val sent = SyncTable.entries.associateWith { table ->
            repo.getMeta(FamilyInteractionRepository.META_SYNC_SENT_PREFIX + table.key)
                ?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
        }
        val rows = engine.deltasSince(sent)
        if (rows.isEmpty()) return
        hostServer.broadcastMessage(WireMessage.SyncBatch(engine.nodeId(), SyncJson.rowsToJson(rows)))
        val maxSent = HashMap<SyncTable, Long>()
        for (row in rows) {
            val prev = maxSent[row.table]
            if (prev == null || row.updatedMs > prev) maxSent[row.table] = row.updatedMs
        }
        for ((table, ms) in maxSent) {
            repo.setMeta(FamilyInteractionRepository.META_SYNC_SENT_PREFIX + table.key, ms.toString())
        }
    }

    fun startServer() {
        if (hostServer.isRunning.value) return
        hostServer.start(
            preferredPort = MonitorProtocol.DEFAULT_PORT,
            onStarted = { boundPort ->
                acquireCpuWakeLock()
                registerNetworkCallback(boundPort)
                imuMonitor.start()
                hostTelemetryCollector.start()
                val ifaceIps = runCatching { FrameSocket.getLocalInterfaceIps() }.getOrDefault(emptyList())
                val ips = ifaceIps.map { it.ipAddress }
                val ifaceSummary = ifaceIps.joinToString { "${it.interfaceName}=${it.ipAddress}" }
                    .ifBlank { "no LAN IP" }
                _uiState.update {
                    it.copy(
                        serverRunning = true,
                        port = boundPort,
                        localIps = ips,
                    )
                }
                addLog("Server Started", "Listening on :$boundPort ($ifaceSummary)")
                addLog("Tailscale VPN", "Host operating in Tailscale VPN-only mode (LAN broadcast discovery disabled)")
                startTelemetryLoop()
            },
            onError = { err ->
                addLog("Server Error", err, isError = true)
            },
        )
    }

    fun stopAll() {
        desiredAudioStreaming = false
        desiredCameraStreaming = false
        cameraRequestTracker.cancelAll()
        imuMonitor.stop()
        hostTelemetryCollector.stop()
        unregisterNetworkCallback()
        telemetryJob?.cancel()
        telemetryJob = null
        forensicTransferJob?.cancel()
        forensicTransferJob = null
        commandExecutor.release()
        audioStreamer.stop(notify = false)
        forensicArchiver.stop()
        cameraStreamer.stop(notify = false)
        screenCaptureManager.stop(notify = false)
        udpAdvertiser.stop()
        hostServer.stop()
        OrtSessionManager.closeAll()
        releaseCpuWakeLock()
        _uiState.update {
            it.copy(
                serverRunning = false,
                connectedViewers = 0,
                cameraStreaming = false,
                screenStreaming = false,
                audioStreaming = false,
                audioLevelDb = AudioDsp.SILENCE_DB,
                audioActive = false,
                motionDetected = false,
                motionScore = 0f,
                motionLocation = "",
            )
        }
        addLog("Server Stopped", "All streams and sockets closed")
    }

    fun setStreamQuality(quality: StreamQuality) {
        cameraStreamer.setQuality(quality)
        screenCaptureManager.setQuality(quality)
        _uiState.update { it.copy(streamQuality = quality) }
        addLog("Stream Quality", "Changed to ${quality.label}")
        publishImmediateTelemetry()
    }

    fun applySurvivalProfile(
        stepDown720p: Boolean,
        blackoutDimmer: Boolean,
        pauseTelemetry: Boolean,
    ) {
        if (stepDown720p) {
            setStreamQuality(StreamQuality.LOW)
        }
        val active = stepDown720p || blackoutDimmer || pauseTelemetry
        val summary = buildList {
            if (stepDown720p) add("720p Low-Power")
            if (blackoutDimmer) add("OLED Dimmer")
            if (pauseTelemetry) add("Throttled Telemetry")
        }.joinToString(" • ").ifBlank { "Nominal" }
        _uiState.update {
            it.copy(
                survivalProfileActive = active,
                blackoutDimmerEnabled = blackoutDimmer,
                adaptiveStreamSummary = if (active) "Survival: $summary" else "Nominal",
            )
        }
        addLog("Survival Profile", if (active) "Applied ($summary)" else "Restored nominal profile")
        publishImmediateTelemetry()
    }

    fun restartHostDaemon() {
        addLog("Daemon", "Restarting HostMonitorService on TCP ${_uiState.value.port}...")
        stopAll()
        startServer()
    }

    fun setVideoCodecMode(mode: VideoCodecMode): Pair<Boolean, String> {
        val result = cameraStreamer.setVideoCodecMode(mode)
        _uiState.update { it.copy(videoCodecMode = mode) }
        addLog("Video Codec", result.second)
        publishImmediateTelemetry()
        return result
    }

    fun startAudio(): Pair<Boolean, String> {
        if (!hasAudioPermission()) {
            _audioPermissionPromptRequests.tryEmit(Unit)
            addLog("Ambient Mic", "RECORD_AUDIO permission required (prompted host)", isError = true)
            return false to "Allow Microphone permission on Host phone to stream ambient sound"
        }
        desiredAudioStreaming = true
        HostMonitorService.refreshForeground(appContext)
        val result = audioStreamer.start()
        if (!result.first) {
            addLog("Ambient Mic", result.second, isError = true)
        }
        return result
    }

    fun stopAudio() {
        desiredAudioStreaming = false
        audioStreamer.stop()
        _uiState.update {
            it.copy(
                audioStreaming = false,
                audioLevelDb = AudioDsp.SILENCE_DB,
                audioActive = false,
            )
        }
        publishImmediateTelemetry()
    }

    fun setMotionTracking(enabled: Boolean) {
        cameraStreamer.setMotionTracking(enabled)
        _uiState.update {
            it.copy(
                motionTrackingEnabled = enabled,
                motionDetected = enabled && it.motionDetected,
                motionScore = if (enabled) it.motionScore else 0f,
                motionLocation = if (enabled) it.motionLocation else "",
                motionActivitySummary = if (enabled) it.motionActivitySummary else "",
                motionSummary = if (enabled) it.motionSummary else MotionSceneSummary(),
            )
        }
        addLog("Motion Tracking", if (enabled) "Enabled AI & CV motion analyzer" else "Disabled")
        publishImmediateTelemetry()
    }

    fun setCameraBrightnessMode(mode: CameraBrightnessMode): Pair<Boolean, String> {
        val result = cameraStreamer.setBrightnessMode(mode)
        _uiState.update { it.copy(cameraBrightnessMode = cameraStreamer.getBrightnessMode()) }
        publishImmediateTelemetry()
        return result
    }

    fun setMotionSensitivity(sensitivity: Int): Pair<Boolean, String> {
        val result = cameraStreamer.setMotionSensitivity(sensitivity)
        val actual = cameraStreamer.getMotionSensitivity()
        _uiState.update { it.copy(motionSensitivity = actual) }
        addLog("Motion Sensitivity", "Set to $actual%")
        publishImmediateTelemetry()
        return result
    }

    fun startCamera() {
        if (!hasCameraPermission()) {
            desiredCameraStreaming = false
            addLog("Camera", BackgroundCameraPolicy.ERROR_CAMERA_PERMISSION_MISSING, isError = true)
            return
        }
        acquireCpuWakeLock()
        if (HostMonitorService.isRunning) {
            HostMonitorService.refreshForeground(appContext)
        } else {
            HostMonitorService.startService(appContext)
        }
        val requestToken = cameraRequestTracker.beginRequest()
        lastCameraStartRequestedElapsedMs = SystemClock.elapsedRealtime()
        cameraStreamer.start(_uiState.value.cameraLens) { ok, msg ->
            if (!cameraRequestTracker.completeRequest(requestToken)) return@start
            if (ok) {
                desiredCameraStreaming = true
                consecutiveCameraRecoveryFailures = 0
                lastCameraRecoveryElapsedMs = SystemClock.elapsedRealtime()
            } else {
                desiredCameraStreaming = false
                addLog("Camera", msg, isError = true)
            }
        }
    }

    fun stopCamera() {
        desiredCameraStreaming = false
        cameraRequestTracker.cancelAll()
        consecutiveCameraRecoveryFailures = 0
        cameraStreamer.stop()
        _uiState.update { it.copy(cameraStreaming = false) }
        publishImmediateTelemetry()
    }

    fun selectCameraLens(lens: CameraLens) {
        cameraStreamer.selectLens(lens)
    }

    fun selectCameraSourceKey(key: String) {
        cameraStreamer.selectSource(key, startIfStopped = false)
    }

    fun setCameraZoom(zoom: Float): Pair<Boolean, String> {
        val result = cameraStreamer.setZoomRatio(zoom)
        _uiState.update { it.copy(cameraZoomRatio = cameraStreamer.getZoomRatio()) }
        publishImmediateTelemetry()
        return result
    }

    fun startScreenCapture(resultCode: Int, data: Intent): Boolean {
        val started = screenCaptureManager.start(resultCode, data)
        _uiState.update { it.copy(screenStreaming = started) }
        if (started) {
            addLog("Screen Share", "Screen streaming started (${_uiState.value.streamQuality.label})")
            publishImmediateTelemetry()
        } else {
            addLog("Screen Share", "Failed to start MediaProjection", isError = true)
        }
        return started
    }

    fun stopScreenCapture() {
        screenCaptureManager.stop()
        _uiState.update { it.copy(screenStreaming = false) }
        publishImmediateTelemetry()
    }

    fun toggleFlashlight(): Pair<Boolean, String> = setFlashlight(!_uiState.value.flashlightOn)

    fun setFlashlight(enabled: Boolean): Pair<Boolean, String> {
        val torchResult = cameraStreamer.setTorch(enabled)
        val ok = torchResult.first
        val detail = torchResult.second
        if (ok) {
            _uiState.update { it.copy(flashlightOn = enabled) }
            addLog("Flashlight", detail)
            publishImmediateTelemetry()
        } else {
            addLog("Flashlight", detail, isError = true)
        }
        return ok to detail
    }

    fun refreshTelemetryLocal() {
        scope.launch(Dispatchers.IO) {
            val snapshot = collectSnapshotAsync()
            val ips = runCatching { FrameSocket.getLocalIpv4Addresses() }.getOrDefault(emptyList())
            _uiState.update {
                it.copy(
                    latestTelemetry = snapshot,
                    localIps = ips,
                )
            }
        }
    }

    private fun registerNetworkCallback(boundPort: Int) {
        unregisterNetworkCallback()
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                refreshAddressesAndDiscovery(boundPort)
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                refreshAddressesAndDiscovery(boundPort)
            }

            override fun onLost(network: Network) {
                refreshAddressesAndDiscovery(boundPort)
            }
        }
        val request = NetworkRequest.Builder()
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        runCatching {
            cm.registerNetworkCallback(request, cb)
            networkCallback = cb
        }
    }

    private fun unregisterNetworkCallback() {
        val cb = networkCallback ?: return
        networkCallback = null
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return
        runCatching { cm.unregisterNetworkCallback(cb) }
    }

    @Suppress("UNUSED_PARAMETER")
    private fun refreshAddressesAndDiscovery(boundPort: Int) {
        scope.launch {
            delay(300.milliseconds)
            if (!hostServer.isRunning.value) return@launch
            val ips = runCatching { FrameSocket.getLocalIpv4Addresses() }.getOrDefault(emptyList())
            val tsIp = ips.firstOrNull { TelemetryCollector.isTailscaleIp(it) }.orEmpty()
            val lanIp = ips.firstOrNull { !TelemetryCollector.isTailscaleIp(it) && it != "127.0.0.1" }.orEmpty()
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val hasVpn = cm?.activeNetwork?.let { net ->
                cm.getNetworkCapabilities(net)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            } == true
            val realTimeState = when {
                !hostServer.isRunning.value -> "Offline"
                tsIp.isNotEmpty() && hasVpn -> "Tailscale Direct"
                tsIp.isNotEmpty() -> "Tailscale DERP/VPN"
                lanIp.isNotEmpty() -> "LAN Fallback"
                else -> "Offline"
            }
            _uiState.update {
                it.copy(
                    localIps = ips,
                    realTimeTransportState = realTimeState,
                    activePeerIp = tsIp.ifEmpty { lanIp },
                )
            }

            publishImmediateTelemetry()
        }
    }

    private fun acquireCpuWakeLock() {
        runCatching {
            if (cpuWakeLock?.isHeld == true) return
            val pm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            val lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RemoteMonitor:HostServer")
            lock.setReferenceCounted(false)
            // No timeout: the lock is always released in stopAll(), while a fixed
            // timeout would silently expire mid-surveillance on 24h+ runs.
            @Suppress("WakelockTimeout")
            lock.acquire()
            cpuWakeLock = lock
        }
    }

    private fun releaseCpuWakeLock() {
        runCatching {
            if (cpuWakeLock?.isHeld == true) cpuWakeLock?.release()
        }
        cpuWakeLock = null
    }

    private suspend fun <T> withCameraStartWakeLock(block: suspend () -> T): T {
        val pm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val wakeLock = runCatching {
            pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RemoteMonitor:CameraStart")?.apply {
                setReferenceCounted(false)
                acquire(CAMERA_START_WAKE_LOCK_TIMEOUT_MS)
            }
        }.getOrNull()
        return try {
            block()
        } finally {
            runCatching {
                if (wakeLock?.isHeld == true) wakeLock.release()
            }
        }
    }

    private suspend fun ensureCameraForegroundServiceReady() {
        if (cameraStreamer.hasBackgroundCameraCapability()) return
        if (HostMonitorService.isRunning) {
            HostMonitorService.refreshForeground(appContext)
        } else {
            HostMonitorService.startService(appContext)
        }
        val deadline = SystemClock.elapsedRealtime() + CAMERA_FGS_PROMOTE_WAIT_MS
        while (!cameraStreamer.hasBackgroundCameraCapability() && SystemClock.elapsedRealtime() < deadline) {
            delay(50.milliseconds)
        }
    }

    private suspend fun startCameraSuspend(): Pair<Boolean, String> {
        if (!hasCameraPermission()) {
            desiredCameraStreaming = false
            return false to BackgroundCameraPolicy.ERROR_CAMERA_PERMISSION_MISSING
        }
        return withCameraStartWakeLock {
            acquireCpuWakeLock()
            val requestToken = cameraRequestTracker.beginRequest()
            lastCameraStartRequestedElapsedMs = SystemClock.elapsedRealtime()
            try {
                ensureCameraForegroundServiceReady()
                if (!cameraRequestTracker.isCurrent(requestToken)) {
                    return@withCameraStartWakeLock false to "Superseded by newer camera request"
                }
                val result = suspendCancellableCoroutine { cont ->
                    cameraStreamer.start(_uiState.value.cameraLens) { ok, msg ->
                        if (cont.isActive) cont.resume(ok to msg)
                    }
                }
                if (cameraRequestTracker.completeRequest(requestToken)) {
                    if (result.first) {
                        desiredCameraStreaming = true
                        consecutiveCameraRecoveryFailures = 0
                        lastCameraRecoveryElapsedMs = SystemClock.elapsedRealtime()
                        _uiState.update { it.copy(cameraStreaming = true) }
                        publishImmediateTelemetry()
                    } else {
                        desiredCameraStreaming = false
                        _uiState.update { it.copy(cameraStreaming = false) }
                    }
                }
                result
            } finally {
                cameraRequestTracker.completeRequest(requestToken)
            }
        }
    }

    private suspend fun switchCameraSuspend(): Pair<Boolean, String> {
        return withCameraStartWakeLock {
            val requestToken = cameraRequestTracker.beginRequest()
            lastCameraStartRequestedElapsedMs = SystemClock.elapsedRealtime()
            try {
                suspendCancellableCoroutine { cont ->
                    cameraStreamer.switchLens { ok, msg ->
                        if (cont.isActive) cont.resume(ok to msg)
                    }
                }
            } finally {
                cameraRequestTracker.completeRequest(requestToken)
            }
        }
    }

    private suspend fun selectCameraSourceSuspend(target: String): Pair<Boolean, String> {
        if (!hasCameraPermission()) {
            desiredCameraStreaming = false
            return false to BackgroundCameraPolicy.ERROR_CAMERA_PERMISSION_MISSING
        }
        return withCameraStartWakeLock {
            acquireCpuWakeLock()
            val requestToken = cameraRequestTracker.beginRequest()
            lastCameraStartRequestedElapsedMs = SystemClock.elapsedRealtime()
            try {
                ensureCameraForegroundServiceReady()
                if (!cameraRequestTracker.isCurrent(requestToken)) {
                    return@withCameraStartWakeLock false to "Superseded by newer camera request"
                }
                val result = suspendCancellableCoroutine { cont ->
                    cameraStreamer.selectSource(target = target, startIfStopped = true) { ok, msg ->
                        if (cont.isActive) cont.resume(ok to msg)
                    }
                }
                if (cameraRequestTracker.completeRequest(requestToken)) {
                    if (result.first) {
                        desiredCameraStreaming = true
                        consecutiveCameraRecoveryFailures = 0
                        lastCameraRecoveryElapsedMs = SystemClock.elapsedRealtime()
                        _uiState.update { it.copy(cameraStreaming = true) }
                        publishImmediateTelemetry()
                    } else {
                        desiredCameraStreaming = false
                        _uiState.update { it.copy(cameraStreaming = false) }
                    }
                }
                result
            } finally {
                cameraRequestTracker.completeRequest(requestToken)
            }
        }
    }

    private fun startTelemetryLoop() {
        telemetryJob?.cancel()
        telemetryJob = scope.launch {
            while (isActive && hostServer.isRunning.value) {
                try {
                    val snapshot = collectSnapshotAsync()
                    val ips = runCatching { FrameSocket.getLocalIpv4Addresses() }.getOrDefault(emptyList())
                    val hasTailscaleIp = ips.any { TelemetryCollector.isTailscaleIp(it) } || hostServer.hasTailscaleClient()
                    val transport = TransportKind.fromNetworkType(snapshot.networkType, hasTailscaleIp)
                    linkTransitionTracker.onTransportChanged(transport, snapshot.timestampMs)

                    // Pillar 1: Evaluate RTT, HostServer backpressure, transport, battery, and thermal tier.
                    val backpressure = hostServer.getBackpressureSnapshot()
                    val healthTel = hostTelemetryCollector.telemetryState.value
                    val profile = adaptiveStreamController.evaluate(
                        AdaptiveStreamInputs(
                            requestedQuality = _uiState.value.streamQuality,
                            rttMs = latestViewerRttMs,
                            backpressure = backpressure,
                            transport = transport,
                            batteryTempC = snapshot.batteryTempC,
                            batteryPercent = snapshot.batteryPercent,
                            isCharging = snapshot.isCharging,
                            nowMs = snapshot.timestampMs,
                            thermalHeadroom = healthTel.thermalHeadroom,
                            thermalStatus = healthTel.thermalStatus,
                        ),
                    )
                    cameraStreamer.applyAdaptiveProfile(profile)
                    val summary = profile.compactSummary()

                    _uiState.update {
                        it.copy(
                            latestTelemetry = snapshot,
                            localIps = ips,
                            adaptiveStreamSummary = summary,
                            droppedVideoFrames = backpressure.droppedVideoFrames,
                            pendingVideoFrames = backpressure.pendingVideoFrames,
                            effectiveBitrateKbps = (profile.h264BitrateBps / 1_000).coerceAtLeast(0),
                            effectiveFps = profile.h264Fps,
                        )
                    }
                    try {
                        hostServer.broadcastTelemetry(snapshot)
                    } catch (e: Exception) {
                        Log.w(TAG, "broadcastTelemetry failed: ${e.message}")
                    }

                    // Pillar 5: Lightweight self-healing pipeline watchdog.
                    runSelfHealingWatchdogTick()
                } catch (e: Exception) {
                    Log.w(TAG, "Telemetry loop error: ${e.message}", e)
                }
                delay(2.seconds)
            }
        }
    }

    private fun runSelfHealingWatchdogTick() {
        val nowElapsed = SystemClock.elapsedRealtime()

        // Periodic retention TTL enforcement using persisted setting (runs on startup + every 6 hours).
        if (hostPrefs.contains(retentionTtlDaysKey) &&
            (lastRetentionSweepElapsedMs == 0L || nowElapsed - lastRetentionSweepElapsedMs >= RETENTION_SWEEP_INTERVAL_MS)
        ) {
            lastRetentionSweepElapsedMs = nowElapsed
            val savedDays = hostPrefs.getInt(retentionTtlDaysKey, 0)
            if (savedDays in 1..365) {
                scope.launch(Dispatchers.IO) {
                    runCatching { setRetentionTtlDays(savedDays) }
                }
            }
        }

        // Recover stalled or unexpectedly stopped ambient mic when desired (independent cooldown + backoff).
        if (desiredAudioStreaming && hasAudioPermission()) {
            val lastAudio = audioStreamer.lastFrameElapsedMs
            val audioStalled = audioStreamer.isStreaming && lastAudio > 0L &&
                (nowElapsed - lastAudio) > AUDIO_STALL_THRESHOLD_MS
            if (!audioStreamer.isStreaming || audioStalled) {
                if (consecutiveAudioRecoveryFailures < MAX_WATCHDOG_CONSECUTIVE_FAILURES) {
                    val backoffMs = (WATCHDOG_RECOVERY_BACKOFF_MS shl consecutiveAudioRecoveryFailures.coerceAtMost(3))
                        .coerceAtMost(MAX_WATCHDOG_BACKOFF_MS)
                    if (nowElapsed - lastAudioRecoveryElapsedMs >= backoffMs) {
                        lastAudioRecoveryElapsedMs = nowElapsed
                        watchdogRecoveries++
                        diagnosticRingBuffer.warn(
                            "Watchdog",
                            "Recovering ambient mic (streaming=${audioStreamer.isStreaming}, stalled=$audioStalled, fail#$consecutiveAudioRecoveryFailures)",
                            System.currentTimeMillis(),
                        )
                        audioStreamer.stop(notify = false)
                        val startRes = audioStreamer.start()
                        val ok = startRes.first
                        val msg = startRes.second
                        if (ok) {
                            consecutiveAudioRecoveryFailures = 0
                        } else {
                            consecutiveAudioRecoveryFailures++
                        }
                        addLog("Watchdog Recovery", "Ambient mic restart: $msg", isError = !ok)
                    }
                }
            } else {
                consecutiveAudioRecoveryFailures = 0
            }
        }

        // Recover stopped or stalled camera pipeline when desired (independent cooldown + backoff).
        if (desiredCameraStreaming && hasCameraPermission()) {
            val lastStart = maxOf(lastCameraStartRequestedElapsedMs, cameraStreamer.getLastStartElapsedMs())
            val lastCam = cameraStreamer.getLastFrameElapsedMs()
            val frameFromCurrentSession = lastCam > 0L && lastCam >= lastStart
            val camStalled = cameraStreamer.isStreaming && (
                (frameFromCurrentSession && (nowElapsed - lastCam) > CAMERA_STALL_THRESHOLD_MS) ||
                    (!frameFromCurrentSession && lastStart > 0L && (nowElapsed - lastStart) > CAMERA_STALL_THRESHOLD_MS)
                )
            val shouldRecover = BackgroundCameraPolicy.shouldTriggerCameraWatchdogRecovery(
                desiredCameraStreaming = desiredCameraStreaming,
                hasCameraPermission = true,
                cameraStartInFlight = cameraRequestTracker.hasInFlightRequest() || cameraStreamer.isStarting,
                isStreaming = cameraStreamer.isStreaming,
                lastStartElapsedMs = lastStart,
                lastFrameElapsedMs = lastCam,
                nowElapsedMs = nowElapsed,
                lastRecoveryElapsedMs = lastCameraRecoveryElapsedMs,
                consecutiveFailures = consecutiveCameraRecoveryFailures,
                startGraceMs = CAMERA_START_GRACE_MS,
                stallThresholdMs = CAMERA_STALL_THRESHOLD_MS,
                baseBackoffMs = WATCHDOG_RECOVERY_BACKOFF_MS,
                maxBackoffMs = MAX_WATCHDOG_BACKOFF_MS,
                maxConsecutiveFailures = MAX_WATCHDOG_CONSECUTIVE_FAILURES,
            )
            if (shouldRecover) {
                lastCameraRecoveryElapsedMs = nowElapsed
                lastCameraStartRequestedElapsedMs = nowElapsed
                val requestToken = cameraRequestTracker.beginRequest()
                watchdogRecoveries++
                diagnosticRingBuffer.warn(
                    "Watchdog",
                    "Recovering camera stream (streaming=${cameraStreamer.isStreaming}, stalled=$camStalled, fail#$consecutiveCameraRecoveryFailures)",
                    System.currentTimeMillis(),
                )
                if (HostMonitorService.isRunning && !cameraStreamer.hasBackgroundCameraCapability()) {
                    HostMonitorService.refreshForeground(appContext)
                }
                cameraStreamer.stop(notify = false)
                cameraStreamer.start(_uiState.value.cameraLens) { ok, msg ->
                    if (!cameraRequestTracker.completeRequest(requestToken)) return@start
                    if (ok) {
                        consecutiveCameraRecoveryFailures = 0
                        lastCameraRecoveryElapsedMs = SystemClock.elapsedRealtime()
                        addLog("Watchdog Recovery", "Restarted camera pipeline: $msg")
                    } else {
                        consecutiveCameraRecoveryFailures++
                        addLog("Watchdog Recovery", "Camera restart failed: $msg", isError = true)
                    }
                }
            } else if (cameraStreamer.isStreaming && !camStalled) {
                consecutiveCameraRecoveryFailures = 0
            }
        }
    }

    private fun publishImmediateTelemetry() {
        immediateTelemetryPending.set(true)
        if (!immediateTelemetryRunning.compareAndSet(false, true)) return
        scope.launch(Dispatchers.IO) {
            try {
                while (immediateTelemetryPending.getAndSet(false)) {
                    val snapshot = collectSnapshotAsync()
                    _uiState.update { it.copy(latestTelemetry = snapshot) }
                    if (hostServer.isRunning.value) {
                        hostServer.broadcastMessage(snapshot)
                    }
                }
            } finally {
                immediateTelemetryRunning.set(false)
                if (immediateTelemetryPending.get()) {
                    publishImmediateTelemetry()
                }
            }
        }
    }

    private suspend fun collectSnapshotAsync(): WireMessage.TelemetrySnapshot {
        val state = _uiState.value
        val catalog = state.availableCameras.ifEmpty { cameraStreamer.getCatalog() }
        return telemetryCollector.collectAsync(
            cameraStreaming = state.cameraStreaming,
            cameraLens = state.cameraLens,
            screenStreaming = state.screenStreaming,
            flashlightOn = state.flashlightOn,
            streamQuality = state.streamQuality,
            audioStreaming = audioStreamer.isStreaming,
            audioLevelDb = audioStreamer.latestLevelDb,
            audioActive = audioStreamer.isAudioActive,
            motionTrackingEnabled = state.motionTrackingEnabled,
            motionDetected = state.motionDetected,
            motionScore = state.motionScore,
            activeCameraKey = state.activeCameraKey.ifBlank { cameraStreamer.getActiveKey() },
            activeCameraLabel = state.activeCameraLabel.ifBlank { cameraStreamer.getActiveLabel() },
            cameraZoomRatio = cameraStreamer.getZoomRatio(),
            availableCameras = catalog,
            cameraBrightnessMode = cameraStreamer.getBrightnessMode(),
            sceneBrightnessPercent = cameraStreamer.getSceneBrightnessPercent()
                .takeIf { it > 0 } ?: state.sceneBrightnessPercent,
            motionSensitivity = cameraStreamer.getMotionSensitivity(),
            motionSummaryEncoded = if (state.motionTrackingEnabled) {
                state.motionSummary.encode()
            } else {
                ""
            },
            videoCodecMode = cameraStreamer.getVideoCodecMode(),
        )
    }

    private fun collectSnapshot(): WireMessage.TelemetrySnapshot {
        val state = _uiState.value
        val catalog = state.availableCameras.ifEmpty { cameraStreamer.getCatalog() }
        return telemetryCollector.collect(
            cameraStreaming = state.cameraStreaming,
            cameraLens = state.cameraLens,
            screenStreaming = state.screenStreaming,
            flashlightOn = state.flashlightOn,
            streamQuality = state.streamQuality,
            audioStreaming = audioStreamer.isStreaming,
            audioLevelDb = audioStreamer.latestLevelDb,
            audioActive = audioStreamer.isAudioActive,
            motionTrackingEnabled = state.motionTrackingEnabled,
            motionDetected = state.motionDetected,
            motionScore = state.motionScore,
            activeCameraKey = state.activeCameraKey.ifBlank { cameraStreamer.getActiveKey() },
            activeCameraLabel = state.activeCameraLabel.ifBlank { cameraStreamer.getActiveLabel() },
            cameraZoomRatio = cameraStreamer.getZoomRatio(),
            availableCameras = catalog,
            cameraBrightnessMode = cameraStreamer.getBrightnessMode(),
            sceneBrightnessPercent = cameraStreamer.getSceneBrightnessPercent()
                .takeIf { it > 0 } ?: state.sceneBrightnessPercent,
            motionSensitivity = cameraStreamer.getMotionSensitivity(),
            motionSummaryEncoded = if (state.motionTrackingEnabled) {
                state.motionSummary.encode()
            } else {
                ""
            },
            videoCodecMode = cameraStreamer.getVideoCodecMode(),
        )
    }

    private fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED

    private fun hasAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    private fun addLog(title: String, detail: String, isError: Boolean = false) {
        val nowMs = System.currentTimeMillis()
        diagnosticRingBuffer.record(
            level = if (isError) DiagLevel.WARN else DiagLevel.INFO,
            tag = title,
            message = detail,
            timestampMs = nowMs,
        )
        if (isError) {
            Log.w(TAG, "$title: $detail")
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

    fun regeneratePairingPin(): String {
        val nextPin = AuthHandshake.generatePairingPin()
        synchronized(pinStateLock) {
            pinGeneration.incrementAndGet()
            pairingPin = nextPin
        }
        _uiState.update { it.copy(pairingPin = nextPin) }
        scope.launch(Dispatchers.IO) {
            synchronized(pinIoLock) {
                val latest = pairingPin
                if (latest.isNotEmpty()) {
                    persistPairingPin(latest)
                }
            }
        }
        addLog("Security", "Generated new 6-digit pairing PIN")
        return nextPin
    }

    private fun resolvePairingPinBlocking(): String {
        pairingPin.takeIf { it.isNotEmpty() }?.let { return it }
        return ensurePairingPinLoaded()
    }

    private fun ensurePairingPinLoaded(): String {
        pairingPin.takeIf { it.isNotEmpty() }?.let { return it }
        synchronized(pinIoLock) {
            pairingPin.takeIf { it.isNotEmpty() }?.let { return it }
            val startGen = pinGeneration.get()
            val loaded = loadOrCreatePairingPin()
            synchronized(pinStateLock) {
                if (pinGeneration.get() == startGen && pairingPin.isEmpty()) {
                    pairingPin = loaded
                    _uiState.update { it.copy(pairingPin = loaded) }
                }
            }
            Log.i("HostController", "Host pairing PIN loaded")
            return pairingPin.ifEmpty { loaded }
        }
    }

    private fun loadOrCreatePairingPin(): String {
        val stored = hostPrefs.getString(KEY_PAIRING_PIN, null)
        val cipherRes = com.shamim.remotemonitor.security.SecurePrefsCipher.open(
            appContext,
            stored,
            AAD_HOST_PAIRING_PIN,
        )
        val plain = cipherRes.first
        val needsMigration = cipherRes.second
        val existing = AuthHandshake.normalizePin(plain.orEmpty())
        if (existing.length >= 4) {
            if (needsMigration) persistPairingPin(existing)
            return existing
        }
        val created = AuthHandshake.generatePairingPin()
        persistPairingPin(created)
        return created
    }

    private fun persistPairingPin(pin: String) {
        val cleanPin = AuthHandshake.normalizePin(pin)
        val sealed = runCatching {
            com.shamim.remotemonitor.security.SecurePrefsCipher.seal(
                appContext,
                cleanPin,
                AAD_HOST_PAIRING_PIN,
            )
        }.onFailure { err ->
            Log.e(TAG, "Refusing to store unencrypted pairing PIN: ${err.message}", err)
        }.getOrNull() ?: return
        hostPrefs.edit(commit = true) { putString(KEY_PAIRING_PIN, sealed) }
    }

    private fun broadcastOrQueueMonitorEvent(event: WireMessage.MonitorEvent) {
        if (hostServer.isRunning.value && hostServer.connectedClients.value > 0) {
            hostServer.broadcastMessage(event)
        } else {
            synchronized(pendingOfflineEvents) {
                if (pendingOfflineEvents.size >= MAX_OFFLINE_EVENTS) {
                    pendingOfflineEvents.removeFirst()
                }
                pendingOfflineEvents.addLast(event)
            }
            diagnosticRingBuffer.info("OfflineQueue", "Queued ${event.type.name}: ${event.title}", event.timestampMs)
        }
    }

    private fun handleEdgeAcousticEvent(edgeEvent: EdgeAcousticEvent) {
        presenceFusionEngine.updateAudio(
            AudioPresenceObservation(
                audioActive = true,
                audioLevelDb = edgeEvent.peakDb,
                speechActive = false,
                sourceType = null,
                edgeAcousticEvent = edgeEvent.kind,
                timestampMs = edgeEvent.timestampMs,
            ),
        )
        diagnosticRingBuffer.info("EdgeAudio", "${edgeEvent.kind.name}: ${edgeEvent.summary}", edgeEvent.timestampMs)
    }

    private fun saveEdgeContextClipAsync(clip: CapturedEventClip) {
        scope.launch(Dispatchers.IO) {
            runCatching {
                val dir = File(appContext.filesDir, "edge_clips")
                val file = File(dir, "edge_${clip.event.kind.name.lowercase()}_${clip.event.timestampMs}.wav")
                val wav = AudioDsp.encodeMonoWav16k(
                    samples = clip.pcmSamples,
                    sampleRate = clip.sampleRate,
                    applyAmbientEnhancement = false,
                )
                AtomicFileOps.writeBytesAtomically(file, wav)
                savedEdgeClipsCount.incrementAndGet()
                val all = dir.listFiles()?.sortedByDescending { it.lastModified() }.orEmpty()
                if (all.size > MAX_EDGE_CLIPS) {
                    all.drop(MAX_EDGE_CLIPS).forEach { runCatching { it.delete() } }
                }
                diagnosticRingBuffer.info(
                    "EdgeRingBuf",
                    "Saved ${clip.preRollMs / 1000}s+${clip.postRollMs / 1000}s clip ${file.name} (${wav.size / 1024} KB)",
                    System.currentTimeMillis(),
                )
            }
        }
    }

    private fun handleLinkMetricsUpdate(payload: String): Pair<Boolean, String> {
        val parts = payload.trim().split("|")
        val rtt = parts.getOrNull(0)?.trim()?.toLongOrNull()
        if (rtt != null && rtt in 0L..60_000L) {
            latestViewerRttMs = rtt
            val st = _uiState.value
            val snap = st.latestTelemetry
            if (snap != null) {
                val hasTs = st.localIps.any { TelemetryCollector.isTailscaleIp(it) } || hostServer.hasTailscaleClient()
                val transport = TransportKind.fromNetworkType(snap.networkType, hasTs)
                val healthTel = hostTelemetryCollector.telemetryState.value
                val updatedProfile = adaptiveStreamController.evaluate(
                    AdaptiveStreamInputs(
                        requestedQuality = st.streamQuality,
                        rttMs = rtt,
                        backpressure = hostServer.getBackpressureSnapshot(),
                        transport = transport,
                        batteryTempC = snap.batteryTempC,
                        batteryPercent = snap.batteryPercent,
                        isCharging = snap.isCharging,
                        nowMs = System.currentTimeMillis(),
                        thermalHeadroom = healthTel.thermalHeadroom,
                        thermalStatus = healthTel.thermalStatus,
                    ),
                )
                cameraStreamer.applyAdaptiveProfile(updatedProfile)
            }
        }
        val profile = adaptiveStreamController.currentProfile()
        return true to "Adaptive profile: ${profile.compactSummary()}"
    }

    fun buildDiagnosticSnapshot(): DiagnosticSnapshot {
        val st = _uiState.value
        val tel = st.latestTelemetry
        val bp = hostServer.getBackpressureSnapshot()
        val profile = adaptiveStreamController.currentProfile()
        return DiagnosticSnapshot(
            role = "HOST",
            generatedAtUtcMs = System.currentTimeMillis(),
            connectionSummary = "running=${st.serverRunning}, port=${st.port}, viewers=${st.connectedViewers}, ips=${st.localIps.joinToString()}",
            transportSummary = "transport=${linkTransitionTracker.currentTransport().label}, state=${linkTransitionTracker.currentState().label}, handoffs=${linkTransitionTracker.handoffCount()}",
            codecAndStreamSummary = "codec=${st.videoCodecMode.label}, cam=${st.cameraStreaming}, audio=${st.audioStreaming}, screen=${st.screenStreaming}, quality=${st.streamQuality.label}",
            adaptiveSummary = profile.compactSummary(),
            thermalAndBatterySummary = if (tel != null) {
                "battery=${tel.batteryPercent}% (charging=${tel.isCharging}), temp=${tel.batteryTempC}C, tier=${profile.thermalTier.label}"
            } else {
                "tier=${profile.thermalTier.label}"
            },
            backpressureSummary = "droppedVideo=${bp.droppedVideoFrames}, droppedAudio=${bp.droppedAudioChunks}, stalledWrites=${bp.stalledWrites}, pendingVideo=${bp.pendingVideoFrames}",
            presenceAndAcousticSummary = "presence=${latestPresenceAssessment?.summary ?: "Idle"}, edgeClips=${savedEdgeClipsCount.get()}",
            forensicSummary = "segments=${st.forensicArchive.segmentCount}, bytes=${st.forensicArchive.totalBytes}, enabled=${st.forensicArchive.enabled}",
            securitySummary = hostServer.getSecuritySummary(),
            rttStats = null,
            watchdogRecoveries = watchdogRecoveries,
            recentLogs = diagnosticRingBuffer.snapshot(80),
        )
    }

    private fun sendDiagnosticSnapshotToViewers(): Pair<Boolean, String> {
        val snap = buildDiagnosticSnapshot()
        hostServer.broadcastMessage(
            WireMessage.DiagnosticReport(
                role = snap.role,
                snapshotJson = snap.toJson(),
                timestampMs = snap.generatedAtUtcMs,
            ),
        )
        diagnosticRingBuffer.info("Diag", "Sent on-demand diagnostic snapshot to viewer", snap.generatedAtUtcMs)
        return true to "Sent Host diagnostic snapshot (${snap.recentLogs.size} ring-buffer logs)"
    }

    fun exportDiagnosticSnapshot(): Pair<Boolean, String> {
        return try {
            val snap = buildDiagnosticSnapshot()
            val dir = File(
                appContext.getExternalFilesDir(android.os.Environment.DIRECTORY_DOCUMENTS) ?: appContext.filesDir,
                "RemoteMonitor",
            )
            val file = File(dir, "HostDiagnostics_${snap.generatedAtUtcMs}.json")
            AtomicFileOps.writeTextAtomically(file, snap.toJson())
            addLog("Diagnostics", "Saved snapshot to ${file.name}")
            true to "Saved diagnostics to ${file.name}"
        } catch (e: Exception) {
            false to "Diagnostic export failed: ${e.message ?: "error"}"
        }
    }

    private fun flushPendingOfflineEvents() {
        val queued = synchronized(pendingOfflineEvents) {
            val copy = pendingOfflineEvents.toList()
            pendingOfflineEvents.clear()
            copy
        }
        if (queued.isEmpty()) return
        scope.launch(Dispatchers.IO) {
            for (ev in queued) {
                hostServer.broadcastMessage(ev)
            }
            diagnosticRingBuffer.info("OfflineQueue", "Flushed ${queued.size} offline event(s) to viewer", System.currentTimeMillis())
        }
    }

    /** Handles a direct TCP viewer connection (JSON line protocol over a raw socket). */
    fun attachDirect(socket: java.net.Socket, reader: java.io.BufferedReader, writer: java.io.BufferedWriter) {
        scope.launch(Dispatchers.IO) {
            var line: String?
            try {
                while (socket.isConnected && !socket.isClosed) {
                    line = reader.readLine()
                    if (line.isNullOrBlank()) continue
                    val cmd = runCatching {
                        val obj = org.json.JSONObject(line)
                        val actionName = obj.optString("action", "")
                        val action = CommandAction.entries.firstOrNull { it.name == actionName }
                            ?: throw IllegalArgumentException("Unknown action: $actionName")
                        WireMessage.RemoteCommand(
                            id = obj.optString("id", java.util.UUID.randomUUID().toString()),
                            action = action,
                            message = obj.optString("message", ""),
                        )
                    }.getOrNull() ?: run {
                        writer.write("{\"error\":\"invalid_command\",\"line\":\"${line.take(80)}\"}\n")
                        writer.flush()
                        continue
                    }
                    val ackResult = commandExecutor.execute(cmd)
                    val ack = org.json.JSONObject().apply {
                        put("commandId", ackResult.commandId)
                        put("action", ackResult.action.name)
                        put("success", ackResult.success)
                        put("detail", ackResult.detail)
                        put("timestampMs", ackResult.timestampMs)
                    }
                    writer.write(ack.toString() + "\n")
                    writer.flush()
                }
            } catch (e: Exception) {
                Log.w(TAG, "direct connection error: ${e.message}")
            } finally {
                try { reader.close() } catch (_: Exception) {}
                try { writer.close() } catch (_: Exception) {}
                try { socket.close() } catch (_: Exception) {}
            }
        }
    }

    companion object {
        private const val TAG = "RemoteMonitorHost"
        private const val PREFS_NAME = "remotemonitor_host_prefs"
        private const val KEY_PAIRING_PIN = "pairing_pin"
        private const val AAD_HOST_PAIRING_PIN = "remotemonitor_host_pairing_pin_v1"
        private const val MOTION_TELEMETRY_PUSH_INTERVAL_MS = 250L
        private const val FORENSIC_CHUNK_PACE_MS = 18L
        private const val FORENSIC_WIFI_LIVE_CHUNK_BYTES = 24 * 1024
        private const val FORENSIC_WIFI_LIVE_PACE_MS = 45L
        private const val FORENSIC_CELLULAR_IDLE_CHUNK_BYTES = 16 * 1024
        private const val FORENSIC_CELLULAR_IDLE_PACE_MS = 75L
        private const val FORENSIC_CELLULAR_LIVE_CHUNK_BYTES = 12 * 1024
        private const val FORENSIC_CELLULAR_LIVE_PACE_MS = 180L
        private const val FORENSIC_LIVE_YIELD_MS = 120L
        private const val MAX_OFFLINE_EVENTS = 20
        private const val MAX_EDGE_CLIPS = 10
        private const val MAX_RECENT_FACE_EMBEDDINGS = 64
        private const val WATCHDOG_RECOVERY_BACKOFF_MS = 30_000L
        private const val MAX_WATCHDOG_BACKOFF_MS = 240_000L
        private const val MAX_WATCHDOG_CONSECUTIVE_FAILURES = 5
        private const val RETENTION_SWEEP_INTERVAL_MS = 6L * 60L * 60L * 1000L
        private const val AUDIO_STALL_THRESHOLD_MS = 15_000L
        private const val CAMERA_STALL_THRESHOLD_MS = 22_000L
        private const val CAMERA_START_GRACE_MS = BackgroundCameraPolicy.DEFAULT_START_GRACE_MS
        private const val CAMERA_START_WAKE_LOCK_TIMEOUT_MS = 15_000L
        private const val CAMERA_FGS_PROMOTE_WAIT_MS = 400L

        @Volatile
        private var instance: HostController? = null

        @JvmStatic
        fun getInstance(context: Context): HostController =
            instance ?: synchronized(this) {
                instance ?: HostController(context.applicationContext).also { instance = it }
            }
    }
}
