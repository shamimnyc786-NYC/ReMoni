package com.shamim.remotemonitor.viewer.ui.screens.host

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.shamim.remotemonitor.protocol.CameraSourceInfo
import com.shamim.remotemonitor.protocol.CommandAction
import com.shamim.remotemonitor.protocol.MotionSceneSummary
import com.shamim.remotemonitor.viewer.ConnectionStatus
import com.shamim.remotemonitor.viewer.MotionHudCanvasOverlay
import com.shamim.remotemonitor.viewer.ViewerClient
import com.shamim.remotemonitor.viewer.ViewerUiState
import com.shamim.remotemonitor.viewer.ui.accessibility.rememberAccessiblePulseAlphaState
import com.shamim.remotemonitor.viewer.ui.screens.common.KonnectedBottomNavBar
import com.shamim.remotemonitor.viewer.ui.screens.common.KonnectedIcons
import com.shamim.remotemonitor.viewer.ui.screens.common.KonnectedTopBarActions
import com.shamim.remotemonitor.viewer.ui.screens.common.LiveCameraViewport
import com.shamim.remotemonitor.viewer.ui.screens.dashboard.DashboardIcons
import com.shamim.remotemonitor.viewer.ui.screens.dashboard.DashboardNavTab
import com.shamim.remotemonitor.viewer.ui.theme.KonnectedThemeTokens
import com.shamim.remotemonitor.viewer.ui.theme.MonoMdStyle
import com.shamim.remotemonitor.viewer.ui.theme.MonoSmStyle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.time.Duration.Companion.milliseconds

private data class CameraStreamZoneRow(
    val id: String,
    val title: String,
    val zoneLabel: String,
    val online: Boolean,
    val bitrateLabel: String,
    val cameraKey: String?,
    val targetAction: StreamRowTarget,
)

private enum class StreamRowTarget {
    LANDSCAPE_SPLIT_VIEW,
    WATCHDOG_TRIAGE,
    CAMERA_CONTROL_DRAWER,
    FORENSIC_RECORDINGS,
    SPEAKER_DIARIZATION,
}

@Composable
fun HostRoute(
    onSelectNavTab: (DashboardNavTab) -> Unit,
    onOpenLiveView: () -> Unit,
    onOpenLandscapeSplitView: () -> Unit,
    onOpenCameraControlDrawer: () -> Unit,
    onOpenSpeakerDiarization: () -> Unit,
    onOpenWatchdogTriage: () -> Unit,
    onOpenForensicRecordings: () -> Unit,
    onOpenTranscriptionSettings: () -> Unit,
    onOpenMotionAlerts: () -> Unit,
    onOpenHostDetails: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val client = remember(context) { ViewerClient.getInstance(context) }
    val state by client.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val uiScope = rememberCoroutineScope()
    var confirmForceLan by remember { mutableStateOf(value = false) }

    HostScreen(
        state = state,
        cameraFrameFlow = client.cameraFrameFlow,
        snackbarHostState = snackbarHostState,
        onSelectNavTab = onSelectNavTab,
        onOpenLiveView = {
            if ((state.telemetry?.cameraStreaming != true) && (state.connectionStatus == ConnectionStatus.CONNECTED)) {
                client.sendCommand(CommandAction.START_CAMERA, "")
            }
            onOpenLiveView()
        },
        onOpenLandscapeSplitView = {
            if ((state.telemetry?.cameraStreaming != true) && (state.connectionStatus == ConnectionStatus.CONNECTED)) {
                client.sendCommand(CommandAction.START_CAMERA, "")
            }
            onOpenLandscapeSplitView()
        },
        onOpenCameraControlDrawer = onOpenCameraControlDrawer,
        onOpenSpeakerDiarization = onOpenSpeakerDiarization,
        onOpenWatchdogTriage = onOpenWatchdogTriage,
        onOpenForensicRecordings = onOpenForensicRecordings,
        onOpenTranscriptionSettings = onOpenTranscriptionSettings,
        onOpenMotionAlerts = onOpenMotionAlerts,
        onOpenHostDetails = onOpenHostDetails,
        onForceLan = { confirmForceLan = true },
        onRefreshAll = {
            client.startDiscovery()
            if (state.connectionStatus == ConnectionStatus.CONNECTED) {
                client.sendCommand(CommandAction.PING, "")
                client.sendCommand(CommandAction.REQUEST_DIAGNOSTICS, "")
            }
        },
        onSelectCameraKey = { key ->
            if ((state.connectionStatus == ConnectionStatus.CONNECTED) && key.isNotBlank()) {
                client.sendCommand(CommandAction.SET_CAMERA_LENS, key)
            }
        },
        modifier = modifier,
    )
    if (confirmForceLan) {
        AlertDialog(
            onDismissRequest = { confirmForceLan = false },
            title = { Text("Force LAN?") },
            text = { Text("This can interrupt the current Tailscale connection while switching to LAN.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmForceLan = false
                        val (_, msg) = client.forceLanFailover()
                        uiScope.launch { snackbarHostState.showSnackbar(msg) }
                    },
                ) { Text("Switch") }
            },
            dismissButton = {
                TextButton(onClick = { confirmForceLan = false }) { Text("Cancel") }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HostScreen(
    state: ViewerUiState,
    snackbarHostState: SnackbarHostState,
    onSelectNavTab: (DashboardNavTab) -> Unit,
    onOpenLiveView: () -> Unit,
    onOpenLandscapeSplitView: () -> Unit,
    onOpenCameraControlDrawer: () -> Unit,
    onOpenSpeakerDiarization: () -> Unit,
    onOpenWatchdogTriage: () -> Unit,
    onOpenForensicRecordings: () -> Unit,
    onOpenTranscriptionSettings: () -> Unit,
    onOpenMotionAlerts: () -> Unit,
    onOpenHostDetails: () -> Unit,
    onForceLan: () -> Unit,
    onRefreshAll: () -> Unit,
    onSelectCameraKey: (String) -> Unit,
    modifier: Modifier = Modifier,
    cameraFrameFlow: StateFlow<ImageBitmap?>? = null,
) {
    val telemetry = state.telemetry
    val isConnected = state.connectionStatus == ConnectionStatus.CONNECTED
    val isLive = telemetry?.cameraStreaming == true
    val hostAddr = state.connectedAddress.ifBlank {
        telemetry?.ipAddress?.takeIf { it.isNotBlank() }?.let { "$it:8765" }
            ?: "Host unavailable"
    }
    val hostIpOnly = hostAddr.substringBefore(":")
    val estimatedMbps = remember(state.cameraFps, state.cameraFrameKb, isLive) {
        if (isLive && (state.cameraFps > 0.5f) && (state.cameraFrameKb > 0)) {
            val mbps = (state.cameraFrameKb * 8f * state.cameraFps) / 1000f
            String.format(Locale.US, "%.1f Mbps", mbps)
        } else if (isLive) {
            "Unavailable"
        } else {
            "Idle"
        }
    }
    val latencyLabel = state.lastPingMs?.let { "${it}ms" } ?: "--"
    val availableCameras = remember(telemetry?.availableCamerasEncoded) {
        CameraSourceInfo.decodeList(telemetry?.availableCamerasEncoded.orEmpty())
    }
    val motionSummary = remember(telemetry?.motionSummaryEncoded) {
        MotionSceneSummary.decode(telemetry?.motionSummaryEncoded.orEmpty())
    }
    val pulseAlphaState = rememberAccessiblePulseAlphaState(
        enabled = isLive || state.isReconnecting,
        label = "host_live_pulse",
    )

    var refreshSynced by remember { mutableStateOf(value = false) }
    LaunchedEffect(refreshSynced) {
        if (refreshSynced) {
            delay(1200.milliseconds)
            refreshSynced = false
        }
    }

    val isLanFallbackEngaged = (state.connectionStatus == ConnectionStatus.CONNECTED) &&
            (state.connectedAddress.isNotBlank()) &&
            (!state.connectedAddress.startsWith("100.")) &&
            (!state.connectedAddress.startsWith("localhost")) &&
            (!state.connectedAddress.startsWith("127."))

    // Failover banner visibility & real progress - only show when disconnected/reconnecting, or when LAN fallback is actually engaged.
    val failoverProgress = when {
        state.isReconnecting -> 0.72f
        state.connectionStatus == ConnectionStatus.CONNECTING -> 0.54f
        !isConnected -> 0.35f
        isLanFallbackEngaged -> 0.84f
        else -> 0.72f
    }
    val showFailoverBanner = (state.isReconnecting || !isConnected || isLanFallbackEngaged) &&
            (!hostIpOnly.startsWith("100.") || isLanFallbackEngaged)

    val streamRows = remember(availableCameras, hostAddr, estimatedMbps, isConnected, isLive, telemetry?.activeCameraKey) {
        availableCameras.asSequence()
            .filter { it.key.isNotBlank() }
            .distinctBy { it.key }
            .map { camera ->
                val active = (isConnected && isLive) && (telemetry.activeCameraKey == camera.key)
                CameraStreamZoneRow(
                    id = camera.key,
                    title = camera.label.ifBlank { "Camera ${camera.key}" },
                    zoneLabel = hostAddr,
                    online = active,
                    bitrateLabel = if (active) estimatedMbps else "Not streaming",
                    cameraKey = camera.key,
                    targetAction = StreamRowTarget.LANDSCAPE_SPLIT_VIEW,
                )
            }
            .toList()
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = KonnectedThemeTokens.colors.surfaceCanvas,
        contentColor = MaterialTheme.colorScheme.onSurface,
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.clickable(onClick = onOpenHostDetails),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(KonnectedThemeTokens.colors.navPillActive),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = DashboardIcons.Videocam,
                                contentDescription = null,
                                tint = KonnectedThemeTokens.colors.navIconActive,
                                modifier = Modifier.size(24.dp),
                            )
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                            Text(
                                text = "KonnectedMilon",
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.semantics { heading() },
                            )
                            Text(
                                text = hostAddr,
                                style = MonoSmStyle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
                actions = {
                    KonnectedTopBarActions(
                        onDiagnosticsClick = onOpenForensicRecordings,
                        onProfileClick = onOpenTranscriptionSettings,
                        alertCount = state.monitorEvents.size,
                        onAlertsClick = onOpenMotionAlerts,
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = KonnectedThemeTokens.colors.surfaceCanvas,
                    scrolledContainerColor = Color(0xFF1D1B20),
                ),
            )
        },
        bottomBar = {
            KonnectedBottomNavBar(
                selectedTab = DashboardNavTab.HOST,
                onSelectTab = onSelectNavTab,
            )
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item(key = "failover_banner") {
                AnimatedVisibility(visible = showFailoverBanner) {
                    TailscaleFailoverBanner(
                        hostIp = hostIpOnly,
                        progress = failoverProgress,
                        reconnectingNote = state.reconnectingNote,
                        isReconnecting = state.isReconnecting || !isConnected,
                        onForceLan = onForceLan,
                    )
                }
            }

            item(key = "featured_preview") {
                FeaturedLivePreviewCard(
                    state = state,
                    cameraFrameFlow = cameraFrameFlow,
                    hostAddr = hostAddr,
                    estimatedMbps = estimatedMbps,
                    latencyLabel = latencyLabel,
                    zoneCount = availableCameras.size,
                    motionSummary = motionSummary,
                    pulseAlphaState = pulseAlphaState,
                    onOpenLiveView = onOpenLiveView,
                    onOpenLandscapeSplitView = onOpenLandscapeSplitView,
                )
            }

            item(key = "active_streams_header") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "Active Camera Streams",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.semantics { heading() },
                        )
                        Surface(
                            shape = CircleShape,
                            color = Color(0xFF4A4458),
                        ) {
                            Text(
                                text = streamRows.count { it.online }.toString(),
                                style = MaterialTheme.typography.labelMedium,
                                color = Color(0xFFE8DEF8),
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                    }

                    TextButton(
                        onClick = {
                            onRefreshAll()
                            refreshSynced = true
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(
                            text = if (refreshSynced) "Synced" else "Refresh All",
                            style = MaterialTheme.typography.labelLarge,
                            color = KonnectedThemeTokens.colors.lavenderPrimary,
                        )
                        Icon(
                            imageVector = KonnectedIcons.ChevronRight,
                            contentDescription = null,
                            tint = KonnectedThemeTokens.colors.lavenderPrimary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            if (streamRows.isEmpty()) {
                item(key = "no_camera_sources") {
                    Text(
                        text = "No camera sources reported",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                }
            }

            itemsIndexed(streamRows, key = { _, item -> item.id }) { _, row ->
                CameraStreamCard(row = row) {
                    row.cameraKey?.let(onSelectCameraKey)
                    when (row.targetAction) {
                        StreamRowTarget.LANDSCAPE_SPLIT_VIEW -> onOpenLandscapeSplitView()
                        StreamRowTarget.WATCHDOG_TRIAGE -> onOpenWatchdogTriage()
                        StreamRowTarget.CAMERA_CONTROL_DRAWER -> onOpenCameraControlDrawer()
                        StreamRowTarget.FORENSIC_RECORDINGS -> onOpenForensicRecordings()
                        StreamRowTarget.SPEAKER_DIARIZATION -> onOpenSpeakerDiarization()
                    }
                }
            }
        }
    }
}

@Composable
private fun TailscaleFailoverBanner(
    hostIp: String,
    progress: Float,
    reconnectingNote: String,
    isReconnecting: Boolean,
    onForceLan: () -> Unit,
) {
    val ext = KonnectedThemeTokens.colors
    val percentInt = (progress * 100f).toInt().coerceIn(5, 100)
    val routeLine = "Tailscale ${hostIp.ifBlank { "android-device" }} -> LAN Fallback"

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                liveRegion = LiveRegionMode.Polite
            },
        shape = RoundedCornerShape(12.dp),
        color = ext.failoverBg,
        border = BorderStroke(1.dp, ext.failoverProgress.copy(alpha = 0.45f)),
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
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = KonnectedIcons.SwapHoriz,
                        contentDescription = null,
                        tint = ext.failoverText,
                        modifier = Modifier.size(22.dp),
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = if (isReconnecting) "Active Network Failover" else "Tailscale -> LAN Failover Ready",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = ext.failoverText,
                        )
                        Text(
                            text = reconnectingNote.ifBlank { routeLine },
                            style = MonoSmStyle,
                            color = ext.failoverText,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Text(
                    text = "$percentInt%",
                    style = MonoSmStyle,
                    fontWeight = FontWeight.Bold,
                    color = ext.failoverText,
                )
            }

            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(CircleShape),
                color = ext.failoverProgress,
                trackColor = ext.dockSurface.copy(alpha = 0.4f),
                strokeCap = StrokeCap.Round,
            ) {}

            Button(
                onClick = onForceLan,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = ext.tealCta,
                    contentColor = ext.onTealCta,
                ),
            ) {
                Icon(
                    imageVector = KonnectedIcons.Lan,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Force LAN",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

@Composable
private fun FeaturedLivePreviewCard(
    state: ViewerUiState,
    cameraFrameFlow: StateFlow<ImageBitmap?>?,
    hostAddr: String,
    estimatedMbps: String,
    latencyLabel: String,
    zoneCount: Int,
    motionSummary: MotionSceneSummary?,
    pulseAlphaState: State<Float>,
    onOpenLiveView: () -> Unit,
    onOpenLandscapeSplitView: () -> Unit,
) {
    val ext = KonnectedThemeTokens.colors
    val telemetry = state.telemetry
    val isLive = telemetry?.cameraStreaming == true
    val activeCam = telemetry?.activeCameraLabel?.ifBlank { null } ?: "Camera unavailable"

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = Color(0xFF1D1B20),
        border = BorderStroke(1.dp, Color(0xFF49454F)),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .background(ext.dockSurface)
                    .clickable(onClick = onOpenLandscapeSplitView),
            ) {
                LiveCameraViewport(
                    cameraFrameFlow = cameraFrameFlow,
                    fallbackFrame = state.cameraFrame,
                    contentDescription = "Live H.264 camera preview from $activeCam",
                    contentScale = ContentScale.Crop,
                    rotationDeg = state.cameraRotationDeg,
                    modifier = Modifier.fillMaxSize(),
                    overlayContent = { frameWidth, frameHeight ->
                        if (telemetry?.motionTrackingEnabled == true && motionSummary != null) {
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
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    imageVector = DashboardIcons.Videocam,
                                    contentDescription = null,
                                    tint = ext.navIconActive.copy(alpha = 0.6f),
                                    modifier = Modifier.size(36.dp),
                                )
                                Text(
                                    text = if (isLive) "Decoding H.264 stream..." else "Tap Open Live View to start stream",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = ext.captionSecondary,
                                )
                            }
                        }
                    },
                )

                // Legibility scrim
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                listOf(
                                    ext.dockSurface.copy(alpha = 0.45f),
                                    Color.Transparent,
                                    ext.dockSurface.copy(alpha = 0.85f),
                                ),
                            ),
                        ),
                )

                // Top overlay badges
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Surface(
                        shape = CircleShape,
                        color = if (isLive) ext.successContainer else ext.warningContainer,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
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
                                text = if (isLive) "LIVE · Zone 1" else "STANDBY · Zone 1",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = if (isLive) ext.onSuccessContainer else ext.onWarningContainer,
                            )
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = ext.dockSurface.copy(alpha = 0.82f),
                    ) {
                        Text(
                            text = estimatedMbps,
                            style = MonoSmStyle,
                            color = ext.captionPrimary,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }

                // Bottom title strip
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = activeCam,
                        style = MaterialTheme.typography.titleMedium,
                        color = ext.captionPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = hostAddr,
                        style = MonoSmStyle,
                        color = ext.captionSecondary,
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    HostMetricPill(
                        label = "Bitrate",
                        value = estimatedMbps,
                        valueColor = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    HostMetricPill(
                        label = "Latency",
                        value = latencyLabel,
                        valueColor = ext.success,
                        modifier = Modifier.weight(1f),
                    )
                    HostMetricPill(
                        label = "Zones",
                        value = "$zoneCount Active",
                        valueColor = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                }

                Button(
                    onClick = onOpenLiveView,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ext.lavenderPrimary,
                        contentColor = ext.onLavenderPrimary,
                    ),
                ) {
                    Icon(
                        imageVector = DashboardIcons.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Open Live View",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

@Composable
private fun HostMetricPill(
    label: String,
    value: String,
    valueColor: Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(8.dp),
        color = Color(0xFF211F26),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
            Text(
                text = value,
                style = MonoMdStyle,
                color = valueColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun CameraStreamCard(
    row: CameraStreamZoneRow,
    onClick: () -> Unit,
) {
    val ext = KonnectedThemeTokens.colors
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = Color(0xFF1D1B20),
        border = BorderStroke(
            width = 1.dp,
            color = if (row.targetAction == StreamRowTarget.WATCHDOG_TRIAGE) {
                ext.alertBorder.copy(alpha = 0.45f)
            } else {
                Color(0xFF49454F)
            },
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(ext.dockSurface),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = when (row.targetAction) {
                        StreamRowTarget.WATCHDOG_TRIAGE -> KonnectedIcons.NotificationsActive
                        StreamRowTarget.CAMERA_CONTROL_DRAWER -> DashboardIcons.Tune
                        StreamRowTarget.FORENSIC_RECORDINGS -> DashboardIcons.ReceiptLong
                        StreamRowTarget.SPEAKER_DIARIZATION -> KonnectedIcons.GraphicEq
                        StreamRowTarget.LANDSCAPE_SPLIT_VIEW -> DashboardIcons.Videocam
                    },
                    contentDescription = null,
                    tint = if (row.online) ext.navIconActive else ext.warning,
                    modifier = Modifier.size(24.dp),
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = row.title,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = if (row.online) ext.successContainer else ext.warningContainer,
                    ) {
                        Text(
                            text = if (row.online) "Online" else "Standby",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (row.online) ext.onSuccessContainer else ext.onWarningContainer,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
                Text(
                    text = row.zoneLabel,
                    style = MonoSmStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Surface(
                shape = RoundedCornerShape(8.dp),
                color = Color(0xFF2B2930),
            ) {
                Text(
                    text = row.bitrateLabel,
                    style = MonoSmStyle,
                    color = if (row.online) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
        }
    }
}
