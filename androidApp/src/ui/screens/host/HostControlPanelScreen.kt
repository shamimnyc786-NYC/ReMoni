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
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.shamim.remotemonitor.host.HostUiState
import com.shamim.remotemonitor.protocol.StreamQuality
import com.shamim.remotemonitor.protocol.VideoCodecMode
import com.shamim.remotemonitor.ui.screens.streamhub.StreamHubIcons
import com.shamim.remotemonitor.ui.theme.HostMonoMdStyle
import com.shamim.remotemonitor.ui.theme.HostMonoSmStyle
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Phase C `host_control_panel` (Tactical Slate Glass for Galaxy A56):
 * - `HostMonitorService` `LISTENING • 8765` hero card + 80x48dp master toggle
 * - 56dp hardware pipeline rows (Camera2 H.264, Ambient 16kHz PCM Mic, Screen Mirror, Forensic Archiver)
 * - 48dp H.264 profile chips (`720p`, `1080p`, `Adaptive Bitrate`)
 * - Stacked 48dp `Restart Host Daemon` & `Emergency Stop All Streams` CTAs
 */
@Composable
fun HostControlPanelScreen(
    state: HostUiState,
    onSelectTab: (HostTacticalTab) -> Unit,
    onToggleServer: (Boolean) -> Unit,
    onToggleCamera: (Boolean) -> Unit,
    onToggleAudio: (Boolean) -> Unit,
    onToggleScreen: (Boolean) -> Unit,
    onToggleForensicArchiver: (Boolean) -> Unit,
    onSelectQuality: (StreamQuality) -> Unit,
    onSelectCodec: (VideoCodecMode) -> Unit,
    onRestartDaemon: () -> Unit,
    onEmergencyStop: () -> Unit,
    onOpenSurvivalSheet: () -> Unit,
    onOpenStreamHub: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = TacticalPalette.Canvas,
        contentColor = TacticalPalette.TextPrimary,
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            val deviceModel = android.os.Build.MODEL.ifBlank { "ANDROID DEVICE" }
            HostTacticalTopBar(
                title = "Host Control Panel",
                subtitle = "${deviceModel.uppercase()} HARDWARE PIPELINES",
                survivalActive = state.survivalProfileActive,
                thermalTempC = state.latestTelemetry?.batteryTempC,
                onOpenSurvivalSheet = onOpenSurvivalSheet,
                onOpenStreamHub = onOpenStreamHub,
            )
        },
        bottomBar = {
            HostTacticalBottomBar(
                selectedTab = HostTacticalTab.CONTROL,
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
            // HostMonitorService Hero Card
            item(key = "service_hero") {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = TacticalPalette.Card,
                    border = BorderStroke(
                        1.5.dp,
                        if (state.serverRunning) TacticalPalette.Listening else TacticalPalette.Border,
                    ),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = if (state.serverRunning) {
                                    TacticalPalette.Listening.copy(alpha = 0.18f)
                                } else {
                                    TacticalPalette.Warning.copy(alpha = 0.16f)
                                },
                            ) {
                                Text(
                                    text = if (state.serverRunning) {
                                        "LISTENING • ${state.port}"
                                    } else {
                                        "SERVICE STOPPED"
                                    },
                                    style = HostMonoSmStyle,
                                    fontWeight = FontWeight.Bold,
                                    color = if (state.serverRunning) {
                                        TacticalPalette.Listening
                                    } else {
                                        TacticalPalette.Warning
                                    },
                                    modifier = Modifier.padding(
                                        horizontal = 10.dp,
                                        vertical = 4.dp
                                    ),
                                )
                            }
                            Text(
                                text = "HostMonitorService",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = "${state.resolveTailscaleAddress()} • ${state.connectedViewers} active client(s)",
                                style = HostMonoSmStyle,
                                color = TacticalPalette.TextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Switch(
                            checked = state.serverRunning,
                            onCheckedChange = onToggleServer,
                            modifier = Modifier
                                .width(64.dp)
                                .heightIn(min = 48.dp),
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = TacticalPalette.OnPrimary,
                                checkedTrackColor = TacticalPalette.Listening,
                                uncheckedThumbColor = TacticalPalette.TextSecondary,
                                uncheckedTrackColor = TacticalPalette.Row,
                                uncheckedBorderColor = TacticalPalette.Border,
                            ),
                        )
                    }
                }
            }

            // 56dp Hardware Pipeline Rows
            item(key = "hardware_rows") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "HARDWARE CAPTURE PIPELINES",
                        style = MaterialTheme.typography.labelMedium,
                        color = TacticalPalette.TextSecondary,
                    )

                    TacticalToggleRow(
                        icon = StreamHubIcons.Videocam,
                        title = "Camera2 H.264 Video",
                        subtitle = if (state.cameraStreaming) {
                            "${state.activeCameraLabel.ifBlank { state.cameraLens.name }} • ${state.videoCodecMode.label}"
                        } else {
                            "Standby • MediaCodec hardware encoder"
                        },
                        checked = state.cameraStreaming,
                        onCheckedChange = onToggleCamera,
                    )

                    TacticalToggleRow(
                        icon = StreamHubIcons.Mic,
                        title = "Ambient 16kHz PCM Audio",
                        subtitle = if (state.audioStreaming) {
                            String.format(
                                Locale.US,
                                "Live • %.1f dBFS • Edge VAD",
                                state.audioLevelDb
                            )
                        } else {
                            "Muted • Tap to stream room audio"
                        },
                        checked = state.audioStreaming,
                        onCheckedChange = onToggleAudio,
                    )

                    TacticalToggleRow(
                        icon = StreamHubIcons.ScreenShare,
                        title = "Screen Mirror (MediaProjection)",
                        subtitle = if (state.screenStreaming) {
                            "Streaming display frames"
                        } else {
                            "Idle • Requires system cast approval"
                        },
                        checked = state.screenStreaming,
                        onCheckedChange = onToggleScreen,
                    )

                    TacticalToggleRow(
                        icon = StreamHubIcons.Lock,
                        title = "Forensic SHA-256 Archiver",
                        subtitle = if (state.forensicArchive.enabled) {
                            "Sealed ${state.forensicArchive.segmentCount} clip(s) • ${state.forensicArchive.totalBytes / 1024L} KB"
                        } else {
                            "Disabled • 60s rolling vault segments"
                        },
                        checked = state.forensicArchive.enabled,
                        onCheckedChange = onToggleForensicArchiver,
                    )
                }
            }

            // H.264 Bitrate & Resolution Profile Chips
            item(key = "h264_profiles") {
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
                            Text(
                                text = "H.264 ENCODER PROFILE",
                                style = MaterialTheme.typography.labelMedium,
                                color = TacticalPalette.TextSecondary,
                            )
                            Text(
                                text = "${state.videoCodecMode.label} • ${state.streamQuality.label}",
                                style = HostMonoSmStyle,
                                color = TacticalPalette.Primary,
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            val profiles = listOf(
                                Triple("720p", StreamQuality.LOW, VideoCodecMode.H264),
                                Triple("1080p", StreamQuality.HIGH, VideoCodecMode.H264),
                                Triple("Adaptive", StreamQuality.MEDIUM, VideoCodecMode.H264),
                            )
                            profiles.forEach { (label, quality, codec) ->
                                val selected =
                                    state.streamQuality == quality && state.videoCodecMode == codec
                                if (selected) {
                                    Button(
                                        onClick = {
                                            onSelectCodec(codec)
                                            onSelectQuality(quality)
                                        },
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 48.dp),
                                        shape = RoundedCornerShape(12.dp),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = TacticalPalette.Primary,
                                            contentColor = TacticalPalette.OnPrimary,
                                        ),
                                        contentPadding = PaddingValues(horizontal = 8.dp),
                                    ) {
                                        Text(label, fontWeight = FontWeight.Bold, maxLines = 1)
                                    }
                                } else {
                                    OutlinedButton(
                                        onClick = {
                                            onSelectCodec(codec)
                                            onSelectQuality(quality)
                                        },
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 48.dp),
                                        shape = RoundedCornerShape(12.dp),
                                        border = BorderStroke(1.dp, TacticalPalette.Border),
                                        contentPadding = PaddingValues(horizontal = 8.dp),
                                    ) {
                                        Text(
                                            label,
                                            color = TacticalPalette.TextPrimary,
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Stacked 48dp Restart Daemon & Emergency Stop CTAs
            item(key = "daemon_actions") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = {
                            onRestartDaemon()
                            scope.launch { snackbarHostState.showSnackbar("Host daemon restarted on TCP ${state.port}") }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 50.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = TacticalPalette.Primary,
                            contentColor = TacticalPalette.OnPrimary,
                        ),
                    ) {
                        Icon(
                            imageVector = StreamHubIcons.Sync,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            "Restart Host Daemon",
                            style = HostMonoMdStyle,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    Button(
                        onClick = {
                            onEmergencyStop()
                            scope.launch { snackbarHostState.showSnackbar("Emergency stop executed — all streams halted") }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 50.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = TacticalPalette.DangerBg,
                            contentColor = TacticalPalette.DangerText,
                        ),
                    ) {
                        Icon(
                            imageVector = StreamHubIcons.Power,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            "Emergency Stop All Streams",
                            style = HostMonoMdStyle,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TacticalToggleRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = TacticalPalette.Row,
        border = BorderStroke(
            1.dp,
            if (checked) TacticalPalette.Primary.copy(alpha = 0.65f) else TacticalPalette.Border,
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                shape = CircleShape,
                color = if (checked) TacticalPalette.Primary.copy(alpha = 0.18f) else TacticalPalette.Card,
                modifier = Modifier.size(40.dp),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (checked) TacticalPalette.Primary else TacticalPalette.TextSecondary,
                    modifier = Modifier.padding(9.dp),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = TacticalPalette.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = HostMonoSmStyle,
                    color = if (checked) TacticalPalette.Listening else TacticalPalette.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                modifier = Modifier.heightIn(min = 48.dp),
                colors = SwitchDefaults.colors(
                    checkedThumbColor = TacticalPalette.OnPrimary,
                    checkedTrackColor = TacticalPalette.Primary,
                    uncheckedThumbColor = TacticalPalette.TextSecondary,
                    uncheckedTrackColor = TacticalPalette.Card,
                    uncheckedBorderColor = TacticalPalette.Border,
                ),
            )
        }
    }
}
