package com.shamim.remotemonitor.ui.screens.host

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.shamim.remotemonitor.host.HostUiState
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
 * Phase C `sensor_fusion_diagnostics` (Tactical Slate Glass for Galaxy A56):
 * - Fused Presence `ACTIVE` hero card + `CONF XX%` badge
 * - IMU Accelerometer / Device Motion Telemetry
 * - Edge Acoustic VAD dBFS level meter
 * - Vision Motion & Person Detection diagnostics + toggle
 * - 48dp `Export Diagnostic Snapshot` CTA
 */
@Composable
fun SensorFusionDiagnosticsScreen(
    state: HostUiState,
    onSelectTab: (HostTacticalTab) -> Unit,
    onToggleMotionTracking: (Boolean) -> Unit,
    onExportDiagnostics: () -> Pair<Boolean, String>,
    onOpenSurvivalSheet: () -> Unit,
    onOpenStreamHub: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    val presenceActive = state.presenceConfidence >= 50 || state.motionDetected || state.audioActive
    val confPct = state.presenceConfidence.coerceIn(0, 100)
    val audioFraction = ((state.audioLevelDb + 72f) / 72f).coerceIn(0f, 1f)
    val imuFraction = (state.imuAccelMps2 / 6f).coerceIn(0f, 1f)
    val motionFraction = state.motionScore.coerceIn(0f, 1f)

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.tacticalCanvas,
        contentColor = MaterialTheme.colorScheme.tacticalTextPrimary,
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            HostTacticalTopBar(
                title = "Sensor Fusion Diagnostics",
                subtitle = "IMU + EDGE ACOUSTIC VAD + VISION",
                survivalActive = state.survivalProfileActive,
                thermalTempC = state.latestTelemetry?.batteryTempC,
                onOpenSurvivalSheet = onOpenSurvivalSheet,
                onOpenStreamHub = onOpenStreamHub,
            )
        },
        bottomBar = {
            HostTacticalBottomBar(
                selectedTab = HostTacticalTab.SENSORS,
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
            // Fused Presence Hero Card
            item(key = "fusion_hero") {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.tacticalCard,
                    border = BorderStroke(
                        1.5.dp,
                        if (presenceActive) MaterialTheme.colorScheme.tacticalListening else MaterialTheme.colorScheme.tacticalBorder,
                    ),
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
                                    imageVector = StreamHubIcons.Sensors,
                                    contentDescription = null,
                                    tint = if (presenceActive) MaterialTheme.colorScheme.tacticalListening else MaterialTheme.colorScheme.tacticalPrimary,
                                    modifier = Modifier.size(22.dp),
                                )
                                Text(
                                    text = if (presenceActive) "FUSED PRESENCE ACTIVE" else "FUSED PRESENCE STANDBY",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                            Surface(
                                shape = CircleShape,
                                color = if (presenceActive) {
                                    MaterialTheme.colorScheme.tacticalListening.copy(alpha = 0.18f)
                                } else {
                                    MaterialTheme.colorScheme.tacticalRow
                                },
                            ) {
                                Text(
                                    text = "CONF $confPct%",
                                    style = HostMonoSmStyle,
                                    fontWeight = FontWeight.Bold,
                                    color = if (presenceActive) MaterialTheme.colorScheme.tacticalListening else MaterialTheme.colorScheme.tacticalPrimary,
                                    modifier = Modifier.padding(
                                        horizontal = 10.dp,
                                        vertical = 4.dp
                                    ),
                                )
                            }
                        }

                        Text(
                            text = state.lastPresenceSummary.ifBlank {
                                "Monitoring IMU stability, 16kHz Edge VAD, and Camera2 motion vectors."
                            },
                            style = HostMonoSmStyle,
                            color = MaterialTheme.colorScheme.tacticalTextSecondary,
                        )
                    }
                }
            }

            // IMU Accelerometer / Tilt Diagnostics
            item(key = "imu_card") {
                SensorChannelCard(
                    icon = StreamHubIcons.Speed,
                    title = "IMU Tilt & Vibration Guard",
                    badge = if (state.imuMoving) "DEVICE MOVING" else "STATIONARY",
                    badgeColor = if (state.imuMoving) MaterialTheme.colorScheme.tacticalWarning else MaterialTheme.colorScheme.tacticalListening,
                    primaryMetric = String.format(Locale.US, "%.2f m/s²", state.imuAccelMps2),
                    detail = if (state.imuMoving) {
                        "Suppressing camera shake false alarms"
                    } else {
                        "Tripod / mount stable — clean motion baseline"
                    },
                    fraction = imuFraction,
                    barColor = if (state.imuMoving) MaterialTheme.colorScheme.tacticalWarning else MaterialTheme.colorScheme.tacticalPrimary,
                )
            }

            // Edge Acoustic VAD Diagnostics
            item(key = "acoustic_card") {
                SensorChannelCard(
                    icon = StreamHubIcons.Mic,
                    title = "Edge Acoustic VAD",
                    badge = if (state.audioActive) "VOICE / SOUND" else "QUIET",
                    badgeColor = if (state.audioActive) MaterialTheme.colorScheme.tacticalListening else MaterialTheme.colorScheme.tacticalTextSecondary,
                    primaryMetric = String.format(Locale.US, "%.1f dBFS", state.audioLevelDb),
                    detail = if (state.audioStreaming) {
                        "16kHz PCM ring buffer streaming + pre/post roll armed"
                    } else {
                        "Enable Ambient Mic in Control Panel for live VAD"
                    },
                    fraction = audioFraction,
                    barColor = if (state.audioActive) MaterialTheme.colorScheme.tacticalListening else MaterialTheme.colorScheme.tacticalPrimary,
                )
            }

            // Vision Motion & Person Detection Card
            item(key = "vision_card") {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.tacticalRow,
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
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Vision Motion & Subject Tracker",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.tacticalTextPrimary,
                                )
                                Text(
                                    text = state.motionActivitySummary.ifBlank {
                                        if (state.motionTrackingEnabled) "Scene scanning active" else "Tracker paused"
                                    },
                                    style = HostMonoSmStyle,
                                    color = MaterialTheme.colorScheme.tacticalTextSecondary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Switch(
                                checked = state.motionTrackingEnabled,
                                onCheckedChange = onToggleMotionTracking,
                                modifier = Modifier.heightIn(min = 48.dp),
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = MaterialTheme.colorScheme.tacticalOnPrimary,
                                    checkedTrackColor = MaterialTheme.colorScheme.tacticalPrimary,
                                ),
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "Regions: ${state.motionSummary.regions.size} • Zone: ${state.motionLocation.ifBlank { "Full Frame" }}",
                                style = HostMonoSmStyle,
                                color = MaterialTheme.colorScheme.tacticalPrimary,
                            )
                            Text(
                                text = String.format(
                                    Locale.US,
                                    "Score %.0f%%",
                                    motionFraction * 100f
                                ),
                                style = HostMonoSmStyle,
                                color = if (state.motionDetected) MaterialTheme.colorScheme.tacticalWarning else MaterialTheme.colorScheme.tacticalTextSecondary,
                            )
                        }

                        LinearProgressIndicator(
                            progress = { motionFraction },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(CircleShape),
                            color = if (state.motionDetected) MaterialTheme.colorScheme.tacticalWarning else MaterialTheme.colorScheme.tacticalPrimary,
                            trackColor = MaterialTheme.colorScheme.tacticalTerminal,
                            strokeCap = StrokeCap.Round,
                            drawStopIndicator = {},
                        )
                    }
                }
            }

            // Export Diagnostic Snapshot CTA
            item(key = "export_diagnostics_cta") {
                Button(
                    onClick = {
                        val (_, msg) = onExportDiagnostics()
                        scope.launch { snackbarHostState.showSnackbar(msg) }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 50.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.tacticalPrimary,
                        contentColor = MaterialTheme.colorScheme.tacticalOnPrimary,
                    ),
                ) {
                    Icon(
                        StreamHubIcons.MonitorHeart,
                        contentDescription = "Export diagnostic snapshot JSON",
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        "Export Diagnostic Snapshot JSON",
                        style = HostMonoMdStyle,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

@Composable
private fun SensorChannelCard(
    icon: ImageVector,
    title: String,
    badge: String,
    badgeColor: Color,
    primaryMetric: String,
    detail: String,
    fraction: Float,
    barColor: Color,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.tacticalRow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.tacticalBorder),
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
                        icon,
                        contentDescription = null,
                        tint = barColor,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.tacticalTextPrimary,
                    )
                }
                Surface(
                    shape = CircleShape,
                    color = badgeColor.copy(alpha = 0.16f),
                ) {
                    Text(
                        text = badge,
                        style = HostMonoSmStyle,
                        fontWeight = FontWeight.Bold,
                        color = badgeColor,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
            Text(
                text = primaryMetric,
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.tacticalTextPrimary,
            )
            LinearProgressIndicator(
                progress = { fraction },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(CircleShape),
                color = barColor,
                trackColor = MaterialTheme.colorScheme.tacticalTerminal,
                strokeCap = StrokeCap.Round,
                drawStopIndicator = {},
            )
            Text(
                text = detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.tacticalTextSecondary,
            )
        }
    }
}

/* ============================ Previews ============================ */

@Preview(showBackground = true, name = "SensorFusionDiagnosticsScreen — Dark")
@Composable
private fun PreviewSensorFusionDiagnosticsScreen() {
    KonnectedHostTheme(darkTheme = true) {
        SensorFusionDiagnosticsScreen(
            state = HostUiState(
                presenceConfidence = 75,
                motionDetected = true,
                audioActive = false,
                audioLevelDb = -45f,
                audioStreaming = false,
                imuAccelMps2 = 1.2f,
                imuMoving = false,
                motionScore = 0.6f,
                motionActivitySummary = "Person detected at center zone",
                motionTrackingEnabled = true,
                motionLocation = "Center",
                motionSummary = com.shamim.remotemonitor.protocol.MotionSceneSummary(regions = listOf()),
                lastPresenceSummary = "Fused presence active — IMU + VAD + Vision",
                latestTelemetry = null,
                survivalProfileActive = false,
                adaptiveStreamSummary = "Nominal",
                logs = emptyList(),
                cameraStreaming = false,
                streamQuality = com.shamim.remotemonitor.protocol.StreamQuality.MEDIUM,
                videoCodecMode = com.shamim.remotemonitor.protocol.VideoCodecMode.H264,
                serverRunning = false,
                port = 8765,
                connectedViewers = 0,
                localIps = emptyList(),
                realTimeTransportState = "Offline",
                activeCameraLabel = "",
                cameraLens = com.shamim.remotemonitor.protocol.CameraLens.BACK,
                screenStreaming = false,
                forensicArchive = com.shamim.remotemonitor.host.ForensicArchiveStats(),
                droppedVideoFrames = 0L,
                pendingVideoFrames = 0,
                effectiveBitrateKbps = 0,
                effectiveFps = 0,
                pairingPin = "",
                blackoutDimmerEnabled = false,
            ),
            onSelectTab = {},
            onToggleMotionTracking = {},
            onExportDiagnostics = { Pair(false, "") },
            onOpenSurvivalSheet = {},
            onOpenStreamHub = {},
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
        )
    }
}
