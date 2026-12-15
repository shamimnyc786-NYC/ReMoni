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
import com.shamim.remotemonitor.ui.theme.tacticalCanvas
import com.shamim.remotemonitor.ui.theme.tacticalTextPrimary

@Composable
fun HostDiagnosticsSetupScreen(
    state: HostUiState,
    onSelectTab: (HostTacticalTab) -> Unit,
    onRegeneratePin: () -> String,
    onToggleMotionTracking: (Boolean) -> Unit,
    onExportDiagnostics: () -> Pair<Boolean, String>,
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
                    title = "Diagnostics & Setup",
                    subtitle = "PAIRING • PERMISSIONS • SENSOR FUSION",
                    survivalActive = state.survivalProfileActive,
                    thermalTempC = state.latestTelemetry?.batteryTempC,
                    onOpenSurvivalSheet = onOpenSurvivalSheet,
                    onOpenStreamHub = onOpenStreamHub,
                )
                PrimaryTabRow(selectedTabIndex = section, modifier = Modifier.fillMaxWidth()) {
                    listOf("Sensors", "Pairing & Permissions").forEachIndexed { index, label ->
                        Tab(selected = section == index, onClick = { section = index }, text = { Text(label) })
                    }
                }
            }
        },
        bottomBar = { HostTacticalBottomBar(HostTacticalTab.DIAGNOSTICS_SETUP, onSelectTab) },
    ) { padding ->
        when (section) {
            0 -> SensorFusionDiagnosticsScreen(
                state, onSelectTab, onToggleMotionTracking, onExportDiagnostics,
                onOpenSurvivalSheet, onOpenStreamHub, modifier = Modifier.padding(padding),
            )
            else -> PairingPermissionsScreen(
                state, onSelectTab, onRegeneratePin, onOpenSurvivalSheet, onOpenStreamHub,
                modifier = Modifier.padding(padding),
            )
        }
    }
}
