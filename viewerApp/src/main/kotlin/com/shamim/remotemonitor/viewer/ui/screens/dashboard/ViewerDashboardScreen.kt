package com.shamim.remotemonitor.viewer.ui.screens.dashboard

import android.content.res.Configuration
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarDefaults
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.shamim.remotemonitor.protocol.CameraBrightnessMode
import com.shamim.remotemonitor.protocol.CommandAction
import com.shamim.remotemonitor.protocol.MonitorEventType
import com.shamim.remotemonitor.ui.formatLocalTime
import com.shamim.remotemonitor.viewer.ConnectionStatus
import com.shamim.remotemonitor.viewer.ViewerClient
import com.shamim.remotemonitor.viewer.ViewerUiState
import com.shamim.remotemonitor.viewer.ui.accessibility.rememberAccessiblePulseAlphaState
import com.shamim.remotemonitor.viewer.ui.accessibility.rememberIsLargeFontScale
import com.shamim.remotemonitor.viewer.ui.screens.common.LiveCameraViewport
import com.shamim.remotemonitor.viewer.ui.theme.KonnectedTheme
import com.shamim.remotemonitor.viewer.ui.theme.KonnectedThemeTokens
import com.shamim.remotemonitor.viewer.ui.theme.MonoSmStyle
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.Locale

enum class DashboardConnectionBadge(val label: String) {
    CONNECTED("CONNECTED"),
    RECONNECTING("RECONNECTING"),
    DISCONNECTED("DISCONNECTED"),
}

enum class DashboardEventSeverity {
    POSITIVE,
    SENSOR,
    SECURITY,
    NEUTRAL,
    ALERT,
}

enum class DashboardEventFilter(val label: String) {
    ALL("Filter"),
    ALERTS("Alerts"),
    SYSTEM("System"),
}

enum class DashboardNavTab(val label: String) {
    HOST("Hub"),
    MONITOR("Live"),
    ACTIVITY("Activity"),
    SETTINGS("Settings");

    companion object {
        val TELEMETRY get() = ACTIVITY
        val ZONES get() = MONITOR
        val DEVICES get() = HOST
    }
}

@Immutable
data class DashboardEventItem(
    val id: String,
    val timeLabel: String,
    val categoryLabel: String,
    val message: String,
    val severity: DashboardEventSeverity,
)

@Immutable
data class ViewerDashboardUiState(
    val title: String = "Host Dashboard",
    val hostDeviceName: String = "No Host Connected",
    val hostAddress: String = "--",
    val realTimeTransportState: String = "Offline",
    val activePeerIp: String = "",
    val lastDisconnectReason: String = "",
    val connectionBadge: DashboardConnectionBadge = DashboardConnectionBadge.DISCONNECTED,
    val transportBadge: String = "Standby",
    val batteryPercent: Int? = null,
    val batteryDetail: String = "Waiting for telemetry",
    val latencyMs: Long? = null,
    val latencyDetail: String = "Awaiting ping",
    val latencyBars: List<Float> = listOf(0.55f, 0.35f, 0.85f, 0.45f, 0.65f),
    val networkTitle: String = "Network",
    val networkPrimaryValue: String = "--",
    val networkUnit: String = "",
    val networkDetail: String = "No link info",
    val networkSignalFraction: Float = 0f,
    val uptimeFormatted: String = "--:--:--",
    val frameCountLabel: String = "0 frames",
    val droppedFramesLabel: String = "Monitoring",
    val cameraFrame: ImageBitmap? = null,
    val isLiveStreaming: Boolean = false,
    val liveBadgeLabel: String = "STANDBY",
    val streamCodecBadge: String = "H.264 HW",
    val activeCameraLabel: String = "Primary Camera",
    val cameraSensorReadout: String = "1.0x",
    val torchOn: Boolean = false,
    val audioFeedActive: Boolean = false,
    val audioFeedStatusLabel: String = "Muted",
    val nightVisionMode: CameraBrightnessMode = CameraBrightnessMode.AUTO,
    val events: List<DashboardEventItem> = emptyList(),
    val activeEventFilter: DashboardEventFilter = DashboardEventFilter.ALL,
    val selectedNavTab: DashboardNavTab = DashboardNavTab.HOST,
    val showFailoverBanner: Boolean = false,
    val failoverBannerTitle: String = "Tailscale Connection Active",
    val failoverBannerSubtitle: String = "Secure TCP connection on Port 8765",
    val failoverProgress: Float = 0.65f,
    val alertCount: Int = 0,
    val forensicCount: Int = 0,
) {
    val filteredEvents: List<DashboardEventItem>
        get() = when (activeEventFilter) {
            DashboardEventFilter.ALL -> events
            DashboardEventFilter.ALERTS -> events.filter { item ->
                (item.severity == DashboardEventSeverity.ALERT) ||
                        (item.severity == DashboardEventSeverity.SECURITY)
            }

            DashboardEventFilter.SYSTEM -> events.filter { item ->
                (item.severity == DashboardEventSeverity.POSITIVE) ||
                        (item.severity == DashboardEventSeverity.SENSOR) ||
                        (item.severity == DashboardEventSeverity.NEUTRAL)
            }
        }
}

sealed interface ViewerDashboardAction {
    data object RequestDiagnostics : ViewerDashboardAction
    data object OpenProfileOrDisconnect : ViewerDashboardAction
    data object OpenLiveView : ViewerDashboardAction
    data object ToggleTorch : ViewerDashboardAction
    data object ToggleAudioFeed : ViewerDashboardAction
    data object CycleNightVision : ViewerDashboardAction
    data object CycleEventFilter : ViewerDashboardAction
    data object ForceLanFailover : ViewerDashboardAction
    data object OpenHostDetails : ViewerDashboardAction
    data object OpenMotionAlerts : ViewerDashboardAction
    data object OpenForensicRecordings : ViewerDashboardAction
    data object OpenCameraDrawer : ViewerDashboardAction
    data class SelectNavTab(val tab: DashboardNavTab) : ViewerDashboardAction
}

/**
 * Stateful route wired to the existing [ViewerClient] `StateFlow<ViewerUiState>`.
 */
@Composable
fun ViewerDashboardRoute(
    onOpenLiveView: () -> Unit,
    onSelectNavTab: (DashboardNavTab) -> Unit,
    modifier: Modifier = Modifier,
    onOpenHostDetails: () -> Unit = {},
    onOpenMotionAlerts: () -> Unit = {},
    onOpenForensicRecordings: () -> Unit = {},
    onOpenCameraDrawer: () -> Unit = {},
    onOpenProfileOrDisconnect: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val viewerClient = remember(context) { ViewerClient.getInstance(context) }
    val viewerState by viewerClient.uiState.collectAsStateWithLifecycle()
    var eventFilter by rememberSaveable { mutableStateOf(DashboardEventFilter.ALL) }
    var confirmForceLan by rememberSaveable { mutableStateOf(value = false) }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    val dashboardState = remember(viewerState, eventFilter) {
        mapViewerStateToDashboardUiState(
            state = viewerState,
            eventFilter = eventFilter,
        )
    }

    Box(modifier = modifier) {
        ViewerDashboardScreen(
            state = dashboardState,
            cameraFrameFlow = viewerClient.cameraFrameFlow,
            snackbarHostState = snackbarHostState,
            onAction = { action ->
                when (action) {
                    ViewerDashboardAction.RequestDiagnostics -> {
                        viewerClient.sendCommand(CommandAction.PING, "")
                        viewerClient.sendCommand(CommandAction.REQUEST_DIAGNOSTICS, "")
                    }

                    ViewerDashboardAction.OpenProfileOrDisconnect -> {
                        if (onOpenProfileOrDisconnect != null) {
                            onOpenProfileOrDisconnect()
                        } else {
                            viewerClient.disconnect()
                        }
                    }

                    ViewerDashboardAction.OpenLiveView -> {
                        if (viewerState.telemetry?.cameraStreaming != true) {
                            viewerClient.sendCommand(CommandAction.START_CAMERA, "")
                        }
                        onOpenLiveView()
                    }

                    ViewerDashboardAction.ToggleTorch -> {
                        viewerClient.sendCommand(CommandAction.TOGGLE_FLASHLIGHT, "")
                    }

                    ViewerDashboardAction.ToggleAudioFeed -> {
                        val hostAudioOn = viewerState.telemetry?.audioStreaming == true
                        if (!hostAudioOn) {
                            viewerClient.setAudioSpeakerMuted(muted = false)
                            viewerClient.toggleHostAmbientMic()
                        } else {
                            viewerClient.setAudioSpeakerMuted(muted = !viewerState.audioSpeakerMuted)
                        }
                    }

                    ViewerDashboardAction.CycleNightVision -> {
                        val currentMode =
                            viewerState.telemetry?.cameraBrightnessMode ?: CameraBrightnessMode.AUTO
                        val nextMode = when (currentMode) {
                            CameraBrightnessMode.NORMAL -> CameraBrightnessMode.AUTO
                            CameraBrightnessMode.AUTO -> CameraBrightnessMode.BRIGHT
                            CameraBrightnessMode.BRIGHT -> CameraBrightnessMode.NIGHT
                            CameraBrightnessMode.NIGHT -> CameraBrightnessMode.NORMAL
                        }
                        viewerClient.sendCommand(CommandAction.SET_CAMERA_BRIGHTNESS, nextMode.name)
                    }

                    ViewerDashboardAction.CycleEventFilter -> {
                        val filters = DashboardEventFilter.entries
                        eventFilter = filters[(filters.indexOf(eventFilter) + 1) % filters.size]
                    }

                    ViewerDashboardAction.ForceLanFailover -> {
                        confirmForceLan = true
                    }

                    ViewerDashboardAction.OpenHostDetails -> onOpenHostDetails()
                    ViewerDashboardAction.OpenMotionAlerts -> onOpenMotionAlerts()
                    ViewerDashboardAction.OpenForensicRecordings -> onOpenForensicRecordings()
                    ViewerDashboardAction.OpenCameraDrawer -> onOpenCameraDrawer()

                    is ViewerDashboardAction.SelectNavTab -> {
                        onSelectNavTab(action.tab)
                    }
                }
            },
        )

        if (confirmForceLan) {
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { confirmForceLan = false },
                title = { Text("Force LAN?") },
                text = { Text("This can interrupt the current Tailscale connection while switching to LAN.") },
                confirmButton = {
                    TextButton(
                        onClick = {
                            confirmForceLan = false
                            val failoverRes = viewerClient.forceLanFailover()
                            val msg = failoverRes.second
                            scope.launch { snackbarHostState.showSnackbar(msg) }
                        },
                    ) { Text("Switch") }
                },
                dismissButton = {
                    TextButton(onClick = { confirmForceLan = false }) { Text("Cancel") }
                },
            )
        }
    }
}

private fun mapViewerStateToDashboardUiState(
    state: ViewerUiState,
    eventFilter: DashboardEventFilter,
): ViewerDashboardUiState {
    val telemetry = state.telemetry
    val connectionBadge = when {
        state.isReconnecting -> DashboardConnectionBadge.RECONNECTING
        state.connectionStatus == ConnectionStatus.CONNECTED -> DashboardConnectionBadge.CONNECTED
        else -> DashboardConnectionBadge.DISCONNECTED
    }

    val batteryPercent = telemetry?.batteryPercent?.coerceIn(0, 100)
    val batteryDetail = if (telemetry != null) {
        val chargeState = if (telemetry.isCharging) "Charging" else "On Battery"
        val tempText = String.format(Locale.US, "%.0f°C", telemetry.batteryTempC)
        "$chargeState • $tempText"
    } else {
        "Waiting for telemetry"
    }

    val latencyRouteLabel = state.linkHealthSummary.ifBlank {
        if (connectionBadge == DashboardConnectionBadge.CONNECTED) "Direct" else "Offline"
    }
    val latencyDetail = if (state.lastPingMs != null) {
        "RTT live • $latencyRouteLabel"
    } else {
        latencyRouteLabel
    }

    val networkType = telemetry?.networkType?.ifBlank { "Network" } ?: "Network"
    val networkSignalFraction = when {
        connectionBadge != DashboardConnectionBadge.CONNECTED -> 0.15f
        (state.lastPingMs != null) && (state.lastPingMs <= 40L) -> 0.88f
        (state.lastPingMs != null) && (state.lastPingMs <= 120L) -> 0.65f
        else -> 0.48f
    }

    val uptimeFormatted = telemetry?.uptimeMinutes?.let(::formatUptimeMinutes) ?: "--:--:--"
    val frameCountLabel = String.format(Locale.US, "%,d frames", state.cameraFrameCount)
    val isLiveStreaming = telemetry?.cameraStreaming == true
    val droppedFramesLabel = when {
        isLiveStreaming && (state.cameraFps > 0f) ->
            String.format(Locale.US, "%.1f fps live", state.cameraFps)

        isLiveStreaming -> "Streaming"
        else -> "Camera idle"
    }

    val liveBadgeLabel = if ((telemetry != null) && telemetry.cameraStreaming) {
        val qualityWidth = telemetry.streamQuality.cameraMaxWidth
        val fpsSuffix = if (state.cameraFps > 0.5f) {
            "${state.cameraFps.toInt()}fps"
        } else {
            telemetry.streamQuality.label
        }
        "LIVE ${qualityWidth}p • $fpsSuffix"
    } else {
        "CAMERA STANDBY"
    }

    val streamCodecBadge = buildList {
        if (state.cameraFrameKb > 0) add("${state.cameraFrameKb} KB/f")
        add(state.cameraCodecLabel.ifBlank { telemetry?.videoCodecMode?.label ?: "H.264 HW" })
    }.joinToString(" • ")

    val activeCameraLabel = telemetry?.activeCameraLabel?.ifBlank { null }
        ?: telemetry?.cameraLens?.label
        ?: "Primary Camera"

    val cameraSensorReadout = if (telemetry != null) {
        val zoom = String.format(Locale.US, "%.1fx", telemetry.cameraZoomRatio)
        val brightness = if (telemetry.sceneBrightnessPercent > 0) {
            " • Luma ${telemetry.sceneBrightnessPercent}%"
        } else {
            ""
        }
        "Zoom $zoom$brightness"
    } else {
        "Zoom 1.0x"
    }

    val audioHostStreaming = telemetry?.audioStreaming == true
    val audioFeedActive = audioHostStreaming && !state.audioSpeakerMuted
    val audioFeedStatusLabel = when {
        !audioHostStreaming -> "Off"
        state.audioSpeakerMuted -> "Muted"
        else -> "Listening"
    }

    val mappedMonitorEvents = state.monitorEvents.asSequence().take(6).mapIndexed { index, ev ->
        DashboardEventItem(
            id = "mon_${ev.timestampMs}_$index",
            timeLabel = formatLocalTime(ev.timestampMs),
            categoryLabel = ev.type.label,
            message = sequenceOf(ev.title, ev.detail).filter { it.isNotBlank() }
                .joinToString(" — "),
            severity = when (ev.type) {
                MonitorEventType.MOTION -> DashboardEventSeverity.ALERT
                MonitorEventType.SOUND, MonitorEventType.SPEECH -> DashboardEventSeverity.SENSOR
                MonitorEventType.BOOKMARK -> DashboardEventSeverity.SECURITY
                MonitorEventType.STATUS -> DashboardEventSeverity.POSITIVE
            },
        )
    }.toList()

    val mappedLogs = state.logs.asSequence().take(6).mapIndexed { index, entry ->
        DashboardEventItem(
            id = "log_${entry.timestampMs}_$index",
            timeLabel = formatLocalTime(entry.timestampMs),
            categoryLabel = if (entry.isError) "Alert" else "Core",
            message = sequenceOf(entry.title, entry.detail).filter { it.isNotBlank() }
                .joinToString(" — "),
            severity = if (entry.isError) DashboardEventSeverity.ALERT else DashboardEventSeverity.NEUTRAL,
        )
    }

    val combinedEvents = (mappedMonitorEvents + mappedLogs).take(8)

    val activePeerIp = state.activePeerIp.ifBlank { state.connectedAddress.substringBefore(':') }

    return ViewerDashboardUiState(
        title = "Host Dashboard",
        hostDeviceName = telemetry?.deviceName?.ifBlank { null }
            ?: telemetry?.model?.ifBlank { null }
            ?: "Remote Host",
        hostAddress = state.connectedAddress.ifBlank {
            telemetry?.ipAddress?.ifBlank { "--" } ?: "--"
        },
        realTimeTransportState = state.realTimeTransportState,
        activePeerIp = activePeerIp,
        lastDisconnectReason = state.lastDisconnectReason,
        connectionBadge = connectionBadge,
        transportBadge = state.realTimeTransportState,
        batteryPercent = batteryPercent,
        batteryDetail = batteryDetail,
        latencyMs = state.lastPingMs,
        latencyDetail = latencyDetail,
        latencyBars = buildLatencySparkline(state.lastPingMs),
        networkTitle = networkType,
        networkPrimaryValue = if (connectionBadge == DashboardConnectionBadge.CONNECTED) state.realTimeTransportState else "Idle",
        networkUnit = "",
        networkDetail = activePeerIp.ifBlank { telemetry?.ipAddress?.ifBlank { "No IP reported" } ?: "No IP reported" },
        networkSignalFraction = networkSignalFraction,
        uptimeFormatted = uptimeFormatted,
        frameCountLabel = frameCountLabel,
        droppedFramesLabel = droppedFramesLabel,
        cameraFrame = state.cameraFrame,
        isLiveStreaming = isLiveStreaming,
        liveBadgeLabel = liveBadgeLabel,
        streamCodecBadge = streamCodecBadge,
        activeCameraLabel = activeCameraLabel,
        cameraSensorReadout = cameraSensorReadout,
        torchOn = telemetry?.flashlightOn == true,
        audioFeedActive = audioFeedActive,
        audioFeedStatusLabel = audioFeedStatusLabel,
        nightVisionMode = telemetry?.cameraBrightnessMode ?: CameraBrightnessMode.AUTO,
        events = combinedEvents,
        activeEventFilter = eventFilter,
        selectedNavTab = DashboardNavTab.HOST,
        showFailoverBanner = ((state.isReconnecting) ||
                (state.connectionStatus != ConnectionStatus.CONNECTED) ||
                ((state.lastPingMs != null) && (state.lastPingMs >= 150L)) ||
                (state.reconnectingNote.isNotBlank()) ||
                (state.lastDisconnectReason.isNotBlank()) ||
                (state.connectedAddress.startsWith("100."))),
        failoverBannerTitle = "Transport: ${state.realTimeTransportState} (${activePeerIp.ifBlank { "android-device" }})",
        failoverBannerSubtitle = if (state.lastDisconnectReason.isNotBlank()) {
            "Last disconnect reason: ${state.lastDisconnectReason}"
        } else state.reconnectingNote.ifBlank {
            if (state.isReconnecting) {
                "Socket reconnecting • bounded exponential backoff probe active"
            } else {
                "WireGuard mesh active • fast-path recovery ready"
            }
        },
        failoverProgress = when {
            state.isReconnecting -> 0.55f
            state.connectionStatus == ConnectionStatus.CONNECTED -> 1.0f
            else -> 0.25f
        },
        alertCount = state.monitorEvents.size,
        forensicCount = state.forensicSegments.size,
    )
}

private fun formatUptimeMinutes(uptimeMinutes: Long): String {
    val totalMinutes = uptimeMinutes.coerceAtLeast(0L)
    val hours = totalMinutes / 60L
    val minutes = totalMinutes % 60L
    return String.format(Locale.US, "%02d:%02d:00", hours, minutes)
}

private fun buildLatencySparkline(lastPingMs: Long?): List<Float> = when {
    lastPingMs == null -> listOf(0.25f, 0.25f, 0.25f, 0.25f, 0.25f)
    lastPingMs <= 30L -> listOf(0.65f, 0.45f, 0.85f, 0.50f, 0.70f)
    lastPingMs <= 90L -> listOf(0.55f, 0.75f, 0.60f, 0.90f, 0.70f)
    else -> listOf(0.85f, 0.95f, 0.80f, 1.0f, 0.90f)
}

/**
 * Stateless Precision Telemetry Material 3 Viewer Dashboard screen.
 */
@Composable
fun ViewerDashboardScreen(
    state: ViewerDashboardUiState,
    onAction: (ViewerDashboardAction) -> Unit,
    modifier: Modifier = Modifier,
    cameraFrameFlow: StateFlow<ImageBitmap?>? = null,
    @Suppress("UNUSED_PARAMETER")
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
) {
    var bannerDismissed by remember { mutableStateOf(value = false) }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (state.showFailoverBanner && !bannerDismissed) {
            item(key = "tailscale_lan_failover_banner") {
                TailscaleLanFailoverBanner(
                    title = state.failoverBannerTitle,
                    subtitle = state.failoverBannerSubtitle,
                    progress = state.failoverProgress,
                    onForceLan = { onAction(ViewerDashboardAction.ForceLanFailover) },
                    onDismiss = { bannerDismissed = true },
                )
            }
        }

        item(key = "host_identity") {
            HostIdentityStrip(
                deviceName = state.hostDeviceName,
                hostAddress = state.hostAddress,
                transportBadge = state.transportBadge,
                connectionBadge = state.connectionBadge,
            )
        }

        item(key = "host_quick_hub_links") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilledTonalButton(
                    onClick = { onAction(ViewerDashboardAction.OpenMotionAlerts) },
                    modifier = Modifier.heightIn(min = 40.dp),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Icon(
                        DashboardIcons.NotificationsActive,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Alerts (${state.alertCount})")
                }
                FilledTonalButton(
                    onClick = { onAction(ViewerDashboardAction.OpenForensicRecordings) },
                    modifier = Modifier.heightIn(min = 40.dp),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Icon(
                        DashboardIcons.Download,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Vault (${state.forensicCount})")
                }
                FilledTonalButton(
                    onClick = { onAction(ViewerDashboardAction.OpenHostDetails) },
                    modifier = Modifier.heightIn(min = 40.dp),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Icon(
                        DashboardIcons.Dns,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Host Details")
                }
            }
        }

            item(key = "host_diagnostics") {
                HostDiagnosticsCard(state = state)
            }

            item(key = "live_feed_hero") {
                LiveFeedHeroCard(
                    state = state,
                    cameraFrameFlow = cameraFrameFlow,
                    onOpenLiveView = { onAction(ViewerDashboardAction.OpenLiveView) },
                )
            }

            item(key = "live_stream_action_button") {
                Button(
                    onClick = { onAction(ViewerDashboardAction.OpenLiveView) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                    shape = MaterialTheme.shapes.medium,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                ) {
                    Icon(
                        imageVector = DashboardIcons.Videocam,
                        contentDescription = null,
                        modifier = Modifier.size(22.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (state.isLiveStreaming) "Open Live Stream & Captions" else "Start Camera & View Live Stream",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }

            item(key = "quick_controls") {
                QuickHostControlsSection(
                    state = state,
                    onToggleTorch = { onAction(ViewerDashboardAction.ToggleTorch) },
                    onToggleAudio = { onAction(ViewerDashboardAction.ToggleAudioFeed) },
                    onCycleNightVision = { onAction(ViewerDashboardAction.CycleNightVision) },
                    onOpenLiveView = { onAction(ViewerDashboardAction.OpenLiveView) },
                )
            }

            item(key = "event_stream") {
                LiveEventStreamCard(
                    events = state.filteredEvents,
                    totalCount = state.events.size,
                    activeFilter = state.activeEventFilter,
                    onFilterClick = { onAction(ViewerDashboardAction.CycleEventFilter) },
                )
            }
        }
}

@Suppress("unused")
@Composable
private fun HostDashboardTopBar(
    title: String,
    connectionBadge: DashboardConnectionBadge,
    onDiagnosticsClick: () -> Unit,
    onProfileClick: () -> Unit,
) {
    val dotColor = connectionAccentColor(connectionBadge)
    val pulseAlphaState = rememberAccessiblePulseAlphaState(
        enabled = connectionBadge != DashboardConnectionBadge.DISCONNECTED,
        label = "topbar_status_pulse",
    )

    TopAppBar(
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .graphicsLayer { alpha = pulseAlphaState.value }
                        .clip(CircleShape)
                        .background(dotColor),
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() },
                )
            }
        },
        actions = {
            IconButton(
                onClick = onDiagnosticsClick,
                modifier = Modifier.minimumInteractiveComponentSize(),
            ) {
                Icon(
                    imageVector = DashboardIcons.Sensors,
                    contentDescription = "Run host diagnostics and ping",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(22.dp),
                )
            }
            IconButton(
                onClick = onProfileClick,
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
            titleContentColor = MaterialTheme.colorScheme.onSurface,
            actionIconContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        ),
        windowInsets = TopAppBarDefaults.windowInsets,
    )
}

@Composable
private fun HostIdentityStrip(
    deviceName: String,
    hostAddress: String,
    transportBadge: String = "",
    connectionBadge: DashboardConnectionBadge,
) {
    val accent = connectionAccentColor(connectionBadge)
    val pulseAlphaState = rememberAccessiblePulseAlphaState(
        enabled = connectionBadge != DashboardConnectionBadge.DISCONNECTED,
        label = "identity_status_pulse",
    )
    val isLargeFont = rememberIsLargeFontScale()
    val liveMode = if (connectionBadge == DashboardConnectionBadge.DISCONNECTED) {
        LiveRegionMode.Assertive
    } else {
        LiveRegionMode.Polite
    }

    val subtitle = if (transportBadge.isNotBlank()) "$hostAddress • $transportBadge" else hostAddress

    FlowRow(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                liveRegion = liveMode
                stateDescription = "Host $deviceName at $hostAddress is ${connectionBadge.label}"
            },
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(
            modifier = Modifier
                .weight(1f, fill = !isLargeFont)
                .padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = DashboardIcons.Smartphone,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = deviceName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Surface(
            shape = CircleShape,
            color = accent.copy(alpha = 0.15f),
            contentColor = accent,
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
                        .background(accent),
                )
                Text(
                    text = connectionBadge.label,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = accent,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

@Composable
private fun HostDiagnosticsCard(
    state: ViewerDashboardUiState,
) {
    val isLargeFont = rememberIsLargeFontScale()

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
        tonalElevation = 1.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = DashboardIcons.Dns,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = "Host Diagnostics",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.semantics { heading() },
                    )
                }

                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                ) {
                    Text(
                        text = state.transportBadge,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }

            val batteryTile: @Composable (Modifier) -> Unit = { tileMod ->
                DiagnosticMetricTile(
                    label = "Battery",
                    icon = DashboardIcons.BatteryCharging,
                    summaryDescription = "Battery ${state.batteryPercent?.let { "$it percent" } ?: "unavailable"}, ${state.batteryDetail}",
                    modifier = tileMod,
                ) {
                    Text(
                        text = state.batteryPercent?.let { "$it%" } ?: "--",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = state.batteryDetail,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = if (isLargeFont) 2 else 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    LinearProgressIndicator(
                        progress = { ((state.batteryPercent ?: 0) / 100f).coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(CircleShape),
                        color = if ((state.batteryPercent ?: 100) <= 20) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                        trackColor = MaterialTheme.colorScheme.surfaceVariant,
                        strokeCap = StrokeCap.Round,
                        drawStopIndicator = {},
                    )
                }
            }

            val latencyTile: @Composable (Modifier) -> Unit = { tileMod ->
                DiagnosticMetricTile(
                    label = "Latency",
                    icon = DashboardIcons.Speed,
                    summaryDescription = "Latency ${state.latencyMs?.let { "$it milliseconds" } ?: "unavailable"}, ${state.latencyDetail}",
                    modifier = tileMod,
                ) {
                    Row(
                        verticalAlignment = Alignment.Bottom,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = state.latencyMs?.toString() ?: "--",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        if (state.latencyMs != null) {
                            Text(
                                text = "ms",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(bottom = 2.dp),
                            )
                        }
                    }
                    Text(
                        text = state.latencyDetail,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = if (isLargeFont) 2 else 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    LatencyMiniSparkline(bars = state.latencyBars)
                }
            }

            if (isLargeFont) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    batteryTile(Modifier.fillMaxWidth())
                    latencyTile(Modifier.fillMaxWidth())
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    batteryTile(Modifier.weight(1f))
                    latencyTile(Modifier.weight(1f))
                }
            }

            val networkTile: @Composable (Modifier) -> Unit = { tileMod ->
                DiagnosticMetricTile(
                    label = state.networkTitle,
                    icon = DashboardIcons.NetworkCheck,
                    summaryDescription = "${state.networkTitle} ${state.networkPrimaryValue} ${state.networkUnit}, ${state.networkDetail}",
                    modifier = tileMod,
                ) {
                    Row(
                        verticalAlignment = Alignment.Bottom,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = state.networkPrimaryValue,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (state.networkUnit.isNotBlank()) {
                            Text(
                                text = state.networkUnit,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(bottom = 2.dp),
                            )
                        }
                    }
                    Text(
                        text = state.networkDetail,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = if (isLargeFont) 2 else 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    LinearProgressIndicator(
                        progress = { state.networkSignalFraction.coerceIn(0f, 1f) },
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

            val uptimeTile: @Composable (Modifier) -> Unit = { tileMod ->
                DiagnosticMetricTile(
                    label = "Stream Uptime",
                    icon = DashboardIcons.Schedule,
                    summaryDescription = "Stream uptime ${state.uptimeFormatted}, ${state.frameCountLabel}, ${state.droppedFramesLabel}",
                    modifier = tileMod,
                ) {
                    Text(
                        text = state.uptimeFormatted,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                    )
                    Text(
                        text = state.frameCountLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = if (isLargeFont) 2 else 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary),
                        )
                        Text(
                            text = state.droppedFramesLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = if (isLargeFont) 2 else 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            if (isLargeFont) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    networkTile(Modifier.fillMaxWidth())
                    uptimeTile(Modifier.fillMaxWidth())
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    networkTile(Modifier.weight(1f))
                    uptimeTile(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun DiagnosticMetricTile(
    label: String,
    icon: ImageVector,
    summaryDescription: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Surface(
        modifier = modifier.semantics(mergeDescendants = true) {
            stateDescription = summaryDescription
        },
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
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
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp),
                )
            }
            content()
        }
    }
}

@Composable
private fun LatencyMiniSparkline(
    bars: List<Float>,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(10.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        bars.forEach { heightFraction ->
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(heightFraction.coerceIn(0.2f, 1f))
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary),
            )
        }
    }
}

@Composable
private fun LiveFeedHeroCard(
    state: ViewerDashboardUiState,
    cameraFrameFlow: StateFlow<ImageBitmap?>?,
    onOpenLiveView: () -> Unit,
) {
    val reticleColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)
    val scrimColor = MaterialTheme.colorScheme.surfaceContainerLowest
    val backdropMid = MaterialTheme.colorScheme.surfaceContainerLow
    val livePulseState = rememberAccessiblePulseAlphaState(
        enabled = state.isLiveStreaming,
        label = "live_feed_pulse",
    )

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(16f / 9f)
            .clip(MaterialTheme.shapes.large)
            .clickable(
                role = Role.Button,
                onClickLabel = "Open live camera stream and bilingual captions",
                onClick = onOpenLiveView,
            )
            .semantics(mergeDescendants = true) {
                contentDescription =
                    "Live host camera preview. ${state.liveBadgeLabel}, ${state.activeCameraLabel}, ${state.streamCodecBadge}"
            },
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        tonalElevation = 2.dp,
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            LiveCameraViewport(
                cameraFrameFlow = cameraFrameFlow,
                fallbackFrame = state.cameraFrame,
                contentDescription = "Live host camera preview",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
                emptyContent = {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.radialGradient(
                                    colors = listOf(backdropMid, scrimColor),
                                ),
                            ),
                    )
                },
            )

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                scrimColor.copy(alpha = 0.65f),
                                Color.Transparent,
                                scrimColor.copy(alpha = 0.85f),
                            ),
                        ),
                    ),
            )

            Canvas(modifier = Modifier.fillMaxSize()) {
                val center = Offset(size.width / 2f, size.height / 2f)
                val dashEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f), 0f)
                drawLine(
                    color = reticleColor,
                    start = Offset(center.x, size.height * 0.35f),
                    end = Offset(center.x, size.height * 0.65f),
                    strokeWidth = 1.dp.toPx(),
                    pathEffect = dashEffect,
                )
                drawLine(
                    color = reticleColor,
                    start = Offset(size.width * 0.40f, center.y),
                    end = Offset(size.width * 0.60f, center.y),
                    strokeWidth = 1.dp.toPx(),
                    pathEffect = dashEffect,
                )
                drawCircle(
                    color = reticleColor,
                    radius = 20.dp.toPx(),
                    center = center,
                    style = Stroke(width = 1.dp.toPx()),
                )
            }

            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .padding(10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.84f),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .graphicsLayer { alpha = livePulseState.value }
                                .clip(CircleShape)
                                .background(
                                    if (state.isLiveStreaming) {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                ),
                        )
                        Text(
                            text = state.liveBadgeLabel,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }

                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.84f),
                ) {
                    Text(
                        text = state.streamCodecBadge,
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }

            Button(
                onClick = onOpenLiveView,
                modifier = Modifier
                    .align(Alignment.Center)
                    .heightIn(min = 48.dp),
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
            ) {
                Icon(
                    imageVector = DashboardIcons.PlayArrow,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Tap to Open Live View",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                )
            }

            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    shape = MaterialTheme.shapes.extraSmall,
                    color = MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.82f),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(
                            imageVector = DashboardIcons.Videocam,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = state.activeCameraLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                Surface(
                    shape = MaterialTheme.shapes.extraSmall,
                    color = MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.82f),
                ) {
                    Text(
                        text = state.cameraSensorReadout,
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun QuickHostControlsSection(
    state: ViewerDashboardUiState,
    onToggleTorch: () -> Unit,
    onToggleAudio: () -> Unit,
    onCycleNightVision: () -> Unit,
    onOpenLiveView: () -> Unit,
) {
    val isLargeFont = rememberIsLargeFontScale()
    val nightVisionActive = state.nightVisionMode != CameraBrightnessMode.NORMAL
    val nightVisionLabel = when (state.nightVisionMode) {
        CameraBrightnessMode.NORMAL -> "Off"
        CameraBrightnessMode.AUTO -> "Auto"
        CameraBrightnessMode.BRIGHT -> "Bright+"
        CameraBrightnessMode.NIGHT -> "Night Max"
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "QUICK HOST CONTROLS",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.semantics { heading() },
        )

        val tiles: @Composable (Modifier) -> Unit = { itemModifier ->
            QuickControlTile(
                title = "Torch",
                statusLabel = if (state.torchOn) "Active" else "Off",
                active = state.torchOn,
                icon = if (state.torchOn) DashboardIcons.FlashlightOn else DashboardIcons.FlashlightOff,
                semanticRole = Role.Switch,
                onClick = onToggleTorch,
                modifier = itemModifier,
            )
            QuickControlTile(
                title = "Audio Feed",
                statusLabel = state.audioFeedStatusLabel,
                active = state.audioFeedActive,
                icon = if (state.audioFeedActive) DashboardIcons.VolumeUp else DashboardIcons.VolumeOff,
                semanticRole = Role.Switch,
                onClick = onToggleAudio,
                modifier = itemModifier,
            )
            QuickControlTile(
                title = "Night Vision",
                statusLabel = nightVisionLabel,
                active = nightVisionActive,
                icon = DashboardIcons.NightsStay,
                semanticRole = Role.Button,
                onClick = onCycleNightVision,
                modifier = itemModifier,
            )
            QuickControlTile(
                title = "Live Stream",
                statusLabel = if (state.isLiveStreaming) "Live" else "Standby",
                active = state.isLiveStreaming,
                icon = DashboardIcons.Videocam,
                semanticRole = Role.Button,
                onClick = onOpenLiveView,
                modifier = itemModifier,
            )
        }

        if (isLargeFont) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                tiles(Modifier.fillMaxWidth())
            }
        } else {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    QuickControlTile(
                        title = "Torch",
                        statusLabel = if (state.torchOn) "Active" else "Off",
                        active = state.torchOn,
                        icon = if (state.torchOn) DashboardIcons.FlashlightOn else DashboardIcons.FlashlightOff,
                        semanticRole = Role.Switch,
                        onClick = onToggleTorch,
                        modifier = Modifier.weight(1f),
                    )
                    QuickControlTile(
                        title = "Audio Feed",
                        statusLabel = state.audioFeedStatusLabel,
                        active = state.audioFeedActive,
                        icon = if (state.audioFeedActive) DashboardIcons.VolumeUp else DashboardIcons.VolumeOff,
                        semanticRole = Role.Switch,
                        onClick = onToggleAudio,
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    QuickControlTile(
                        title = "Night Vision",
                        statusLabel = nightVisionLabel,
                        active = nightVisionActive,
                        icon = DashboardIcons.NightsStay,
                        semanticRole = Role.Button,
                        onClick = onCycleNightVision,
                        modifier = Modifier.weight(1f),
                    )
                    QuickControlTile(
                        title = "Live Stream",
                        statusLabel = if (state.isLiveStreaming) "Live" else "Standby",
                        active = state.isLiveStreaming,
                        icon = DashboardIcons.Videocam,
                        semanticRole = Role.Button,
                        onClick = onOpenLiveView,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun QuickControlTile(
    title: String,
    statusLabel: String,
    active: Boolean,
    icon: ImageVector,
    semanticRole: Role,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        modifier = modifier
            .minimumInteractiveComponentSize()
            .semantics(mergeDescendants = true) {
                role = semanticRole
                stateDescription = statusLabel
            },
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
        tonalElevation = if (active) 2.dp else 0.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(
                        if (active) {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (active) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.size(20.dp),
                )
            }
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
            Text(
                text = statusLabel,
                style = MaterialTheme.typography.labelSmall,
                color = if (active) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun LiveEventStreamCard(
    events: List<DashboardEventItem>,
    totalCount: Int,
    activeFilter: DashboardEventFilter,
    onFilterClick: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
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
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = DashboardIcons.ReceiptLong,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = "Live Event Stream",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.semantics { heading() },
                    )
                }

                TextButton(
                    onClick = onFilterClick,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .semantics {
                            stateDescription =
                                "Event filter ${activeFilter.label}, $totalCount total"
                        },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Text(
                        text = "${activeFilter.label} ($totalCount)",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }

            if (events.isEmpty()) {
                Text(
                    text = "No telemetry events match this filter yet.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            } else {
                Column(
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    events.forEach { item ->
                        EventStreamRow(item = item)
                    }
                }
            }
        }
    }
}

@Composable
private fun EventStreamRow(item: DashboardEventItem) {
    val isLargeFont = rememberIsLargeFontScale()
    val eventVisuals = when (item.severity) {
        DashboardEventSeverity.POSITIVE -> Triple(
            DashboardIcons.CheckCircle,
            MaterialTheme.colorScheme.primary,
            MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
        )

        DashboardEventSeverity.SENSOR -> Triple(
            DashboardIcons.Thermostat,
            MaterialTheme.colorScheme.surfaceTint,
            MaterialTheme.colorScheme.surfaceTint.copy(alpha = 0.12f),
        )

        DashboardEventSeverity.SECURITY -> Triple(
            DashboardIcons.VerifiedUser,
            MaterialTheme.colorScheme.primary,
            MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
        )

        DashboardEventSeverity.ALERT -> Triple(
            DashboardIcons.Info,
            MaterialTheme.colorScheme.error,
            MaterialTheme.colorScheme.error.copy(alpha = 0.14f),
        )

        DashboardEventSeverity.NEUTRAL -> Triple(
            DashboardIcons.Info,
            MaterialTheme.colorScheme.onSurfaceVariant,
            MaterialTheme.colorScheme.surfaceVariant,
        )
    }
    val icon = eventVisuals.first
    val accentColor = eventVisuals.second
    val containerColor = eventVisuals.third

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .background(MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.65f))
            .padding(horizontal = 10.dp, vertical = 8.dp)
            .semantics(mergeDescendants = true) {
                if (item.severity == DashboardEventSeverity.ALERT) {
                    liveRegion = LiveRegionMode.Assertive
                }
            },
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            modifier = Modifier
                .padding(top = 2.dp)
                .size(28.dp)
                .clip(CircleShape)
                .background(containerColor),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = accentColor,
                modifier = Modifier.size(16.dp),
            )
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = item.timeLabel,
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = item.categoryLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = accentColor,
                )
            }
            Text(
                text = item.message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = if (isLargeFont) 4 else 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun TailscaleLanFailoverBanner(
    title: String,
    subtitle: String,
    progress: Float,
    onForceLan: () -> Unit,
    onDismiss: (() -> Unit)? = null,
) {
    val ext = KonnectedThemeTokens.colors
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = ext.failoverBg,
        contentColor = ext.failoverText,
        border = BorderStroke(1.dp, ext.failoverProgress.copy(alpha = 0.55f)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = DashboardIcons.Lan,
                        contentDescription = null,
                        tint = ext.failoverProgress,
                        modifier = Modifier.size(20.dp),
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = title,
                            style = MonoSmStyle,
                            fontWeight = FontWeight.Bold,
                            color = ext.failoverText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = ext.failoverText.copy(alpha = 0.85f),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Button(
                        onClick = onForceLan,
                        modifier = Modifier.heightIn(min = 40.dp),
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ext.tealCta,
                            contentColor = ext.onTealCta,
                        ),
                        contentPadding = PaddingValues(horizontal = 12.dp),
                    ) {
                        Text(
                            text = "Force LAN",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                        )
                    }
                    onDismiss?.let { dismissAction ->
                        IconButton(
                            onClick = dismissAction,
                            modifier = Modifier.size(36.dp),
                        ) {
                            Icon(
                                DashboardIcons.Close,
                                contentDescription = "Dismiss Banner",
                                tint = ext.failoverText,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }

            LinearProgressIndicator(
                progress = { progress.coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(CircleShape),
                color = ext.failoverProgress,
                trackColor = ext.dockSurface.copy(alpha = 0.45f),
                strokeCap = StrokeCap.Round,
                drawStopIndicator = {},
            )
        }
    }
}

@Composable
internal fun HostDashboardBottomBar(
    selectedTab: DashboardNavTab,
    onSelectTab: (DashboardNavTab) -> Unit,
    enabled: Boolean = false,
) {
    if (!enabled) return
    val ext = KonnectedThemeTokens.colors
    NavigationBar(
        containerColor = ext.telemetryCard,
        contentColor = MaterialTheme.colorScheme.onSurface,
        windowInsets = NavigationBarDefaults.windowInsets,
    ) {
        DashboardNavTab.entries.forEach { tab ->
            val icon = when (tab) {
                DashboardNavTab.HOST -> DashboardIcons.Router
                DashboardNavTab.MONITOR -> DashboardIcons.Videocam
                DashboardNavTab.ACTIVITY -> DashboardIcons.MonitorHeart
                DashboardNavTab.SETTINGS -> DashboardIcons.Tune
            }
            NavigationBarItem(
                selected = selectedTab == tab,
                onClick = { onSelectTab(tab) },
                icon = {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        modifier = Modifier.size(22.dp),
                    )
                },
                label = {
                    Text(
                        text = tab.label,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = ext.navIconActive,
                    selectedTextColor = ext.navIconActive,
                    indicatorColor = ext.navPillActive,
                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
            )
        }
    }
}

@Composable
private fun connectionAccentColor(badge: DashboardConnectionBadge): Color = when (badge) {
    DashboardConnectionBadge.CONNECTED -> MaterialTheme.colorScheme.primary
    DashboardConnectionBadge.RECONNECTING -> MaterialTheme.colorScheme.secondary
    DashboardConnectionBadge.DISCONNECTED -> MaterialTheme.colorScheme.error
}

private val SampleDashboardUiState = ViewerDashboardUiState(
    title = "Host Dashboard",
    hostDeviceName = "Pixel 8 Pro",
    hostAddress = "10.0.4.82:50443",
    connectionBadge = DashboardConnectionBadge.CONNECTED,
    transportBadge = "H.264 HW",
    batteryPercent = 88,
    batteryDetail = "Charging • 31°C",
    latencyMs = 24L,
    latencyDetail = "Jitter 2ms • Direct",
    latencyBars = listOf(0.65f, 0.45f, 0.90f, 0.50f, 0.70f),
    networkTitle = "Wi-Fi 6",
    networkPrimaryValue = "-52",
    networkUnit = "dBm",
    networkDetail = "5 GHz • 866 Mbps",
    networkSignalFraction = 0.76f,
    uptimeFormatted = "04:28:15",
    frameCountLabel = "483,120 frames",
    droppedFramesLabel = "0 dropped",
    isLiveStreaming = true,
    liveBadgeLabel = "LIVE 1080p60",
    streamCodecBadge = "4.2 Mbps • H.265",
    activeCameraLabel = "Primary Wide (24mm)",
    cameraSensorReadout = "ISO 125 • f/1.68",
    torchOn = false,
    audioFeedActive = false,
    audioFeedStatusLabel = "Muted",
    nightVisionMode = CameraBrightnessMode.AUTO,
    events = listOf(
        DashboardEventItem(
            id = "1",
            timeLabel = "09:40:12",
            categoryLabel = "Stream",
            message = "Stream resolution adapted to 1080p @ 60fps",
            severity = DashboardEventSeverity.POSITIVE,
        ),
        DashboardEventItem(
            id = "2",
            timeLabel = "09:35:48",
            categoryLabel = "Sensor",
            message = "Thermal state normal (31.4°C)",
            severity = DashboardEventSeverity.SENSOR,
        ),
        DashboardEventItem(
            id = "3",
            timeLabel = "09:12:04",
            categoryLabel = "Mesh VPN",
            message = "Host re-authenticated via WireGuard Mesh",
            severity = DashboardEventSeverity.SECURITY,
        ),
        DashboardEventItem(
            id = "4",
            timeLabel = "08:45:00",
            categoryLabel = "Core Daemon",
            message = "Host service initialized by watchdog",
            severity = DashboardEventSeverity.NEUTRAL,
        ),
    ),
)

@Preview(name = "Light", showBackground = true)
@Composable
private fun ViewerDashboardLightPreview() {
    KonnectedTheme(darkTheme = false) {
        ViewerDashboardScreen(
            state = SampleDashboardUiState,
            onAction = {},
        )
    }
}

@Preview(name = "Dark", uiMode = Configuration.UI_MODE_NIGHT_YES, showBackground = true)
@Composable
private fun ViewerDashboardDarkPreview() {
    KonnectedTheme(darkTheme = true) {
        ViewerDashboardScreen(
            state = SampleDashboardUiState,
            onAction = {},
        )
    }
}
