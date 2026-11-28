package com.shamim.remotemonitor.viewer.ui.screens.hostdetails

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.shamim.remotemonitor.protocol.CameraSourceInfo
import com.shamim.remotemonitor.protocol.CommandAction
import com.shamim.remotemonitor.viewer.ViewerClient
import com.shamim.remotemonitor.viewer.ViewerUiState
import com.shamim.remotemonitor.viewer.ui.screens.common.KonnectedBottomNavBar
import com.shamim.remotemonitor.viewer.ui.screens.common.KonnectedIcons
import com.shamim.remotemonitor.viewer.ui.screens.common.KonnectedTopBarActions
import com.shamim.remotemonitor.viewer.ui.screens.common.KonnectedTopBarIconButton
import com.shamim.remotemonitor.viewer.ui.screens.common.LiveCameraViewport
import com.shamim.remotemonitor.viewer.ui.screens.dashboard.DashboardIcons
import com.shamim.remotemonitor.viewer.ui.screens.dashboard.DashboardNavTab
import com.shamim.remotemonitor.viewer.ui.theme.KonnectedThemeTokens
import com.shamim.remotemonitor.viewer.ui.theme.MonoMdStyle
import com.shamim.remotemonitor.viewer.ui.theme.MonoSmStyle
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.Locale

@Composable
fun HostDetailsRoute(
    onBack: () -> Unit,
    onSelectNavTab: (DashboardNavTab) -> Unit,
    onOpenForensicRecordings: () -> Unit,
    onOpenTranscriptionSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val client = remember(context) { ViewerClient.getInstance(context) }
    val state by client.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val uiScope = rememberCoroutineScope()

    HostDetailsScreen(
        state = state,
        cameraFrameFlow = client.cameraFrameFlow,
        snackbarHostState = snackbarHostState,
        onBack = onBack,
        onSelectNavTab = onSelectNavTab,
        onOpenForensicRecordings = onOpenForensicRecordings,
        onOpenTranscriptionSettings = onOpenTranscriptionSettings,
        onShareAddress = { addr ->
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            @Suppress("UsePropertyAccessSyntax")
            cm?.setPrimaryClip(ClipData.newPlainText("KonnectedHost Address", addr))
            uiScope.launch { snackbarHostState.showSnackbar("Copied $addr") }
        },
        onToggleStream = {
            if (state.telemetry?.cameraStreaming == true) {
                client.sendCommand(CommandAction.STOP_CAMERA, "")
            } else {
                client.sendCommand(CommandAction.START_CAMERA, "")
            }
        },
        onRunDiagnostics = {
            client.sendCommand(CommandAction.PING, "")
            client.sendCommand(CommandAction.REQUEST_DIAGNOSTICS, "")
            uiScope.launch {
                val (_, msg) = client.exportDiagnosticsBundle()
                snackbarHostState.showSnackbar(msg)
            }
        },
        onRestartStream = {
            client.sendCommand(CommandAction.STOP_CAMERA, "")
            client.sendCommand(CommandAction.START_CAMERA, "")
            uiScope.launch { snackbarHostState.showSnackbar("Restarting H.264 stream on Host...") }
        },
        modifier = modifier,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HostDetailsScreen(
    state: ViewerUiState,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
    onSelectNavTab: (DashboardNavTab) -> Unit,
    onOpenForensicRecordings: () -> Unit,
    onOpenTranscriptionSettings: () -> Unit,
    onShareAddress: (String) -> Unit,
    onToggleStream: () -> Unit,
    onRunDiagnostics: () -> Unit,
    onRestartStream: () -> Unit,
    modifier: Modifier = Modifier,
    cameraFrameFlow: StateFlow<ImageBitmap?>? = null,
) {
    val ext = KonnectedThemeTokens.colors
    val telemetry = state.telemetry
    val hostAddr = state.connectedAddress.ifBlank { "android-device:8765" }
    val isLive = telemetry?.cameraStreaming == true
    var isFavorite by rememberSaveable { mutableStateOf(true) }

    val zoneCount = remember(telemetry?.availableCamerasEncoded) {
        CameraSourceInfo.decodeList(telemetry?.availableCamerasEncoded.orEmpty()).size
    }
    val rttLabel = state.lastPingMs?.let { "${it}ms" } ?: "--"
    val mbpsLabel = remember(state.cameraFps, state.cameraFrameKb, isLive) {
        if (isLive && state.cameraFps > 0.5f && state.cameraFrameKb > 0) {
            String.format(
                Locale.US,
                "%.1f",
                ((state.cameraFrameKb * 8f * state.cameraFps) / 1000f).coerceIn(0.2f, 18.0f)
            )
        } else {
            "---"
        }
    }
    val uptimeFormatted = telemetry?.uptimeMinutes?.let { mins ->
        String.format(Locale.US, "%02d:%02d", mins / 60L, mins % 60L)
    } ?: "00:00"

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = ext.surfaceCanvas,
        contentColor = MaterialTheme.colorScheme.onSurface,
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                navigationIcon = {
                    KonnectedTopBarIconButton(
                        icon = DashboardIcons.ArrowBack,
                        contentDescription = "Back",
                        onClick = onBack,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                },
                title = {
                    Text(
                        text = "Host Details",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.semantics { heading() },
                    )
                },
                actions = {
                    KonnectedTopBarActions(
                        onDiagnosticsClick = onOpenForensicRecordings,
                        onProfileClick = onOpenTranscriptionSettings,
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = ext.surfaceCanvas,
                    scrolledContainerColor = Color(0xFF1D1B20),
                ),
            )
        },
        bottomBar = {
            KonnectedBottomNavBar(
                selectedTab = DashboardNavTab.DEVICES,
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
            item(key = "detail_header") {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = Color(0xFF1D1B20),
                    border = BorderStroke(1.dp, Color(0xFF49454F)),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.Top,
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = hostAddr,
                                    style = MonoMdStyle.copy(fontSize = MaterialTheme.typography.titleLarge.fontSize),
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = "LAN fallback enabled",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = ext.success,
                                )
                                Text(
                                    text = "diagnostic · settings · ${telemetry?.model ?: "Galaxy A56"}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                KonnectedTopBarIconButton(
                                    icon = KonnectedIcons.Favorite,
                                    contentDescription = "Favorite host",
                                    onClick = { isFavorite = !isFavorite },
                                    iconTint = if (isFavorite) ext.lavenderPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                KonnectedTopBarIconButton(
                                    icon = KonnectedIcons.Share,
                                    contentDescription = "Copy host address",
                                    onClick = { onShareAddress(hostAddr) },
                                )
                            }
                        }

                        HorizontalDivider(thickness = 1.dp, color = Color(0x9949454F))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                        ) {
                            DetailCountColumn(
                                value = zoneCount.toString(),
                                label = "Zones",
                                valueColor = MaterialTheme.colorScheme.onSurface,
                            )
                            DetailCountColumn(
                                value = rttLabel,
                                label = "Latency",
                                valueColor = ext.success,
                            )
                            DetailCountColumn(
                                value = mbpsLabel,
                                label = "Mbps",
                                valueColor = ext.lavenderPrimary,
                            )
                        }
                    }
                }
            }

            item(key = "media_player_card") {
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
                                .background(ext.dockSurface),
                        ) {
                            LiveCameraViewport(
                                cameraFrameFlow = cameraFrameFlow,
                                fallbackFrame = state.cameraFrame,
                                contentDescription = "Host main stream preview",
                                contentScale = ContentScale.Crop,
                                rotationDeg = state.cameraRotationDeg,
                                modifier = Modifier.fillMaxSize(),
                                emptyContent = {
                                    Box(
                                        modifier = Modifier.fillMaxSize(),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            imageVector = DashboardIcons.Videocam,
                                            contentDescription = null,
                                            tint = ext.navIconActive.copy(alpha = 0.55f),
                                            modifier = Modifier.size(40.dp),
                                        )
                                    }
                                },
                            )

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .align(Alignment.TopCenter)
                                    .padding(12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Surface(
                                    shape = CircleShape,
                                    color = if (isLive) Color(0xFF8C1D18) else ext.warningContainer,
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
                                                .size(8.dp)
                                                .clip(CircleShape)
                                                .background(if (isLive) Color(0xFFF2B8B5) else ext.warning),
                                        )
                                        Text(
                                            text = if (isLive) "LIVE" else "PAUSED",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = if (isLive) Color(0xFFF9DEDC) else ext.onWarningContainer,
                                        )
                                    }
                                }

                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = ext.dockSurface.copy(alpha = 0.82f),
                                ) {
                                    Text(
                                        text = uptimeFormatted,
                                        style = MonoSmStyle,
                                        color = ext.captionPrimary,
                                        modifier = Modifier.padding(
                                            horizontal = 8.dp,
                                            vertical = 4.dp
                                        ),
                                    )
                                }
                            }
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = telemetry?.activeCameraLabel?.ifBlank { "Camera unavailable" }
                                        ?: "Camera unavailable",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = "KonnectedMilon Main Stream · ${state.cameraCodecLabel}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            KonnectedTopBarIconButton(
                                icon = if (isLive) KonnectedIcons.Pause else DashboardIcons.PlayArrow,
                                contentDescription = if (isLive) "Pause stream" else "Start stream",
                                onClick = onToggleStream,
                                containerColor = Color(0xFF4A4458),
                                iconTint = Color(0xFFE8DEF8),
                            )
                        }
                    }
                }
            }

            item(key = "primary_actions") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Button(
                        onClick = onRunDiagnostics,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ext.lavenderPrimary,
                            contentColor = ext.onLavenderPrimary,
                        ),
                    ) {
                        Icon(
                            imageVector = KonnectedIcons.Terminal,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Run Diagnostics",
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                    Button(
                        onClick = onRestartStream,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF4A4458),
                            contentColor = Color(0xFFE8DEF8),
                        ),
                    ) {
                        Icon(
                            imageVector = KonnectedIcons.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Restart Stream",
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }

            item(key = "hardware_specs") {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = Color(0xFF211F26),
                    border = BorderStroke(1.dp, Color(0x9949454F)),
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
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    imageVector = DashboardIcons.Tune,
                                    contentDescription = null,
                                    tint = ext.lavenderPrimary,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = "Motion sensitivity ${telemetry?.motionSensitivity ?: 60}%",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                            Text(
                                text = "Android ${telemetry?.androidVersion ?: "--"}",
                                style = MonoSmStyle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (telemetry != null) {
                            Text(
                                text = "Battery ${telemetry.batteryPercent}% (${
                                    String.format(
                                        Locale.US,
                                        "%.1f°C",
                                        telemetry.batteryTempC
                                    )
                                }) · RAM ${telemetry.ramUsedMb}/${telemetry.ramTotalMb} MB · Storage ${
                                    String.format(
                                        Locale.US,
                                        "%.1f/%.1f GB",
                                        telemetry.storageUsedGb,
                                        telemetry.storageTotalGb
                                    )
                                }",
                                style = MonoSmStyle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailCountColumn(
    value: String,
    label: String,
    valueColor: Color,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = value,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
            color = valueColor,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
