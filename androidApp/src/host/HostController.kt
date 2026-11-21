package com.example.remotemonitor.host

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkRequest
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.camera.core.SurfaceRequest
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.lifecycle.LifecycleOwner
import com.example.remotemonitor.analysis.AudioDsp
import com.example.remotemonitor.network.AuthHandshake
import com.example.remotemonitor.network.FrameSocket
import com.example.remotemonitor.network.UdpHostAdvertiser
import com.example.remotemonitor.protocol.ActivityLogEntry
import com.example.remotemonitor.protocol.CameraBrightnessMode
import com.example.remotemonitor.protocol.CameraLens
import com.example.remotemonitor.protocol.CameraSourceInfo
import com.example.remotemonitor.protocol.ForensicChunkFrame
import com.example.remotemonitor.protocol.FrameType
import com.example.remotemonitor.protocol.MonitorProtocol
import com.example.remotemonitor.protocol.MotionSceneSummary
import com.example.remotemonitor.protocol.StreamQuality
import com.example.remotemonitor.protocol.VideoCodecMode
import com.example.remotemonitor.protocol.WireCodec
import com.example.remotemonitor.protocol.WireMessage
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
import java.io.RandomAccessFile
import kotlin.coroutines.resume
import kotlin.time.Duration.Companion.milliseconds

data class HostUiState(
    val serverRunning: Boolean = false,
    val port: Int = MonitorProtocol.DEFAULT_PORT,
    val localIps: List<String> = emptyList(),
    val nsdRegistered: Boolean = false,
    val nsdServiceName: String = "",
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
)

class HostController private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val hostPrefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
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

    @Volatile
    private var pairingPin: String = loadOrCreatePairingPin()

    private val _uiState = MutableStateFlow(
        HostUiState(
            localIps = FrameSocket.getLocalIpv4Addresses(),
            pairingPin = pairingPin,
        ),
    )
    val uiState: StateFlow<HostUiState> = _uiState.asStateFlow()

    private val _screenSharePromptRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val screenSharePromptRequests: SharedFlow<Unit> = _screenSharePromptRequests.asSharedFlow()

    private val _audioPermissionPromptRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val audioPermissionPromptRequests: SharedFlow<Unit> = _audioPermissionPromptRequests.asSharedFlow()

    private val telemetryCollector = TelemetryCollector(appContext)
    private val nsdRegistrar = NsdHostRegistrar(appContext)
    private val udpAdvertiser = UdpHostAdvertiser(appContext)

    private val forensicArchiver: ForensicSegmentArchiver = ForensicSegmentArchiver(
        context = appContext,
        metadataProvider = {
            val st = _uiState.value
            val camId = st.activeCameraKey.ifBlank { st.cameraLens.name }
            val fps = if (st.cameraStreaming && (st.streamQuality.cameraIntervalMs > 0L)) {
                1000f / st.streamQuality.cameraIntervalMs.toFloat()
            } else {
                0f
            }
            camId to fps
        },
        onSegmentSealed = { sealed ->
            if (hostServer.isRunning.value && hostServer.connectedClients.value > 0) {
                scope.launch(Dispatchers.IO) {
                    val segments = forensicArchiver.listCompletedSegments()
                    hostServer.broadcastMessage(WireMessage.ForensicSegmentListSnapshot(segments))
                    addLog("Forensic Auto-Push", "Notified Viewer of sealed ${sealed.segmentId} (${segments.size} total)")
                }
            }
        },
    )

    private val audioStreamer: AudioStreamer = AudioStreamer(
        context = appContext,
        onPcmFrame = { pcmBytes, levelDb, active ->
            hostServer.broadcastAudioFrame(pcmBytes)
            val now = SystemClock.elapsedRealtime()
            if (now - lastAudioUiUpdateMs >= 160L) {
                lastAudioUiUpdateMs = now
                _uiState.update { it.copy(audioLevelDb = levelDb, audioActive = active) }
            }
        },
        onSoundEvent = { event ->
            addLog("Ambient Sound", "${event.title} ? ${event.detail}")
            hostServer.broadcastMessage(event)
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
    )

    private val appInventoryManager = AppInventoryManager(appContext)

    private val cameraStreamer: CameraStreamer = CameraStreamer(
        context = appContext,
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
                _uiState.value.connectedViewers > 0 &&
                now - lastMotionTelemetryPushMs >= MOTION_TELEMETRY_PUSH_INTERVAL_MS
            ) {
                lastMotionTelemetryPushMs = now
                publishImmediateTelemetry()
            }
        },
        onMotionEvent = { event ->
            addLog("Motion", "${event.title}: ${event.detail}")
            hostServer.broadcastMessage(event)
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
                    availableCameras = info.catalog,
                )
            }
            addLog("Camera", info.message)
            publishImmediateTelemetry()
            HostMonitorService.refreshForeground(appContext)
        },
    )

    val cameraSurfaceRequest: StateFlow<SurfaceRequest?> = cameraStreamer.surfaceRequest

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
        onStartCamera = { startCameraSuspend() },
        onStopCamera = {
            stopCamera()
            true to "Camera stopped"
        },
        onSwitchCamera = { switchCameraSuspend() },
        onSelectCameraSource = { target -> selectCameraSourceSuspend(target) },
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
    )

    private val hostServer: HostServer = HostServer(
        onClientConnected = { remote ->
            addLog("Viewer Connected", remote)
            cameraStreamer.requestKeyFrame()
            publishImmediateTelemetry()
        },
        onClientDisconnected = { remote ->
            addLog("Viewer Disconnected", remote)
        },
        onCommandReceived = { cmd ->
            addLog("Remote Command", "${cmd.action.label}${if (cmd.message.isNotBlank()) ": ${cmd.message}" else ""}")
            val ack = commandExecutor.execute(cmd)
            if (!ack.success) {
                addLog("Command Failed", ack.detail, isError = true)
            }
            ack
        },
        onInitialSnapshot = { collectSnapshot() },
        pairingTokenProvider = { pairingPin },
    )

    init {
        val initialCatalog = cameraStreamer.getCatalog()
        _uiState.update {
            it.copy(
                availableCameras = initialCatalog,
                activeCameraKey = cameraStreamer.getActiveKey(),
                activeCameraLabel = cameraStreamer.getActiveLabel(),
                cameraZoomRatio = cameraStreamer.getZoomRatio(),
            )
        }
        scope.launch {
            hostServer.connectedClients.collect { count ->
                _uiState.update { it.copy(connectedViewers = count) }
            }
        }
        scope.launch {
            nsdRegistrar.isRegistered.collect { reg ->
                _uiState.update { it.copy(nsdRegistered = reg, nsdServiceName = nsdRegistrar.registeredName.value) }
            }
        }
        scope.launch {
            forensicArchiver.stats.collect { archiveStats ->
                _uiState.update { it.copy(forensicArchive = archiveStats) }
            }
        }
        refreshTelemetryLocal()
    }

    fun setForensicArchiveEnabled(enabled: Boolean) {
        forensicArchiver.enabled = enabled
        if (enabled && audioStreamer.isStreaming) {
            forensicArchiver.start()
        } else if (!enabled) {
            forensicArchiver.stop()
        }
        addLog("Forensic Archive", if (enabled) "Enabled 60s lossless WAV + SHA-256 ring buffer" else "Paused")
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
                        val (targetChunkBytes, paceMs) = when {
                            onCellular && liveActive -> FORENSIC_CELLULAR_LIVE_CHUNK_BYTES to FORENSIC_CELLULAR_LIVE_PACE_MS
                            onCellular -> FORENSIC_CELLULAR_IDLE_CHUNK_BYTES to FORENSIC_CELLULAR_IDLE_PACE_MS
                            liveActive -> FORENSIC_WIFI_LIVE_CHUNK_BYTES to FORENSIC_WIFI_LIVE_PACE_MS
                            else -> MonitorProtocol.FORENSIC_CHUNK_BYTES to FORENSIC_CHUNK_PACE_MS
                        }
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
        cameraStreamer.attachServiceLifecycle(owner, hasCameraFgs)
    }

    fun startServer() {
        if (hostServer.isRunning.value) return
        hostServer.start(
            preferredPort = MonitorProtocol.DEFAULT_PORT,
            onStarted = { boundPort ->
                acquireCpuWakeLock()
                registerNetworkCallback(boundPort)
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
                nsdRegistrar.register(boundPort) { msg ->
                    addLog("NSD Discovery", msg)
                    _uiState.update { it.copy(nsdServiceName = nsdRegistrar.registeredName.value) }
                }
                udpAdvertiser.start(boundPort) { msg ->
                    addLog("LAN Discovery", msg)
                }
                startTelemetryLoop()
            },
            onError = { err ->
                addLog("Server Error", err, isError = true)
            },
        )
    }

    fun stopAll() {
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
        nsdRegistrar.unregister()
        udpAdvertiser.stop()
        hostServer.stop()
        releaseCpuWakeLock()
        _uiState.update {
            it.copy(
                serverRunning = false,
                nsdRegistered = false,
                nsdServiceName = "",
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
        HostMonitorService.refreshForeground(appContext)
        val result = audioStreamer.start()
        if (!result.first) {
            addLog("Ambient Mic", result.second, isError = true)
        }
        return result
    }

    fun stopAudio() {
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
                motionDetected = if (enabled) it.motionDetected else false,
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
            addLog("Camera", "CAMERA permission required", isError = true)
            return
        }
        cameraStreamer.start(_uiState.value.cameraLens)
    }

    fun stopCamera() {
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

    fun toggleFlashlight(): Pair<Boolean, String> {
        val target = !_uiState.value.flashlightOn
        val (ok, detail) = cameraStreamer.setTorch(target)
        if (ok) {
            _uiState.update { it.copy(flashlightOn = target) }
            addLog("Flashlight", detail)
            publishImmediateTelemetry()
        } else {
            addLog("Flashlight", detail, isError = true)
        }
        return ok to detail
    }

    fun refreshTelemetryLocal() {
        val snapshot = collectSnapshot()
        _uiState.update {
            it.copy(
                latestTelemetry = snapshot,
                localIps = FrameSocket.getLocalIpv4Addresses(),
            )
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

            override fun onLost(network: Network) {
                refreshAddressesAndDiscovery(boundPort)
            }
        }
        runCatching {
            cm.registerNetworkCallback(NetworkRequest.Builder().build(), cb)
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

    private fun refreshAddressesAndDiscovery(boundPort: Int) {
        scope.launch {
            delay(500L)
            if (!hostServer.isRunning.value) return@launch
            val ips = runCatching { FrameSocket.getLocalIpv4Addresses() }.getOrDefault(emptyList())
            _uiState.update { it.copy(localIps = ips) }
            if (!nsdRegistrar.isRegistered.value) {
                nsdRegistrar.register(boundPort) { msg ->
                    addLog("NSD Discovery", msg)
                    _uiState.update { it.copy(nsdServiceName = nsdRegistrar.registeredName.value) }
                }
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

    private suspend fun startCameraSuspend(): Pair<Boolean, String> {
        if (!hasCameraPermission()) {
            return false to "CAMERA permission not granted on host"
        }
        return suspendCancellableCoroutine { cont ->
            cameraStreamer.start(_uiState.value.cameraLens) { ok, msg ->
                if (cont.isActive) cont.resume(ok to msg)
            }
        }
    }

    private suspend fun switchCameraSuspend(): Pair<Boolean, String> {
        return suspendCancellableCoroutine { cont ->
            cameraStreamer.switchLens { ok, msg ->
                if (cont.isActive) cont.resume(ok to msg)
            }
        }
    }

    private suspend fun selectCameraSourceSuspend(target: String): Pair<Boolean, String> {
        if (!hasCameraPermission()) {
            return false to "CAMERA permission not granted on host"
        }
        return suspendCancellableCoroutine { cont ->
            cameraStreamer.selectSource(target = target, startIfStopped = true) { ok, msg ->
                if (cont.isActive) cont.resume(ok to msg)
            }
        }
    }

    private fun startTelemetryLoop() {
        telemetryJob?.cancel()
        telemetryJob = scope.launch {
            while (isActive && hostServer.isRunning.value) {
                try {
                    val snapshot = collectSnapshot()
                    _uiState.update {
                        it.copy(
                            latestTelemetry = snapshot,
                            localIps = runCatching { FrameSocket.getLocalIpv4Addresses() }.getOrDefault(emptyList()),
                        )
                    }
                    try {
                        hostServer.broadcastTelemetry(snapshot)
                    } catch (e: Exception) {
                        Log.w(TAG, "broadcastTelemetry failed: ${e.message}")
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Telemetry loop error: ${e.message}", e)
                }
                delay(2000L)
            }
        }
    }

    private fun publishImmediateTelemetry() {
        val snapshot = collectSnapshot()
        _uiState.update { it.copy(latestTelemetry = snapshot) }
        if (hostServer.isRunning.value) {
            hostServer.broadcastMessage(snapshot)
        }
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
        if (isError) {
            Log.w(TAG, "$title: $detail")
        } else {
            Log.i(TAG, "$title: $detail")
        }
        val entry = ActivityLogEntry(
            timestampMs = System.currentTimeMillis(),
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
        pairingPin = nextPin
        hostPrefs.edit { putString(KEY_PAIRING_PIN, nextPin) }
        _uiState.update { it.copy(pairingPin = nextPin) }
        addLog("Security", "Generated new 6-digit pairing PIN")
        return nextPin
    }

    private fun loadOrCreatePairingPin(): String {
        val existing = hostPrefs.getString(KEY_PAIRING_PIN, "").orEmpty().trim()
        if (existing.length >= 4) return existing
        val created = AuthHandshake.generatePairingPin()
        hostPrefs.edit { putString(KEY_PAIRING_PIN, created) }
        return created
    }

    companion object {
        private const val TAG = "RemoteMonitorHost"
        private const val PREFS_NAME = "remotemonitor_host_prefs"
        private const val KEY_PAIRING_PIN = "pairing_pin"
        private const val MOTION_TELEMETRY_PUSH_INTERVAL_MS = 250L
        private const val FORENSIC_CHUNK_PACE_MS = 18L
        private const val FORENSIC_WIFI_LIVE_CHUNK_BYTES = 24 * 1024
        private const val FORENSIC_WIFI_LIVE_PACE_MS = 45L
        private const val FORENSIC_CELLULAR_IDLE_CHUNK_BYTES = 16 * 1024
        private const val FORENSIC_CELLULAR_IDLE_PACE_MS = 75L
        private const val FORENSIC_CELLULAR_LIVE_CHUNK_BYTES = 12 * 1024
        private const val FORENSIC_CELLULAR_LIVE_PACE_MS = 180L
        private const val FORENSIC_LIVE_YIELD_MS = 120L

        @Volatile
        private var instance: HostController? = null

        fun getInstance(context: Context): HostController =
            instance ?: synchronized(this) {
                instance ?: HostController(context.applicationContext).also { instance = it }
            }
    }
}
