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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.shamim.remotemonitor.host.HostUiState
import com.shamim.remotemonitor.ui.formatLocalTime
import com.shamim.remotemonitor.ui.screens.streamhub.StreamHubIcons
import com.shamim.remotemonitor.ui.theme.HostMonoMdStyle
import com.shamim.remotemonitor.ui.theme.HostMonoSmStyle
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
        containerColor = TacticalPalette.Canvas,
        contentColor = TacticalPalette.TextPrimary,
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
                    color = TacticalPalette.Card,
                    border = BorderStroke(1.dp, TacticalPalette.Border),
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
                                color = TacticalPalette.TextSecondary,
                            )
                            Surface(
                                shape = CircleShape,
                                color = if (state.serverRunning) {
                                    TacticalPalette.Listening.copy(alpha = 0.16f)
                                } else {
                                    TacticalPalette.Warning.copy(alpha = 0.16f)
                                },
                                border = BorderStroke(
                                    1.dp,
                                    if (state.serverRunning) TacticalPalette.Listening else TacticalPalette.Warning,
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
                                                if (state.serverRunning) TacticalPalette.Listening else TacticalPalette.Warning,
                                            ),
                                    )
                                    Text(
                                        text = if (state.serverRunning) "${state.realTimeTransportState.uppercase(Locale.US)} • ${state.port}" else "STANDBY",
                                        style = HostMonoSmStyle,
                                        fontWeight = FontWeight.Bold,
                                        color = if (state.serverRunning) TacticalPalette.Listening else TacticalPalette.Warning,
                                    )
                                }
                            }
                        }

                        EndpointCopyRow(
                            label = "TAILSCALE MESH (android-device)",
                            address = tailscaleAddr,
                            accent = TacticalPalette.Primary,
                            onCopy = {
                                copyHostTextToClipboard(context, "Tailscale Host", "android-device:8765 ($tailscaleAddr)")
                                scope.launch { snackbarHostState.showSnackbar("Copied android-device ($tailscaleAddr)") }
                            },
                        )

                        EndpointCopyRow(
                            label = "LOCAL NETWORK (PORT 8765)",
                            address = lanAddr,
                            accent = TacticalPalette.Listening,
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
                            ) TacticalPalette.Warning else TacticalPalette.Listening,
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
                                TacticalPalette.Warning
                            } else {
                                TacticalPalette.Primary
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
                            accent = if (state.cameraStreaming) TacticalPalette.Listening else TacticalPalette.TextSecondary,
                            onClick = onOpenControlPanel,
                        )
                        TacticalHealthTile(
                            modifier = Modifier.weight(1f),
                            icon = StreamHubIcons.Router,
                            label = "VIEWERS",
                            value = state.connectedViewers.toString(),
                            detail = "Direct Socket",
                            accent = if (state.connectedViewers > 0) TacticalPalette.Primary else TacticalPalette.TextSecondary,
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
                    color = TacticalPalette.Card,
                    border = BorderStroke(1.dp, TacticalPalette.Border),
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
                                    contentDescription = null,
                                    tint = TacticalPalette.Primary,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = "LIVE AGENT LOG TERMINAL",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = TacticalPalette.TextSecondary,
                                )
                            }
                            Text(
                                text = "${state.logs.size} events",
                                style = HostMonoSmStyle,
                                color = TacticalPalette.Primary,
                            )
                        }

                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            color = TacticalPalette.Terminal,
                            border = BorderStroke(1.dp, TacticalPalette.Border.copy(alpha = 0.7f)),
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
                                        color = TacticalPalette.Listening,
                                    )
                                    Text(
                                        text = "[NET] Tailscale $tailscaleAddr • LAN $lanAddr",
                                        style = HostMonoSmStyle,
                                        color = TacticalPalette.Primary,
                                    )
                                } else {
                                    recentLogs.forEach { entry ->
                                        val time = formatLocalTime(entry.timestampMs)
                                        Text(
                                            text = "[$time] ${entry.title}: ${entry.detail}",
                                            style = HostMonoSmStyle,
                                            color = if (entry.isError) {
                                                TacticalPalette.Warning
                                            } else {
                                                TacticalPalette.TextPrimary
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
                        containerColor = TacticalPalette.Primary,
                        contentColor = TacticalPalette.OnPrimary,
                    ),
                ) {
                    Icon(
                        imageVector = StreamHubIcons.Tune,
                        contentDescription = null,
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
        color = TacticalPalette.Terminal,
        border = BorderStroke(1.dp, TacticalPalette.Border.copy(alpha = 0.75f)),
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
                    color = TacticalPalette.TextSecondary,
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
                containerColor = TacticalPalette.Row,
                borderColor = TacticalPalette.Border,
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
        modifier = modifier.heightIn(min = 104.dp),
        shape = RoundedCornerShape(14.dp),
        color = TacticalPalette.Card,
        border = BorderStroke(1.dp, TacticalPalette.Border),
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
                    color = TacticalPalette.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = value,
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                color = TacticalPalette.TextPrimary,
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
