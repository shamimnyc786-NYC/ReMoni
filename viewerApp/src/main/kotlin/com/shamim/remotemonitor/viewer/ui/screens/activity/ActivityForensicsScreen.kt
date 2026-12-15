package com.shamim.remotemonitor.viewer.ui.screens.activity

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.shamim.remotemonitor.protocol.CommandAction
import com.shamim.remotemonitor.viewer.ViewerClient
import com.shamim.remotemonitor.viewer.ViewerUiState
import com.shamim.remotemonitor.viewer.ui.screens.alerts.MotionAlertsScreen
import com.shamim.remotemonitor.viewer.ui.screens.common.KonnectedBottomNavBar
import com.shamim.remotemonitor.viewer.ui.screens.common.KonnectedTopBarActions
import com.shamim.remotemonitor.viewer.ui.screens.dashboard.DashboardNavTab
import com.shamim.remotemonitor.viewer.ui.screens.forensic.ForensicRecordingsScreen
import com.shamim.remotemonitor.viewer.ui.screens.hostdetails.HostDetailsScreen
import com.shamim.remotemonitor.viewer.ui.screens.telemetry.TelemetryScreen
import kotlinx.coroutines.launch

@Composable
fun ActivityForensicsRoute(
    onSelectNavTab: (DashboardNavTab) -> Unit,
    onOpenTranscriptionSettings: () -> Unit,
    onOpenAlertTriage: (String, String, String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val client = remember(context) { ViewerClient.getInstance(context) }
    val state by client.uiState.collectAsStateWithLifecycle()
    ActivityForensicsScreen(state, onSelectNavTab, onOpenTranscriptionSettings, onOpenAlertTriage, modifier)
}

@Composable
fun ActivityForensicsScreen(
    state: ViewerUiState,
    onSelectNavTab: (DashboardNavTab) -> Unit,
    onOpenTranscriptionSettings: () -> Unit,
    onOpenAlertTriage: (String, String, String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val client = remember(context) { ViewerClient.getInstance(context) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val titles = listOf("Alerts", "Forensics", "Telemetry", "Host Specs")
    LaunchedEffect(Unit) { client.refreshForensicSegments() }
    Scaffold(
        modifier = modifier.fillMaxSize(),
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            Column {
                TopAppBar(
                    title = { Text("Activity & System Health") },
                    actions = {
                        KonnectedTopBarActions(
                            onDiagnosticsClick = { tab = 2 },
                            onProfileClick = onOpenTranscriptionSettings,
                            alertCount = state.monitorEvents.size,
                        ) { tab = 0 }
                    },
                )
                PrimaryTabRow(selectedTabIndex = tab) {
                    titles.forEachIndexed { index, title ->
                        Tab(selected = tab == index, onClick = { tab = index }, text = { Text(title) })
                    }
                }
            }
        },
        bottomBar = {
            KonnectedBottomNavBar(DashboardNavTab.ACTIVITY, onSelectNavTab)
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when (tab) {
                0 -> MotionAlertsScreen(
                    state = state,
                    onBack = {},
                    onSelectNavTab = onSelectNavTab,
                    onOpenForensicRecordings = { tab = 1 },
                    onOpenTranscriptionSettings = onOpenTranscriptionSettings,
                    onClearAll = client::clearMonitorEvents,
                    onOpenAlertTriage = onOpenAlertTriage,
                )
                1 -> ForensicRecordingsScreen(
                    state = state,
                    snackbarHostState = snackbar,
                    onBack = {},
                    onRefresh = client::refreshForensicSegments,
                    onDownloadSegment = client::downloadForensicSegment,
                    onExportSegment = { id ->
                        scope.launch { snackbar.showSnackbar(client.exportForensicSegment(id).second) }
                    },
                    onExportLiveAudioWav = {
                        scope.launch { snackbar.showSnackbar(client.saveRecentAudioClip(seconds = 30).second) }
                    },
                )
                2 -> TelemetryScreen(
                    state = state,
                    onSelectNavTab = onSelectNavTab,
                    onOpenForensicRecordings = { tab = 1 },
                    onOpenTranscriptionSettings = onOpenTranscriptionSettings,
                    onOpenHostDetails = { tab = 3 },
                )
                else -> HostDetailsScreen(
                    state = state,
                    cameraFrameFlow = client.cameraFrameFlow,
                    snackbarHostState = snackbar,
                    onBack = {},
                    onSelectNavTab = onSelectNavTab,
                    onOpenForensicRecordings = { tab = 1 },
                    onOpenTranscriptionSettings = onOpenTranscriptionSettings,
                    onShareAddress = { addr ->
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        @Suppress("UsePropertyAccessSyntax")
                        clipboard?.setPrimaryClip(ClipData.newPlainText("KonnectedHost Address", addr))
                        scope.launch { snackbar.showSnackbar("Copied $addr") }
                    },
                    onToggleStream = {
                        val action = if (state.telemetry?.cameraStreaming == true) CommandAction.STOP_CAMERA else CommandAction.START_CAMERA
                        client.sendCommand(action, "")
                    },
                    onRunDiagnostics = {
                        client.sendCommand(CommandAction.PING, "")
                        client.sendCommand(CommandAction.REQUEST_DIAGNOSTICS, "")
                        scope.launch { snackbar.showSnackbar(client.exportDiagnosticsBundle().second) }
                    },
                    onRestartStream = {
                        client.sendCommand(CommandAction.STOP_CAMERA, "")
                        client.sendCommand(CommandAction.START_CAMERA, "")
                    },
                )
            }
        }
    }
}
