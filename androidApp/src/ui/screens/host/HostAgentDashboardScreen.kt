package com.shamim.remotemonitor.ui.screens.host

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
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.shamim.remotemonitor.host.HostUiState
import com.shamim.remotemonitor.protocol.ActivityLogEntry
import com.shamim.remotemonitor.protocol.StreamQuality
import com.shamim.remotemonitor.protocol.VideoCodecMode
import com.shamim.remotemonitor.ui.formatLocalTime
import com.shamim.remotemonitor.ui.screens.streamhub.StreamHubIcons
import com.shamim.remotemonitor.ui.theme.HostMonoMdStyle
import com.shamim.remotemonitor.ui.theme.HostMonoSmStyle
import com.shamim.remotemonitor.ui.theme.KonnectedHostTheme
import com.shamim.remotemonitor.ui.theme.tacticalBorder
import com.shamim.remotemonitor.ui.theme.tacticalCanvas
import com.shamim.remotemonitor.ui.theme.tacticalCard
import com.shamim.remotemonitor.ui.theme.tacticalListening
import com.shamim.remotemonitor.ui.theme.tacticalOnPrimary
import com.shamim.remotemonitor.ui.theme.tacticalPrimary
import com.shamim.remotemonitor.ui.theme.tacticalRow
import com.shamim.remotemonitor.ui.theme.tacticalTerminal
import com.shamim.remotemonitor.ui.theme.tacticalTextPrimary
import com.shamim.remotemonitor.ui.theme.tacticalTextSecondary
import com.shamim.remotemonitor.ui.theme.tacticalWarning
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Phase C `host_agent_dashboard` (Tactical Slate Glass for Galaxy A56):
 * - Copyable Tailscale (`100.80.120.118:8765`) & LAN endpoint cards
 * - 2x2 Hardware Health Grid (Battery, Thermal, H.264 Stream, Connected Viewers)
 * - `#060E20` Live Agent Log Terminal
 * - 48dp `#8ED5FF` `Open Host Control Panel` CTA
 */
@Composable
fun HostAgentDashboardScreen(
    state: HostUiState,
    onSelectTab: (HostTacticalTab) -> Unit,
    onOpenControlPanel: () -> Unit,
    onOpenSurvivalSheet: () -> Unit,
    onOpenStreamHub: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    val tailscaleAddr = state.resolveTailscaleAddress()
    val lanAddr = state.resolveLanAddress()
    val tel = state.latestTelemetry
    val batteryPct = tel?.batteryPercent
    val batteryTempC = tel?.batteryTempC
    val isCharging = tel?.isCharging == true
    val fpsEstimate = if (state.cameraStreaming && state.streamQuality.cameraIntervalMs > 0L) {
        String.format(Locale.US, "%.0f fps", 1000f / state.streamQuality.cameraIntervalMs.toFloat())
    } else {
        "IDLE"
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.tacticalCanvas,
        contentColor = MaterialTheme.colorScheme.tacticalTextPrimary,
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            HostTacticalTopBar(
                title = "KonnectedHost Agent",
                subtitle = if (state.serverRunning) {
                    "LISTENING • TCP ${state.port} • ${state.connectedViewers} VIEWER(S)"
                } else {
                    "DAEMON STANDBY • TCP ${state.port}"
                },
                survivalActive = state.survivalProfileActive,
                thermalTempC = batteryTempC,
                onOpenSurvivalSheet = onOpenSurvivalSheet,
                onOpenStreamHub = onOpenStreamHub,
            )
        },
        bottomBar = {
            HostTacticalBottomBar(
                selectedTab = HostTacticalTab.AGENT,
                onSelectTab = onSelectTab,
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
            // Tailscale & LAN Socket Endpoints Card
            item(key = "endpoint_card") {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.tacticalCard,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.tacticalBorder),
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
                            Text(
                                text = "SOCKET ENDPOINTS",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.tacticalTextSecondary,
                            )
                            Surface(
                                shape = CircleShape,
                                color = if (state.serverRunning) {
                                    MaterialTheme.colorScheme.tacticalListening.copy(alpha = 0.16f)
                                } else {
                                    MaterialTheme.colorScheme.tacticalWarning.copy(alpha = 0.16f)
                                },
                                border = BorderStroke(
                                    1.dp,
                                    if (state.serverRunning) MaterialTheme.colorScheme.tacticalListening else MaterialTheme.colorScheme.tacticalWarning,
                                ),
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
                                            .background(
                                                if (state.serverRunning) MaterialTheme.colorScheme.tacticalListening else MaterialTheme.colorScheme.tacticalWarning,
                                            ),
                                    )
                                    Text(
                                        text = if (state.serverRunning) "${state.realTimeTransportState.uppercase(Locale.US)} • ${state.port}" else "STANDBY",
                                        style = HostMonoSmStyle,
                                        fontWeight = FontWeight.Bold,
                                        color = if (state.serverRunning) MaterialTheme.colorScheme.tacticalListening else MaterialTheme.colorScheme.tacticalWarning,
                                    )
                                }
                            }
                        }

                        EndpointCopyRow(
                            label = "TAILSCALE MESH (android-device)",
                            address = tailscaleAddr,
                            accent = MaterialTheme.colorScheme.tacticalPrimary,
                            onCopy = {
                                copyHostTextToClipboard(context, "Tailscale Host", "android-device:8765 ($tailscaleAddr)")
                                scope.launch { snackbarHostState.showSnackbar("Copied android-device ($tailscaleAddr)") }
                            },
                        )

                        EndpointCopyRow(
                            label = "LOCAL NETWORK (PORT 8765)",
                            address = lanAddr,
                            accent = MaterialTheme.colorScheme.tacticalListening,
                            onCopy = {
                                copyHostTextToClipboard(context, "Local Host", lanAddr)
                                scope.launch { snackbarHostState.showSnackbar("Copied $lanAddr") }
                            },
                        )
                    }
                }
            }

            // 2x2 Hardware Health Grid
            item(key = "health_grid") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        TacticalHealthTile(
                            modifier = Modifier.weight(1f),
                            icon = StreamHubIcons.BatteryCharging,
                            label = "BATTERY",
                            value = if (batteryPct != null) "$batteryPct%" else "--%",
                            detail = if (isCharging) "AC Charging" else "On Battery",
                            accent = if ((batteryPct
                                    ?: 100) <= 20
                            ) MaterialTheme.colorScheme.tacticalWarning else MaterialTheme.colorScheme.tacticalListening,
                            onClick = onOpenSurvivalSheet,
                        )
                        TacticalHealthTile(
                            modifier = Modifier.weight(1f),
                            icon = StreamHubIcons.Thermostat,
                            label = "THERMAL",
                            value = if (batteryTempC != null) {
                                String.format(Locale.US, "%.1f°C", batteryTempC)
                            } else {
                                "--°C"
                            },
                            detail = if (state.survivalProfileActive) "Survival Active" else state.adaptiveStreamSummary,
                            accent = if ((batteryTempC
                                    ?: 0f) >= 40f || state.survivalProfileActive
                            ) {
                                MaterialTheme.colorScheme.tacticalWarning
                            } else {
                                MaterialTheme.colorScheme.tacticalPrimary
                            },
                            onClick = onOpenSurvivalSheet,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        TacticalHealthTile(
                            modifier = Modifier.weight(1f),
                            icon = StreamHubIcons.Videocam,
                            label = "H.264 PIPELINE",
                            value = fpsEstimate,
                            detail = "${state.videoCodecMode.label} • ${state.streamQuality.label}",
                            accent = if (state.cameraStreaming) MaterialTheme.colorScheme.tacticalListening else MaterialTheme.colorScheme.tacticalTextSecondary,
                            onClick = onOpenControlPanel,
                        )
                        TacticalHealthTile(
                            modifier = Modifier.weight(1f),
                            icon = StreamHubIcons.Router,
                            label = "VIEWERS",
                            value = state.connectedViewers.toString(),
                            detail = "Direct Socket",
                            accent = if (state.connectedViewers > 0) MaterialTheme.colorScheme.tacticalPrimary else MaterialTheme.colorScheme.tacticalTextSecondary,
                            onClick = onOpenControlPanel,
                        )
                    }
                }
            }

            // #060E20 Live Agent Log Terminal
            item(key = "agent_log_terminal") {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.tacticalCard,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.tacticalBorder),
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
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    imageVector = StreamHubIcons.Terminal,
                                    contentDescription = "Live agent log terminal",
                                    tint = MaterialTheme.colorScheme.tacticalPrimary,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = "LIVE AGENT LOG TERMINAL",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.tacticalTextSecondary,
                                )
                            }
                            Text(
                                text = "${state.logs.size} events",
                                style = HostMonoSmStyle,
                                color = MaterialTheme.colorScheme.tacticalPrimary,
                            )
                        }

                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.tacticalTerminal,
                            border = BorderStroke(
                                1.dp,
                                MaterialTheme.colorScheme.tacticalBorder.copy(alpha = 0.7f)
                            ),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                val recentLogs = state.logs.take(8)
                                if (recentLogs.isEmpty()) {
                                    Text(
                                        text = "[BOOT] HostMonitorService ready on 0.0.0.0:${state.port}",
                                        style = HostMonoSmStyle,
                                        color = MaterialTheme.colorScheme.tacticalListening,
                                    )
                                    Text(
                                        text = "[NET] Tailscale $tailscaleAddr • LAN $lanAddr",
                                        style = HostMonoSmStyle,
                                        color = MaterialTheme.colorScheme.tacticalPrimary,
                                    )
                                } else {
                                    recentLogs.forEach { entry ->
                                        val time = formatLocalTime(entry.timestampMs)
                                        Text(
                                            text = "[$time] ${entry.title}: ${entry.detail}",
                                            style = HostMonoSmStyle,
                                            color = if (entry.isError) {
                                                MaterialTheme.colorScheme.tacticalWarning
                                            } else {
                                                MaterialTheme.colorScheme.tacticalTextPrimary
                                            },
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Primary 48dp Open Host Control Panel CTA
            item(key = "open_control_panel_cta") {
                Button(
                    onClick = onOpenControlPanel,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.tacticalPrimary,
                        contentColor = MaterialTheme.colorScheme.tacticalOnPrimary,
                    ),
                ) {
                    Icon(
                        imageVector = StreamHubIcons.Tune,
                        contentDescription = "Open Host Control Panel",
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Open Host Control Panel",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
    }
}

@Composable
private fun EndpointCopyRow(
    label: String,
    address: String,
    accent: Color,
    onCopy: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.tacticalTerminal,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.tacticalBorder.copy(alpha = 0.75f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.tacticalTextSecondary,
                )
                Text(
                    text = address,
                    style = HostMonoMdStyle,
                    color = accent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            TacticalIconButton(
                icon = StreamHubIcons.Copy,
                contentDescription = "Copy $label address",
                tint = accent,
                containerColor = MaterialTheme.colorScheme.tacticalRow,
                borderColor = MaterialTheme.colorScheme.tacticalBorder,
                onClick = onCopy,
            )
        }
    }
}

@Composable
private fun TacticalHealthTile(
    icon: ImageVector,
    label: String,
    value: String,
    detail: String,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        modifier = modifier
            .heightIn(min = 104.dp)
            .semantics {
                contentDescription = label
                role = Role.Button
            },
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.tacticalCard,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.tacticalBorder),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.tacticalTextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = value,
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.tacticalTextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = detail,
                style = HostMonoSmStyle,
                color = accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/* ============================ Previews ============================ */

@Preview(showBackground = true, name = "HostAgentDashboardScreen — Dark")
@Composable
private fun PreviewHostAgentDashboardScreen() {
    KonnectedHostTheme(darkTheme = true) {
        HostAgentDashboardScreen(
            state = HostUiState(
                serverRunning = true,
                port = 8765,
                connectedViewers = 3,
                cameraStreaming = true,
                audioStreaming = false,
                screenStreaming = false,
                forensicArchive = com.shamim.remotemonitor.host.ForensicArchiveStats(),
                videoCodecMode = VideoCodecMode.H264,
                streamQuality = StreamQuality.HIGH,
                latestTelemetry = null,
                survivalProfileActive = false,
                adaptiveStreamSummary = "Nominal",
                logs = emptyList<ActivityLogEntry>(),
                activeCameraLabel = "Back Camera",
                cameraLens = com.shamim.remotemonitor.protocol.CameraLens.BACK,
                motionDetected = false,
                motionScore = 0f,
                motionActivitySummary = "",
                motionTrackingEnabled = false,
                motionSummary = com.shamim.remotemonitor.protocol.MotionSceneSummary(),
                motionLocation = "",
                presenceConfidence = 0,
                audioLevelDb = -96f,
                audioActive = false,
                effectiveFps = 30,
                effectiveBitrateKbps = 2400,
                droppedVideoFrames = 0L,
                pendingVideoFrames = 0,
                pairingPin = "123456",
                localIps = listOf("100.80.120.118"),
                realTimeTransportState = "LISTENING",
                blackoutDimmerEnabled = false,
            ),
            onSelectTab = {},
            onOpenControlPanel = {},
            onOpenSurvivalSheet = {},
            onOpenStreamHub = {},
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
        )
    }
}
