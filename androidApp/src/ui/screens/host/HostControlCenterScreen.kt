package com.shamim.remotemonitor.ui.screens.host

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.shamim.remotemonitor.host.HostUiState
import com.shamim.remotemonitor.protocol.StreamQuality
import com.shamim.remotemonitor.protocol.VideoCodecMode
import com.shamim.remotemonitor.ui.theme.tacticalCanvas
import com.shamim.remotemonitor.ui.theme.tacticalTextPrimary

@Composable
fun HostControlCenterScreen(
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
    var section by rememberSaveable { mutableIntStateOf(0) }
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.tacticalCanvas,
        contentColor = MaterialTheme.colorScheme.tacticalTextPrimary,
        topBar = {
            Column {
                HostTacticalTopBar(
                    title = "Host Control Center",
                    subtitle = if (state.serverRunning) "LISTENING • TCP ${state.port} • ${state.connectedViewers} VIEWER(S)" else "DAEMON STANDBY • TCP ${state.port}",
                    survivalActive = state.survivalProfileActive,
                    thermalTempC = state.latestTelemetry?.batteryTempC,
                    onOpenSurvivalSheet = onOpenSurvivalSheet,
                    onOpenStreamHub = onOpenStreamHub,
                )
                PrimaryTabRow(selectedTabIndex = section, modifier = Modifier.fillMaxWidth()) {
                    listOf("Controls", "Agent Status").forEachIndexed { index, label ->
                        Tab(selected = section == index, onClick = { section = index }, text = { Text(label) })
                    }
                }
            }
        },
        bottomBar = {
            HostTacticalBottomBar(HostTacticalTab.CONTROL_CENTER, onSelectTab)
        },
    ) { padding ->
        when (section) {
            0 -> HostControlPanelScreen(
                state, onSelectTab, onToggleServer, onToggleCamera, onToggleAudio, onToggleScreen,
                onToggleForensicArchiver, onSelectQuality, onSelectCodec, onRestartDaemon,
                onEmergencyStop, onOpenSurvivalSheet, onOpenStreamHub,
                modifier = Modifier.padding(padding),
            )
            else -> HostAgentDashboardScreen(
                state, onSelectTab, { section = 0 }, onOpenSurvivalSheet, onOpenStreamHub,
                modifier = Modifier.padding(padding),
            )
        }
    }
}
