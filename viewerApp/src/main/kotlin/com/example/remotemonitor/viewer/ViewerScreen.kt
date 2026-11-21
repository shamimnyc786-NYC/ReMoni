package com.example.remotemonitor.viewer

import android.Manifest
import android.app.Activity
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.remotemonitor.analysis.AmbientBoostMode
import com.example.remotemonitor.analysis.AudioDsp
import com.example.remotemonitor.analysis.AudioSourceType
import com.example.remotemonitor.analysis.TemporalLabelTracker
import com.example.remotemonitor.analysis.FusionJudgePreference
import com.example.remotemonitor.analysis.LowLightEnhancer
import com.example.remotemonitor.analysis.OpenAiAudioTransport
import com.example.remotemonitor.analysis.TranscriberProviderId
import com.example.remotemonitor.analysis.TranscriptLanguageMode
import com.example.remotemonitor.analysis.TranscriptionCombineMode
import com.example.remotemonitor.analysis.ViewerAlertConfig
import com.example.remotemonitor.protocol.CameraBrightnessMode
import com.example.remotemonitor.protocol.CameraLens
import com.example.remotemonitor.protocol.CameraSourceInfo
import com.example.remotemonitor.protocol.CommandAction
import com.example.remotemonitor.protocol.MonitorEventType
import com.example.remotemonitor.protocol.MonitorProtocol
import com.example.remotemonitor.protocol.MotionSceneSummary
import com.example.remotemonitor.protocol.StreamQuality
import com.example.remotemonitor.protocol.VideoCodecMode
import com.example.remotemonitor.protocol.WireMessage
import com.example.remotemonitor.ui.ActivityLogCard
import com.example.remotemonitor.ui.RemoteMonitorTheme
import com.example.remotemonitor.ui.StatusPill
import com.example.remotemonitor.ui.TelemetryOverviewCard
import com.example.remotemonitor.ui.formatLocalTime
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

private enum class ViewerTab(val title: String, val badge: String) {
    TELEMETRY("Status", "S"),
    AUDIO("Audio", "A"),
    CAMERA("Camera", "C"),
    SCREEN("Screen", "D"),
    COMMANDS("Tools", "T"),
    APPS("Apps", "P"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ViewerScreen(
    initialHost: String = "",
    initialPort: Int = MonitorProtocol.DEFAULT_PORT,
    connectTrigger: Int = 0,
    openFullscreenCameraTrigger: Int = 0,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val client = remember(context) { ViewerClient.getInstance(context) }
    val state by client.uiState.collectAsState()
    var selectedTab by remember { mutableStateOf(ViewerTab.TELEMETRY) }
    var isFullscreen by remember { mutableStateOf(false) }
    var isLandscapeLocked by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }
    val uiScope = rememberCoroutineScope()

    DisposableEffect(lifecycleOwner, client) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> client.setUiForeground(true)
                Lifecycle.Event.ON_STOP -> client.setUiForeground(false)
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            client.setUiForeground(true)
        }
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val sessionMounted = state.connectionStatus == ConnectionStatus.CONNECTED || state.hasActiveSession
    val keepScreenAwake = sessionMounted &&
        (selectedTab == ViewerTab.CAMERA || selectedTab == ViewerTab.SCREEN || state.telemetry?.audioStreaming == true)
    DisposableEffect(context, keepScreenAwake) {
        val window = (context as? Activity)?.window
        if (keepScreenAwake) {
            window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    // Immersive fullscreen lock: hide status & nav bars with BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    // and never drop out of fullscreen on transient Tailscale/Wi-Fi reconnections.
    DisposableEffect(context, isFullscreen) {
        val window = (context as? Activity)?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        if (isFullscreen) {
            controller?.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller?.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller?.show(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            controller?.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    // One-tap Portrait / Landscape lock while in fullscreen; restores sensor auto-rotation on exit.
    @Suppress("SourceLockedOrientationActivity")
    DisposableEffect(context, isFullscreen, isLandscapeLocked) {
        val activity = context as? Activity
        if (activity != null) {
            activity.requestedOrientation = when {
                isFullscreen && isLandscapeLocked -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                isFullscreen -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
        }
        onDispose {
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    LaunchedEffect(initialHost, initialPort, connectTrigger) {
        if (initialHost.isNotBlank() && connectTrigger > 0) {
            client.connect(initialHost, initialPort)
        }
    }

    // Alert notification tap: jump straight into fullscreen Camera + Live CC.
    LaunchedEffect(openFullscreenCameraTrigger) {
        if (openFullscreenCameraTrigger > 0) {
            selectedTab = ViewerTab.CAMERA
            isFullscreen = true
        }
    }

    // Only exit fullscreen on explicit disconnect (hasActiveSession == false) or non-video tab switch.
    LaunchedEffect(state.hasActiveSession, state.connectionStatus, selectedTab) {
        val fullyDisconnected = !state.hasActiveSession && state.connectionStatus == ConnectionStatus.DISCONNECTED
        if (fullyDisconnected || (selectedTab != ViewerTab.CAMERA && selectedTab != ViewerTab.SCREEN)) {
            isFullscreen = false
            isLandscapeLocked = false
        }
    }

    val saveSnapshotAction: (Boolean) -> Unit = { isScreen ->
        uiScope.launch {
            val (_, msg) = client.saveSnapshot(isScreen = isScreen)
            snackbarHostState.showSnackbar(msg)
        }
    }

    val topTitle = if (sessionMounted) {
        state.telemetry?.deviceName?.ifBlank { null } ?: "RemoteMonitor"
    } else {
        "RemoteMonitor Viewer"
    }

    RemoteMonitorTheme {
        Scaffold(
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            topBar = {
                if (!isFullscreen) {
                    TopAppBar(
                        title = {
                            Text(
                                text = topTitle,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        ),
                        actions = {
                            StatusPill(
                                label = if (state.isReconnecting) "Reconnecting" else state.connectionStatus.label,
                                active = state.connectionStatus == ConnectionStatus.CONNECTED,
                                modifier = Modifier.padding(end = 4.dp),
                            )
                            if (state.connectionStatus != ConnectionStatus.DISCONNECTED || state.hasActiveSession) {
                                TextButton(onClick = { client.disconnect() }) {
                                    Text("Leave")
                                }
                            }
                        },
                    )
                }
            },
            bottomBar = {
                if (sessionMounted && !isFullscreen) {
                    NavigationBar {
                        ViewerTab.entries.forEach { tab ->
                            NavigationBarItem(
                                selected = selectedTab == tab,
                                onClick = { selectedTab = tab },
                                icon = {
                                    Text(
                                        text = tab.badge,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                    )
                                },
                                label = {
                                    Text(
                                        text = tab.title,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                            )
                        }
                    }
                }
            },
        ) { innerPadding ->
            Box(
                modifier = if (isFullscreen) {
                    Modifier.fillMaxSize()
                } else {
                    Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                },
            ) {
                if (!sessionMounted) {
                    ConnectScreen(
                        state = state,
                        onIpChange = client::updateHostIp,
                        onPortChange = client::updateHostPort,
                        onPinChange = client::updatePairingPin,
                        onConnect = { ip, port, pin -> client.connect(ip, port, pin) },
                        onRemoveSaved = client::removeSavedHost,
                        onAutoReconnectChange = client::setAutoReconnect,
                        onCancelReconnect = client::cancelAutoReconnect,
                        onRefreshScan = { client.startDiscovery() },
                    )
                } else {
                    when (selectedTab) {
                        ViewerTab.TELEMETRY -> TelemetryTab(
                            state = state,
                            onPing = { client.sendCommand(CommandAction.PING, "") },
                            onQuickListenAudio = {
                                selectedTab = ViewerTab.AUDIO
                                if (state.telemetry?.audioStreaming != true) {
                                    client.toggleHostAmbientMic()
                                }
                            },
                        )

                        ViewerTab.AUDIO -> AudioTab(
                            state = state,
                            onToggleHostMic = client::toggleHostAmbientMic,
                            onToggleMute = { client.setAudioSpeakerMuted(!state.audioSpeakerMuted) },
                            onBoostMode = client::setAudioBoostMode,
                            onCompressorChange = client::setAudioCompressorEnabled,
                            onHumFilterChange = client::setAudioHumFilterEnabled,
                            onSaveRecentClip = {
                                uiScope.launch {
                                    val (_, msg) = client.saveRecentAudioClip(15)
                                    snackbarHostState.showSnackbar(msg)
                                }
                            },
                            onToggleRecordWav = {
                                uiScope.launch {
                                    val (_, msg) = client.toggleAudioRecording()
                                    snackbarHostState.showSnackbar(msg)
                                }
                            },
                            onCombineModeChange = client::setCombineMode,
                            onToggleProviderChip = client::toggleProviderChip,
                            onSetPrimaryProvider = client::setPrimaryProvider,
                            onSetProviderEnabled = client::setProviderEnabled,
                            onProviderApiKeyChange = client::updateProviderApiKey,
                            onProviderBaseUrlChange = client::updateProviderBaseUrl,
                            onProviderModelChange = client::updateProviderModel,
                            onProviderTransportChange = client::updateProviderTransport,
                            onTestProvider = { id ->
                                uiScope.launch {
                                    val (_, msg) = client.testTranscriberProvider(id)
                                    snackbarHostState.showSnackbar("${id.shortLabel}: $msg")
                                }
                            },
                            onFusionJudgeChange = client::setFusionJudge,
                            onLanguageModeChange = client::setTranscriptLanguageMode,
                            onClipSecondsChange = client::setTranscriptClipSeconds,
                            onVadTrimChange = client::setTranscriptVadTrim,
                            onContextCarryoverChange = client::setTranscriptContextCarryover,
                            onTranscribeNow = {
                                uiScope.launch {
                                    val (_, msg) = client.transcribeRecentAudio()
                                    snackbarHostState.showSnackbar(msg)
                                }
                            },
                            onContinuousTranscribeChange = client::setContinuousTranscribe,
                            onAddBookmark = { note -> client.addBookmark(note) },
                            onExportReport = {
                                uiScope.launch {
                                    val (_, msg) = client.exportSessionReport()
                                    snackbarHostState.showSnackbar(msg)
                                }
                            },
                            onRefreshForensicSegments = client::refreshForensicSegments,
                            onDownloadForensicSegment = client::downloadForensicSegment,
                            onAutoSyncForensicChange = client::setAutoSyncForensicEnabled,
                            onDeleteHostAfterVerifyChange = client::setDeleteHostAfterVerify,
                            onExportForensicSegment = { segId ->
                                uiScope.launch {
                                    val (_, msg) = client.exportForensicSegment(segId)
                                    snackbarHostState.showSnackbar(msg)
                                }
                            },
                            onEnrollSessionSpeaker = { clusterId, name ->
                                val (_, msg) = client.enrollSessionSpeaker(clusterId, name)
                                uiScope.launch { snackbarHostState.showSnackbar(msg) }
                            },
                            onEnrollLiveVoiceprint = { name ->
                                val (_, msg) = client.enrollLiveVoiceprint(name)
                                uiScope.launch { snackbarHostState.showSnackbar(msg) }
                            },
                            onDeleteEnrolledSpeaker = { name ->
                                val (_, msg) = client.deleteEnrolledSpeaker(name)
                                uiScope.launch { snackbarHostState.showSnackbar(msg) }
                            },
                            onSwitchRoom = { roomId ->
                                val (_, msg) = client.switchRoomProfile(roomId)
                                uiScope.launch { snackbarHostState.showSnackbar(msg) }
                            },
                            onCreateRoom = { roomName ->
                                val (_, msg) = client.createRoomProfile(roomName)
                                uiScope.launch { snackbarHostState.showSnackbar(msg) }
                            },
                            onDeleteRoom = { roomId ->
                                val (_, msg) = client.deleteRoomProfile(roomId)
                                uiScope.launch { snackbarHostState.showSnackbar(msg) }
                            },
                            onAddVocabTerm = { term, mistakenAs, translationHint ->
                                val (_, msg) = client.addVocabularyCorrection(term, mistakenAs, translationHint)
                                uiScope.launch { snackbarHostState.showSnackbar(msg) }
                            },
                            onRemoveVocabTerm = { term ->
                                val (_, msg) = client.removeVocabularyCorrection(term)
                                uiScope.launch { snackbarHostState.showSnackbar(msg) }
                            },
                            onIgnoreStaticObject = { label ->
                                val (_, msg) = client.ignoreStaticSceneObject(label)
                                uiScope.launch { snackbarHostState.showSnackbar(msg) }
                            },
                            onRemoveStaticObject = { label ->
                                val (_, msg) = client.removeIgnoredStaticObject(label)
                                uiScope.launch { snackbarHostState.showSnackbar(msg) }
                            },
                            onResetActiveRoom = {
                                val (_, msg) = client.resetActiveRoomMemory()
                                uiScope.launch { snackbarHostState.showSnackbar(msg) }
                            },
                            onMarkTranscriptTvOrNoise = { ev ->
                                val (_, msg) = client.markTranscriptAsTvOrNoise(ev)
                                uiScope.launch { snackbarHostState.showSnackbar(msg) }
                            },
                            onWatchdogEnabledChange = client::setWatchdogEnabled,
                            onAlertConfigChange = client::updateAlertConfig,
                            onAddAlertKeyword = { keyword ->
                                val (_, msg) = client.addAlertKeyword(keyword)
                                uiScope.launch { snackbarHostState.showSnackbar(msg) }
                            },
                            onRemoveAlertKeyword = { keyword ->
                                val (_, msg) = client.removeAlertKeyword(keyword)
                                uiScope.launch { snackbarHostState.showSnackbar(msg) }
                            },
                        )

                        ViewerTab.CAMERA -> CameraTab(
                            state = state,
                            isFullscreen = isFullscreen,
                            isLandscapeLocked = isLandscapeLocked,
                            onToggleFullscreen = {
                                val next = !isFullscreen
                                isFullscreen = next
                                if (!next) isLandscapeLocked = false
                            },
                            onToggleLandscapeLock = { isLandscapeLocked = !isLandscapeLocked },
                            onRotate = client::rotateCameraQuarterTurn,
                            onToggleMic = client::toggleHostAmbientMic,
                            onSetLiveCaptions = client::setLiveCaptionsEnabled,
                            onTranscribeNow = {
                                uiScope.launch {
                                    client.transcribeRecentAudio()
                                }
                            },
                            onSaveSnapshot = { saveSnapshotAction(false) },
                            onCommand = { action, msg -> client.sendCommand(action, msg) },
                        )

                        ViewerTab.SCREEN -> ScreenTab(
                            state = state,
                            isFullscreen = isFullscreen,
                            isLandscapeLocked = isLandscapeLocked,
                            onToggleFullscreen = {
                                val next = !isFullscreen
                                isFullscreen = next
                                if (!next) isLandscapeLocked = false
                            },
                            onToggleLandscapeLock = { isLandscapeLocked = !isLandscapeLocked },
                            onSaveSnapshot = { saveSnapshotAction(true) },
                            onCommand = { action, msg -> client.sendCommand(action, msg) },
                        )

                        ViewerTab.COMMANDS -> CommandsTab(
                            state = state,
                            onToggleMic = client::toggleHostAmbientMic,
                            onCommand = { action, msg -> client.sendCommand(action, msg) },
                        )
                        ViewerTab.APPS -> AppInventoryTab(
                            state = state,
                            onCommand = { action, msg -> client.sendCommand(action, msg) }
                        )
                    }

                    // Translucent zero-click recovery overlay shown over the frozen last frame
                    // during transient Tailscale/Wi-Fi drops while keeping fullscreen locked.
                    if (state.connectionStatus != ConnectionStatus.CONNECTED) {
                        Surface(
                            color = Color.Black.copy(alpha = 0.72f),
                            shape = RoundedCornerShape(20.dp),
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .then(if (isFullscreen) Modifier.statusBarsPadding() else Modifier)
                                .padding(top = 12.dp, start = 16.dp, end = 16.dp),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(Color(0xFFFBBF24)),
                                )
                                Text(
                                    text = state.reconnectingNote.ifBlank { "Reconnecting to Host..." },
                                    style = MaterialTheme.typography.labelMedium,
                                    color = Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.widthIn(max = 260.dp),
                                )
                                TextButton(onClick = { client.disconnect() }) {
                                    Text("Leave", color = Color(0xFFF87171))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConnectScreen(
    state: ViewerUiState,
    onIpChange: (String) -> Unit,
    onPortChange: (String) -> Unit,
    onPinChange: (String) -> Unit,
    onConnect: (String, Int, String?) -> Unit,
    onRemoveSaved: (String, Int) -> Unit,
    onAutoReconnectChange: (Boolean) -> Unit,
    onCancelReconnect: () -> Unit,
    onRefreshScan: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (state.reconnectingNote.isNotBlank()) {
            ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = state.reconnectingNote,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onCancelReconnect) {
                        Text("Cancel")
                    }
                }
            }
        }

        if (state.savedHosts.isNotEmpty()) {
            ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "Saved & Recent Hosts",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    state.savedHosts.forEach { saved ->
                        HorizontalDivider()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = saved.displayTitle,
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = saved.addressText,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            TextButton(onClick = { onRemoveSaved(saved.host, saved.port) }) {
                                Text("Remove")
                            }
                            Button(
                                onClick = {
                                    onConnect(
                                        saved.host,
                                        saved.port,
                                        saved.pairingPin.takeIf { it.isNotBlank() },
                                    )
                                },
                                enabled = state.connectionStatus != ConnectionStatus.CONNECTING,
                            ) {
                                Text("Connect")
                            }
                        }
                    }
                }
            }
        }

        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Nearby Hosts (LAN Discovery)",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    FilledTonalButton(onClick = onRefreshScan) {
                        Text(if (state.isScanning) "Rescan" else "Scan")
                    }
                }

                if (state.discoveredHosts.isEmpty()) {
                    Text(
                        text = "Searching for RemoteMonitor Host on Wi-Fi...",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    state.discoveredHosts.forEach { host ->
                        HorizontalDivider()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = host.serviceName,
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                Text(
                                    text = "${host.hostAddress}:${host.port}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Button(
                                onClick = { onConnect(host.hostAddress, host.port, null) },
                                enabled = state.connectionStatus != ConnectionStatus.CONNECTING,
                            ) {
                                Text("Connect")
                            }
                        }
                    }
                }
            }
        }

        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "Manual Connect",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                OutlinedTextField(
                    value = state.hostIpInput,
                    onValueChange = onIpChange,
                    label = { Text("Host IP Address (LAN or Tailscale)") },
                    placeholder = { Text("e.g. 192.168.1.42 or 100.66.x.x") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = state.hostPortInput,
                    onValueChange = onPortChange,
                    label = { Text("Port") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = state.pairingPinInput,
                    onValueChange = onPinChange,
                    label = { Text("Host Pairing PIN") },
                    placeholder = { Text("6-digit PIN shown on Host app") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Auto-Reconnect",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            text = "Automatically retry if the host link drops",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = state.autoReconnectEnabled,
                        onCheckedChange = onAutoReconnectChange,
                    )
                }
                Button(
                    onClick = {
                        val port = state.hostPortInput.toIntOrNull() ?: MonitorProtocol.DEFAULT_PORT
                        onConnect(state.hostIpInput, port, state.pairingPinInput)
                    },
                    enabled = state.connectionStatus != ConnectionStatus.CONNECTING,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        if (state.connectionStatus == ConnectionStatus.CONNECTING) {
                            "Connecting..."
                        } else {
                            "Connect to Host"
                        },
                    )
                }
            }
        }

        ActivityLogCard(title = "Connection Log", entries = state.logs)
    }
}

@Composable
private fun TelemetryTab(
    state: ViewerUiState,
    onPing: () -> Unit,
    onQuickListenAudio: () -> Unit,
) {
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000L)
            nowMs = System.currentTimeMillis()
        }
    }

    val ageSec = if (state.lastTelemetryReceivedMs > 0L) {
        ((nowMs - state.lastTelemetryReceivedMs) / 1000L).coerceAtLeast(0L)
    } else {
        null
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Host: ${state.connectedAddress}",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val statusBits = buildList {
                    state.lastPingMs?.let { add("RTT ${it} ms") }
                    ageSec?.let { add(if (it <= 1L) "Live" else "Updated ${it}s ago") }
                }.joinToString(" • ")
                if (statusBits.isNotBlank()) {
                    Text(
                        text = statusBits,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (ageSec != null && ageSec > 5L) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                    )
                }
            }
            FilledTonalButton(onClick = onQuickListenAudio) {
                Text(if (state.telemetry?.audioStreaming == true) "Audio Live" else "Listen")
            }
            OutlinedButton(onClick = onPing) {
                Text("Ping")
            }
        }

        val telemetry = state.telemetry
        if (telemetry != null) {
            TelemetryOverviewCard(telemetry = telemetry)
        } else {
            ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "Waiting for initial telemetry snapshot from Host...",
                    modifier = Modifier.padding(16.dp),
                )
            }
        }
        ActivityLogCard(title = "Recent Events", entries = state.logs)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WatchdogAlertsCard(
    state: ViewerUiState,
    onWatchdogEnabledChange: (Boolean) -> Unit,
    onAlertConfigChange: (ViewerAlertConfig) -> Unit,
    onAddAlertKeyword: (String) -> Unit,
    onRemoveAlertKeyword: (String) -> Unit,
) {
    val context = LocalContext.current
    val config = state.alertConfig
    var showKeywordDialog by remember { mutableStateOf(false) }
    var keywordInput by remember { mutableStateOf("") }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) onWatchdogEnabledChange(true)
    }
    fun requestEnableWatchdog() {
        val notificationsGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        if (notificationsGranted) {
            onWatchdogEnabledChange(true)
        } else {
            permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Background Watchdog & Alerts",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Switch(
                    checked = config.watchdogEnabled,
                    onCheckedChange = { enabled ->
                        if (enabled) requestEnableWatchdog() else onWatchdogEnabledChange(false)
                    },
                )
            }
            Text(
                text = if (state.watchdogRunning) {
                    "Watchdog active — alerts fire even with the app in the background."
                } else {
                    "Keeps monitoring alive in the background with bilingual push alerts."
                },
                style = MaterialTheme.typography.bodySmall,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FilterChip(
                    selected = config.alertOnLivePerson,
                    onClick = { onAlertConfigChange(config.copy(alertOnLivePerson = !config.alertOnLivePerson)) },
                    label = { Text("Live Person") },
                )
                FilterChip(
                    selected = config.alertOnAmbientDrift,
                    onClick = { onAlertConfigChange(config.copy(alertOnAmbientDrift = !config.alertOnAmbientDrift)) },
                    label = { Text("Ambient Drift") },
                )
                FilterChip(
                    selected = config.alertOnLowHostBattery,
                    onClick = { onAlertConfigChange(config.copy(alertOnLowHostBattery = !config.alertOnLowHostBattery)) },
                    label = { Text("Low Battery (≤15%)") },
                )
            }
            Text(
                text = "Keywords (tap to remove)",
                style = MaterialTheme.typography.labelLarge,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                config.keywords.forEach { keyword ->
                    FilterChip(
                        selected = true,
                        onClick = { onRemoveAlertKeyword(keyword) },
                        label = { Text("$keyword ×") },
                    )
                }
                FilterChip(
                    selected = false,
                    onClick = {
                        keywordInput = ""
                        showKeywordDialog = true
                    },
                    label = { Text("+ Keyword") },
                )
            }
        }
    }

    if (showKeywordDialog) {
        AlertDialog(
            onDismissRequest = { showKeywordDialog = false },
            title = { Text("Add Alert Keyword") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "English or Bengali word/phrase — matched whole-word in live transcripts.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedTextField(
                        value = keywordInput,
                        onValueChange = { keywordInput = it },
                        label = { Text("Keyword") },
                        singleLine = true,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onAddAlertKeyword(keywordInput.trim())
                        showKeywordDialog = false
                    },
                ) {
                    Text("Add")
                }
            },
            dismissButton = {
                TextButton(onClick = { showKeywordDialog = false }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun AudioTab(
    state: ViewerUiState,
    onToggleHostMic: () -> Unit,
    onToggleMute: () -> Unit,
    onBoostMode: (AmbientBoostMode) -> Unit,
    onCompressorChange: (Boolean) -> Unit,
    onHumFilterChange: (Boolean) -> Unit,
    onSaveRecentClip: () -> Unit,
    onToggleRecordWav: () -> Unit,
    onCombineModeChange: (TranscriptionCombineMode) -> Unit,
    onToggleProviderChip: (TranscriberProviderId) -> Unit,
    onSetPrimaryProvider: (TranscriberProviderId) -> Unit,
    onSetProviderEnabled: (TranscriberProviderId, Boolean) -> Unit,
    onProviderApiKeyChange: (TranscriberProviderId, String) -> Unit,
    onProviderBaseUrlChange: (TranscriberProviderId, String) -> Unit,
    onProviderModelChange: (TranscriberProviderId, String) -> Unit,
    onProviderTransportChange: (TranscriberProviderId, OpenAiAudioTransport) -> Unit,
    onTestProvider: (TranscriberProviderId) -> Unit,
    onFusionJudgeChange: (FusionJudgePreference) -> Unit,
    onLanguageModeChange: (TranscriptLanguageMode) -> Unit,
    onClipSecondsChange: (Int) -> Unit,
    onVadTrimChange: (Boolean) -> Unit,
    onContextCarryoverChange: (Boolean) -> Unit,
    onTranscribeNow: () -> Unit,
    onContinuousTranscribeChange: (Boolean) -> Unit,
    onAddBookmark: (String) -> Unit,
    onExportReport: () -> Unit,
    onRefreshForensicSegments: () -> Unit,
    onDownloadForensicSegment: (String) -> Unit,
    onAutoSyncForensicChange: (Boolean) -> Unit,
    onDeleteHostAfterVerifyChange: (Boolean) -> Unit,
    onExportForensicSegment: (String) -> Unit,
    onEnrollSessionSpeaker: (String, String) -> Unit,
    onEnrollLiveVoiceprint: (String) -> Unit,
    onDeleteEnrolledSpeaker: (String) -> Unit,
    onSwitchRoom: (String) -> Unit,
    onCreateRoom: (String) -> Unit,
    onDeleteRoom: (String) -> Unit,
    onAddVocabTerm: (String, String, String) -> Unit,
    onRemoveVocabTerm: (String) -> Unit,
    onIgnoreStaticObject: (String) -> Unit,
    onRemoveStaticObject: (String) -> Unit,
    onResetActiveRoom: () -> Unit,
    onMarkTranscriptTvOrNoise: (WireMessage.MonitorEvent) -> Unit,
    onWatchdogEnabledChange: (Boolean) -> Unit,
    onAlertConfigChange: (ViewerAlertConfig) -> Unit,
    onAddAlertKeyword: (String) -> Unit,
    onRemoveAlertKeyword: (String) -> Unit,
) {
    val micLive = state.telemetry?.audioStreaming == true
    var eventFilter by remember { mutableStateOf<MonitorEventType?>(null) }
    var holdEventsView by remember { mutableStateOf(false) }
    var frozenEvents by remember { mutableStateOf<List<WireMessage.MonitorEvent>>(emptyList()) }
    var bookmarkNote by remember { mutableStateOf("") }
    var enrollDialogClusterId by remember { mutableStateOf<String?>(null) }
    var showEnrollLiveDialog by remember { mutableStateOf(false) }
    var enrollSpeakerNameInput by remember { mutableStateOf("") }
    var showCreateRoomDialog by remember { mutableStateOf(false) }
    var newRoomNameInput by remember { mutableStateOf("") }
    var showAddTermDialog by remember { mutableStateOf(false) }
    var vocabTermInput by remember { mutableStateOf("") }
    var vocabMistakenInput by remember { mutableStateOf("") }
    var vocabHintInput by remember { mutableStateOf("") }
    var showResetRoomConfirm by remember { mutableStateOf(false) }

    val displayedEvents = if (holdEventsView) frozenEvents else state.monitorEvents
    val filteredEvents = if (eventFilter == null) {
        displayedEvents
    } else {
        displayedEvents.filter { it.type == eventFilter }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        WatchdogAlertsCard(
            state = state,
            onWatchdogEnabledChange = onWatchdogEnabledChange,
            onAlertConfigChange = onAlertConfigChange,
            onAddAlertKeyword = onAddAlertKeyword,
            onRemoveAlertKeyword = onRemoveAlertKeyword,
        )
        // Primary Ambient Sound Monitor Card
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Ambient Sound Monitor",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    StatusPill(
                        label = if (micLive) {
                            "${state.audioLevelDb.roundToInt()} dBFS"
                        } else {
                            "Mic Off"
                        },
                        active = micLive && state.audioLevelDb >= AudioDsp.AMBIENT_ALERT_DB,
                    )
                }

                // Live 28-bar waveform level visualizer
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(72.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 8.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                        verticalAlignment = Alignment.Bottom,
                    ) {
                        val activeColor = MaterialTheme.colorScheme.primary
                        val quietColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)
                        state.audioWaveform.forEach { bar ->
                            val frac = if (micLive) bar.coerceIn(0.06f, 1f) else 0.06f
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight(frac)
                                    .clip(RoundedCornerShape(3.dp))
                                    .background(if (micLive && bar > 0.45f) activeColor else quietColor),
                            )
                        }
                    }
                }

                LinearProgressIndicator(
                    progress = {
                        if (micLive) AudioDsp.dbToMeterFraction(state.audioLevelDb) else 0f
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp)),
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = onToggleHostMic,
                        colors = if (micLive) {
                            ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                        } else {
                            ButtonDefaults.buttonColors()
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(if (micLive) "Stop Host Mic" else "Listen to Phone")
                    }

                    FilledTonalButton(
                        onClick = onToggleMute,
                        enabled = micLive,
                    ) {
                        Text(if (state.audioSpeakerMuted) "Unmute" else "Mute")
                    }
                }

                Text(
                    text = if (micLive) {
                        val muteStr = if (state.audioSpeakerMuted) "Speaker muted" else "Playing live (${state.audioBoostMode.label})"
                        "16 kHz PCM • ${state.audioPacketsReceived} frames • $muteStr"
                    } else {
                        "Tap \"Listen to Phone\" to stream live ambient microphone audio from the Host."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // Motion Logger Acoustic DSP Controls
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "Ambient Boost & Acoustic DSP",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    AmbientBoostMode.entries.forEach { mode ->
                        FilterChip(
                            selected = state.audioBoostMode == mode,
                            onClick = { onBoostMode(mode) },
                            label = { Text(mode.label) },
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Dynamic Compressor (-34 dB, 8:1)", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Amplifies faint whispers & room sounds without clipping",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = state.audioCompressorEnabled,
                        onCheckedChange = onCompressorChange,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("115 Hz Hum & Rumble Filter", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Removes AC hum & low-frequency vibration",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = state.audioHumFilterEnabled,
                        onCheckedChange = onHumFilterChange,
                    )
                }
                HorizontalDivider()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilledTonalButton(
                        onClick = onSaveRecentClip,
                        enabled = micLive,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Save Last 15s WAV")
                    }
                    Button(
                        onClick = onToggleRecordWav,
                        enabled = micLive || state.audioRecording,
                        colors = if (state.audioRecording) {
                            ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                        } else {
                            ButtonDefaults.buttonColors()
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            if (state.audioRecording) {
                                "Stop Rec (${state.audioRecordingSec}s)"
                            } else {
                                "Record WAV"
                            },
                        )
                    }
                }
            }
        }

        // Gold-Standard Multi-Provider AI Audio Transcriber (Google + FreeLLMAPI + HuggingFace + NVIDIA)
        GoldStandardTranscriberCard(
            state = state,
            micLive = micLive,
            onCombineModeChange = onCombineModeChange,
            onToggleProviderChip = onToggleProviderChip,
            onSetPrimaryProvider = onSetPrimaryProvider,
            onSetProviderEnabled = onSetProviderEnabled,
            onProviderApiKeyChange = onProviderApiKeyChange,
            onProviderBaseUrlChange = onProviderBaseUrlChange,
            onProviderModelChange = onProviderModelChange,
            onProviderTransportChange = onProviderTransportChange,
            onTestProvider = onTestProvider,
            onFusionJudgeChange = onFusionJudgeChange,
            onLanguageModeChange = onLanguageModeChange,
            onClipSecondsChange = onClipSecondsChange,
            onVadTrimChange = onVadTrimChange,
            onContextCarryoverChange = onContextCarryoverChange,
            onTranscribeNow = onTranscribeNow,
            onContinuousTranscribeChange = onContinuousTranscribeChange,
        )

        // Smart Audio Intelligence Card: Path A Speaker / TV-vs-Live ID + 3-Band FFT Ambient Drift
        if (state.latestStructuredTranscript != null || state.ambientDriftEvents.isNotEmpty() || state.continuousTranscribe) {
            ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "On-Device Audio Intelligence",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        StatusPill(
                            label = if (state.vadSpeechActive) {
                                "VAD ${(state.vadProbability * 100).roundToInt()}%"
                            } else {
                                "Listening"
                            },
                            active = state.vadSpeechActive,
                        )
                    }
                    state.latestStructuredTranscript?.let { st ->
                        val badge = if (st.sourceType == AudioSourceType.TV_MEDIA) {
                            "TV / Media"
                        } else {
                            "Live Person • ${st.speaker}"
                        }
                        Text(
                            text = "$badge • ${st.langMix} • conf ${(st.confidence * 100).roundToInt()}%",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (st.sourceType == AudioSourceType.TV_MEDIA) {
                                MaterialTheme.colorScheme.tertiary
                            } else {
                                MaterialTheme.colorScheme.primary
                            },
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    if (state.ambientDriftEvents.isNotEmpty()) {
                        val latestDrift = state.ambientDriftEvents.first()
                        Text(
                            text = "Ambient Drift [${latestDrift.band.label}]: ${latestDrift.acousticClass.replace('_', ' ')} (+${String.format(Locale.US, "%.1f", latestDrift.deltaDb)} dB, z=${String.format(Locale.US, "%.1f", latestDrift.zScore)})",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.secondary,
                        )
                    }
                }
            }
        }

        // Voiceprints & Speaker Enrollment (persisted on Galaxy S22 Ultra)
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Voiceprints & Speaker ID",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "Name detected speakers and persist voiceprints on S22 Ultra",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    FilledTonalButton(
                        onClick = {
                            enrollSpeakerNameInput = ""
                            enrollDialogClusterId = null
                            showEnrollLiveDialog = true
                        },
                    ) {
                        Text("Enroll Live")
                    }
                }

                if (state.enrolledSpeakers.isNotEmpty()) {
                    Text(
                        text = "Saved Voiceprints (tap to remove)",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        state.enrolledSpeakers.forEach { speakerName ->
                            FilterChip(
                                selected = true,
                                onClick = { onDeleteEnrolledSpeaker(speakerName) },
                                label = { Text("$speakerName ✕") },
                            )
                        }
                    }
                }

                if (state.detectedSessionSpeakers.isNotEmpty()) {
                    Text(
                        text = "Detected This Session (tap to name & save)",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        state.detectedSessionSpeakers.forEach { clusterId ->
                            FilterChip(
                                selected = false,
                                onClick = {
                                    enrollSpeakerNameInput = ""
                                    enrollDialogClusterId = clusterId
                                    showEnrollLiveDialog = false
                                },
                                label = { Text("Name $clusterId") },
                            )
                        }
                    }
                }

                if (state.enrolledSpeakers.isEmpty() && state.detectedSessionSpeakers.isEmpty()) {
                    Text(
                        text = "Detected live speakers (Speaker_1, Speaker_2…) appear here automatically. Tap any speaker or Enroll Live to save their voiceprint.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                if (state.voiceEnrollmentStatus.isNotBlank()) {
                    Text(
                        text = state.voiceEnrollmentStatus,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }

        if (enrollDialogClusterId != null || showEnrollLiveDialog) {
            val targetCluster = enrollDialogClusterId
            AlertDialog(
                onDismissRequest = {
                    enrollDialogClusterId = null
                    showEnrollLiveDialog = false
                },
                title = {
                    Text(
                        if (targetCluster != null) {
                            "Name $targetCluster"
                        } else {
                            "Enroll Live Voiceprint"
                        },
                    )
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = if (targetCluster != null) {
                                "Assign a persistent name to $targetCluster. Future speech and this session's transcript log will update immediately."
                            } else {
                                "Enroll the most recent live speaker (or last 4s of audio) under a saved name on S22 Ultra."
                            },
                            style = MaterialTheme.typography.bodySmall,
                        )
                        OutlinedTextField(
                            value = enrollSpeakerNameInput,
                            onValueChange = { enrollSpeakerNameInput = it },
                            label = { Text("Speaker Name (e.g. Mom, Dad)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                },
                confirmButton = {
                    Button(
                        enabled = enrollSpeakerNameInput.trim().isNotEmpty(),
                        onClick = {
                            val clean = enrollSpeakerNameInput.trim()
                            if (targetCluster != null) {
                                onEnrollSessionSpeaker(targetCluster, clean)
                            } else {
                                onEnrollLiveVoiceprint(clean)
                            }
                            enrollDialogClusterId = null
                            showEnrollLiveDialog = false
                        },
                    ) {
                        Text("Save Voiceprint")
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = {
                            enrollDialogClusterId = null
                            showEnrollLiveDialog = false
                        },
                    ) {
                        Text("Cancel")
                    }
                },
            )
        }

        // Adaptive Memory (Gold Standard) — Multi-Room Acoustic & Scene Intelligence on S22 Ultra
        val mem = state.adaptiveMemory
        val activeRoom = mem.activeRoom
        val liveMotionSummary = remember(state.telemetry?.motionSummaryEncoded) {
            MotionSceneSummary.decode(state.telemetry?.motionSummaryEncoded.orEmpty())
        }
        val liveIgnorableLabels = remember(liveMotionSummary, activeRoom.knownStaticBackground) {
            val existingKeys = activeRoom.knownStaticBackground
                .map { TemporalLabelTracker.normalizeSceneLabelKey(it) }
                .toSet()
            liveMotionSummary?.sceneLabels.orEmpty()
                .map { TemporalLabelTracker.stripConfidenceSuffix(it) }
                .filter { lbl ->
                    val k = TemporalLabelTracker.normalizeSceneLabelKey(lbl)
                    k.isNotEmpty() && !TemporalLabelTracker.isHumanSceneLabel(k) && k !in existingKeys
                }
                .distinctBy { TemporalLabelTracker.normalizeSceneLabelKey(it) }
                .take(4)
        }
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Adaptive Memory (Gold Standard)",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "Room-isolated acoustics & static objects • Global bilingual vocabulary & voiceprints",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                // Room Profile Switcher
                Text(
                    text = "Active Room Profile",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    mem.rooms.forEach { room ->
                        val selected = room.roomId == mem.activeRoomId
                        FilterChip(
                            selected = selected,
                            onClick = { if (!selected) onSwitchRoom(room.roomId) },
                            label = {
                                Text(
                                    if (selected) "${room.displayName} ●" else room.displayName,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                        )
                    }
                    FilterChip(
                        selected = false,
                        onClick = {
                            newRoomNameInput = ""
                            showCreateRoomDialog = true
                        },
                        label = { Text("+ Room") },
                    )
                }

                // Active Room Status Metrics
                val baselineLabel = if (activeRoom.isAcousticBaselineReady) "Ready" else "Calibrating"
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    StatusPill(
                        label = "Baseline: $baselineLabel",
                        active = activeRoom.isAcousticBaselineReady,
                    )
                    StatusPill(
                        label = "Global Terms: ${mem.vocabulary.size}",
                        active = mem.vocabulary.isNotEmpty(),
                    )
                    StatusPill(
                        label = "Corroborated: ${mem.corroboratedEventsCount}",
                        active = mem.corroboratedEventsCount > 0,
                    )
                    if (mem.speakerRefinementsCount > 0) {
                        StatusPill(
                            label = "Voice Refinements: ${mem.speakerRefinementsCount}",
                            active = true,
                        )
                    }
                }

                // Active room's suppressed static background objects
                if (activeRoom.knownStaticBackground.isNotEmpty()) {
                    Text(
                        text = "${activeRoom.displayName} Suppressed Static Objects (tap to re-enable)",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        activeRoom.knownStaticBackground.forEach { obj ->
                            FilterChip(
                                selected = true,
                                onClick = { onRemoveStaticObject(obj) },
                                label = { Text("$obj ×") },
                            )
                        }
                    }
                }

                // Quick 1-tap ignore for currently visible non-human objects in active room
                if (liveIgnorableLabels.isNotEmpty()) {
                    Text(
                        text = "Seen now in ${activeRoom.displayName} (tap to suppress as static background)",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        liveIgnorableLabels.forEach { lbl ->
                            FilterChip(
                                selected = false,
                                onClick = { onIgnoreStaticObject(lbl) },
                                label = { Text("Ignore $lbl") },
                            )
                        }
                    }
                }

                // Global bilingual vocabulary chips
                if (mem.vocabulary.isNotEmpty()) {
                    Text(
                        text = "Global Bilingual Terms & Names (tap to remove)",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        mem.vocabulary.take(16).forEach { entry ->
                            val chipText = if (entry.mistakenAs.isNotBlank()) {
                                "${entry.mistakenAs} → ${entry.term} ×"
                            } else {
                                "${entry.term} ×"
                            }
                            FilterChip(
                                selected = false,
                                onClick = { onRemoveVocabTerm(entry.term) },
                                label = { Text(chipText, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            )
                        }
                    }
                }

                // Quick Actions Row
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    FilledTonalButton(
                        onClick = {
                            vocabTermInput = ""
                            vocabMistakenInput = ""
                            vocabHintInput = ""
                            showAddTermDialog = true
                        },
                    ) {
                        Text("+ Add Term")
                    }
                    OutlinedButton(onClick = { showResetRoomConfirm = true }) {
                        Text("Reset Room")
                    }
                    if (mem.rooms.size > 1) {
                        TextButton(onClick = { onDeleteRoom(activeRoom.roomId) }) {
                            Text("Delete ${activeRoom.displayName}")
                        }
                    }
                }

                if (state.adaptiveMemoryStatus.isNotBlank()) {
                    Text(
                        text = state.adaptiveMemoryStatus,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }

        if (showCreateRoomDialog) {
            AlertDialog(
                onDismissRequest = { showCreateRoomDialog = false },
                title = { Text("Create Room Profile") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Each room keeps its own 3-band acoustic baseline and suppressed static objects while sharing global voiceprints and bilingual terms.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        OutlinedTextField(
                            value = newRoomNameInput,
                            onValueChange = { newRoomNameInput = it },
                            label = { Text("Room Name (e.g. Nursery, Office)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                },
                confirmButton = {
                    Button(
                        enabled = newRoomNameInput.trim().isNotEmpty(),
                        onClick = {
                            onCreateRoom(newRoomNameInput.trim())
                            showCreateRoomDialog = false
                        },
                    ) {
                        Text("Create Room")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showCreateRoomDialog = false }) {
                        Text("Cancel")
                    }
                },
            )
        }

        if (showAddTermDialog) {
            AlertDialog(
                onDismissRequest = { showAddTermDialog = false },
                title = { Text("Add Bilingual Term / Correction") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Saved globally across all rooms for Gold Fusion & Gemini adjudication (never sent to Whisper).",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        OutlinedTextField(
                            value = vocabTermInput,
                            onValueChange = { vocabTermInput = it },
                            label = { Text("Correct Term or Name (e.g. শামীম, Shamim)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = vocabMistakenInput,
                            onValueChange = { vocabMistakenInput = it },
                            label = { Text("Often Misheard As (optional)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = vocabHintInput,
                            onValueChange = { vocabHintInput = it },
                            label = { Text("Meaning / Note (optional)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                },
                confirmButton = {
                    Button(
                        enabled = vocabTermInput.trim().isNotEmpty(),
                        onClick = {
                            onAddVocabTerm(
                                vocabTermInput.trim(),
                                vocabMistakenInput.trim(),
                                vocabHintInput.trim(),
                            )
                            showAddTermDialog = false
                        },
                    ) {
                        Text("Save Term")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showAddTermDialog = false }) {
                        Text("Cancel")
                    }
                },
            )
        }

        if (showResetRoomConfirm) {
            AlertDialog(
                onDismissRequest = { showResetRoomConfirm = false },
                title = { Text("Reset ${activeRoom.displayName} Memory?") },
                text = {
                    Text(
                        text = "This clears only ${activeRoom.displayName}'s acoustic baseline and suppressed static objects. Other rooms, enrolled voiceprints, and global bilingual terms will be preserved.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                },
                confirmButton = {
                    Button(
                        onClick = {
                            onResetActiveRoom()
                            showResetRoomConfirm = false
                        },
                    ) {
                        Text("Reset Room")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showResetRoomConfirm = false }) {
                        Text("Cancel")
                    }
                },
            )
        }

        // Forensic Archive Sync (Galaxy A56 -> Galaxy S22 Ultra)
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Forensic Archive Sync (A56 → S22)",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "Direct phone-to-phone SHA-256 verified 60s lossless WAV sync",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    OutlinedButton(
                        onClick = onRefreshForensicSegments,
                        enabled = state.connectionStatus == ConnectionStatus.CONNECTED,
                    ) {
                        Text("Refresh")
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Auto-sync new 60s segments in background",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Switch(
                        checked = state.autoSyncForensicEnabled,
                        onCheckedChange = onAutoSyncForensicChange,
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Prune segment on A56 after SHA-256 ✓",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Switch(
                        checked = state.deleteHostAfterVerify,
                        onCheckedChange = onDeleteHostAfterVerifyChange,
                    )
                }

                if (state.forensicSyncStatus.isNotBlank()) {
                    Text(
                        text = state.forensicSyncStatus,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (state.forensicSyncStatus.contains("mismatch", ignoreCase = true) ||
                            state.forensicSyncStatus.contains("failed", ignoreCase = true)
                        ) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                    )
                }

                if (state.forensicSegments.isEmpty()) {
                    Text(
                        text = "Tap Refresh to fetch sealed 60-second WAV segments stored on Galaxy A56.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    state.forensicSegments.take(8).forEachIndexed { idx, seg ->
                        if (idx > 0) HorizontalDivider()
                        val isVerified = seg.segmentId in state.verifiedSegmentIds
                        val isDownloading = state.activeDownloadSegmentId == seg.segmentId
                        val partialBytes = state.partialSegmentBytes[seg.segmentId] ?: 0L
                        val hasPartial = !isVerified && partialBytes in 1L until seg.sizeBytes
                        val sizeMb = seg.sizeBytes.toFloat() / (1024f * 1024f)
                        val durSec = ((seg.endUtcMs - seg.startUtcMs).coerceAtLeast(0L) / 1000L)

                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "${formatLocalTime(seg.startUtcMs)} • ${durSec}s • ${String.format(Locale.US, "%.2f", sizeMb)} MB",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text(
                                        text = "${seg.segmentId} • sha256:${seg.sha256.take(10)}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (isVerified) {
                                        StatusPill(label = "Verified ✓", active = true)
                                        FilledTonalButton(onClick = { onExportForensicSegment(seg.segmentId) }) {
                                            Text("Export")
                                        }
                                    } else {
                                        FilledTonalButton(
                                            onClick = { onDownloadForensicSegment(seg.segmentId) },
                                            enabled = state.connectionStatus == ConnectionStatus.CONNECTED &&
                                                (state.activeDownloadSegmentId == null || isDownloading),
                                        ) {
                                            Text(
                                                when {
                                                    isDownloading -> "${(state.downloadProgress * 100).roundToInt()}%"
                                                    hasPartial -> "Resume"
                                                    else -> "Download"
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                            if (isDownloading) {
                                LinearProgressIndicator(
                                    progress = { state.downloadProgress.coerceIn(0f, 1f) },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(6.dp)
                                        .clip(RoundedCornerShape(3.dp)),
                                )
                            } else if (hasPartial) {
                                val pct = ((partialBytes.toFloat() / seg.sizeBytes.toFloat()) * 100f).roundToInt()
                                Text(
                                    text = "Partial saved: ${partialBytes / 1024}/${seg.sizeBytes / 1024} KB ($pct%) — tap Resume",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.secondary,
                                )
                            }
                        }
                    }
                }
            }
        }

        // Motion & Sound Chronology Card (with Filter, Hold View, Bookmarks & Markdown Export)
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Sound & Motion Chronology",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedButton(onClick = onExportReport) {
                        Text("Export .md")
                    }
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    FilterChip(
                        selected = eventFilter == null,
                        onClick = { eventFilter = null },
                        label = { Text("All (${displayedEvents.size})") },
                    )
                    listOf(
                        MonitorEventType.SOUND,
                        MonitorEventType.MOTION,
                        MonitorEventType.SPEECH,
                        MonitorEventType.BOOKMARK,
                    ).forEach { type ->
                        FilterChip(
                            selected = eventFilter == type,
                            onClick = { eventFilter = type },
                            label = { Text(type.label) },
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = bookmarkNote,
                        onValueChange = { bookmarkNote = it },
                        label = { Text("Bookmark note") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    FilledTonalButton(
                        onClick = {
                            onAddBookmark(bookmarkNote)
                            bookmarkNote = ""
                        },
                    ) {
                        Text("+ Mark")
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (holdEventsView) "View held (${state.monitorEvents.size - frozenEvents.size} new)" else "Live auto-updating list",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TextButton(
                        onClick = {
                            if (!holdEventsView) {
                                frozenEvents = state.monitorEvents
                                holdEventsView = true
                            } else {
                                holdEventsView = false
                            }
                        },
                    ) {
                        Text(if (holdEventsView) "Resume Live" else "Hold View")
                    }
                }

                if (filteredEvents.isEmpty()) {
                    Text(
                        text = "No chronology events yet. Start Ambient Mic or Motion Tracking.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    filteredEvents.take(25).forEach { ev ->
                        HorizontalDivider()
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "[${ev.type.label}] ${ev.title}",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = formatLocalTime(ev.timestampMs),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.outline,
                                )
                            }
                            Text(
                                text = ev.detail,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (ev.type == MonitorEventType.SPEECH &&
                                !ev.title.contains("Marked TV/Noise", ignoreCase = true)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End,
                                ) {
                                    TextButton(
                                        onClick = { onMarkTranscriptTvOrNoise(ev) },
                                    ) {
                                        Text(
                                            text = "Mark TV/Noise",
                                            style = MaterialTheme.typography.labelSmall,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))
    }
}

@Composable
private fun CameraTab(
    state: ViewerUiState,
    isFullscreen: Boolean,
    isLandscapeLocked: Boolean,
    onToggleFullscreen: () -> Unit,
    onToggleLandscapeLock: () -> Unit,
    onRotate: () -> Unit,
    onToggleMic: () -> Unit,
    onSetLiveCaptions: (Boolean) -> Boolean,
    onTranscribeNow: () -> Unit,
    onSaveSnapshot: () -> Unit,
    onCommand: (CommandAction, String) -> Unit,
) {
    val telemetry = state.telemetry
    val camStreaming = telemetry?.cameraStreaming == true
    val torchOn = telemetry?.flashlightOn == true
    val micLive = telemetry?.audioStreaming == true
    val motionEnabled = telemetry?.motionTrackingEnabled == true
    val motionDetected = telemetry?.motionDetected == true
    val motionScore = telemetry?.motionScore ?: 0f
    val activeLens = telemetry?.cameraLens ?: CameraLens.BACK
    val activeKey = telemetry?.activeCameraKey.orEmpty()
    val activeLabel = telemetry?.activeCameraLabel.orEmpty()
    val zoomRatio = telemetry?.cameraZoomRatio ?: 1f
    val currentQuality = telemetry?.streamQuality ?: StreamQuality.MEDIUM
    val brightnessMode = telemetry?.cameraBrightnessMode ?: CameraBrightnessMode.AUTO
    val sceneBrightnessPercent = telemetry?.sceneBrightnessPercent ?: 0
    val motionSensitivity = telemetry?.motionSensitivity ?: 60
    val rawMotionSummary = remember(telemetry?.motionSummaryEncoded) {
        MotionSceneSummary.decode(telemetry?.motionSummaryEncoded.orEmpty())
    }
    val activeRoomProfile = state.adaptiveMemory.activeRoom
    val motionSummary = remember(
        rawMotionSummary,
        activeRoomProfile.knownStaticBackground,
        activeRoomProfile.labelAliases,
    ) {
        rawMotionSummary?.let { raw ->
            val staticKeys = activeRoomProfile.knownStaticBackground
                .map { TemporalLabelTracker.normalizeSceneLabelKey(it) }
                .toSet()
            val aliases = activeRoomProfile.labelAliases
            fun filterLabels(input: List<String>): List<String> = input.mapNotNull { lbl ->
                val base = TemporalLabelTracker.stripConfidenceSuffix(lbl)
                val key = TemporalLabelTracker.normalizeSceneLabelKey(base)
                if (key.isEmpty() || key in staticKeys) null else aliases[key] ?: lbl
            }
            val filteredRegions = raw.regions.filter { r ->
                val isHuman = r.kind.equals("person", ignoreCase = true) ||
                    r.kind.equals("face", ignoreCase = true) ||
                    TemporalLabelTracker.isHumanSceneLabel(r.label)
                val key = TemporalLabelTracker.normalizeSceneLabelKey(r.label)
                isHuman || key !in staticKeys
            }
            raw.copy(
                sceneLabels = filterLabels(raw.sceneLabels),
                newSceneLabels = filterLabels(raw.newSceneLabels),
                regions = filteredRegions,
            )
        }
    }

    var showFullscreenCaptions by remember { mutableStateOf(true) }
    var showHudOverlay by remember { mutableStateOf(true) }
    var showMotionInspector by remember { mutableStateOf(true) }
    var autoStartedContinuous by remember { mutableStateOf(false) }
    var autoStartedMic by remember { mutableStateOf(false) }

    fun restoreAutoStartedCaptions() {
        if (autoStartedContinuous) {
            onSetLiveCaptions(false)
            autoStartedContinuous = false
        }
        if (autoStartedMic) {
            onCommand(CommandAction.STOP_AUDIO, "")
            autoStartedMic = false
        }
    }

    // Automatically run live AI captions while viewing camera fullscreen (if a provider is configured),
    // and cleanly restore only the controls that fullscreen itself enabled.
    LaunchedEffect(isFullscreen) {
        if (isFullscreen) {
            if (showFullscreenCaptions && state.transcriberConfig.hasAnyReadyProvider()) {
                val needContinuous = !state.continuousTranscribe
                val needMic = !micLive
                if (needContinuous || needMic) {
                    val started = onSetLiveCaptions(true)
                    if (started) {
                        if (needContinuous) autoStartedContinuous = true
                        if (needMic) autoStartedMic = true
                    }
                }
            }
        } else {
            restoreAutoStartedCaptions()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            restoreAutoStartedCaptions()
        }
    }

    val availableCameras = remember(telemetry?.availableCamerasEncoded) {
        CameraSourceInfo.decodeList(telemetry?.availableCamerasEncoded.orEmpty())
    }
    val activeCamInfo = availableCameras.firstOrNull { it.key == activeKey }
    val zoomSteps = remember(activeCamInfo) {
        buildList {
            val minZ = activeCamInfo?.minZoom ?: 1f
            val maxZ = activeCamInfo?.maxZoom ?: 1f
            if (minZ < 0.95f) add(minZ)
            add(1f)
            if (maxZ >= 2f) add(2f)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(if (isFullscreen) 0.dp else 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (!isFullscreen) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = {
                        onCommand(
                            if (camStreaming) CommandAction.STOP_CAMERA else CommandAction.START_CAMERA,
                            "",
                        )
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (camStreaming) "Stop Cam" else "Start Cam")
                }
                FilledTonalButton(
                    onClick = onToggleMic,
                ) {
                    Text(if (micLive) "Mic ON" else "Mic")
                }
                FilledTonalButton(
                    onClick = { onCommand(CommandAction.TOGGLE_FLASHLIGHT, "") },
                ) {
                    Text(if (torchOn) "Torch ON" else "Torch")
                }
            }

            // Discovered Camera2 lenses on Host (every Rear Wide / Ultra-Wide / Main / Physical / Front lens)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (availableCameras.isNotEmpty()) {
                    availableCameras.forEach { cam ->
                        FilterChip(
                            selected = activeKey == cam.key,
                            onClick = { onCommand(CommandAction.SET_CAMERA_LENS, cam.key) },
                            label = { Text(cam.label, maxLines = 1) },
                        )
                    }
                } else {
                    CameraLens.entries.forEach { lens ->
                        FilterChip(
                            selected = activeLens == lens,
                            onClick = { onCommand(CommandAction.SET_CAMERA_LENS, lens.name) },
                            label = { Text(lens.label) },
                        )
                    }
                }
            }

            // Brightness Boost + Live Scene Lighting row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CameraBrightnessMode.entries.forEach { mode ->
                    FilterChip(
                        selected = brightnessMode == mode,
                        onClick = { onCommand(CommandAction.SET_CAMERA_BRIGHTNESS, mode.name) },
                        label = { Text(mode.label, maxLines = 1) },
                    )
                }
                if (sceneBrightnessPercent > 0) {
                    val lightCond = motionSummary?.lightingCondition?.takeIf { it.isNotBlank() }
                        ?: LowLightEnhancer.classifyLighting(sceneBrightnessPercent * 2.55f)
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        shape = RoundedCornerShape(8.dp),
                    ) {
                        Text(
                            text = "$lightCond · $sceneBrightnessPercent%",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                        )
                    }
                }
            }

            // Optical Zoom + Motion + Analyzer + Rotate row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (zoomSteps.size > 1) {
                    zoomSteps.forEach { z ->
                        FilterChip(
                            selected = abs(zoomRatio - z) < 0.08f,
                            onClick = {
                                onCommand(CommandAction.SET_CAMERA_ZOOM, String.format(Locale.US, "%.2f", z))
                            },
                            label = { Text(String.format(Locale.US, "%.1fx", z)) },
                        )
                    }
                }
                FilterChip(
                    selected = motionEnabled,
                    onClick = { onCommand(CommandAction.TOGGLE_MOTION, "") },
                    label = {
                        val trackCount = motionSummary?.activeTrackCount ?: 0
                        Text(
                            when {
                                motionDetected && trackCount > 0 -> "Moving ${motionScore.roundToInt()}% ($trackCount)"
                                motionDetected -> "Moving ${motionScore.roundToInt()}%"
                                motionEnabled -> "Tracker ON"
                                else -> "Motion AI"
                            },
                        )
                    },
                )
                if (motionEnabled) {
                    FilterChip(
                        selected = showMotionInspector,
                        onClick = { showMotionInspector = !showMotionInspector },
                        label = { Text(if (showMotionInspector) "Intel ON" else "Intel") },
                    )
                }
                val activeCodecMode = telemetry?.videoCodecMode ?: VideoCodecMode.H264
                FilterChip(
                    selected = activeCodecMode == VideoCodecMode.H264,
                    onClick = {
                        val next = if (activeCodecMode == VideoCodecMode.H264) {
                            VideoCodecMode.JPEG
                        } else {
                            VideoCodecMode.H264
                        }
                        onCommand(CommandAction.SET_VIDEO_CODEC, next.name)
                    },
                    label = { Text(activeCodecMode.label) },
                )
                OutlinedButton(onClick = onRotate) {
                    Text("Rot ${state.cameraRotationDeg}°")
                }
            }

            StreamQualityAndSnapshotRow(
                currentQuality = currentQuality,
                hasFrame = state.cameraFrame != null,
                onSelectQuality = { q -> onCommand(CommandAction.SET_STREAM_QUALITY, q.name) },
                onSaveSnapshot = onSaveSnapshot,
            )
        }

        val captionsLive = showFullscreenCaptions && state.continuousTranscribe && micLive
        ZoomableStreamBox(
            frame = state.cameraFrame,
            contentDescription = "Live host camera feed",
            emptyMessage = if (camStreaming) {
                "Receiving camera frames..."
            } else {
                "Camera is off. Tap any lens chip or Start Cam above."
            },
            fps = state.cameraFps,
            frameKb = state.cameraFrameKb,
            rotationDegrees = state.cameraRotationDeg,
            isFullscreen = isFullscreen,
            isLandscapeLocked = isLandscapeLocked,
            elevateVideoForBottomDock = isFullscreen && !isLandscapeLocked && showFullscreenCaptions,
            onToggleFullscreen = onToggleFullscreen,
            onToggleLandscapeLock = onToggleLandscapeLock,
            topEndExtraControls = {
                if (motionEnabled) {
                    FullscreenOverlayPill(
                        label = if (showHudOverlay) "HUD" else "HUD Off",
                        dotColor = when {
                            !showHudOverlay -> Color.White.copy(alpha = 0.35f)
                            motionDetected -> Color(0xFFFB7185)
                            else -> Color(0xFF22D3EE)
                        },
                        onClick = { showHudOverlay = !showHudOverlay },
                    )
                }
                if (isFullscreen) {
                    FullscreenOverlayPill(
                        label = if (showFullscreenCaptions) "CC" else "CC Off",
                        dotColor = when {
                            !showFullscreenCaptions -> Color.White.copy(alpha = 0.35f)
                            state.isTranscribing -> Color(0xFF38BDF8)
                            captionsLive -> Color(0xFF4ADE80)
                            else -> Color(0xFFFBBF24)
                        },
                        onClick = {
                            if (showFullscreenCaptions) {
                                val needContinuous = !state.continuousTranscribe
                                val needMic = !micLive
                                if (needContinuous || needMic) {
                                    val started = onSetLiveCaptions(true)
                                    if (started) {
                                        if (needContinuous) autoStartedContinuous = true
                                        if (needMic) autoStartedMic = true
                                    }
                                } else {
                                    showFullscreenCaptions = false
                                    restoreAutoStartedCaptions()
                                }
                            } else {
                                showFullscreenCaptions = true
                                val needContinuous = !state.continuousTranscribe
                                val needMic = !micLive
                                if (needContinuous || needMic) {
                                    val started = onSetLiveCaptions(true)
                                    if (started) {
                                        if (needContinuous) autoStartedContinuous = true
                                        if (needMic) autoStartedMic = true
                                    }
                                }
                            }
                        },
                    )
                    if (showFullscreenCaptions && micLive && state.transcriberConfig.hasAnyReadyProvider()) {
                        FullscreenOverlayPill(
                            label = if (state.isTranscribing) "…" else "Now",
                            dotColor = null,
                            enabled = !state.isTranscribing,
                            onClick = onTranscribeNow,
                        )
                    }
                }
            },
            imageOverlayContent = {
                val frame = state.cameraFrame
                if (frame != null && motionEnabled && showHudOverlay && motionSummary != null) {
                    MotionHudCanvasOverlay(
                        frameWidth = frame.width,
                        frameHeight = frame.height,
                        summary = motionSummary,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            },
            overlayContent = {
                val showHudBadge = motionEnabled && showHudOverlay && motionSummary != null
                val showCaptionDock = isFullscreen && showFullscreenCaptions
                if (showHudBadge || showCaptionDock) {
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .then(if (isFullscreen) Modifier.navigationBarsPadding() else Modifier)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (showHudBadge) {
                            MotionHudBottomBadge(
                                summary = motionSummary,
                                motionDetected = motionDetected,
                                motionScore = motionScore,
                                modifier = Modifier.align(Alignment.Start),
                            )
                        }
                        if (showCaptionDock) {
                            FullscreenLiveCaptionOverlay(
                                state = state,
                                isLandscape = isLandscapeLocked,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        )

        if (!isFullscreen && motionEnabled && showMotionInspector) {
            MotionAnalyzerInspectorCard(
                summary = motionSummary,
                motionDetected = motionDetected,
                motionScore = motionScore,
                motionSensitivity = motionSensitivity,
                sceneBrightnessPercent = sceneBrightnessPercent,
                brightnessMode = brightnessMode,
                recentMotionEvents = remember(state.monitorEvents) {
                    state.monitorEvents
                        .asSequence()
                        .filter { it.type == MonitorEventType.MOTION }
                        .take(3)
                        .toList()
                },
                onSetSensitivity = { value ->
                    onCommand(CommandAction.SET_MOTION_SENSITIVITY, value.toString())
                },
            )
        }

        if (!isFullscreen) {
            val lensSummary = if (activeLabel.isNotBlank()) {
                "$activeLabel (${String.format(Locale.US, "%.1fx", zoomRatio)}) • "
            } else {
                ""
            }
            Text(
                text = "${lensSummary}${state.cameraCodecLabel} • ${brightnessMode.label} • Frames: ${state.cameraFrameCount} • Pinch to zoom",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ScreenTab(
    state: ViewerUiState,
    isFullscreen: Boolean,
    isLandscapeLocked: Boolean,
    onToggleFullscreen: () -> Unit,
    onToggleLandscapeLock: () -> Unit,
    onSaveSnapshot: () -> Unit,
    onCommand: (CommandAction, String) -> Unit,
) {
    val screenStreaming = state.telemetry?.screenStreaming == true
    val currentQuality = state.telemetry?.streamQuality ?: StreamQuality.MEDIUM

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(if (isFullscreen) 0.dp else 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (!isFullscreen) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StatusPill(
                    label = if (screenStreaming) "Screen Live" else "Not Sharing",
                    active = screenStreaming,
                )
                if (screenStreaming) {
                    Button(
                        onClick = { onCommand(CommandAction.STOP_SCREEN, "") },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                        ),
                    ) {
                        Text("Stop Screen Share")
                    }
                } else {
                    Button(
                        onClick = { onCommand(CommandAction.REQUEST_SCREEN_SHARE, "") },
                    ) {
                        Text("Request Screen Share")
                    }
                }
            }

            StreamQualityAndSnapshotRow(
                currentQuality = currentQuality,
                hasFrame = state.screenFrame != null,
                onSelectQuality = { q -> onCommand(CommandAction.SET_STREAM_QUALITY, q.name) },
                onSaveSnapshot = onSaveSnapshot,
            )
        }

        ZoomableStreamBox(
            frame = state.screenFrame,
            contentDescription = "Live host screen capture",
            emptyMessage = if (screenStreaming) {
                "Receiving screen frames..."
            } else {
                "Tap \"Request Screen Share\" above (or \"Share Screen\" on the Host) to approve Android screen capture."
            },
            fps = state.screenFps,
            frameKb = state.screenFrameKb,
            rotationDegrees = 0,
            isFullscreen = isFullscreen,
            isLandscapeLocked = isLandscapeLocked,
            onToggleFullscreen = onToggleFullscreen,
            onToggleLandscapeLock = onToggleLandscapeLock,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        )

        if (!isFullscreen) {
            Text(
                text = "Screen frames: ${state.screenFrameCount} • Pinch to zoom, double-tap to reset",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun StreamQualityAndSnapshotRow(
    currentQuality: StreamQuality,
    hasFrame: Boolean,
    onSelectQuality: (StreamQuality) -> Unit,
    onSaveSnapshot: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StreamQuality.entries.forEach { quality ->
                FilterChip(
                    selected = currentQuality == quality,
                    onClick = { onSelectQuality(quality) },
                    label = { Text(quality.label) },
                )
            }
        }
        OutlinedButton(
            onClick = onSaveSnapshot,
            enabled = hasFrame,
        ) {
            Text("Save")
        }
    }
}

@Composable
private fun ZoomableStreamBox(
    frame: ImageBitmap?,
    contentDescription: String,
    emptyMessage: String,
    fps: Float,
    frameKb: Int,
    rotationDegrees: Int,
    isFullscreen: Boolean,
    onToggleFullscreen: () -> Unit,
    modifier: Modifier = Modifier,
    isLandscapeLocked: Boolean = false,
    onToggleLandscapeLock: (() -> Unit)? = null,
    elevateVideoForBottomDock: Boolean = false,
    topEndExtraControls: @Composable RowScope.() -> Unit = {},
    imageOverlayContent: @Composable BoxScope.() -> Unit = {},
    overlayContent: @Composable BoxScope.() -> Unit = {},
) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var showChrome by remember { mutableStateOf(true) }

    LaunchedEffect(frame == null) {
        if (frame == null) {
            scale = 1f
            offset = Offset.Zero
        }
    }

    LaunchedEffect(isFullscreen) {
        showChrome = true
    }

    BoxWithConstraints(
        modifier = modifier
            .clip(RoundedCornerShape(if (isFullscreen) 0.dp else 12.dp))
            .background(Color.Black)
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ ->
                    val newScale = (scale * zoom).coerceIn(1f, 5f)
                    scale = newScale
                    offset = if (newScale > 1.01f) {
                        offset + pan
                    } else {
                        Offset.Zero
                    }
                }
            }
            .pointerInput(isFullscreen) {
                detectTapGestures(
                    onTap = {
                        if (isFullscreen) {
                            showChrome = !showChrome
                        }
                    },
                    onDoubleTap = {
                        if (scale > 1.05f) {
                            scale = 1f
                            offset = Offset.Zero
                        } else {
                            scale = 2.2f
                        }
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        val isPortraitViewport = maxHeight > maxWidth
        val normalizedRot = ((rotationDegrees % 360) + 360) % 360
        val isLandscapeFrame = (frame != null) &&
            (frame.width > frame.height) &&
            (normalizedRot == 0 || normalizedRot == 180)
        val shouldElevateVideo = isFullscreen &&
            elevateVideoForBottomDock &&
            isPortraitViewport &&
            isLandscapeFrame
        val videoAlignment: Alignment = if (shouldElevateVideo) {
            BiasAlignment(0f, -0.18f)
        } else {
            Alignment.Center
        }

        if (frame != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer(
                        scaleX = scale,
                        scaleY = scale,
                        rotationZ = rotationDegrees.toFloat(),
                        translationX = offset.x,
                        translationY = offset.y,
                    ),
                contentAlignment = videoAlignment,
            ) {
                val frameModifier = if (shouldElevateVideo) {
                    Modifier
                        .fillMaxWidth()
                        .aspectRatio(frame.width.toFloat() / frame.height.toFloat().coerceAtLeast(1f))
                } else {
                    Modifier.fillMaxSize()
                }
                Box(modifier = frameModifier) {
                    Image(
                        bitmap = frame,
                        contentDescription = contentDescription,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize(),
                    )
                    imageOverlayContent()
                }
            }
        } else {
            Text(
                text = emptyMessage,
                color = Color.White,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(24.dp),
            )
        }

        overlayContent()

        val topOverlayModifier = if (isFullscreen) Modifier.statusBarsPadding() else Modifier

        AnimatedVisibility(
            visible = !isFullscreen || showChrome,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = topOverlayModifier
                .align(Alignment.TopCenter)
                .fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (frame != null) {
                    val fpsText = String.format(Locale.US, "%.1f fps", fps)
                    val zoomText = if (scale > 1.05f) {
                        " • ${String.format(Locale.US, "%.1fx", scale)}"
                    } else {
                        ""
                    }
                    Surface(
                        color = DARK_GLASS_PILL_BG,
                        shape = RoundedCornerShape(50),
                        border = BorderStroke(1.dp, DARK_GLASS_PILL_BORDER),
                    ) {
                        Text(
                            text = "$fpsText • ${frameKb} KB$zoomText",
                            color = Color.White.copy(alpha = 0.94f),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        )
                    }
                } else {
                    Spacer(modifier = Modifier.size(1.dp))
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    topEndExtraControls()
                    if (isFullscreen && onToggleLandscapeLock != null) {
                        FullscreenOverlayPill(
                            label = if (isLandscapeLocked) "Port" else "Land",
                            dotColor = if (isLandscapeLocked) Color(0xFF38BDF8) else null,
                            onClick = onToggleLandscapeLock,
                        )
                    }
                    FullscreenOverlayPill(
                        label = if (isFullscreen) "Exit Full" else "Fullscreen",
                        dotColor = null,
                        onClick = onToggleFullscreen,
                    )
                }
            }
        }
    }
}

@Composable
private fun FullscreenOverlayPill(
    label: String,
    dotColor: Color?,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    Surface(
        color = DARK_GLASS_PILL_BG,
        shape = RoundedCornerShape(50),
        border = BorderStroke(1.dp, DARK_GLASS_PILL_BORDER),
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .clickable(enabled = enabled, onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (dotColor != null) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(dotColor),
                )
            }
            Text(
                text = label,
                color = if (enabled) Color.White.copy(alpha = 0.96f) else Color.White.copy(alpha = 0.48f),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

internal data class ParsedLiveCaption(
    val soundCueSummary: String = "",
    val primaryText: String = "",
    val englishSubline: String = "",
)

private val CAPTION_SOUND_PAREN_REGEX = Regex("\\(\\s*(?:sound|noise)\\s*[:=][^)]+\\)", RegexOption.IGNORE_CASE)
private val CAPTION_SOUND_SEGMENT_REGEX = Regex(
    "(?:^|\\n)\\s*(?:sound|noise)\\s*[:=]\\s*([^\\n]+)",
    RegexOption.IGNORE_CASE,
)
private val CAPTION_INLINE_SOUND_REGEX = Regex(
    "(?:sound|noise)\\s*[:=]\\s*([^(\\n.]+)",
    RegexOption.IGNORE_CASE,
)
private val CAPTION_SPEAKER_PREFIX_REGEX = Regex(
    "^\\s*(?:speaker[\\s_#-]*\\d+|live\\s+person|tv\\s*/\\s*media|person\\s*\\d*)\\s*[:\\-]\\s*",
    RegexOption.IGNORE_CASE,
)
private val CAPTION_TRAILING_TRANSLATION_REGEX = Regex("^(.*?)\\s*\\(([^()]{3,})\\)\\s*$")

internal fun parseLiveCaptionForOverlay(
    rawText: String,
    activeSpeaker: String? = null,
): ParsedLiveCaption {
    val trimmed = rawText.trim()
    if (trimmed.isEmpty()) return ParsedLiveCaption()

    val cues = LinkedHashSet<String>()
    fun recordCue(rawCue: String) {
        val cleaned = rawCue.trim().trimEnd('.', ',', ';', ')', ' ')
        if (cleaned.isNotEmpty() && cues.none { it.equals(cleaned, ignoreCase = true) }) {
            cues.add(cleaned)
        }
    }

    // Extract and strip parenthetical "(Sound: ...)" / "(Noise: ...)" echoes first
    var working = CAPTION_SOUND_PAREN_REGEX.replace(trimmed) { match ->
        val inner = match.value.removePrefix("(").removeSuffix(")")
        val colonIdx = inner.indexOfFirst { it == ':' || it == '=' }
        if (colonIdx >= 0) recordCue(inner.substring(colonIdx + 1))
        " "
    }

    // Extract dedicated "Sound: ..." / "Noise: ..." lines
    val speechLines = mutableListOf<String>()
    for (line in working.lines()) {
        val t = line.trim()
        if (t.isEmpty()) continue
        if (t.startsWith("[Acoustic environment:", ignoreCase = true)) continue
        val m = CAPTION_SOUND_SEGMENT_REGEX.matchEntire(t)
        if (m != null) {
            // Split chained inline cues like "Sound: a Sound: b"
            val inlineMatches = CAPTION_INLINE_SOUND_REGEX.findAll(t).toList()
            if (inlineMatches.isNotEmpty()) {
                inlineMatches.forEach { recordCue(it.groupValues[1]) }
            } else {
                recordCue(m.groupValues[1])
            }
        } else {
            speechLines.add(t)
        }
    }

    working = speechLines.joinToString(" ").replace(Regex("\\s{2,}"), " ").trim()

    // Strip redundant inline speaker prefix when header pill already shows the speaker
    if (!activeSpeaker.isNullOrBlank()) {
        val escapedSpeaker = Regex.escape(activeSpeaker.trim())
        val namedPrefix = Regex("^\\s*$escapedSpeaker\\s*[:\\-]\\s*", RegexOption.IGNORE_CASE)
        working = working.replaceFirst(namedPrefix, "")
    }
    working = working.replaceFirst(CAPTION_SPEAKER_PREFIX_REGEX, "").trim()

    // Separate Bengali/original primary text from trailing "(English translation)" sub-line
    var primary = working
    var englishSubline = ""
    val transMatch = CAPTION_TRAILING_TRANSLATION_REGEX.matchEntire(working)
    if (transMatch != null) {
        val before = transMatch.groupValues[1].trim()
        val inside = transMatch.groupValues[2].trim()
        val beforeHasNonLatin = before.any { ch -> ch.code in 0x0980..0x09FF || ch.code > 0x024F }
        val insideHasLatin = inside.any { ch -> ch in 'A'..'Z' || ch in 'a'..'z' }
        val insideIsSoundCue = inside.startsWith("sound:", ignoreCase = true) ||
            inside.startsWith("noise:", ignoreCase = true)
        if (before.isNotEmpty() && insideHasLatin && !insideIsSoundCue && (beforeHasNonLatin || !before.equals(inside, ignoreCase = true))) {
            primary = before
            englishSubline = inside
        }
    }

    val soundCueSummary = if (cues.isEmpty()) {
        ""
    } else {
        "Sound: ${cues.take(2).joinToString(", ")}"
    }

    return ParsedLiveCaption(
        soundCueSummary = soundCueSummary,
        primaryText = primary,
        englishSubline = englishSubline,
    )
}

@Composable
private fun FullscreenLiveCaptionOverlay(
    state: ViewerUiState,
    modifier: Modifier = Modifier,
    isLandscape: Boolean = false,
) {
    val configuration = LocalConfiguration.current
    val inLandscape = isLandscape || configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    val micLive = state.telemetry?.audioStreaming == true
    val hasProvider = state.transcriberConfig.hasAnyReadyProvider()
    val lastRes = state.lastTranscriptionResult
    val activeStructured = state.latestStructuredTranscript ?: lastRes?.structuredEvent
    val activeSpeakerName = remember(activeStructured) {
        when {
            activeStructured == null -> null
            activeStructured.sourceType == AudioSourceType.TV_MEDIA -> "TV/Media"
            activeStructured.speaker.isNotBlank() -> activeStructured.speaker
            else -> null
        }
    }
    val recentSpeech = remember(state.monitorEvents) {
        state.monitorEvents
            .asSequence()
            .filter { it.type == MonitorEventType.SPEECH && it.detail.isNotBlank() }
            .take(2)
            .toList()
            .reversed()
    }

    val dotColor = when {
        !hasProvider -> Color(0xFFF87171)
        state.isTranscribing -> Color(0xFF38BDF8)
        micLive && state.continuousTranscribe -> Color(0xFF4ADE80)
        micLive -> Color(0xFF86EFAC)
        else -> Color(0xFFFBBF24)
    }

    val liveModeLabel = when {
        !hasProvider -> "NO AI KEY"
        state.isTranscribing -> "TRANSCRIBING…"
        micLive && state.continuousTranscribe -> "LIVE CC"
        micLive -> "MIC ON"
        else -> "STARTING MIC…"
    }

    val engineTag = remember(lastRes) {
        when {
            lastRes == null -> ""
            lastRes.ok && !lastRes.isNoSpeech -> {
                if (lastRes.providerResults.size > 1) {
                    "${lastRes.modeUsed.label} ${lastRes.agreementPercent}%"
                } else {
                    lastRes.modeUsed.label
                }
            }
            !lastRes.ok && lastRes.error.isNotBlank() -> lastRes.error.take(28)
            else -> ""
        }
    }

    Box(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Surface(
            color = CAPTION_CARD_BG,
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(1.dp, CAPTION_CARD_BORDER),
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = if (inLandscape) 560.dp else 720.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                // Header Row (1 compact line): dot + LIVE CC • dBFS • speaker pill • Gold Fusion 100%
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(dotColor),
                    )
                    Text(
                        text = buildString {
                            append(liveModeLabel)
                            if (micLive) append(" • ${state.audioLevelDb.toInt()} dBFS")
                        },
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = Color.White.copy(alpha = 0.86f),
                        maxLines = 1,
                        softWrap = false,
                    )

                    if (activeSpeakerName != null) {
                        val isTv = activeStructured?.sourceType == AudioSourceType.TV_MEDIA
                        val langSuffix = activeStructured?.langMix?.takeIf { it.isNotBlank() }?.let { " • $it" }.orEmpty()
                        Surface(
                            color = if (isTv) {
                                Color(0x33FBBF24)
                            } else {
                                Color(0x3338BDF8)
                            },
                            shape = RoundedCornerShape(50),
                        ) {
                            Text(
                                text = "$activeSpeakerName$langSuffix",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                                color = if (isTv) Color(0xFFFDE68A) else Color(0xFFBAE6FD),
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                            )
                        }
                    }

                    if (engineTag.isNotBlank()) {
                        Spacer(modifier = Modifier.weight(1f))
                        Text(
                            text = engineTag,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Medium,
                            ),
                            color = Color.White.copy(alpha = 0.62f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            softWrap = false,
                        )
                    }
                }

                if (recentSpeech.isNotEmpty()) {
                    // History: at most 1 previous utterance above the latest
                    val previousEvent = if (recentSpeech.size >= 2) recentSpeech[recentSpeech.size - 2] else null
                    if (previousEvent != null) {
                        val parsedPrev = remember(previousEvent.detail, activeSpeakerName) {
                            parseLiveCaptionForOverlay(previousEvent.detail, activeSpeakerName)
                        }
                        val prevDisplay = buildString {
                            if (parsedPrev.primaryText.isNotBlank()) {
                                append(parsedPrev.primaryText)
                                if (parsedPrev.englishSubline.isNotBlank()) {
                                    append(" — ")
                                    append(parsedPrev.englishSubline)
                                }
                            } else if (parsedPrev.soundCueSummary.isNotBlank()) {
                                append(parsedPrev.soundCueSummary)
                            }
                        }
                        if (prevDisplay.isNotBlank()) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.Top,
                            ) {
                                Surface(
                                    color = Color.White.copy(alpha = 0.08f),
                                    shape = RoundedCornerShape(4.dp),
                                ) {
                                    Text(
                                        text = formatLocalTime(previousEvent.timestampMs),
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Medium,
                                        ),
                                        color = Color.White.copy(alpha = 0.55f),
                                        maxLines = 1,
                                        softWrap = false,
                                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                                    )
                                }
                                Text(
                                    text = prevDisplay,
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontSize = 12.sp,
                                        lineHeight = 16.sp,
                                    ),
                                    color = Color.White.copy(alpha = 0.55f),
                                    textAlign = TextAlign.Start,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }

                    // Latest utterance
                    val latest = recentSpeech.last()
                    AnimatedContent(
                        targetState = latest,
                        transitionSpec = { fadeIn() togetherWith fadeOut() },
                        label = "fullscreenLiveCaption",
                    ) { event ->
                        val parsed = remember(event.detail, activeSpeakerName) {
                            parseLiveCaptionForOverlay(event.detail, activeSpeakerName)
                        }
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            if (parsed.soundCueSummary.isNotBlank()) {
                                Text(
                                    text = parsed.soundCueSummary,
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Normal,
                                    ),
                                    color = Color.White.copy(alpha = 0.58f),
                                    textAlign = TextAlign.Start,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }

                            if (parsed.primaryText.isNotBlank()) {
                                Text(
                                    text = buildAnnotatedString {
                                        withStyle(
                                            SpanStyle(
                                                color = Color.White.copy(alpha = 0.52f),
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Medium,
                                            ),
                                        ) {
                                            append(formatLocalTime(event.timestampMs))
                                            append("  ")
                                        }
                                        append(parsed.primaryText)
                                    },
                                    style = MaterialTheme.typography.bodyLarge.copy(
                                        fontSize = 16.sp,
                                        lineHeight = 22.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    ),
                                    color = Color.White.copy(alpha = 0.98f),
                                    textAlign = TextAlign.Start,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }

                            if (parsed.englishSubline.isNotBlank()) {
                                Text(
                                    text = parsed.englishSubline,
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        fontSize = 13.sp,
                                        lineHeight = 18.sp,
                                        fontWeight = FontWeight.Medium,
                                    ),
                                    color = CAPTION_ENGLISH_SKY_BLUE,
                                    textAlign = TextAlign.Start,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                } else {
                    val placeholder = when {
                        !hasProvider -> "Configure a transcriber API key in the Audio tab for live captions"
                        state.isTranscribing -> "Transcribing live audio…"
                        micLive && state.continuousTranscribe -> "Listening for speech…"
                        micLive -> "Tap CC or Now to transcribe live audio"
                        else -> "Connecting host ambient microphone…"
                    }
                    Text(
                        text = placeholder,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontSize = 13.sp,
                        ),
                        color = Color.White.copy(alpha = 0.72f),
                        textAlign = TextAlign.Start,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

private val DARK_GLASS_PILL_BG = Color(0xB30B0F17)
private val DARK_GLASS_PILL_BORDER = Color.White.copy(alpha = 0.14f)
private val CAPTION_CARD_BG = Color(0xC70A0D14)
private val CAPTION_CARD_BORDER = Color.White.copy(alpha = 0.10f)
private val CAPTION_ENGLISH_SKY_BLUE = Color(0xFF93C5FD)

@Composable
private fun CommandsTab(
    state: ViewerUiState,
    onToggleMic: () -> Unit,
    onCommand: (CommandAction, String) -> Unit,
) {
    var notifText by remember { mutableStateOf("") }
    var speakText by remember { mutableStateOf("") }
    val micLive = state.telemetry?.audioStreaming == true
    val motionEnabled = state.telemetry?.motionTrackingEnabled == true

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Quick Remote Actions & Volume",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = onToggleMic,
                        colors = if (micLive) {
                            ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                        } else {
                            ButtonDefaults.buttonColors()
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(if (micLive) "Stop Mic" else "Ambient Mic")
                    }
                    FilledTonalButton(
                        onClick = { onCommand(CommandAction.TOGGLE_MOTION, "") },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(if (motionEnabled) "Motion: ON" else "Motion: OFF")
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = { onCommand(CommandAction.VOLUME_DOWN, "") },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("- Host Vol")
                    }
                    OutlinedButton(
                        onClick = { onCommand(CommandAction.VOLUME_UP, "") },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("+ Host Vol")
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilledTonalButton(
                        onClick = { onCommand(CommandAction.PING, "") },
                        modifier = Modifier.weight(1f),
                    ) {
                        val rtt = state.lastPingMs?.let { " (${it}ms)" }.orEmpty()
                        Text("Ping$rtt")
                    }
                    FilledTonalButton(
                        onClick = { onCommand(CommandAction.VIBRATE, "") },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Vibrate")
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilledTonalButton(
                        onClick = { onCommand(CommandAction.RING, "") },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Ring Alert")
                    }
                    FilledTonalButton(
                        onClick = { onCommand(CommandAction.WAKE_SCREEN, "") },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Wake Screen")
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = { onCommand(CommandAction.TOGGLE_FLASHLIGHT, "") },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            if (state.telemetry?.flashlightOn == true) "Torch: ON" else "Toggle Torch",
                        )
                    }
                    OutlinedButton(
                        onClick = { onCommand(CommandAction.REQUEST_SCREEN_SHARE, "") },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Prompt Screen")
                    }
                }
            }
        }

        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Speak Aloud on Host (TTS)",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                OutlinedTextField(
                    value = speakText,
                    onValueChange = { speakText = it },
                    label = { Text("Text to speak") },
                    placeholder = { Text("Enter message to speak on Host speaker...") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    onClick = {
                        onCommand(CommandAction.SPEAK_TEXT, speakText)
                        speakText = ""
                    },
                    enabled = speakText.isNotBlank(),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Speak on Host")
                }
            }
        }

        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Send Host Notification",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                OutlinedTextField(
                    value = notifText,
                    onValueChange = { notifText = it },
                    label = { Text("Alert message") },
                    placeholder = { Text("Enter message to show on Host...") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    onClick = {
                        onCommand(CommandAction.SHOW_NOTIFICATION, notifText)
                        notifText = ""
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Send Notification")
                }
            }
        }

        ActivityLogCard(title = "Command & Event Log", entries = state.logs)
        Spacer(modifier = Modifier.height(16.dp))
    }
}

@Composable
private fun MotionHudCanvasOverlay(
    frameWidth: Int,
    frameHeight: Int,
    summary: MotionSceneSummary,
    modifier: Modifier = Modifier,
) {
    if (frameWidth <= 0 || frameHeight <= 0 || summary.regions.isEmpty()) return
    val textMeasurer = rememberTextMeasurer()

    Canvas(modifier = modifier) {
        val fitScale = min(size.width / frameWidth.toFloat(), size.height / frameHeight.toFloat())
        val dispW = frameWidth * fitScale
        val dispH = frameHeight * fitScale
        val originX = (size.width - dispW) / 2f
        val originY = (size.height - dispH) / 2f

        val strokePx = 2.dp.toPx()
        val thinPx = 1.dp.toPx()
        val labelPadH = 5.dp.toPx()
        val labelPadV = 2.dp.toPx()

        for (region in summary.regions) {
            val left = originX + region.left.coerceIn(0f, 1f) * dispW
            val top = originY + region.top.coerceIn(0f, 1f) * dispH
            val right = originX + region.right.coerceIn(0f, 1f) * dispW
            val bottom = originY + region.bottom.coerceIn(0f, 1f) * dispH
            val boxW = (right - left).coerceAtLeast(8f)
            val boxH = (bottom - top).coerceAtLeast(8f)

            val accent = when (region.kind.lowercase(Locale.US)) {
                "face" -> Color(0xFF22D3EE)
                "person" -> Color(0xFF4ADE80)
                "object" -> Color(0xFFFBBF24)
                else -> Color(0xFFFB7185)
            }

            // Soft tinted interior + subtle frame outline
            drawRect(
                color = accent.copy(alpha = 0.11f),
                topLeft = Offset(left, top),
                size = Size(boxW, boxH),
            )
            drawRect(
                color = accent.copy(alpha = 0.42f),
                topLeft = Offset(left, top),
                size = Size(boxW, boxH),
                style = Stroke(width = thinPx),
            )

            // Crisp tactical corner brackets
            val corner = min(min(boxW, boxH) * 0.24f, 18.dp.toPx()).coerceAtLeast(6.dp.toPx())
            // Top-left
            drawLine(accent, Offset(left, top), Offset(left + corner, top), strokePx, StrokeCap.Round)
            drawLine(accent, Offset(left, top), Offset(left, top + corner), strokePx, StrokeCap.Round)
            // Top-right
            drawLine(accent, Offset(right, top), Offset(right - corner, top), strokePx, StrokeCap.Round)
            drawLine(accent, Offset(right, top), Offset(right, top + corner), strokePx, StrokeCap.Round)
            // Bottom-left
            drawLine(accent, Offset(left, bottom), Offset(left + corner, bottom), strokePx, StrokeCap.Round)
            drawLine(accent, Offset(left, bottom), Offset(left, bottom - corner), strokePx, StrokeCap.Round)
            // Bottom-right
            drawLine(accent, Offset(right, bottom), Offset(right - corner, bottom), strokePx, StrokeCap.Round)
            drawLine(accent, Offset(right, bottom), Offset(right, bottom - corner), strokePx, StrokeCap.Round)

            // Velocity vector arrow when moving
            val speedNorm = hypot(region.vx.toDouble(), region.vy.toDouble()).toFloat()
            if (speedNorm > 0.03f) {
                val cx = (left + right) * 0.5f
                val cy = (top + bottom) * 0.5f
                val dx = (region.vx * dispW * 0.45f).coerceIn(-dispW * 0.25f, dispW * 0.25f)
                val dy = (region.vy * dispH * 0.45f).coerceIn(-dispH * 0.25f, dispH * 0.25f)
                val endX = cx + dx
                val endY = cy + dy
                drawLine(accent, Offset(cx, cy), Offset(endX, endY), strokePx, StrokeCap.Round)

                val angle = atan2(dy.toDouble(), dx.toDouble())
                val headLen = 8.dp.toPx()
                val spread = 0.52
                val hx1 = endX - (headLen * cos(angle - spread)).toFloat()
                val hy1 = endY - (headLen * sin(angle - spread)).toFloat()
                val hx2 = endX - (headLen * cos(angle + spread)).toFloat()
                val hy2 = endY - (headLen * sin(angle + spread)).toFloat()
                drawLine(accent, Offset(endX, endY), Offset(hx1, hy1), strokePx, StrokeCap.Round)
                drawLine(accent, Offset(endX, endY), Offset(hx2, hy2), strokePx, StrokeCap.Round)
            }

            // Floating target tag above box
            val tagText = buildString {
                append("#").append(region.id).append(" ")
                append(region.label.ifBlank { region.kind.replaceFirstChar { it.uppercase() } })
                if (region.confidence >= 0.5f && region.kind != "motion") {
                    append(" ").append((region.confidence * 100f).roundToInt()).append("%")
                } else if (region.directionLabel.isNotBlank() && region.directionLabel != "stationary") {
                    append(" · ").append(region.directionLabel)
                }
                if (region.dwellSec >= 1f) {
                    append(" · ").append(String.format(Locale.US, "%.1fs", region.dwellSec))
                }
            }
            val measured = textMeasurer.measure(
                text = tagText,
                style = TextStyle(
                    color = Color.White,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                maxLines = 1,
            )
            val pillW = measured.size.width + labelPadH * 2f
            val pillH = measured.size.height + labelPadV * 2f
            val pillX = left.coerceIn(originX, (originX + dispW - pillW).coerceAtLeast(originX))
            val preferredY = top - pillH - 2.dp.toPx()
            val pillY = if (preferredY >= originY) {
                preferredY
            } else {
                (top + 2.dp.toPx()).coerceAtMost((originY + dispH - pillH).coerceAtLeast(originY))
            }

            drawRoundRect(
                color = Color.Black.copy(alpha = 0.72f),
                topLeft = Offset(pillX, pillY),
                size = Size(pillW, pillH),
                cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
            )
            drawRoundRect(
                color = accent.copy(alpha = 0.85f),
                topLeft = Offset(pillX, pillY),
                size = Size(pillW, pillH),
                cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
                style = Stroke(width = thinPx),
            )
            drawText(
                textLayoutResult = measured,
                topLeft = Offset(pillX + labelPadH, pillY + labelPadV),
            )
        }
    }
}

@Composable
private fun MotionHudBottomBadge(
    summary: MotionSceneSummary,
    motionDetected: Boolean,
    motionScore: Float,
    modifier: Modifier = Modifier,
) {
    val conciseLabel = remember(summary, motionDetected, motionScore) {
        when {
            summary.newSceneLabels.isNotEmpty() ->
                "NEW ${summary.newSceneLabels.take(2).joinToString(" • ")}"
            motionDetected && summary.activitySummary.isNotBlank() ->
                summary.activitySummary
            summary.sceneLabels.isNotEmpty() ->
                summary.sceneLabels.take(2).joinToString(" • ")
            summary.activitySummary.isNotBlank() ->
                summary.activitySummary
            motionDetected ->
                "Motion ${motionScore.roundToInt()}%"
            else ->
                "Scene Calm"
        }
    }

    Surface(
        color = DARK_GLASS_PILL_BG,
        shape = RoundedCornerShape(50),
        border = BorderStroke(1.dp, DARK_GLASS_PILL_BORDER),
        modifier = modifier.widthIn(max = 320.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 3x3 Spatial Zone Heatmap mini-grid
            Column(verticalArrangement = Arrangement.spacedBy(1.5.dp)) {
                for (row in 0 until 3) {
                    Row(horizontalArrangement = Arrangement.spacedBy(1.5.dp)) {
                        for (col in 0 until 3) {
                            val heat = (summary.zoneHeat.getOrNull(row * 3 + col) ?: 0).coerceIn(0, 100)
                            val cellColor = when {
                                heat >= 55 -> Color(0xFFFB7185)
                                heat >= 22 -> Color(0xFFFBBF24)
                                heat >= 6 -> Color(0xFF38BDF8)
                                else -> Color.White.copy(alpha = 0.18f)
                            }
                            Box(
                                modifier = Modifier
                                    .size(5.dp)
                                    .clip(RoundedCornerShape(1.dp))
                                    .background(cellColor),
                            )
                        }
                    }
                }
            }

            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(if (motionDetected) Color(0xFFFB7185) else Color(0xFF4ADE80)),
            )

            Text(
                text = conciseLabel,
                color = Color.White.copy(alpha = 0.94f),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun MotionAnalyzerInspectorCard(
    summary: MotionSceneSummary?,
    motionDetected: Boolean,
    motionScore: Float,
    motionSensitivity: Int,
    sceneBrightnessPercent: Int,
    brightnessMode: CameraBrightnessMode,
    recentMotionEvents: List<WireMessage.MonitorEvent>,
    onSetSensitivity: (Int) -> Unit,
) {
    ElevatedCard(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 220.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(if (motionDetected) Color(0xFFEF4444) else Color(0xFF22C55E)),
                    )
                    Text(
                        text = summary?.activitySummary?.takeIf { it.isNotBlank() }
                            ?: if (motionDetected) "Motion Active (${motionScore.roundToInt()}%)" else "AI Analyzer Watching",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf("Low" to 35, "Med" to 60, "High" to 82).forEach { (label, value) ->
                        val selected = abs(motionSensitivity - value) <= 10
                        Surface(
                            color = if (selected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            },
                            shape = RoundedCornerShape(6.dp),
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { onSetSensitivity(value) },
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (selected) {
                                    MaterialTheme.colorScheme.onPrimary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                            )
                        }
                    }
                }
            }

            // Live Kinematic & Lighting Telemetry Pills
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val lightLabel = summary?.lightingCondition?.takeIf { it.isNotBlank() }
                    ?: if (sceneBrightnessPercent > 0) {
                        LowLightEnhancer.classifyLighting(sceneBrightnessPercent * 2.55f)
                    } else {
                        brightnessMode.label
                    }
                val metrics = buildList {
                    add("Score ${String.format(Locale.US, "%.1f%%", motionScore)}")
                    if (summary != null && summary.peakScore > 0f) {
                        add("Peak ${String.format(Locale.US, "%.1f%%", summary.peakScore)}")
                    }
                    if (summary != null && summary.activeTrackCount > 0) {
                        add("Targets ${summary.activeTrackCount}")
                    }
                    if (summary != null && summary.direction.isNotBlank()) {
                        add("Dir ${summary.direction}")
                    }
                    if (summary != null && summary.speed.isNotBlank()) {
                        add("Speed ${summary.speed}")
                    }
                    if (summary != null && summary.activeZone.isNotBlank()) {
                        add("Zone ${summary.activeZone}")
                    }
                    if (summary != null && summary.boutDurationSec >= 0.5f) {
                        add("Bout ${String.format(Locale.US, "%.1fs", summary.boutDurationSec)}")
                    }
                    add(
                        if (sceneBrightnessPercent > 0) {
                            "$lightLabel $sceneBrightnessPercent%"
                        } else {
                            lightLabel
                        },
                    )
                }
                metrics.forEach { metric ->
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        shape = RoundedCornerShape(6.dp),
                    ) {
                        Text(
                            text = metric,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                        )
                    }
                }
            }

            // Active Tracked Subjects breakdown
            val regions = summary?.regions.orEmpty()
            if (regions.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    regions.take(3).forEach { r ->
                        val desc = buildString {
                            append("#").append(r.id).append(" ")
                            append(r.label.ifBlank { r.kind.replaceFirstChar { it.uppercase() } })
                            if (r.confidence >= 0.5f && r.kind != "motion") {
                                append(" (").append((r.confidence * 100f).roundToInt()).append("%)")
                            }
                            if (r.directionLabel.isNotBlank()) {
                                append(" · ").append(r.directionLabel)
                            }
                            if (r.speedLabel.isNotBlank()) {
                                append(" · ").append(r.speedLabel)
                            }
                            if (r.areaPercent >= 0.5f) {
                                append(" · ").append(String.format(Locale.US, "%.0f%% frame", r.areaPercent))
                            }
                            if (r.dwellSec >= 0.5f) {
                                append(" · ").append(String.format(Locale.US, "%.1fs", r.dwellSec))
                            }
                        }
                        Text(
                            text = desc,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            // Detected Scene Labels & Newly Appeared Objects
            val newLabels = summary?.newSceneLabels.orEmpty()
            val sceneLabels = summary?.sceneLabels.orEmpty()
            if (newLabels.isNotEmpty() || sceneLabels.isNotEmpty()) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    newLabels.forEach { tag ->
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            shape = RoundedCornerShape(6.dp),
                        ) {
                            Text(
                                text = "NEW: $tag",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                    sceneLabels.take(6).forEach { tag ->
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(6.dp),
                        ) {
                            Text(
                                text = tag,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
            }

            // Recent Motion Narrative Timeline
            if (recentMotionEvents.isNotEmpty()) {
                HorizontalDivider()
                recentMotionEvents.forEach { ev ->
                    Text(
                        text = "${formatLocalTime(ev.timestampMs)} • ${ev.title}: ${ev.detail}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
