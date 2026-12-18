package com.shamim.remotemonitor.viewer.ui.screens.camera

import android.content.res.Configuration
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.shamim.remotemonitor.family.MemberRole
import com.shamim.remotemonitor.protocol.CameraBrightnessMode
import com.shamim.remotemonitor.protocol.CameraLens
import com.shamim.remotemonitor.protocol.CameraSourceInfo
import com.shamim.remotemonitor.protocol.CommandAction
import com.shamim.remotemonitor.protocol.MotionSceneSummary
import com.shamim.remotemonitor.protocol.StreamQuality
import com.shamim.remotemonitor.protocol.TrackedRegion
import com.shamim.remotemonitor.protocol.VideoCodecMode
import com.shamim.remotemonitor.viewer.MotionHudCanvasOverlay
import com.shamim.remotemonitor.viewer.ViewerClient
import com.shamim.remotemonitor.viewer.ViewerUiState
import com.shamim.remotemonitor.viewer.ui.accessibility.rememberAccessiblePulseAlphaState
import com.shamim.remotemonitor.viewer.ui.accessibility.rememberIsLargeFontScale
import com.shamim.remotemonitor.viewer.ui.screens.common.LiveCameraViewport
import com.shamim.remotemonitor.viewer.ui.screens.dashboard.DashboardIcons
import com.shamim.remotemonitor.viewer.ui.screens.dashboard.DashboardNavTab
import com.shamim.remotemonitor.viewer.ui.screens.dashboard.HostDashboardBottomBar
import com.shamim.remotemonitor.viewer.ui.theme.KonnectedThemeTokens
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private enum class ZonePanelTab(val label: String) {
    TELEMETRY("Telemetry"),
    SENSORS("Sensors"),
    STREAM_STATS("Stream Stats"),
}

/**
 * Stitch `konnectedmilon_live_camera_controls` ("Zone Details") implementation.
 * Provides thumb-reachable live camera controls, snapshot capture, and segmented
 * telemetry / sensor / stream statistics panels wired directly to [ViewerClient].
 */
@Composable
fun LiveCameraControlsRoute(
    onBack: () -> Unit,
    onOpenFullscreenCamera: () -> Unit,
    onOpenBilingualCaptions: () -> Unit,
    onOpenFamilyZones: () -> Unit,
    onDisconnect: () -> Unit,
    modifier: Modifier = Modifier,
    onSelectNavTab: (DashboardNavTab) -> Unit = {},
    onOpenCameraDrawer: () -> Unit = {},
    onOpenMotionAlerts: () -> Unit = {},
) {
    val context = LocalContext.current
    val client = remember(context) { ViewerClient.getInstance(context) }
    val state by client.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val uiScope = rememberCoroutineScope()

    LiveCameraControlsScreen(
        state = state,
        cameraFrameFlow = client.cameraFrameFlow,
        snackbarHostState = snackbarHostState,
        onBack = onBack,
        onOpenFullscreenCamera = {
            if (state.telemetry?.cameraStreaming != true) {
                client.sendCommand(CommandAction.START_CAMERA, "")
            }
            onOpenFullscreenCamera()
        },
        onOpenBilingualCaptions = onOpenBilingualCaptions,
        onOpenFamilyZones = onOpenFamilyZones,
        onDisconnect = onDisconnect,
        onSelectNavTab = onSelectNavTab,
        onOpenCameraDrawer = onOpenCameraDrawer,
        onOpenMotionAlerts = onOpenMotionAlerts,
        onCommand = { action, payload -> client.sendCommand(action, payload) },
        onRotateCamera = client::rotateCameraQuarterTurn,
        onToggleMicOrMute = {
            val hostAudioOn = state.telemetry?.audioStreaming == true
            if (!hostAudioOn) {
                client.setAudioSpeakerMuted(false)
                client.toggleHostAmbientMic()
            } else {
                client.setAudioSpeakerMuted(!state.audioSpeakerMuted)
            }
        },
        onCaptureSnapshot = {
            uiScope.launch {
                val (_, msg) = client.saveSnapshot(isScreen = false)
                snackbarHostState.showSnackbar(msg)
            }
        },
        onToggleAudioRecording = {
            uiScope.launch {
                val (_, msg) = client.toggleAudioRecording()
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
fun LiveCameraControlsScreen(
    state: ViewerUiState,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
    onOpenFullscreenCamera: () -> Unit,
    onOpenBilingualCaptions: () -> Unit,
    onOpenFamilyZones: () -> Unit,
    onDisconnect: () -> Unit,
    onCommand: (CommandAction, String) -> Unit,
    onRotateCamera: () -> Unit,
    onToggleMicOrMute: () -> Unit,
    onCaptureSnapshot: () -> Unit,
    onToggleAudioRecording: () -> Unit,
    modifier: Modifier = Modifier,
    cameraFrameFlow: StateFlow<ImageBitmap?>? = null,
    onSelectNavTab: (DashboardNavTab) -> Unit = {},
    onOpenCameraDrawer: () -> Unit = {},
    onOpenMotionAlerts: () -> Unit = {},
    onRefreshFamily: () -> Unit = {},
    onLabelFace: (suspend (TrackedRegion, String?, String?, MemberRole) -> Pair<Boolean, String>)? = null,
    onShowMessage: (String) -> Unit = {},
) {
    val telemetry = state.telemetry
    val camStreaming = telemetry?.cameraStreaming == true
    val torchOn = telemetry?.flashlightOn == true
    val hostAudioOn = telemetry?.audioStreaming == true
    val audioActive = hostAudioOn && !state.audioSpeakerMuted
    val motionEnabled = telemetry?.motionTrackingEnabled == true
    val motionScore = telemetry?.motionScore ?: 0f
    val activeKey = telemetry?.activeCameraKey.orEmpty()
    val activeLens = telemetry?.cameraLens ?: CameraLens.BACK
    val activeCamLabel = telemetry?.activeCameraLabel?.ifBlank { null } ?: activeLens.label
    val zoomRatio = telemetry?.cameraZoomRatio ?: 1f
    val brightnessMode = telemetry?.cameraBrightnessMode ?: CameraBrightnessMode.AUTO
    val currentQuality = telemetry?.streamQuality ?: StreamQuality.MEDIUM
    val activeCodec = telemetry?.videoCodecMode ?: VideoCodecMode.H264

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

    var selectedPanel by rememberSaveable { mutableStateOf(ZonePanelTab.TELEMETRY) }
    val pulseAlphaState = rememberAccessiblePulseAlphaState(
        enabled = camStreaming,
        label = "zone_camera_pulse",
    )
    val isLargeFont = rememberIsLargeFontScale()
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.minimumInteractiveComponentSize(),
                    ) {
                        Icon(
                            imageVector = DashboardIcons.ArrowBack,
                            contentDescription = "Navigate back to Host Dashboard",
                            tint = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                },
                title = {
                    Text(
                        text = "Zone Details",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.semantics { heading() },
                    )
                },
                actions = {
                    IconButton(
                        onClick = onOpenFamilyZones,
                        modifier = Modifier.minimumInteractiveComponentSize(),
                    ) {
                        Icon(
                            imageVector = DashboardIcons.GridView,
                            contentDescription = "Open Family and Zone Directory",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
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
                    containerColor = MaterialTheme.colorScheme.surface,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
                windowInsets = TopAppBarDefaults.windowInsets,
            )
        },
        bottomBar = {
            val ext = KonnectedThemeTokens.colors
            Column(modifier = Modifier.fillMaxWidth()) {
                // Frosted #0D0E11 52dp circular dock (Camera Switch / Mic Talk / Snapshot / Motion Alert / Drawer)
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = ext.dockSurface.copy(alpha = 0.94f),
                    border = BorderStroke(
                        1.dp,
                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                    ),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ZoneDockCircleButton(
                            icon = DashboardIcons.FlipCamera,
                            contentDescription = "Switch camera lens",
                            active = false,
                            onClick = { onCommand(CommandAction.SWITCH_CAMERA, "") },
                        )
                        ZoneDockCircleButton(
                            icon = if (audioActive) DashboardIcons.Mic else DashboardIcons.MicOff,
                            contentDescription = "Toggle mic audio",
                            active = audioActive,
                            onClick = onToggleMicOrMute,
                        )
                        ZoneDockCircleButton(
                            icon = DashboardIcons.PhotoCamera,
                            contentDescription = "Capture snapshot",
                            active = state.cameraFrame != null,
                            onClick = onCaptureSnapshot,
                        )
                        ZoneDockCircleButton(
                            icon = DashboardIcons.NotificationsActive,
                            contentDescription = "Open Motion Alerts",
                            active = state.monitorEvents.isNotEmpty(),
                            onClick = onOpenMotionAlerts,
                        )
                        ZoneDockCircleButton(
                            icon = DashboardIcons.Tune,
                            contentDescription = "Open Camera Control Drawer",
                            active = false,
                            onClick = onOpenCameraDrawer,
                        )
                    }
                }
                HostDashboardBottomBar(
                    selectedTab = DashboardNavTab.ZONES,
                    onSelectTab = onSelectNavTab,
                )
            }
        },
    ) { innerPadding ->
        val viewportSection: @Composable (Modifier) -> Unit = { boxModifier ->
            Box(
                modifier = boxModifier
                    .clip(MaterialTheme.shapes.large)
                    .background(MaterialTheme.colorScheme.surfaceContainerLowest),
            ) {
                LiveCameraViewport(
                    cameraFrameFlow = cameraFrameFlow,
                    fallbackFrame = state.cameraFrame,
                    contentDescription = "Live host camera feed from $activeCamLabel",
                    contentScale = ContentScale.Fit,
                    rotationDeg = state.cameraRotationDeg,
                    modifier = Modifier.fillMaxSize(),
                    overlayContent = { frameWidth, frameHeight ->
                        if (motionSummary != null && (motionEnabled || motionSummary.regions.isNotEmpty())) {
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
                                        screenScope.launch {
                                            snackbarHostState.showSnackbar("You clicked on ${region.label}")
                                        }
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
                                .padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = if (camStreaming) "Receiving video frames…" else "Camera Standby",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            if (!camStreaming) {
                                FilledTonalButton(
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

                // Top HUD status badges
                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .fillMaxWidth()
                        .padding(8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceDim.copy(alpha = 0.84f),
                        modifier = Modifier.semantics(mergeDescendants = true) {
                            liveRegion = LiveRegionMode.Polite
                        },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .graphicsLayer { alpha = pulseAlphaState.value }
                                    .clip(CircleShape)
                                    .background(
                                        if (camStreaming) {
                                            MaterialTheme.colorScheme.error
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                    ),
                            )
                            Text(
                                text = if (camStreaming) {
                                    String.format(Locale.US, "LIVE • %.1f fps", state.cameraFps)
                                } else {
                                    "STANDBY"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }

                    IconButton(
                        onClick = onOpenFullscreenCamera,
                        modifier = Modifier.minimumInteractiveComponentSize(),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.surfaceDim.copy(alpha = 0.84f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = DashboardIcons.Fullscreen,
                                contentDescription = "Open fullscreen camera view",
                                tint = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }

                // Center-Right Thumb-Reachable Vertical Telemetry Action Rail (>= 48dp hitboxes)
                Surface(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .padding(end = 6.dp),
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceDim.copy(alpha = 0.84f),
                    border = BorderStroke(
                        1.dp,
                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                    ),
                ) {
                    Column(
                        modifier = Modifier.padding(vertical = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        IconButton(
                            onClick = { onCommand(CommandAction.SWITCH_CAMERA, "") },
                            modifier = Modifier.minimumInteractiveComponentSize(),
                        ) {
                            Icon(
                                imageVector = DashboardIcons.FlipCamera,
                                contentDescription = "Switch front or rear camera",
                                tint = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        IconButton(
                            onClick = { onCommand(CommandAction.TOGGLE_FLASHLIGHT, "") },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .semantics {
                                    role = Role.Switch
                                    stateDescription = if (torchOn) "Torch On" else "Torch Off"
                                },
                        ) {
                            Icon(
                                imageVector = if (torchOn) DashboardIcons.FlashlightOn else DashboardIcons.FlashlightOff,
                                contentDescription = "Toggle host torch flashlight",
                                tint = if (torchOn) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        IconButton(
                            onClick = onCaptureSnapshot,
                            enabled = state.cameraFrame != null,
                            modifier = Modifier.minimumInteractiveComponentSize(),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primary),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = DashboardIcons.PhotoCamera,
                                    contentDescription = "Capture camera snapshot to gallery",
                                    tint = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                        IconButton(
                            onClick = onToggleMicOrMute,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .semantics {
                                    role = Role.Switch
                                    stateDescription =
                                        if (audioActive) "Host audio live" else "Host audio muted"
                                },
                        ) {
                            Icon(
                                imageVector = if (audioActive) DashboardIcons.Mic else DashboardIcons.MicOff,
                                contentDescription = "Toggle host audio stream",
                                tint = if (audioActive) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.error
                                },
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
        }

        val diagnosticsPanel: @Composable (Modifier) -> Unit = { panelMod ->
            Column(
                modifier = panelMod.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Stream status pill bar
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                ) {
                    FlowRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .graphicsLayer { alpha = pulseAlphaState.value }
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primary),
                            )
                            Text(
                                text = telemetry?.deviceName?.ifBlank { "Remote Host" }
                                    ?: "Remote Host",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Surface(
                                shape = MaterialTheme.shapes.extraSmall,
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            ) {
                                Text(
                                    text = activeCamLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                        }
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        ) {
                            Text(
                                text = "${currentQuality.cameraMaxWidth}p • ${state.cameraFrameKb} KB/f",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }
                }

                // Segmented Selector Panel
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(MaterialTheme.shapes.small)
                                .background(MaterialTheme.colorScheme.surfaceContainerLowest)
                                .padding(4.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            ZonePanelTab.entries.forEach { tab ->
                                val isSelected = selectedPanel == tab
                                Surface(
                                    onClick = { selectedPanel = tab },
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .semantics {
                                            role = Role.Tab
                                            selected = isSelected
                                        },
                                    shape = MaterialTheme.shapes.small,
                                    color = if (isSelected) {
                                        MaterialTheme.colorScheme.surfaceContainerHigh
                                    } else {
                                        Color.Transparent
                                    },
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text(
                                            text = tab.label,
                                            style = MaterialTheme.typography.labelMedium,
                                            color = if (isSelected) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                            maxLines = if (isLargeFont) 2 else 1,
                                            textAlign = TextAlign.Center,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.padding(horizontal = 4.dp),
                                        )
                                    }
                                }
                            }
                        }

                        when (selectedPanel) {
                            ZonePanelTab.TELEMETRY -> {
                                // Scene Motion & Activity Tracking Grid
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = MaterialTheme.shapes.medium,
                                    color = MaterialTheme.colorScheme.surfaceContainer,
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                text = "SCENE MOTION & LIGHTING",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.onSurface,
                                                modifier = Modifier.semantics { heading() },
                                            )
                                            Text(
                                                text = if (motionEnabled) "TRACKING" else "IDLE",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontFamily = FontFamily.Monospace,
                                                color = if (motionEnabled) {
                                                    MaterialTheme.colorScheme.primary
                                                } else {
                                                    MaterialTheme.colorScheme.onSurfaceVariant
                                                },
                                            )
                                        }
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            VitalTile(
                                                label = "MOTION",
                                                value = "${motionScore.roundToInt()}%",
                                                detail = motionSummary?.activeZone?.ifBlank { "All Zones" }
                                                    ?: "Standby",
                                                progress = (motionScore / 100f).coerceIn(0f, 1f),
                                                modifier = Modifier.weight(1f),
                                            )
                                            VitalTile(
                                                label = "TRACKS",
                                                value = "${motionSummary?.activeTrackCount ?: 0}",
                                                detail = motionSummary?.direction?.ifBlank { "Steady" }
                                                    ?: "Steady",
                                                progress = ((motionSummary?.activeTrackCount
                                                    ?: 0) / 5f).coerceIn(0f, 1f),
                                                modifier = Modifier.weight(1f),
                                            )
                                            VitalTile(
                                                label = "LUMA",
                                                value = "${telemetry?.sceneBrightnessPercent ?: 0}%",
                                                detail = brightnessMode.label,
                                                progress = ((telemetry?.sceneBrightnessPercent
                                                    ?: 0) / 100f).coerceIn(0f, 1f),
                                                modifier = Modifier.weight(1f),
                                            )
                                        }
                                    }
                                }

                                // Thermal & Hardware Vital Matrix
                                val ramPct = if (telemetry != null && telemetry.ramTotalMb > 0L) {
                                    ((telemetry.ramUsedMb * 100L) / telemetry.ramTotalMb).toInt()
                                } else {
                                    0
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    VitalTile(
                                        label = "RAM USED",
                                        value = if (telemetry != null) "$ramPct%" else "--",
                                        detail = telemetry?.let { "${it.ramUsedMb} MB" } ?: "--",
                                        modifier = Modifier.weight(1f),
                                    )
                                    VitalTile(
                                        label = "BATT TEMP",
                                        value = telemetry?.let {
                                            String.format(Locale.US, "%.1f°C", it.batteryTempC)
                                        } ?: "--",
                                        detail = if ((telemetry?.batteryTempC
                                                ?: 0f) >= 40f
                                        ) "Warm" else "Nominal",
                                        modifier = Modifier.weight(1f),
                                    )
                                    VitalTile(
                                        label = "BATTERY",
                                        value = telemetry?.let { "${it.batteryPercent}%" } ?: "--",
                                        detail = if (telemetry?.isCharging == true) "Charging" else "Battery",
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }

                            ZonePanelTab.SENSORS -> {
                                Text(
                                    text = "Camera Lens & Optical Zoom",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.semantics { heading() },
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    if (availableCameras.isNotEmpty()) {
                                        availableCameras.forEach { cam ->
                                            FilterChip(
                                                selected = activeKey == cam.key,
                                                onClick = {
                                                    onCommand(
                                                        CommandAction.SET_CAMERA_LENS,
                                                        cam.key
                                                    )
                                                },
                                                label = { Text(cam.label) },
                                                modifier = Modifier.heightIn(min = 48.dp),
                                            )
                                        }
                                    } else {
                                        CameraLens.entries.forEach { lens ->
                                            FilterChip(
                                                selected = activeLens == lens,
                                                onClick = {
                                                    onCommand(
                                                        CommandAction.SET_CAMERA_LENS,
                                                        lens.name
                                                    )
                                                },
                                                label = { Text(lens.label) },
                                                modifier = Modifier.heightIn(min = 48.dp),
                                            )
                                        }
                                    }
                                }

                                Text(
                                    text = "Brightness & Night Vision",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.semantics { heading() },
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    CameraBrightnessMode.entries.forEach { mode ->
                                        FilterChip(
                                            selected = brightnessMode == mode,
                                            onClick = {
                                                onCommand(
                                                    CommandAction.SET_CAMERA_BRIGHTNESS,
                                                    mode.name
                                                )
                                            },
                                            label = { Text(mode.label) },
                                            modifier = Modifier.heightIn(min = 48.dp),
                                        )
                                    }
                                    FilterChip(
                                        selected = motionEnabled,
                                        onClick = { onCommand(CommandAction.TOGGLE_MOTION, "") },
                                        label = { Text(if (motionEnabled) "Motion AI: ON" else "Motion AI: OFF") },
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    )
                                    FilterChip(
                                        selected = false,
                                        onClick = onRotateCamera,
                                        label = { Text("Rotate ${state.cameraRotationDeg}°") },
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    )
                                }

                                val zoomSteps = listOf(1f, 2f, 3f)
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    zoomSteps.forEach { z ->
                                        FilterChip(
                                            selected = abs(zoomRatio - z) < 0.1f,
                                            onClick = {
                                                onCommand(
                                                    CommandAction.SET_CAMERA_ZOOM,
                                                    String.format(Locale.US, "%.2f", z),
                                                )
                                            },
                                            label = {
                                                Text(
                                                    String.format(
                                                        Locale.US,
                                                        "%.0fx Zoom",
                                                        z
                                                    )
                                                )
                                            },
                                            modifier = Modifier.heightIn(min = 48.dp),
                                        )
                                    }
                                }
                            }

                            ZonePanelTab.STREAM_STATS -> {
                                Text(
                                    text = "Stream Quality & Codec",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.semantics { heading() },
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    StreamQuality.entries.forEach { quality ->
                                        FilterChip(
                                            selected = currentQuality == quality,
                                            onClick = {
                                                onCommand(
                                                    CommandAction.SET_STREAM_QUALITY,
                                                    quality.name
                                                )
                                            },
                                            label = { Text("${quality.label} (${quality.cameraMaxWidth}p)") },
                                            modifier = Modifier.heightIn(min = 48.dp),
                                        )
                                    }
                                    VideoCodecMode.entries.forEach { codec ->
                                        FilterChip(
                                            selected = activeCodec == codec,
                                            onClick = {
                                                onCommand(
                                                    CommandAction.SET_VIDEO_CODEC,
                                                    codec.name
                                                )
                                            },
                                            label = { Text(codec.label) },
                                            modifier = Modifier.heightIn(min = 48.dp),
                                        )
                                    }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    VitalTile(
                                        label = "RTT",
                                        value = state.lastPingMs?.let { "${it}ms" } ?: "--",
                                        detail = state.linkHealthSummary.ifBlank { "Direct" },
                                        modifier = Modifier.weight(1f),
                                    )
                                    VitalTile(
                                        label = "FRAMES",
                                        value = state.cameraFrameCount.toString(),
                                        detail = "${state.cameraFrameKb} KB/f",
                                        modifier = Modifier.weight(1f),
                                    )
                                    VitalTile(
                                        label = "AUDIO",
                                        value = "${state.audioLevelDb.toInt()} dB",
                                        detail = if (hostAudioOn) "Live" else "Off",
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }

                        // Dual Floating Hardware Action Controls (>= 48dp height)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Button(
                                onClick = onToggleAudioRecording,
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 50.dp),
                                shape = CircleShape,
                                colors = if (state.audioRecording) {
                                    ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.error,
                                        contentColor = MaterialTheme.colorScheme.onError,
                                    )
                                } else {
                                    ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                    )
                                },
                                contentPadding = PaddingValues(
                                    horizontal = 12.dp,
                                    vertical = 10.dp
                                ),
                            ) {
                                Icon(
                                    imageVector = DashboardIcons.RecordDot,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = if (state.audioRecording) {
                                        "Stop Rec (${state.audioRecordingSec}s)"
                                    } else {
                                        "Record Audio"
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }

                            FilledTonalButton(
                                onClick = onOpenBilingualCaptions,
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 50.dp),
                                shape = CircleShape,
                                contentPadding = PaddingValues(
                                    horizontal = 12.dp,
                                    vertical = 10.dp
                                ),
                            ) {
                                Icon(
                                    imageVector = DashboardIcons.Subtitles,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "Live Captions",
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }

        if (isLandscape) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                viewportSection(
                    Modifier
                        .weight(1.25f)
                        .fillMaxHeight(),
                )
                diagnosticsPanel(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                )
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                viewportSection(
                    Modifier
                        .fillMaxWidth()
                        .aspectRatio(16f / 9f),
                )
                diagnosticsPanel(
                    Modifier
                        .fillMaxWidth()
                        .weight(1f),
                )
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
                    val res = labelCallback(tappedFace, memberId, null, MemberRole.PARENT)
                    val msg = res.second
                    isLabelingFace = false
                    pendingFaceToLabel = null
                    onShowMessage(msg)
                }
            },
            onCreateAndAssign = { newName, role ->
                isLabelingFace = true
                screenScope.launch {
                    val res = labelCallback(tappedFace, null, newName, role)
                    val msg = res.second
                    isLabelingFace = false
                    pendingFaceToLabel = null
                    onShowMessage(msg)
                }
            },
        )
    }
}

@Composable
private fun VitalTile(
    label: String,
    value: String,
    detail: String,
    modifier: Modifier = Modifier,
    progress: Float? = null,
) {
    Surface(
        modifier = modifier.semantics(mergeDescendants = true) {
            stateDescription = "$label $value, $detail"
        },
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = detail,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (progress != null) {
                Spacer(modifier = Modifier.height(2.dp))
                LinearProgressIndicator(
                    progress = { progress.coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(CircleShape),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant,
                    strokeCap = StrokeCap.Round,
                    drawStopIndicator = {},
                )
            }
        }
    }
}

@Composable
private fun ZoneDockCircleButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    val ext = KonnectedThemeTokens.colors
    Surface(
        onClick = onClick,
        modifier = Modifier.size(52.dp),
        shape = CircleShape,
        color = if (active) ext.tealCta else ext.telemetryCard,
        border = BorderStroke(
            width = 1.dp,
            color = if (active) ext.tealCta else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
        ),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (active) ext.onTealCta else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(14.dp),
        )
    }
}
