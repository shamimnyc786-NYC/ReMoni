package com.shamim.remotemonitor.viewer.ui.screens.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.shamim.remotemonitor.analysis.TranscriberProviderId
import com.shamim.remotemonitor.viewer.ViewerClient
import com.shamim.remotemonitor.viewer.ViewerUiState
import com.shamim.remotemonitor.viewer.ui.screens.common.KonnectedBottomNavBar
import com.shamim.remotemonitor.viewer.ui.screens.common.KonnectedTopBarActions
import com.shamim.remotemonitor.viewer.ui.screens.dashboard.DashboardNavTab
import kotlinx.coroutines.launch

@Composable
fun UnifiedSettingsRoute(
    onSelectNavTab: (DashboardNavTab) -> Unit,
    onOpenForensicRecordings: () -> Unit,
    onOpenHostDetails: () -> Unit,
    onOpenMotionAlerts: () -> Unit,
    onOpenAdvancedTools: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val client = remember(context) { ViewerClient.getInstance(context) }
    val state by client.uiState.collectAsStateWithLifecycle()
    UnifiedSettingsScreen(state, onSelectNavTab, onOpenForensicRecordings, onOpenHostDetails, onOpenMotionAlerts, onOpenAdvancedTools, modifier)
}

@Composable
fun UnifiedSettingsScreen(
    state: ViewerUiState,
    onSelectNavTab: (DashboardNavTab) -> Unit,
    onOpenForensicRecordings: () -> Unit,
    onOpenHostDetails: () -> Unit,
    onOpenMotionAlerts: () -> Unit,
    onOpenAdvancedTools: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val client = remember(context) { ViewerClient.getInstance(context) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val titles = listOf("General", "Audio & AI", "System")
    Scaffold(
        modifier = modifier.fillMaxSize(),
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            Column {
                TopAppBar(
                    title = { Text("Unified Settings") },
                    actions = {
                        KonnectedTopBarActions(
                            onDiagnosticsClick = onOpenForensicRecordings,
                            onProfileClick = { tab = 1 },
                        )
                    },
                )
                PrimaryTabRow(selectedTabIndex = tab) {
                    titles.forEachIndexed { index, title ->
                        Tab(selected = tab == index, onClick = { tab = index }, text = { Text(title) })
                    }
                }
            }
        },
        bottomBar = { KonnectedBottomNavBar(DashboardNavTab.SETTINGS, onSelectNavTab) },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when (tab) {
                0 -> SettingsScreen(
                    state = state,
                    onSelectNavTab = onSelectNavTab,
                    onOpenTranscriptionSettings = { tab = 1 },
                    onOpenForensicRecordings = onOpenForensicRecordings,
                    onOpenHostDetails = onOpenHostDetails,
                    onOpenMotionAlerts = onOpenMotionAlerts,
                    onOpenAdvancedTools = onOpenAdvancedTools,
                    onToggleBilingualCaptions = client::setLiveCaptionsEnabled,
                    onToggleAutoReconnect = client::setAutoReconnect,
                    onToggleWatchdog = client::setWatchdogEnabled,
                    onToggleHumFilter = client::setAudioHumFilterEnabled,
                )
                1 -> TranscriptionSettingsScreen(
                    state = state,
                    snackbarHostState = snackbar,
                    onBack = { tab = 0 },
                    onSelectProvider = { id ->
                        client.setProviderEnabled(id, enabled = true)
                        client.setPrimaryProvider(id)
                    },
                    onUpdateFreeLlmUrl = { url ->
                        client.updateProviderBaseUrl(TranscriberProviderId.FREE_LLM_API, url)
                        scope.launch { snackbar.showSnackbar("Saved FreeLLMAPI endpoint: $url") }
                    },
                    onTestProvider = { id ->
                        scope.launch { snackbar.showSnackbar(client.testTranscriberProvider(id).second) }
                    },
                    onToggleVerbatimMode = client::setTranscriptContextCarryover,
                    onToggleStrictVad = client::setTranscriptVadTrim,
                )
                else -> SettingsScreen(
                    state = state,
                    onSelectNavTab = onSelectNavTab,
                    onOpenTranscriptionSettings = { tab = 1 },
                    onOpenForensicRecordings = onOpenForensicRecordings,
                    onOpenHostDetails = onOpenHostDetails,
                    onOpenMotionAlerts = onOpenMotionAlerts,
                    onOpenAdvancedTools = onOpenAdvancedTools,
                    onToggleBilingualCaptions = client::setLiveCaptionsEnabled,
                    onToggleAutoReconnect = client::setAutoReconnect,
                    onToggleWatchdog = client::setWatchdogEnabled,
                    onToggleHumFilter = client::setAudioHumFilterEnabled,
                )
            }
        }
    }
}
