package com.shamim.remotemonitor.ui.screens.streamhub

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.compose.CameraXViewfinder
import androidx.camera.core.SurfaceRequest
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.shamim.remotemonitor.BuildConfig
import com.shamim.remotemonitor.analysis.AudioDsp
import com.shamim.remotemonitor.host.HostController
import com.shamim.remotemonitor.host.HostMonitorService
import com.shamim.remotemonitor.host.HostUiState
import com.shamim.remotemonitor.protocol.VideoCodecMode
import com.shamim.remotemonitor.ui.formatLocalTime
import com.shamim.remotemonitor.ui.theme.KonnectedHostTheme
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

@Immutable
data class StreamHubUiState(
    val serverRunning: Boolean = false,
    val port: Int = 8765,
    val connectedViewers: Int = 0,
    val appVersionLabel: String = "v1.0",
    val deviceName: String = "Android Host",
    val hostSubtitle: String = "Host Agent Daemon • Local Mesh Bridge",
    val latencyBadgeLabel: String = "Low Latency Host",
    val streamUptimeLabel: String = "00:00:00",
    val droppedFramesNote: String = "Watchdog Active",
    val pipelineFpsValue: String = "--",
    val pipelineSubNote: String = "Standby",
    val cameraStreaming: Boolean = false,
    val cameraCodecTitle: String = "H.264 MediaCodec",
    val cameraQualityBadge: String = "IDLE",
    val audioStreaming: Boolean = false,
    val audioCodecTitle: String = "16kHz PCM",
    val audioLevelFraction: Float = 0f,
    val audioLevelDbLabel: String = "-96.0 dBFS",
    val audioActive: Boolean = false,
    val screenStreaming: Boolean = false,
    val screenStatusLabel: String = "IDLE (Ready)",
    val viewfinderResolutionLabel: String = "Standby",
    val activeCameraLabel: String = "Back Camera",
    val pixelFormatBadge: String = "H.264",
    val encoderHealthBadge: String = "NOMINAL",
    val backpressureValue: String = "--",
    val backpressureNote: String = "Nominal",
    val backpressureFraction: Float = 0.2f,
    val thermalCelsiusLabel: String = "--°C",
    val thermalNote: String = "Thermal telemetry pending",
    val thermalFraction: Float = 0.35f,
    val batteryPercentLabel: String = "--%",
    val batteryChargeTag: String = "Battery",
    val batteryNote: String = "Power telemetry pending",
    val bitrateValueLabel: String = "--",
    val bitrateNote: String = "H.264 Adaptive",
    val pairingPinFormatted: String = "000 - 000",
    val pinExpiryLabel: String = "Persistent until rotated",
    val tailscaleIp: String = "Not detected",
    val lanAddress: String = "0.0.0.0:8765",
    val transcriptTimestamp: String = "--:--:--",
    val transcriptSpeakerLabel: String = "Host Edge Monitor",
    val transcriptPrimaryText: String = "Waiting for live host presence or voice events.",
    val transcriptSecondaryText: String = "লাইভ ট্রান্সক্রিপ্ট ভিউয়ার অ্যাপে সিঙ্ক হয়।",
    val socketEndpointLabel: String = "0.0.0.0:8765 [STANDBY]",
) {
    val engagedStreamCount: Int
        get() = listOf(cameraStreaming, audioStreaming, screenStreaming).count { it }
}

sealed interface StreamHubAction {
    data object Back : StreamHubAction
    data object OpenSettings : StreamHubAction
    data object OpenProfile : StreamHubAction
    data object ToggleMasterService : StreamHubAction
    data object ToggleCamera : StreamHubAction
    data object ToggleMic : StreamHubAction
    data object ToggleScreenMirror : StreamHubAction
    data object RegeneratePin : StreamHubAction
    data object CopyTailscaleIp : StreamHubAction
    data object CopyLanAddress : StreamHubAction
    data object OpenViewfinder : StreamHubAction
    data object OpenDaemonLogs : StreamHubAction
    data object StopOrStartDaemon : StreamHubAction
}

/**
 * Stateful route for Stitch node `27a9156dad44482f8d6b0bafdc5e4b9d`
 * ("IoT Camera Node & Stream Hub"), wired to [HostController].
 */
@Composable
fun StreamHubRoute(
    onOpenClassicControls: () -> Unit,
    modifier: Modifier = Modifier,
    onNavigateBack: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val controller = remember(context) { HostController.getInstance(context) }
    val hostState by controller.uiState.collectAsStateWithLifecycle()
    val surfaceRequest by controller.cameraSurfaceRequest.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val uiScope = rememberCoroutineScope()

    var hasCameraPerm by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                    PackageManager.PERMISSION_GRANTED,
        )
    }
    var hasAudioPerm by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                    PackageManager.PERMISSION_GRANTED,
        )
    }
    var pendingAutoStartAudio by remember { mutableStateOf(false) }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasCameraPerm = granted
        if (granted) {
            HostMonitorService.refreshForeground(context)
            controller.startCamera()
        }
    }

    val audioPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasAudioPerm = granted
        val shouldStart = pendingAutoStartAudio
        pendingAutoStartAudio = false
        if (granted) {
            HostMonitorService.refreshForeground(context)
            if (shouldStart) {
                controller.startAudio()
            }
        }
    }

    val screenProjectionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            HostMonitorService.startScreenProjection(context, result.resultCode, data)
        }
    }

    DisposableEffect(lifecycleOwner) {
        controller.attachCameraLifecycle(lifecycleOwner)
        onDispose {
            controller.attachCameraLifecycle(null)
        }
    }

    val keepScreenAwake = hostState.cameraStreaming || hostState.screenStreaming
    DisposableEffect(context, keepScreenAwake) {
        val window = (context as? Activity)?.window
        if (keepScreenAwake) {
            window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    LaunchedEffect(Unit) {
        controller.startServer()
        HostMonitorService.startService(context)
    }

    LaunchedEffect(controller) {
        controller.audioPermissionPromptRequests.collect {
            if (!hasAudioPerm) {
                if (!lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                    snackbarHostState.showSnackbar("Mic request arrived while Host was backgrounded")
                    return@collect
                }
                pendingAutoStartAudio = true
                audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
    }

    LaunchedEffect(controller) {
        controller.screenSharePromptRequests.collect {
            if (!lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                snackbarHostState.showSnackbar("Screen-share request arrived while Host was backgrounded")
                return@collect
            }
            val mpm =
                context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
            if (mpm != null) {
                screenProjectionLauncher.launch(mpm.createScreenCaptureIntent())
            }
        }
    }

    val uiState = remember(hostState) {
        mapHostStateToStreamHubUiState(hostState)
    }

    fun copyToClipboard(label: String, text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText(label, text))
        }
        uiScope.launch {
            snackbarHostState.showSnackbar("Copied $text")
        }
    }

    StreamHubScreen(
        state = uiState,
        snackbarHostState = snackbarHostState,
        viewfinderContent = {
            LiveCameraPreviewSurface(
                surfaceRequest = surfaceRequest,
                cameraStreaming = hostState.cameraStreaming,
            )
        },
        onAction = { action ->
            when (action) {
                StreamHubAction.Back -> {
                    onNavigateBack?.invoke() ?: onOpenClassicControls()
                }

                StreamHubAction.OpenSettings,
                StreamHubAction.OpenViewfinder,
                StreamHubAction.OpenDaemonLogs,
                    -> {
                    // Route to the full classic HostScreen controls / viewfinder / log drawer.
                    onOpenClassicControls()
                }

                StreamHubAction.OpenProfile -> {
                    // Export host diagnostic snapshot with node metadata, RTT, and backpressure summary.
                    val (_, msg) = controller.exportDiagnosticSnapshot()
                    uiScope.launch { snackbarHostState.showSnackbar(msg) }
                }

                StreamHubAction.ToggleMasterService,
                StreamHubAction.StopOrStartDaemon,
                    -> {
                    if (hostState.serverRunning) {
                        HostMonitorService.stopService(context)
                    } else {
                        controller.startServer()
                        HostMonitorService.startService(context)
                    }
                }

                StreamHubAction.ToggleCamera -> {
                    if (hostState.cameraStreaming) {
                        controller.stopCamera()
                    } else if (hasCameraPerm) {
                        HostMonitorService.refreshForeground(context)
                        controller.startCamera()
                    } else {
                        cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                    }
                }

                StreamHubAction.ToggleMic -> {
                    if (hostState.audioStreaming) {
                        controller.stopAudio()
                    } else if (hasAudioPerm) {
                        HostMonitorService.refreshForeground(context)
                        controller.startAudio()
                    } else {
                        pendingAutoStartAudio = true
                        audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    }
                }

                StreamHubAction.ToggleScreenMirror -> {
                    if (hostState.screenStreaming) {
                        controller.stopScreenCapture()
                    } else {
                        val mpm = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE)
                                as? MediaProjectionManager
                        if (mpm != null) {
                            screenProjectionLauncher.launch(mpm.createScreenCaptureIntent())
                        }
                    }
                }

                StreamHubAction.RegeneratePin -> {
                    val newPin = controller.regeneratePairingPin()
                    uiScope.launch {
                        snackbarHostState.showSnackbar("New pairing PIN: ${formatPairingPin(newPin)}")
                    }
                }

                StreamHubAction.CopyTailscaleIp -> {
                    if (uiState.tailscaleIp != "Not detected") {
                        copyToClipboard("Tailscale Mesh IP", uiState.tailscaleIp)
                    } else {
                        uiScope.launch {
                            snackbarHostState.showSnackbar("No Tailscale 100.x interface detected")
                        }
                    }
                }

                StreamHubAction.CopyLanAddress -> {
                    copyToClipboard("Host LAN Address", uiState.lanAddress)
                }
            }
        },
        modifier = modifier,
    )
}

@Composable
private fun LiveCameraPreviewSurface(
    surfaceRequest: SurfaceRequest?,
    cameraStreaming: Boolean,
) {
    if (cameraStreaming && surfaceRequest != null) {
        CameraXViewfinder(
            surfaceRequest = surfaceRequest,
            modifier = Modifier.fillMaxSize(),
        )
    } else {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.radialGradient(
                        colors = listOf(
                            MaterialTheme.colorScheme.surfaceContainerHigh,
                            MaterialTheme.colorScheme.surfaceContainerLowest,
                        ),
                    ),
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = StreamHubIcons.Videocam,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                modifier = Modifier.size(28.dp),
            )
        }
    }
}

private fun mapHostStateToStreamHubUiState(state: HostUiState): StreamHubUiState {
    val telemetry = state.latestTelemetry
    val deviceName = telemetry?.deviceName?.ifBlank { null }
        ?: Build.MODEL?.ifBlank { null }
        ?: "KonnectedHost Node"

    val uptimeLabel = telemetry?.uptimeMinutes?.let { minutes ->
        val total = minutes.coerceAtLeast(0L)
        String.format(Locale.US, "%02d:%02d:00", total / 60L, total % 60L)
    } ?: "00:00:00"

    val targetFps = if (state.cameraStreaming && state.streamQuality.cameraIntervalMs > 0L) {
        1000f / state.streamQuality.cameraIntervalMs.toFloat()
    } else {
        0f
    }
    val effectiveFps = if (state.effectiveFps > 0) state.effectiveFps.toFloat() else targetFps
    val pipelineFpsValue = if (state.cameraStreaming && effectiveFps > 0f) {
        String.format(Locale.US, "%.1f", effectiveFps)
    } else {
        "--"
    }

    val droppedFramesNote = when {
        state.droppedVideoFrames > 0L -> "${state.droppedVideoFrames} dropped • ${state.pendingVideoFrames} queued"
        state.connectedViewers > 0 -> "${state.connectedViewers} viewer${if (state.connectedViewers == 1) "" else "s"} linked • 0 drops"
        else -> "Ready for viewer"
    }

    val codecTitle = when (state.videoCodecMode) {
        VideoCodecMode.H264 -> "H.264 MediaCodec"
        VideoCodecMode.JPEG -> "MJPEG Frame"
    }
    val cameraQualityBadge = if (state.cameraStreaming) {
        "${state.streamQuality.cameraMaxWidth}p • ${state.streamQuality.label}"
    } else {
        "IDLE"
    }

    val audioFraction = if (state.audioStreaming) {
        AudioDsp.dbToMeterFraction(state.audioLevelDb)
    } else {
        0f
    }
    val audioDbLabel = if (state.audioStreaming) {
        String.format(Locale.US, "%.1f dBFS", state.audioLevelDb)
    } else {
        "Muted"
    }

    val activeCameraLabel = state.activeCameraLabel.ifBlank { state.cameraLens.label }
    val viewfinderResolutionLabel = if (state.cameraStreaming) {
        "${state.streamQuality.cameraMaxWidth}p @ ${targetFps.roundToInt()}fps"
    } else {
        "Camera Idle"
    }

    val tempC = telemetry?.batteryTempC
    val thermalCelsiusLabel = tempC?.let { String.format(Locale.US, "%.1f°C", it) } ?: "--°C"
    val thermalFraction = tempC?.let { ((it - 20f) / 35f).coerceIn(0.1f, 1f) } ?: 0.25f
    val thermalNote = when {
        tempC == null -> "Awaiting sensor"
        tempC >= 42f -> "Elevated thermal load"
        else -> "Thermal nominal"
    }

    val batteryPercent = telemetry?.batteryPercent
    val batteryPercentLabel = batteryPercent?.let { "$it%" } ?: "--%"
    val batteryChargeTag = when (telemetry?.isCharging) {
        true -> "Charging"
        false -> "Battery"
        null -> "Pending"
    }
    val batteryNote = when {
        telemetry == null -> "Telemetry pending"
        telemetry.isCharging -> "AC Power Connected"
        telemetry.batteryPercent <= 20 -> "Low battery warning"
        else -> "Nominal cell discharge"
    }

    val measuredKbpsLabel = when {
        !state.cameraStreaming -> "--"
        state.effectiveBitrateKbps > 0 -> String.format(Locale.US, "%,d", state.effectiveBitrateKbps)
        state.videoCodecMode == VideoCodecMode.H264 -> when (state.streamQuality.name) {
            "HIGH" -> "2,400"
            "MEDIUM" -> "1,400"
            else -> "750"
        }

        else -> "1,800"
    }

    val tailscaleIp = state.localIps.firstOrNull { ip ->
        ip.startsWith("100.")
    } ?: "Not detected"
    val lanIp = state.localIps.firstOrNull { ip ->
        !ip.startsWith("100.")
    } ?: state.localIps.firstOrNull() ?: "0.0.0.0"
    val lanAddress = "$lanIp:${state.port}"

    // Live bilingual ASR runs on KonnectedMilon Viewer; Host surfaces presence & daemon activity here.
    val latestLog = state.logs.firstOrNull()
    val transcriptTimestamp = latestLog?.timestampMs?.let(::formatLocalTime) ?: "--:--:--"
    val transcriptPrimary = when {
        state.lastPresenceSummary.isNotBlank() -> state.lastPresenceSummary
        state.motionActivitySummary.isNotBlank() -> state.motionActivitySummary
        latestLog != null -> "${latestLog.title}: ${latestLog.detail}"
        else -> "Host telemetry online. Live bilingual captions run on KonnectedMilon Viewer."
    }

    val socketStatusTag = when {
        !state.serverRunning -> "STOPPED"
        state.connectedViewers > 0 -> "ESTABLISHED"
        else -> "LISTENING"
    }

    return StreamHubUiState(
        serverRunning = state.serverRunning,
        port = state.port,
        connectedViewers = state.connectedViewers,
        appVersionLabel = "v${BuildConfig.VERSION_NAME}",
        deviceName = deviceName,
        hostSubtitle = "Host Agent Daemon • Local Mesh Bridge",
        latencyBadgeLabel = state.adaptiveStreamSummary.ifBlank { "Nominal" },
        streamUptimeLabel = uptimeLabel,
        droppedFramesNote = droppedFramesNote,
        pipelineFpsValue = pipelineFpsValue,
        pipelineSubNote = if (state.cameraStreaming) {
            "${state.videoCodecMode.label} Active"
        } else {
            "Pipeline Idle"
        },
        cameraStreaming = state.cameraStreaming,
        cameraCodecTitle = codecTitle,
        cameraQualityBadge = cameraQualityBadge,
        audioStreaming = state.audioStreaming,
        audioCodecTitle = "16kHz PCM",
        audioLevelFraction = audioFraction,
        audioLevelDbLabel = audioDbLabel,
        audioActive = state.audioActive,
        screenStreaming = state.screenStreaming,
        screenStatusLabel = if (state.screenStreaming) "LIVE CAST" else "IDLE (Ready)",
        viewfinderResolutionLabel = viewfinderResolutionLabel,
        activeCameraLabel = activeCameraLabel,
        pixelFormatBadge = state.videoCodecMode.label,
        encoderHealthBadge = state.adaptiveStreamSummary.uppercase(Locale.US),
        backpressureValue = when {
            !state.serverRunning -> "--"
            state.pendingVideoFrames > 0 -> "${state.pendingVideoFrames}q"
            else -> "OK"
        },
        backpressureNote = state.adaptiveStreamSummary.ifBlank { "Optimal queue" },
        backpressureFraction = when {
            !state.cameraStreaming -> 0.10f
            state.pendingVideoFrames > 0 -> (0.25f + state.pendingVideoFrames * 0.15f).coerceIn(0.25f, 1f)
            else -> 0.22f
        },
        thermalCelsiusLabel = thermalCelsiusLabel,
        thermalNote = thermalNote,
        thermalFraction = thermalFraction,
        batteryPercentLabel = batteryPercentLabel,
        batteryChargeTag = batteryChargeTag,
        batteryNote = batteryNote,
        bitrateValueLabel = measuredKbpsLabel,
        bitrateNote = "${state.videoCodecMode.label} • ${state.streamQuality.label}",
        pairingPinFormatted = formatPairingPin(state.pairingPin),
        // Pairing PIN persists in EncryptedSharedPreferences until manually rotated by the Host user.
        pinExpiryLabel = "Persistent until rotated",
        tailscaleIp = tailscaleIp,
        lanAddress = lanAddress,
        transcriptTimestamp = transcriptTimestamp,
        transcriptSpeakerLabel = if (state.lastPresenceSummary.isNotBlank()) {
            "Host Presence Engine:"
        } else {
            "Host Daemon Activity:"
        },
        transcriptPrimaryText = transcriptPrimary,
        transcriptSecondaryText = "কনেক্টেড হোস্ট এজ টেলিমেট্রি সক্রিয় (KonnectedMilon-এ লাইভ ক্যাপশন)।",
        socketEndpointLabel = "0.0.0.0:${state.port} [$socketStatusTag]",
    )
}

private fun formatPairingPin(rawPin: String): String {
    val clean = rawPin.filter { it.isDigit() }
    return if (clean.length == 6) {
        "${clean.substring(0, 3)} - ${clean.substring(3, 6)}"
    } else {
        rawPin.ifBlank { "------" }
    }
}

/**
 * Stateless Jetpack Compose implementation of Stitch node `27a9156dad44482f8d6b0bafdc5e4b9d`
 * ("IoT Camera Node & Stream Hub").
 */
@Composable
fun StreamHubScreen(
    state: StreamHubUiState,
    onAction: (StreamHubAction) -> Unit,
    modifier: Modifier = Modifier,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    viewfinderContent: @Composable () -> Unit = { DefaultViewfinderPlaceholder() },
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            StreamHubTopBar(
                serverRunning = state.serverRunning,
                port = state.port,
                onBackClick = { onAction(StreamHubAction.Back) },
                onSettingsClick = { onAction(StreamHubAction.OpenSettings) },
                onProfileClick = { onAction(StreamHubAction.OpenProfile) },
            )
        },
        bottomBar = {
            StreamHubBottomFooter(
                serverRunning = state.serverRunning,
                socketEndpointLabel = state.socketEndpointLabel,
                onToggleDaemon = { onAction(StreamHubAction.StopOrStartDaemon) },
            )
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item(key = "master_status") {
                MasterServerStatusCard(
                    state = state,
                    onToggleMasterService = { onAction(StreamHubAction.ToggleMasterService) },
                )
            }

            item(key = "hardware_toggles") {
                HardwareCodecStreamsSection(
                    state = state,
                    onToggleCamera = { onAction(StreamHubAction.ToggleCamera) },
                    onToggleMic = { onAction(StreamHubAction.ToggleMic) },
                    onToggleScreen = { onAction(StreamHubAction.ToggleScreenMirror) },
                )
            }

            item(key = "preview_and_meter") {
                LivePreviewAndAudioRow(
                    state = state,
                    viewfinderContent = viewfinderContent,
                )
            }

            item(key = "encoder_health") {
                EncoderTelemetryHealthCard(state = state)
            }

            item(key = "security_pairing") {
                SecurityPairingCard(
                    state = state,
                    onRegeneratePin = { onAction(StreamHubAction.RegeneratePin) },
                    onCopyTailscaleIp = { onAction(StreamHubAction.CopyTailscaleIp) },
                    onCopyLanAddress = { onAction(StreamHubAction.CopyLanAddress) },
                )
            }

            item(key = "transcribe_preview") {
                TranscribeStreamPreviewCard(state = state)
            }

            item(key = "quick_launch_bar") {
                QuickLaunchActionBar(
                    onOpenViewfinder = { onAction(StreamHubAction.OpenViewfinder) },
                    onOpenDaemonLogs = { onAction(StreamHubAction.OpenDaemonLogs) },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StreamHubTopBar(
    serverRunning: Boolean,
    port: Int,
    onBackClick: () -> Unit,
    onSettingsClick: () -> Unit,
    onProfileClick: () -> Unit,
) {
    val pulseAlpha = rememberHostPulseAlpha(enabled = serverRunning)

    TopAppBar(
        navigationIcon = {
            IconButton(onClick = onBackClick) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.size(38.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = StreamHubIcons.ArrowBack,
                            contentDescription = "Back",
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        },
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "KonnectedHost",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Surface(
                        shape = CircleShape,
                        color = if (serverRunning) {
                            MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.22f)
                        } else {
                            MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f)
                        },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .alpha(pulseAlpha)
                                    .clip(CircleShape)
                                    .background(
                                        if (serverRunning) {
                                            MaterialTheme.colorScheme.secondary
                                        } else {
                                            MaterialTheme.colorScheme.error
                                        },
                                    ),
                            )
                            Text(
                                text = if (serverRunning) "Port $port" else "Offline",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (serverRunning) {
                                    MaterialTheme.colorScheme.secondary
                                } else {
                                    MaterialTheme.colorScheme.error
                                },
                            )
                        }
                    }
                }
                Text(
                    text = "Host Daemon Manager",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        },
        actions = {
            IconButton(onClick = onSettingsClick) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.size(38.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = StreamHubIcons.Settings,
                            contentDescription = "Host Settings",
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
            Surface(
                onClick = onProfileClick,
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier
                    .padding(end = 12.dp)
                    .size(34.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = StreamHubIcons.Person,
                        contentDescription = "Host diagnostics profile",
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
            scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            titleContentColor = MaterialTheme.colorScheme.onSurface,
        ),
        windowInsets = TopAppBarDefaults.windowInsets,
    )
}

@Composable
private fun MasterServerStatusCard(
    state: StreamHubUiState,
    onToggleMasterService: () -> Unit,
) {
    val pulseAlpha = rememberHostPulseAlpha(enabled = state.serverRunning)
    val accent = if (state.serverRunning) {
        MaterialTheme.colorScheme.secondary
    } else {
        MaterialTheme.colorScheme.error
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
        tonalElevation = 2.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .alpha(pulseAlpha)
                                .clip(CircleShape)
                                .background(accent),
                        )
                        Text(
                            text = if (state.serverRunning) {
                                "SERVER RUNNING • PORT ${state.port}"
                            } else {
                                "SERVER STOPPED • PORT ${state.port}"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = accent,
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = StreamHubIcons.Verified,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = state.appVersionLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = state.deviceName,
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.22f),
                    ) {
                        Text(
                            text = state.latencyBadgeLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                }
                Text(
                    text = state.hostSubtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(
                    modifier = Modifier.weight(1f),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = StreamHubIcons.Timelapse,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.size(13.dp),
                            )
                            Text(
                                text = "STREAM UPTIME",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(
                            text = state.streamUptimeLabel,
                            style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.secondary),
                            )
                            Text(
                                text = state.droppedFramesNote,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.secondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                Surface(
                    modifier = Modifier.weight(1f),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = StreamHubIcons.Speed,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(13.dp),
                            )
                            Text(
                                text = "SOCKET PIPELINE",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.Bottom,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = state.pipelineFpsValue,
                                style = MaterialTheme.typography.headlineSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Text(
                                text = "FPS",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(bottom = 1.dp),
                            )
                        }
                        Text(
                            text = state.pipelineSubNote,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            Button(
                onClick = onToggleMasterService,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp),
                shape = CircleShape,
                colors = if (state.serverRunning) {
                    ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        contentColor = MaterialTheme.colorScheme.error,
                    )
                } else {
                    ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                },
            ) {
                Icon(
                    imageVector = StreamHubIcons.Power,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (state.serverRunning) {
                        "Stop Broadcasting Service"
                    } else {
                        "Start Broadcasting Service"
                    },
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}

@Composable
private fun HardwareCodecStreamsSection(
    state: StreamHubUiState,
    onToggleCamera: () -> Unit,
    onToggleMic: () -> Unit,
    onToggleScreen: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "HARDWARE CODEC STREAMS",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.secondary),
                )
                Text(
                    text = "${state.engagedStreamCount} OF 3 ENGAGED",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.secondary,
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            HardwareStreamToggleCard(
                icon = StreamHubIcons.Videocam,
                tag = "CAM 01",
                title = state.cameraCodecTitle,
                checked = state.cameraStreaming,
                accentPrimary = true,
                onCheckedChange = { onToggleCamera() },
                modifier = Modifier.weight(1f),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(
                                if (state.cameraStreaming) {
                                    MaterialTheme.colorScheme.secondary
                                } else {
                                    MaterialTheme.colorScheme.outline
                                },
                            ),
                    )
                    Text(
                        text = state.cameraQualityBadge,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (state.cameraStreaming) {
                            MaterialTheme.colorScheme.secondary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            HardwareStreamToggleCard(
                icon = StreamHubIcons.Mic,
                tag = "MIC IN",
                title = state.audioCodecTitle,
                checked = state.audioStreaming,
                accentPrimary = false,
                onCheckedChange = { onToggleMic() },
                modifier = Modifier.weight(1f),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "LVL",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = if (state.audioStreaming) "LIVE" else "OFF",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (state.audioStreaming) {
                                MaterialTheme.colorScheme.secondary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                    LinearProgressIndicator(
                        progress = { state.audioLevelFraction.coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(CircleShape),
                        color = MaterialTheme.colorScheme.secondary,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        strokeCap = StrokeCap.Round,
                        drawStopIndicator = {},
                    )
                }
            }

            HardwareStreamToggleCard(
                icon = StreamHubIcons.ScreenShare,
                tag = "DISPLAY",
                title = "Screen Mirr",
                checked = state.screenStreaming,
                accentPrimary = false,
                onCheckedChange = { onToggleScreen() },
                modifier = Modifier.weight(1f),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(
                                if (state.screenStreaming) {
                                    MaterialTheme.colorScheme.secondary
                                } else {
                                    MaterialTheme.colorScheme.outline
                                },
                            ),
                    )
                    Text(
                        text = state.screenStatusLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (state.screenStreaming) {
                            MaterialTheme.colorScheme.secondary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun HardwareStreamToggleCard(
    icon: ImageVector,
    tag: String,
    title: String,
    checked: Boolean,
    accentPrimary: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    footer: @Composable () -> Unit,
) {
    val iconTint = when {
        !checked -> MaterialTheme.colorScheme.onSurfaceVariant
        accentPrimary -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.secondary
    }
    val iconBg = when {
        !checked -> MaterialTheme.colorScheme.surfaceContainerHighest
        accentPrimary -> MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
        else -> MaterialTheme.colorScheme.secondary.copy(alpha = 0.16f)
    }

    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(
            width = 1.dp,
            color = if (checked) {
                iconTint.copy(alpha = 0.30f)
            } else {
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
            },
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(iconBg),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = tag,
                        tint = iconTint,
                        modifier = Modifier.size(16.dp),
                    )
                }

                Switch(
                    checked = checked,
                    onCheckedChange = onCheckedChange,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = MaterialTheme.colorScheme.onSecondary,
                        checkedTrackColor = MaterialTheme.colorScheme.secondaryContainer,
                        uncheckedThumbColor = MaterialTheme.colorScheme.outline,
                        uncheckedTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        uncheckedBorderColor = MaterialTheme.colorScheme.outlineVariant,
                    ),
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = tag,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            footer()
        }
    }
}

@Composable
private fun LivePreviewAndAudioRow(
    state: StreamHubUiState,
    viewfinderContent: @Composable () -> Unit,
) {
    val pulseAlpha = rememberHostPulseAlpha(enabled = state.cameraStreaming)

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Viewfinder live preview card
        Surface(
            modifier = Modifier.weight(1f),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(
                1.dp,
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
            ),
        ) {
            Column(
                modifier = Modifier.padding(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(98.dp)
                        .clip(MaterialTheme.shapes.medium)
                        .background(MaterialTheme.colorScheme.surfaceContainerLowest),
                ) {
                    viewfinderContent()

                    Surface(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(6.dp),
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.82f),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .alpha(pulseAlpha)
                                    .clip(CircleShape)
                                    .background(
                                        if (state.cameraStreaming) {
                                            MaterialTheme.colorScheme.secondary
                                        } else {
                                            MaterialTheme.colorScheme.outline
                                        },
                                    ),
                            )
                            Text(
                                text = if (state.cameraStreaming) "LIVE FEED" else "STANDBY",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (state.cameraStreaming) {
                                    MaterialTheme.colorScheme.secondary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        }
                    }

                    Surface(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(6.dp),
                        shape = MaterialTheme.shapes.extraSmall,
                        color = MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.78f),
                    ) {
                        Text(
                            text = state.viewfinderResolutionLabel,
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                        )
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = state.activeCameraLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = state.pixelFormatBadge,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }

        // Segmented dBFS Audio Meter card
        Surface(
            modifier = Modifier.weight(1f),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(
                1.dp,
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
            ),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(132.dp)
                    .padding(10.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "AUDIO METER",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = state.audioLevelDbLabel,
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = if (state.audioStreaming) {
                            MaterialTheme.colorScheme.secondary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SegmentedMeterBar(
                        channelLabel = "L",
                        levelFraction = state.audioLevelFraction,
                    )
                    SegmentedMeterBar(
                        channelLabel = "R",
                        levelFraction = (state.audioLevelFraction * 0.92f).coerceIn(0f, 1f),
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "-48dB",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "-12dB",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "0dB",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
    }
}

@Composable
private fun SegmentedMeterBar(
    channelLabel: String,
    levelFraction: Float,
) {
    val totalSegments = 12
    val activeSegments = (levelFraction.coerceIn(0f, 1f) * totalSegments).roundToInt()

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = channelLabel,
            style = MaterialTheme.typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(12.dp),
        )
        Row(
            modifier = Modifier
                .weight(1f)
                .height(10.dp)
                .clip(MaterialTheme.shapes.extraSmall)
                .background(MaterialTheme.colorScheme.surfaceContainerLowest)
                .padding(2.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            repeat(totalSegments) { index ->
                val isLit = index < activeSegments
                val segColor = when {
                    !isLit -> MaterialTheme.colorScheme.surfaceContainerHighest
                    index >= 10 -> MaterialTheme.colorScheme.error
                    index >= 7 -> MaterialTheme.colorScheme.tertiary
                    else -> MaterialTheme.colorScheme.secondary
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxSize()
                        .clip(MaterialTheme.shapes.extraSmall)
                        .background(segColor),
                )
            }
        }
    }
}

@Composable
private fun EncoderTelemetryHealthCard(state: StreamHubUiState) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
        tonalElevation = 1.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = StreamHubIcons.MonitorHeart,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(19.dp),
                    )
                    Text(
                        text = "Encoder Telemetry Health",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }

                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.22f),
                ) {
                    Text(
                        text = state.encoderHealthBadge,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                HealthMetricTile(
                    label = "BACKPRESSURE",
                    icon = StreamHubIcons.Tune,
                    iconTint = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        text = state.backpressureValue,
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    LinearProgressIndicator(
                        progress = { state.backpressureFraction.coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(CircleShape),
                        color = MaterialTheme.colorScheme.secondary,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        strokeCap = StrokeCap.Round,
                        drawStopIndicator = {},
                    )
                    Text(
                        text = state.backpressureNote,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                HealthMetricTile(
                    label = "HARDWARE THERMAL",
                    icon = StreamHubIcons.Thermostat,
                    iconTint = MaterialTheme.colorScheme.tertiary,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        text = state.thermalCelsiusLabel,
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    LinearProgressIndicator(
                        progress = { state.thermalFraction.coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(CircleShape),
                        color = MaterialTheme.colorScheme.tertiary,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        strokeCap = StrokeCap.Round,
                        drawStopIndicator = {},
                    )
                    Text(
                        text = state.thermalNote,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                HealthMetricTile(
                    label = "BATTERY GUARD",
                    icon = StreamHubIcons.BatteryCharging,
                    iconTint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f),
                ) {
                    Row(
                        verticalAlignment = Alignment.Bottom,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = state.batteryPercentLabel,
                            style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = state.batteryChargeTag,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(bottom = 2.dp),
                        )
                    }
                    Text(
                        text = state.batteryNote,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                HealthMetricTile(
                    label = "BITRATE DYNAMICS",
                    icon = StreamHubIcons.NetworkCheck,
                    iconTint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f),
                ) {
                    Row(
                        verticalAlignment = Alignment.Bottom,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = state.bitrateValueLabel,
                            style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        if (state.bitrateValueLabel != "--") {
                            Text(
                                text = "kbps",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(bottom = 2.dp),
                            )
                        }
                    }
                    Text(
                        text = state.bitrateNote,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun HealthMetricTile(
    label: String,
    icon: ImageVector,
    iconTint: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(15.dp),
                )
            }
            content()
        }
    }
}

@Composable
private fun SecurityPairingCard(
    state: StreamHubUiState,
    onRegeneratePin: () -> Unit,
    onCopyTailscaleIp: () -> Unit,
    onCopyLanAddress: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = StreamHubIcons.Lock,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(19.dp),
                    )
                    Text(
                        text = "Security & Mesh Pairing",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }

                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                ) {
                    Text(
                        text = "HMAC + ECDH",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 14.dp, horizontal = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "DYNAMIC HANDSHAKE PIN",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = state.pairingPinFormatted,
                            style = MaterialTheme.typography.displaySmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Surface(
                            onClick = onRegeneratePin,
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier.size(36.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = StreamHubIcons.Sync,
                                    contentDescription = "Regenerate pairing PIN",
                                    tint = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                    Text(
                        text = state.pinExpiryLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            EndpointRow(
                icon = StreamHubIcons.Hub,
                iconTint = MaterialTheme.colorScheme.primary,
                label = "TAILSCALE MESH IP",
                value = state.tailscaleIp,
                onCopy = onCopyTailscaleIp,
            )

            EndpointRow(
                icon = StreamHubIcons.Router,
                iconTint = MaterialTheme.colorScheme.secondary,
                label = "LOCAL LAN FALLBACK",
                value = state.lanAddress,
                onCopy = onCopyLanAddress,
            )
        }
    }
}

@Composable
private fun EndpointRow(
    icon: ImageVector,
    iconTint: androidx.compose.ui.graphics.Color,
    label: String,
    value: String,
    onCopy: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(18.dp),
                )
                Column {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = value,
                        style = MaterialTheme.typography.titleSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Surface(
                onClick = onCopy,
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                modifier = Modifier.size(34.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = StreamHubIcons.Copy,
                        contentDescription = "Copy $label",
                        tint = iconTint,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun TranscribeStreamPreviewCard(state: StreamHubUiState) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = StreamHubIcons.Translate,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.size(17.dp),
                    )
                    Text(
                        text = "TRANSCRIBE STREAM PREVIEW",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Text(
                    text = state.transcriptTimestamp,
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = state.transcriptSpeakerLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary,
                    )
                    Text(
                        text = state.transcriptPrimaryText,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                    )
                    Text(
                        text = state.transcriptSecondaryText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun QuickLaunchActionBar(
    onOpenViewfinder: () -> Unit,
    onOpenDaemonLogs: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = onOpenViewfinder,
                modifier = Modifier
                    .weight(1f)
                    .height(46.dp),
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ),
            ) {
                Icon(
                    imageVector = StreamHubIcons.Fullscreen,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Host Viewfinder",
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Button(
                onClick = onOpenDaemonLogs,
                modifier = Modifier
                    .weight(1f)
                    .height(46.dp),
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ),
            ) {
                Icon(
                    imageVector = StreamHubIcons.Terminal,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Daemon Logs",
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun StreamHubBottomFooter(
    serverRunning: Boolean,
    socketEndpointLabel: String,
    onToggleDaemon: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        tonalElevation = 3.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = StreamHubIcons.Sensors,
                    contentDescription = null,
                    tint = if (serverRunning) {
                        MaterialTheme.colorScheme.secondary
                    } else {
                        MaterialTheme.colorScheme.error
                    },
                    modifier = Modifier.size(20.dp),
                )
                Column {
                    Text(
                        text = "HOST SOCKET",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = socketEndpointLabel,
                        style = MaterialTheme.typography.titleSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Button(
                onClick = onToggleDaemon,
                shape = CircleShape,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                colors = if (serverRunning) {
                    ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    )
                } else {
                    ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                },
            ) {
                Icon(
                    imageVector = StreamHubIcons.Power,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (serverRunning) "Stop Daemon" else "Start Daemon",
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}

@Composable
private fun DefaultViewfinderPlaceholder() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.linearGradient(
                    colors = listOf(
                        MaterialTheme.colorScheme.surfaceContainerHigh,
                        MaterialTheme.colorScheme.surfaceContainerLowest,
                    ),
                ),
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = StreamHubIcons.Videocam,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.5f),
            modifier = Modifier.size(28.dp),
        )
    }
}

@Composable
private fun rememberHostPulseAlpha(enabled: Boolean): Float {
    if (!enabled) return 1f
    val transition = rememberInfiniteTransition(label = "host_pulse")
    val alpha by transition.animateFloat(
        initialValue = 1f,
        targetValue = 0.35f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "host_pulse_alpha",
    )
    return alpha
}

private val SampleStreamHubUiState = StreamHubUiState(
    serverRunning = true,
    port = 8765,
    connectedViewers = 1,
    appVersionLabel = "v2.4.1",
    deviceName = "Galaxy A56 5G",
    hostSubtitle = "Host Agent Daemon Active • Local Mesh Bridge",
    latencyBadgeLabel = "Low Latency Host",
    streamUptimeLabel = "06:14:28",
    droppedFramesNote = "0 dropped frames",
    pipelineFpsValue = "59.9",
    pipelineSubNote = "Zero VSync Stutter",
    cameraStreaming = true,
    cameraCodecTitle = "H.264 MediaCodec",
    cameraQualityBadge = "1080p60",
    audioStreaming = true,
    audioCodecTitle = "48kHz Opus",
    audioLevelFraction = 0.68f,
    audioLevelDbLabel = "-14.2 dBFS",
    audioActive = true,
    screenStreaming = false,
    screenStatusLabel = "IDLE (Ready)",
    viewfinderResolutionLabel = "1920x1080@60",
    activeCameraLabel = "Camera 0 (Back Wide)",
    pixelFormatBadge = "H.264 HW",
    encoderHealthBadge = "99.8% STABLE",
    backpressureValue = "12 ms",
    backpressureNote = "Optimal Low-Latency Queue",
    backpressureFraction = 0.24f,
    thermalCelsiusLabel = "36.4°C",
    thermalNote = "Normal Active Throttling: OFF",
    thermalFraction = 0.48f,
    batteryPercentLabel = "86%",
    batteryChargeTag = "Bypass AC",
    batteryNote = "Cell Wear Protection Active",
    bitrateValueLabel = "3,840",
    bitrateNote = "H.264 High Profile CBR",
    pairingPinFormatted = "749 - 281",
    pinExpiryLabel = "Expires in 04:30 min",
    tailscaleIp = "100.84.12.9",
    lanAddress = "192.168.1.145:8765",
    transcriptTimestamp = "00:14:22.08",
    transcriptSpeakerLabel = "Host Operator (Spoken EN):",
    transcriptPrimaryText = "\"Initiating secondary low-latency stream buffer on channel A.\"",
    transcriptSecondaryText = "\"চ্যানেল A-তে সেকেন্ডারি লো-লেটেন্সি স্ট্রিম বাফার শুরু করা হচ্ছে।\"",
    socketEndpointLabel = "0.0.0.0:8765 [ESTABLISHED]",
)

@Preview(name = "Light", showBackground = true)
@Composable
private fun StreamHubLightPreview() {
    KonnectedHostTheme(darkTheme = false) {
        StreamHubScreen(
            state = SampleStreamHubUiState,
            onAction = {},
        )
    }
}

@Preview(name = "Dark", uiMode = Configuration.UI_MODE_NIGHT_YES, showBackground = true)
@Composable
private fun StreamHubDarkPreview() {
    KonnectedHostTheme(darkTheme = true) {
        StreamHubScreen(
            state = SampleStreamHubUiState,
            onAction = {},
        )
    }
}
