package com.shamim.remotemonitor.viewer.ui.screens.captions

import android.content.res.Configuration
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.shamim.remotemonitor.analysis.AudioSourceType
import com.shamim.remotemonitor.family.MemberRole
import com.shamim.remotemonitor.protocol.CameraLens
import com.shamim.remotemonitor.protocol.CameraSourceInfo
import com.shamim.remotemonitor.protocol.CommandAction
import com.shamim.remotemonitor.protocol.MonitorEventType
import com.shamim.remotemonitor.protocol.MotionSceneSummary
import com.shamim.remotemonitor.protocol.TrackedRegion
import com.shamim.remotemonitor.ui.formatLocalTime
import com.shamim.remotemonitor.viewer.ConnectionStatus
import com.shamim.remotemonitor.viewer.MotionHudBottomBadge
import com.shamim.remotemonitor.viewer.MotionHudCanvasOverlay
import com.shamim.remotemonitor.viewer.ViewerClient
import com.shamim.remotemonitor.viewer.ViewerUiState
import com.shamim.remotemonitor.viewer.parseLiveCaptionForOverlay
import com.shamim.remotemonitor.viewer.ui.accessibility.rememberAccessiblePulseAlphaState
import com.shamim.remotemonitor.viewer.ui.accessibility.rememberIsLargeFontScale
import com.shamim.remotemonitor.viewer.ui.screens.camera.FaceLabelDialog
import com.shamim.remotemonitor.viewer.ui.screens.camera.enrichMotionSummaryWithFaces
import com.shamim.remotemonitor.viewer.ui.screens.common.LiveCameraViewport
import com.shamim.remotemonitor.viewer.ui.screens.dashboard.DashboardIcons
import com.shamim.remotemonitor.viewer.ui.screens.dashboard.DashboardNavTab
import com.shamim.remotemonitor.viewer.ui.screens.dashboard.HostDashboardBottomBar
import com.shamim.remotemonitor.viewer.ui.theme.BilingualCaptionPrimaryStyle
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Stitch `konnectedmilon_live_stream_bilingual_captions` implementation.
 * Zero-overlap split workstation: upper camera viewport with Motion HUD + lower
 * dedicated Bilingual Bengali/English AI Captions container with dBFS peak meter
 * and bottom thumb-accessible fast control deck.
 */
@Composable
fun LiveStreamBilingualCaptionsRoute(
    onSelectNavTab: (DashboardNavTab) -> Unit,
    onOpenFullscreenCamera: () -> Unit,
    onOpenTelemetryDetails: () -> Unit,
    onOpenAudioSettings: () -> Unit,
    onDisconnect: () -> Unit,
    modifier: Modifier = Modifier,
    onBack: () -> Unit = { onSelectNavTab(DashboardNavTab.HOST) },
    onOpenCameraDrawer: () -> Unit = {},
    onOpenSpeakerDiarization: (String) -> Unit = {},
) {
    val context = LocalContext.current
    val client = remember(context) { ViewerClient.getInstance(context) }
    val state by client.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val uiScope = rememberCoroutineScope()
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    if (isLandscape) {
        LandscapeSplitViewScreen(
            state = state,
            cameraFrameFlow = client.cameraFrameFlow,
            onBack = onBack,
            onCommand = { action, payload -> client.sendCommand(action, payload) },
            onToggleHostMic = client::toggleHostAmbientMic,
            onOpenCameraDrawer = onOpenCameraDrawer,
            onOpenSpeakerDiarization = onOpenSpeakerDiarization,
            onOpenTranscriptionSettings = onOpenAudioSettings,
            onRefreshFamily = client::refreshFamilyDirectory,
            onLabelFace = { region, existingMemberId, newName, role ->
                client.labelFaceFromVideo(
                    trackId = region.id.takeIf { it > 0 },
                    existingMemberId = existingMemberId,
                    newMemberName = newName,
                    newMemberRole = role,
                    fallbackBox = region,
                )
            },
            modifier = modifier,
        )
        return
    }

    LiveStreamBilingualCaptionsScreen(
        state = state,
        cameraFrameFlow = client.cameraFrameFlow,
        snackbarHostState = snackbarHostState,
        onSelectNavTab = onSelectNavTab,
        onOpenFullscreenCamera = {
            if (state.telemetry?.cameraStreaming != true) {
                client.sendCommand(CommandAction.START_CAMERA, "")
            }
            onOpenFullscreenCamera()
        },
        onOpenTelemetryDetails = onOpenTelemetryDetails,
        onOpenAudioSettings = onOpenAudioSettings,
        onDisconnect = onDisconnect,
        onOpenCameraDrawer = onOpenCameraDrawer,
        onOpenSpeakerDiarization = onOpenSpeakerDiarization,
        onCommand = { action, payload -> client.sendCommand(action, payload) },
        onRotateCamera = client::rotateCameraQuarterTurn,
        onToggleHostMic = client::toggleHostAmbientMic,
        onToggleSpeakerMute = { client.setAudioSpeakerMuted(!state.audioSpeakerMuted) },
        onSetLiveCaptions = client::setLiveCaptionsEnabled,
        onTranscribeNow = {
            uiScope.launch {
                val res = client.transcribeRecentAudio()
                val msg = res.second
                if (msg.isNotBlank()) {
                    snackbarHostState.showSnackbar(msg)
                }
            }
        },
        onSaveSnapshot = {
            uiScope.launch {
                val snapshotRes = client.saveSnapshot(isScreen = false)
                val msg = snapshotRes.second
                snackbarHostState.showSnackbar(msg)
            }
        },
        onRefreshFamily = client::refreshFamilyDirectory,
        onLabelFace = { region, existingMemberId, newName, role ->
            client.labelFaceFromVideo(
                trackId = region.id.takeIf { it > 0 },
                existingMemberId = existingMemberId,
                newMemberName = newName,
                newMemberRole = role,
                fallbackBox = region,
            )
        },
        onShowMessage = { msg ->
            uiScope.launch { snackbarHostState.showSnackbar(msg) }
        },
        modifier = modifier,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveStreamBilingualCaptionsScreen(
    state: ViewerUiState,
    snackbarHostState: SnackbarHostState,
    onSelectNavTab: (DashboardNavTab) -> Unit,
    onOpenFullscreenCamera: () -> Unit,
    onOpenTelemetryDetails: () -> Unit,
    onOpenAudioSettings: () -> Unit,
    onDisconnect: () -> Unit,
    onCommand: (CommandAction, String) -> Unit,
    onRotateCamera: () -> Unit,
    onToggleHostMic: () -> Unit,
    onToggleSpeakerMute: () -> Unit,
    onSetLiveCaptions: (Boolean) -> Boolean,
    onTranscribeNow: () -> Unit,
    onSaveSnapshot: () -> Unit,
    modifier: Modifier = Modifier,
    cameraFrameFlow: StateFlow<ImageBitmap?>? = null,
    onOpenCameraDrawer: () -> Unit = {},
    onOpenSpeakerDiarization: (String) -> Unit = {},
    onRefreshFamily: () -> Unit = {},
    onLabelFace: (suspend (TrackedRegion, String?, String?, MemberRole) -> Pair<Boolean, String>)? = null,
    onShowMessage: (String) -> Unit = {},
) {
    val telemetry = state.telemetry
    val camStreaming = telemetry?.cameraStreaming == true
    val torchOn = telemetry?.flashlightOn == true
    val micLive = telemetry?.audioStreaming == true
    val motionEnabled = telemetry?.motionTrackingEnabled == true
    val motionDetected = telemetry?.motionDetected == true
    val motionScore = telemetry?.motionScore ?: 0f
    val hasProvider = state.transcriberConfig.hasAnyReadyProvider()
    val captionsLive = state.continuousTranscribe && micLive
    val isConnected = state.connectionStatus == ConnectionStatus.CONNECTED

    var showMotionHud by rememberSaveable { mutableStateOf(true) }
    val pulseAlphaState = rememberAccessiblePulseAlphaState(
        enabled = camStreaming || captionsLive,
        label = "captions_live_pulse",
    )
    val isLargeFont = rememberIsLargeFontScale()
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    val rawMotionSummary = remember(telemetry?.motionSummaryEncoded) {
        MotionSceneSummary.decode(telemetry?.motionSummaryEncoded.orEmpty())
    }
    val motionSummary = remember(rawMotionSummary, state.liveFaceTracks) {
        enrichMotionSummaryWithFaces(rawMotionSummary, state.liveFaceTracks)
    }
    var pendingFaceToLabel by remember { mutableStateOf<TrackedRegion?>(null) }
    var isLabelingFace by remember { mutableStateOf(false) }
    val screenScope = rememberCoroutineScope()
    val availableCameras = remember(telemetry?.availableCamerasEncoded) {
        CameraSourceInfo.decodeList(telemetry?.availableCamerasEncoded.orEmpty())
    }
    val activeKey = telemetry?.activeCameraKey.orEmpty()
    val activeLens = telemetry?.cameraLens ?: CameraLens.BACK

    val activeStructured =
        state.latestStructuredTranscript ?: state.lastTranscriptionResult?.structuredEvent
    val activeSpeakerName = remember(activeStructured) {
        when {
            activeStructured == null -> null
            activeStructured.sourceType == AudioSourceType.TV_MEDIA -> "TV / Media"
            activeStructured.speaker.isNotBlank() -> activeStructured.speaker
            else -> null
        }
    }
    val recentSpeech = remember(state.monitorEvents) {
        state.monitorEvents
            .asSequence()
            .filter { (it.type == MonitorEventType.SPEECH) && it.detail.isNotBlank() }
            .take(8)
            .toList()
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = "Live Stream & CC",
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.semantics { heading() },
                            )
                            Surface(
                                shape = CircleShape,
                                color = if (isConnected) {
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                                } else {
                                    MaterialTheme.colorScheme.errorContainer
                                },
                            ) {
                                Text(
                                    text = if (isConnected) "AES-256" else "RECONNECTING",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (isConnected) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onErrorContainer
                                    },
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                )
                            }
                        }
                        Text(
                            text = telemetry?.deviceName?.ifBlank { state.connectedAddress }
                                ?: state.connectedAddress.ifBlank { "Host Stream" },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = onOpenAudioSettings,
                        modifier = Modifier.minimumInteractiveComponentSize(),
                    ) {
                        Icon(
                            imageVector = DashboardIcons.Tune,
                            contentDescription = "Open audio and transcriber settings",
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    IconButton(
                        onClick = onDisconnect,
                        modifier = Modifier
                            .padding(end = 4.dp)
                            .minimumInteractiveComponentSize(),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = DashboardIcons.Person,
                                contentDescription = "Disconnect host session",
                                tint = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                ),
                windowInsets = TopAppBarDefaults.windowInsets,
            )
        },
        bottomBar = {
            HostDashboardBottomBar(
                selectedTab = DashboardNavTab.TELEMETRY,
                onSelectTab = onSelectNavTab,
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            // Horizontal Tactical Telemetry & Quick Mode Pill Bar (>= 48dp interactive height)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainerLowest)
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.semantics(mergeDescendants = true) {
                        liveRegion = LiveRegionMode.Polite
                    },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .graphicsLayer { alpha = pulseAlphaState.value }
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary),
                        )
                        Text(
                            text = String.format(Locale.US, "%.1f FPS", state.cameraFps),
                            style = MaterialTheme.typography.labelMedium,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }

                FilterChip(
                    selected = torchOn,
                    onClick = { onCommand(CommandAction.TOGGLE_FLASHLIGHT, "") },
                    label = { Text(if (torchOn) "Torch: ON" else "Torch: OFF") },
                    modifier = Modifier.heightIn(min = 48.dp),
                )

                FilterChip(
                    selected = captionsLive,
                    onClick = { onSetLiveCaptions(!captionsLive) },
                    enabled = hasProvider,
                    label = { Text(if (captionsLive) "Live CC: ON" else "Live CC: OFF") },
                    modifier = Modifier.heightIn(min = 48.dp),
                )

                FilterChip(
                    selected = showMotionHud && motionEnabled,
                    onClick = {
                        if (!motionEnabled) {
                            onCommand(CommandAction.TOGGLE_MOTION, "")
                            showMotionHud = true
                        } else {
                            showMotionHud = !showMotionHud
                        }
                    },
                    label = { Text(if (showMotionHud && motionEnabled) "Motion HUD: ON" else "Motion HUD") },
                    modifier = Modifier.heightIn(min = 48.dp),
                )

                if (availableCameras.isNotEmpty()) {
                    availableCameras.take(3).forEach { cam ->
                        FilterChip(
                            selected = activeKey == cam.key,
                            onClick = { onCommand(CommandAction.SET_CAMERA_LENS, cam.key) },
                            label = { Text(cam.label) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                    }
                } else {
                    CameraLens.entries.forEach { lens ->
                        FilterChip(
                            selected = activeLens == lens,
                            onClick = { onCommand(CommandAction.SET_CAMERA_LENS, lens.name) },
                            label = { Text(lens.label) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                    }
                }

                FilterChip(
                    selected = false,
                    onClick = onRotateCamera,
                    leadingIcon = {
                        Icon(
                            imageVector = DashboardIcons.RotateRight,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                    },
                    label = { Text("Rot: ${state.cameraRotationDeg}°") },
                    modifier = Modifier.heightIn(min = 48.dp),
                )

                FilledTonalButton(
                    onClick = onOpenCameraDrawer,
                    modifier = Modifier.heightIn(min = 48.dp),
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 12.dp),
                ) {
                    Icon(
                        imageVector = DashboardIcons.Tune,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Camera Drawer")
                }

                FilledTonalButton(
                    onClick = onOpenFullscreenCamera,
                    modifier = Modifier.heightIn(min = 48.dp),
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 12.dp),
                ) {
                    Icon(
                        imageVector = DashboardIcons.Fullscreen,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Fullscreen")
                }
            }

            // Split Workstation: Upper Viewport + Lower Dedicated Bilingual Captions
            val viewportCard: @Composable (Modifier) -> Unit = { vpMod ->
                Box(
                    modifier = vpMod
                        .clip(MaterialTheme.shapes.large)
                        .background(MaterialTheme.colorScheme.surfaceContainerLowest),
                ) {
                    LiveCameraViewport(
                        cameraFrameFlow = cameraFrameFlow,
                        fallbackFrame = state.cameraFrame,
                        contentDescription = "Live host surveillance camera stream",
                        contentScale = ContentScale.Fit,
                        rotationDeg = state.cameraRotationDeg,
                        modifier = Modifier.fillMaxSize(),
                        overlayContent = { frameWidth, frameHeight ->
                            if (showMotionHud && motionSummary != null && (motionEnabled || motionSummary.regions.isNotEmpty())) {
                                MotionHudCanvasOverlay(
                                    frameWidth = frameWidth,
                                    frameHeight = frameHeight,
                                    summary = motionSummary,
                                    hostHealthTelemetry = state.hostHealthTelemetry,
                                    labelCounterRotationDegrees = -state.cameraRotationDeg.toFloat(),
                                    onRegionClick = { region ->
                                        if (region.kind.equals("face", ignoreCase = true) && onLabelFace != null) {
                                            onRefreshFamily()
                                            pendingFaceToLabel = region
                                        } else {
                                            onShowMessage("You clicked on ${region.label}")
                                        }
                                    },
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                        },
                        emptyContent = {
                            Column(
                                modifier = Modifier
                                    .align(Alignment.Center)
                                    .padding(16.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = if (camStreaming) "Receiving camera frames…" else "Camera is off",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (!camStreaming) {
                                    Button(
                                        onClick = { onCommand(CommandAction.START_CAMERA, "") },
                                        modifier = Modifier.heightIn(min = 48.dp),
                                        shape = CircleShape,
                                    ) {
                                        Text("Start Camera")
                                    }
                                }
                            }
                        },
                    )

                    Row(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .fillMaxWidth()
                            .padding(8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.84f),
                        ) {
                            Text(
                                text = "${telemetry?.deviceName?.ifBlank { "Host" } ?: "Host"} • ${state.cameraCodecLabel}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (state.cameraFrameKb > 0) {
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.84f),
                            ) {
                                Text(
                                    text = "${state.cameraFrameKb} KB/f",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                )
                            }
                        }
                    }

                    if (motionEnabled && showMotionHud && motionSummary != null) {
                        MotionHudBottomBadge(
                            hudState = state.unifiedHudState,
                            motionDetected = motionDetected,
                            motionScore = motionScore,
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .padding(8.dp),
                        )
                    }
                }
            }

            val captionsCard: @Composable (Modifier) -> Unit = { capMod ->
                Surface(
                    modifier = capMod,
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(
                        1.dp,
                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                    ),
                ) {
                    Column(modifier = Modifier.fillMaxSize()) {
                        // Audio dBFS Peak Meter & Bilingual Engine Header
                        FlowRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(MaterialTheme.colorScheme.surfaceContainer)
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            DbfsPeakMeterBar(
                                levelDb = state.audioLevelDb,
                                micLive = micLive,
                            )

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Surface(
                                    shape = CircleShape,
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                ) {
                                    Row(
                                        modifier = Modifier.padding(
                                            horizontal = 10.dp,
                                            vertical = 4.dp
                                        ),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(7.dp)
                                                .graphicsLayer { alpha = pulseAlphaState.value }
                                                .clip(CircleShape)
                                                .background(
                                                    when {
                                                        !hasProvider -> MaterialTheme.colorScheme.error
                                                        state.isTranscribing -> MaterialTheme.colorScheme.secondary
                                                        captionsLive -> MaterialTheme.colorScheme.primary
                                                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                                                    },
                                                ),
                                        )
                                        Text(
                                            text = when {
                                                !hasProvider -> "NO AI KEY"
                                                state.isTranscribing -> "TRANSCRIBING…"
                                                captionsLive -> "BENGALI CAPTIONS"
                                                else -> "CAPTIONS STANDBY"
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.semantics { heading() },
                                        )
                                    }
                                }
                                state.lastPingMs?.let { pingMs ->
                                    Surface(
                                        shape = MaterialTheme.shapes.small,
                                        color = MaterialTheme.colorScheme.surfaceContainerHighest,
                                    ) {
                                        Text(
                                            text = "${pingMs}ms",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = FontFamily.Monospace,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(
                                                horizontal = 6.dp,
                                                vertical = 4.dp
                                            ),
                                        )
                                    }
                                }
                            }
                        }

                        // Live Bilingual Transcript Stream (LiveRegionMode.Polite)
                        LazyColumn(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .semantics { liveRegion = LiveRegionMode.Polite },
                            contentPadding = PaddingValues(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (recentSpeech.isEmpty()) {
                                item(key = "captions_empty") {
                                    Surface(
                                        modifier = Modifier.fillMaxWidth(),
                                        shape = MaterialTheme.shapes.medium,
                                        color = MaterialTheme.colorScheme.surfaceContainer,
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(14.dp),
                                            verticalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Text(
                                                text = when {
                                                    !hasProvider -> "Configure a transcriber API key in Audio Settings to enable live Bengali captions."
                                                    state.isTranscribing -> "Transcribing live host audio…"
                                                    captionsLive -> "Listening for speech… Bengali captions will appear here."
                                                    else -> "Tap Live CC: ON or Transcribe Now below to start real-time Bengali captions."
                                                },
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                            if (!hasProvider) {
                                                FilledTonalButton(
                                                    onClick = onOpenAudioSettings,
                                                    modifier = Modifier.heightIn(min = 48.dp),
                                                    shape = CircleShape,
                                                ) {
                                                    Text("Configure AI Transcriber")
                                                }
                                            }
                                        }
                                    }
                                }
                            } else {
                                items(
                                    items = recentSpeech,
                                    key = { ev -> "${ev.timestampMs}_${ev.detail.hashCode()}" },
                                ) { event ->
                                    val parsed = remember(event.detail, activeSpeakerName) {
                                        parseLiveCaptionForOverlay(event.detail, activeSpeakerName)
                                    }
                                    Surface(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .semantics(mergeDescendants = true) {},
                                        shape = MaterialTheme.shapes.medium,
                                        color = MaterialTheme.colorScheme.surfaceContainer,
                                    ) {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(12.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Surface(
                                                    onClick = {
                                                        onOpenSpeakerDiarization(
                                                            activeSpeakerName
                                                                ?: event.title.ifBlank { "Speaker 1" },
                                                        )
                                                    },
                                                    shape = CircleShape,
                                                    color = com.shamim.remotemonitor.viewer.ui.theme.KonnectedThemeTokens.colors.navPillActive,
                                                ) {
                                                    Row(
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(
                                                            6.dp
                                                        ),
                                                        modifier = Modifier.padding(
                                                            horizontal = 10.dp,
                                                            vertical = 4.dp
                                                        ),
                                                    ) {
                                                        Icon(
                                                            imageVector = DashboardIcons.Mic,
                                                            contentDescription = "Reassign speaker",
                                                            tint = com.shamim.remotemonitor.viewer.ui.theme.KonnectedThemeTokens.colors.onNavPillActive,
                                                            modifier = Modifier.size(14.dp),
                                                        )
                                                        Text(
                                                            text = activeSpeakerName
                                                                ?: event.title.ifBlank { "Speaker 1" },
                                                            style = MaterialTheme.typography.labelSmall,
                                                            fontWeight = FontWeight.Bold,
                                                            color = com.shamim.remotemonitor.viewer.ui.theme.KonnectedThemeTokens.colors.onNavPillActive,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis,
                                                        )
                                                    }
                                                }
                                                Text(
                                                    text = formatLocalTime(event.timestampMs),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontFamily = FontFamily.Monospace,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }

                                            if (parsed.primaryText.isNotBlank()) {
                                                Text(
                                                    text = parsed.primaryText,
                                                    style = BilingualCaptionPrimaryStyle,
                                                    color = MaterialTheme.colorScheme.onSurface,
                                                    maxLines = if (isLargeFont) 8 else 5,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }

                                            if (parsed.soundCueSummary.isNotBlank()) {
                                                Text(
                                                    text = parsed.soundCueSummary,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // Bottom Fast Control Action Deck (>= 48dp hit targets)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(MaterialTheme.colorScheme.surfaceContainer)
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Button(
                                    onClick = onToggleHostMic,
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .semantics {
                                            role = Role.Switch
                                            stateDescription =
                                                if (micLive) "Host microphone live" else "Host microphone off"
                                        },
                                    shape = CircleShape,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = if (micLive) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.surfaceContainerHighest
                                        },
                                        contentColor = if (micLive) {
                                            MaterialTheme.colorScheme.onPrimary
                                        } else {
                                            MaterialTheme.colorScheme.onSurface
                                        },
                                    ),
                                    contentPadding = PaddingValues(horizontal = 12.dp),
                                ) {
                                    Icon(
                                        imageVector = if (micLive) DashboardIcons.Mic else DashboardIcons.MicOff,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(if (micLive) "Mic ON" else "Mic")
                                }

                                IconButton(
                                    onClick = onSaveSnapshot,
                                    enabled = state.cameraFrame != null,
                                    modifier = Modifier.minimumInteractiveComponentSize(),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(38.dp)
                                            .clip(CircleShape)
                                            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            imageVector = DashboardIcons.PhotoCamera,
                                            contentDescription = "Capture camera snapshot",
                                            tint = MaterialTheme.colorScheme.onSurface,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }

                                IconButton(
                                    onClick = onToggleSpeakerMute,
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .semantics {
                                            role = Role.Switch
                                            stateDescription =
                                                if (state.audioSpeakerMuted) "Speaker muted" else "Speaker unmuted"
                                        },
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(38.dp)
                                            .clip(CircleShape)
                                            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            imageVector = if (state.audioSpeakerMuted) {
                                                DashboardIcons.VolumeOff
                                            } else {
                                                DashboardIcons.VolumeUp
                                            },
                                            contentDescription = "Toggle speaker mute",
                                            tint = if (state.audioSpeakerMuted) {
                                                MaterialTheme.colorScheme.error
                                            } else {
                                                MaterialTheme.colorScheme.primary
                                            },
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                            }

                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (micLive && hasProvider) {
                                    FilledTonalButton(
                                        onClick = onTranscribeNow,
                                        enabled = !state.isTranscribing,
                                        modifier = Modifier.heightIn(min = 48.dp),
                                        shape = CircleShape,
                                        contentPadding = PaddingValues(horizontal = 12.dp),
                                    ) {
                                        Text(if (state.isTranscribing) "…" else "Now")
                                    }
                                }
                                FilledTonalButton(
                                    onClick = onOpenTelemetryDetails,
                                    modifier = Modifier.heightIn(min = 48.dp),
                                    shape = CircleShape,
                                    contentPadding = PaddingValues(horizontal = 12.dp),
                                ) {
                                    Text("Details", maxLines = 1)
                                }
                            }
                        }
                    }
                }
            }

            if (isLandscape) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    viewportCard(
                        Modifier
                            .weight(1.15f)
                            .fillMaxHeight(),
                    )
                    captionsCard(
                        Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                    )
                }
            } else {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    viewportCard(
                        Modifier
                            .fillMaxWidth()
                            .aspectRatio(16f / 9f),
                    )
                    captionsCard(
                        Modifier
                            .fillMaxWidth()
                            .weight(1f),
                    )
                }
            }
        }
    }

    val labelCallback = onLabelFace
    val tappedFace = pendingFaceToLabel
    if (tappedFace != null && labelCallback != null) {
        FaceLabelDialog(
            faceRegion = tappedFace,
            familyMembers = state.familyMembers,
            templateCounts = state.familyTemplateCounts,
            isSubmitting = isLabelingFace,
            onDismiss = { pendingFaceToLabel = null },
            onAssignExisting = { memberId ->
                isLabelingFace = true
                screenScope.launch {
                    val (_, msg) = labelCallback(tappedFace, memberId, null, MemberRole.PARENT)
                    isLabelingFace = false
                    pendingFaceToLabel = null
                    onShowMessage(msg)
                }
            },
            onCreateAndAssign = { newName, role ->
                isLabelingFace = true
                screenScope.launch {
                    val (_, msg) = labelCallback(tappedFace, null, newName, role)
                    isLabelingFace = false
                    pendingFaceToLabel = null
                    onShowMessage(msg)
                }
            },
        )
    }
}

@Composable
private fun DbfsPeakMeterBar(
    levelDb: Float,
    micLive: Boolean,
) {
    val clampedDb = levelDb.coerceIn(-60f, 0f)
    val normalized = if (micLive) ((clampedDb + 60f) / 60f).coerceIn(0f, 1f) else 0f
    val activeTicks = (normalized * 12f).toInt().coerceIn(0, 12)

    Column(
        modifier = Modifier.semantics(mergeDescendants = true) {
            stateDescription = if (micLive) {
                "Audio level ${clampedDb.toInt()} decibels full scale"
            } else {
                "Audio meter idle"
            }
        },
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "dBFS",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = if (micLive) String.format(Locale.US, "%.1f", clampedDb) else "--",
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            for (i in 0 until 12) {
                val baseColor = when {
                    i >= 10 -> MaterialTheme.colorScheme.error
                    i >= 8 -> MaterialTheme.colorScheme.secondary
                    else -> MaterialTheme.colorScheme.primary
                }
                Box(
                    modifier = Modifier
                        .size(width = 6.dp, height = 10.dp)
                        .clip(MaterialTheme.shapes.extraSmall)
                        .background(
                            if (i < activeTicks) baseColor else baseColor.copy(alpha = 0.20f),
                        ),
                )
            }
        }
    }
}

