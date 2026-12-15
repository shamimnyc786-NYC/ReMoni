package com.shamim.remotemonitor.viewer.ui.screens.zones

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.shamim.remotemonitor.protocol.CameraSourceInfo
import com.shamim.remotemonitor.protocol.CommandAction
import com.shamim.remotemonitor.protocol.MotionSceneSummary
import com.shamim.remotemonitor.viewer.MotionHudCanvasOverlay
import com.shamim.remotemonitor.viewer.ViewerClient
import com.shamim.remotemonitor.viewer.ViewerUiState
import com.shamim.remotemonitor.viewer.ui.accessibility.rememberAccessiblePulseAlphaState
import com.shamim.remotemonitor.viewer.ui.screens.common.KonnectedIcons
import com.shamim.remotemonitor.viewer.ui.screens.common.KonnectedTopBarIconButton
import com.shamim.remotemonitor.viewer.ui.screens.common.LiveCameraViewport
import com.shamim.remotemonitor.viewer.ui.screens.dashboard.DashboardIcons
import com.shamim.remotemonitor.viewer.ui.theme.KonnectedThemeTokens
import com.shamim.remotemonitor.viewer.ui.theme.MonoSmStyle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.time.Duration.Companion.milliseconds

@Composable
fun ZonesRoute(
    onBack: () -> Unit,
    onOpenLiveCaptions: () -> Unit,
    onOpenCameraControlDrawer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val client = remember(context) { ViewerClient.getInstance(context) }
    val state by client.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val uiScope = rememberCoroutineScope()

    ZonesScreen(
        state = state,
        cameraFrameFlow = client.cameraFrameFlow,
        snackbarHostState = snackbarHostState,
        onBack = onBack,
        onOpenLiveCaptions = onOpenLiveCaptions,
        onOpenCameraControlDrawer = onOpenCameraControlDrawer,
        onSwitchCamera = {
            client.sendCommand(CommandAction.SWITCH_CAMERA, "")
        },
        onToggleMic = {
            val hostAudioOn = state.telemetry?.audioStreaming == true
            if (!hostAudioOn) {
                client.setAudioSpeakerMuted(muted = false)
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
        onToggleMotionAlert = {
            client.sendCommand(CommandAction.TOGGLE_MOTION, "")
        },
        onSwitchRoom = { id -> client.switchRoomProfile(id) },
        onRemoveStaticObject = { label -> client.removeIgnoredStaticObject(label) },
        modifier = modifier,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ZonesScreen(
    state: ViewerUiState,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
    onOpenLiveCaptions: () -> Unit,
    onOpenCameraControlDrawer: () -> Unit,
    onSwitchCamera: () -> Unit,
    onToggleMic: () -> Unit,
    onCaptureSnapshot: () -> Unit,
    onToggleMotionAlert: () -> Unit,
    onSwitchRoom: (String) -> Unit = {},
    onRemoveStaticObject: (String) -> Unit = {},
    modifier: Modifier = Modifier,
    cameraFrameFlow: StateFlow<ImageBitmap?>? = null,
) {
    val ext = KonnectedThemeTokens.colors
    val telemetry = state.telemetry
    val isLive = telemetry?.cameraStreaming == true
    val hostAddr = state.connectedAddress.ifBlank { "Host unavailable" }
    val bitrateText = remember(state.cameraFps, state.cameraFrameKb, isLive) {
        if (isLive && (state.cameraFps > 0.5f) && (state.cameraFrameKb > 0)) {
            String.format(
                Locale.US,
                "%.1f Mbps",
                (state.cameraFrameKb * 8f * state.cameraFps) / 1000f,
            )
        } else {
            "Bitrate unavailable"
        }
    }
    val availableCameras = remember(telemetry?.availableCamerasEncoded) {
        CameraSourceInfo.decodeList(telemetry?.availableCamerasEncoded.orEmpty())
    }
    val motionSummary = remember(telemetry?.motionSummaryEncoded) {
        MotionSceneSummary.decode(telemetry?.motionSummaryEncoded.orEmpty())
    }
    val pulseAlphaState =
        rememberAccessiblePulseAlphaState(enabled = isLive, label = "zones_live_pulse")

    var snapshotFlash by remember { mutableStateOf(value = false) }
    LaunchedEffect(snapshotFlash) {
        if (snapshotFlash) {
            delay(1200.milliseconds)
            snapshotFlash = false
        }
    }

    val totalZones = availableCameras.size
    val activeZoneName = telemetry?.activeCameraLabel?.ifBlank { null }
        ?: "Camera information unavailable"
    val micActive = (telemetry?.audioStreaming == true) && !state.audioSpeakerMuted
    val motionActive = telemetry?.motionTrackingEnabled == true

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = ext.dockSurface,
        contentColor = ext.captionPrimary,
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                navigationIcon = {
                    KonnectedTopBarIconButton(
                        icon = DashboardIcons.ArrowBack,
                        contentDescription = "Back to Host",
                        onClick = onBack,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                },
                title = {
                    Box(
                        modifier = Modifier.fillMaxWidth(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = if (isLive) ext.successContainer else ext.warningContainer,
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .graphicsLayer { alpha = pulseAlphaState.value }
                                        .clip(CircleShape)
                                        .background(if (isLive) ext.success else ext.warning),
                                )
                                Text(
                                    text = if (isLive) "LIVE" else "STANDBY",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = if (isLive) ext.onSuccessContainer else ext.onWarningContainer,
                                )
                            }
                        }
                    }
                },
                actions = {
                    Surface(
                        shape = CircleShape,
                        color = Color(0xE62B2930),
                        modifier = Modifier.padding(end = 12.dp),
                    ) {
                        Text(
                            text = bitrateText,
                            style = MonoSmStyle,
                            color = ext.captionPrimary,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = ext.dockSurface.copy(alpha = 0.9f),
                ),
            )
        },
        bottomBar = {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
                color = ext.dockSurface.copy(alpha = 0.96f),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    HorizontalDivider(thickness = 1.dp, color = Color(0x8049454F))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 12.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ZonesDockAction(
                            icon = DashboardIcons.FlipCamera,
                            label = "Camera Switch",
                            active = false,
                            alert = false,
                            onClick = onSwitchCamera,
                            modifier = Modifier.weight(1f),
                        )
                        ZonesDockAction(
                            icon = if (micActive) DashboardIcons.Mic else DashboardIcons.MicOff,
                            label = "Mic Talk",
                            active = micActive,
                            alert = false,
                            onClick = onToggleMic,
                            modifier = Modifier.weight(1f),
                        )
                        ZonesDockAction(
                            icon = DashboardIcons.PhotoCamera,
                            label = if (snapshotFlash) "Saved" else "Snapshot",
                            active = snapshotFlash,
                            alert = false,
                            onClick = {
                                snapshotFlash = true
                                onCaptureSnapshot()
                            },
                            modifier = Modifier.weight(1f),
                        )
                        ZonesDockAction(
                            icon = KonnectedIcons.NotificationsActive,
                            label = "Motion Alert",
                            active = false,
                            alert = motionActive,
                            onClick = onToggleMotionAlert,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // 4:3 Live Viewport
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(4f / 3f)
                    .background(Color.Black),
            ) {
                LiveCameraViewport(
                    cameraFrameFlow = cameraFrameFlow,
                    fallbackFrame = state.cameraFrame,
                    contentDescription = "Zone live feed",
                    contentScale = ContentScale.Crop,
                    rotationDeg = state.cameraRotationDeg,
                    modifier = Modifier.fillMaxSize(),
                    overlayContent = { frameWidth, frameHeight ->
                        if (motionActive && (motionSummary != null)) {
                            MotionHudCanvasOverlay(
                                frameWidth = frameWidth,
                                frameHeight = frameHeight,
                                summary = motionSummary,
                                labelCounterRotationDegrees = -state.cameraRotationDeg.toFloat(),
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    },
                    emptyContent = {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = DashboardIcons.Videocam,
                                contentDescription = null,
                                tint = ext.navIconActive.copy(alpha = 0.5f),
                                modifier = Modifier.size(48.dp),
                            )
                        }
                    },
                )

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Transparent, Color.Transparent, ext.dockSurface),
                            ),
                        ),
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.BottomCenter)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = ext.navPillActive,
                        ) {
                            Text(
                                text = if (totalZones > 0) "$totalZones cameras available" else "Cameras unavailable",
                                style = MaterialTheme.typography.labelMedium,
                                color = ext.navIconActive,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            )
                        }
                        Text(
                            text = hostAddr,
                            style = MonoSmStyle,
                            color = ext.captionSecondary,
                        )
                    }

                    Surface(
                        onClick = onOpenLiveCaptions,
                        shape = CircleShape,
                        color = ext.dockSurface.copy(alpha = 0.9f),
                        border = BorderStroke(1.dp, ext.navPillActive),
                        modifier = Modifier.heightIn(min = 36.dp),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = DashboardIcons.Subtitles,
                                contentDescription = null,
                                tint = ext.navIconActive,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = "Captions",
                                style = MaterialTheme.typography.labelMedium,
                                color = ext.navIconActive,
                            )
                        }
                    }
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = activeZoneName,
                        style = MaterialTheme.typography.headlineSmall,
                        color = ext.captionPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f)
                            .semantics { heading() },
                    )
                    Surface(
                        onClick = onOpenCameraControlDrawer,
                        shape = CircleShape,
                        color = Color(0xFF2B2930),
                        border = BorderStroke(1.dp, Color(0xFF49454F)),
                        modifier = Modifier.heightIn(min = 40.dp),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = DashboardIcons.Tune,
                                contentDescription = null,
                                tint = ext.tealCta,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = "Camera2 ISP",
                                style = MaterialTheme.typography.labelMedium,
                                color = ext.captionPrimary,
                            )
                        }
                    }
                }

                // Adaptive Room Memory & Suppressed Objects Section
                AdaptiveMemoryRoomSection(
                    state = state,
                    onSwitchRoom = onSwitchRoom,
                    onRemoveStaticObject = onRemoveStaticObject,
                )

                Spacer(modifier = Modifier.height(12.dp))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AdaptiveMemoryRoomSection(
    state: ViewerUiState,
    onSwitchRoom: (String) -> Unit,
    onRemoveStaticObject: (String) -> Unit,
) {
    val mem = state.adaptiveMemory
    val activeRoom = mem.activeRoom
    var showAllStatic by remember { mutableStateOf(false) }

    androidx.compose.material3.ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "Adaptive Room Memory & Suppressed Objects",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )

            // Room Profile Switcher
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                mem.rooms.forEach { room ->
                    val selected = room.roomId == mem.activeRoomId
                    androidx.compose.material3.FilterChip(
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
            }

            // Suppressed Static Background Objects Chips
            val staticObjects = activeRoom.knownStaticBackground
            if (staticObjects.isNotEmpty()) {
                Text(
                    text = "${activeRoom.displayName} Suppressed Static Objects (${staticObjects.size})",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val displayedObjects = if (showAllStatic || staticObjects.size <= 8) staticObjects else staticObjects.take(8)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    displayedObjects.forEach { obj ->
                        androidx.compose.material3.FilterChip(
                            selected = true,
                            onClick = { onRemoveStaticObject(obj) },
                            label = { Text("$obj ×", maxLines = 1) },
                        )
                    }
                    if (staticObjects.size > 8) {
                        androidx.compose.material3.FilterChip(
                            selected = showAllStatic,
                            onClick = { showAllStatic = !showAllStatic },
                            label = { Text(if (showAllStatic) "Show Less" else "Show All (${staticObjects.size})") },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ZonesDockAction(
    icon: ImageVector,
    label: String,
    active: Boolean,
    alert: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val ext = KonnectedThemeTokens.colors
    val containerColor = when {
        alert -> Color(0xFF8C1D18)
        active -> ext.navPillActive
        else -> Color(0xFF2B2930)
    }
    val iconColor = when {
        alert -> Color(0xFFF9DEDC)
        active -> ext.navIconActive
        else -> ext.captionPrimary
    }
    val borderColor = when {
        alert -> ext.alertBorder.copy(alpha = 0.5f)
        active -> ext.navIconActive.copy(alpha = 0.45f)
        else -> Color(0xFF49454F)
    }

    Column(
        modifier = modifier.clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Surface(
            modifier = Modifier.size(52.dp),
            shape = CircleShape,
            color = containerColor,
            border = BorderStroke(1.dp, borderColor),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = icon,
                    contentDescription = label,
                    tint = iconColor,
                    modifier = Modifier.size(24.dp),
                )
            }
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = if (active || alert) ext.captionPrimary else ext.captionSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
