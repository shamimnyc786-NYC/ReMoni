package com.shamim.remotemonitor.viewer

import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.shamim.remotemonitor.protocol.CommandAction
import com.shamim.remotemonitor.protocol.MonitorProtocol
import com.shamim.remotemonitor.viewer.ui.screens.alerts.MotionAlertsRoute
import com.shamim.remotemonitor.viewer.ui.screens.activity.ActivityForensicsRoute
import com.shamim.remotemonitor.viewer.ui.screens.alerts.WatchdogAlertTriageDialog
import com.shamim.remotemonitor.viewer.ui.screens.camera.CameraControlDrawerSheet
import com.shamim.remotemonitor.viewer.ui.screens.captions.LandscapeSplitViewScreen
import com.shamim.remotemonitor.viewer.ui.screens.captions.LiveMonitorRoute
import com.shamim.remotemonitor.viewer.ui.screens.captions.LiveStreamBilingualCaptionsRoute
import com.shamim.remotemonitor.viewer.ui.screens.captions.SpeakerDiarizationSheet
import com.shamim.remotemonitor.viewer.ui.screens.dashboard.DashboardNavTab
import com.shamim.remotemonitor.viewer.ui.screens.dashboard.DashboardHubRoute
import com.shamim.remotemonitor.viewer.ui.screens.devices.DevicesRoute
import com.shamim.remotemonitor.viewer.ui.screens.forensic.ForensicRecordingsRoute
import com.shamim.remotemonitor.viewer.ui.screens.host.HostRoute
import com.shamim.remotemonitor.viewer.ui.screens.hostdetails.HostDetailsRoute
import com.shamim.remotemonitor.viewer.ui.screens.settings.SettingsRoute
import com.shamim.remotemonitor.viewer.ui.screens.settings.TranscriptionSettingsRoute
import com.shamim.remotemonitor.viewer.ui.screens.settings.UnifiedSettingsRoute
import com.shamim.remotemonitor.viewer.ui.screens.telemetry.TelemetryRoute
import com.shamim.remotemonitor.viewer.ui.screens.zones.ZonesRoute
import com.shamim.remotemonitor.viewer.ui.theme.KonnectedTheme

private data class LaunchTarget(
    val host: String = "",
    val port: Int = MonitorProtocol.DEFAULT_PORT,
    val triggerId: Int = 0,
)

private data class WatchdogTriagePayload(
    val title: String,
    val body: String,
    val badge: String,
)

class ViewerMainActivity : ComponentActivity() {
    private var launchTarget by mutableStateOf(LaunchTarget())
    private var fullscreenCameraTrigger by mutableIntStateOf(0)
    private var navigation by mutableStateOf(ViewerNavigationState())
    private val activeDestination: ViewerDestination get() = navigation.current

    private fun openDestination(destination: ViewerDestination) {
        navigation = navigation.open(destination)
    }

    private fun navigateBack() {
        navigation = navigation.back()
    }
    private var advancedTab by mutableStateOf(ViewerTab.AUDIO)
    private var advancedTabTrigger by mutableIntStateOf(0)
    private var pendingWatchdogTriage by mutableStateOf<WatchdogTriagePayload?>(null)

    override fun onStart() {
        super.onStart()
        ViewerClient.getInstance(this).setUiForeground(true)
    }

    override fun onStop() {
        super.onStop()
        ViewerClient.getInstance(this).setUiForeground(false)
        runCatching { window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState != null) {
            navigation = ViewerNavigationState.restore(
                savedInstanceState.getStringArrayList(STATE_NAVIGATION).orEmpty(),
            )
            advancedTab = ViewerTab.entries.firstOrNull {
                it.name == savedInstanceState.getString(STATE_ADVANCED_TAB)
            } ?: ViewerTab.AUDIO
        }
        if (savedInstanceState == null) {
            applyIntent(intent)
        }
        setContent {
            val client = remember { ViewerClient.getInstance(this) }
            val isActivelyStreaming by client.isActivelyStreaming.collectAsStateWithLifecycle()
            val uiState by client.uiState.collectAsStateWithLifecycle()

            LaunchedEffect(isActivelyStreaming) {
                if (isActivelyStreaming) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }

            var showCameraDrawer by remember { mutableStateOf(false) }
            var speakerDiarizationCluster by remember { mutableStateOf<String?>(null) }

            LaunchedEffect(launchTarget.host, launchTarget.port, launchTarget.triggerId) {
                if (launchTarget.host.isNotBlank() && launchTarget.triggerId > 0) {
                    client.connect(launchTarget.host, launchTarget.port)
                }
            }

            val openAdvancedTools: (ViewerTab) -> Unit = { tab ->
                advancedTab = tab
                advancedTabTrigger += 1
                openDestination(ViewerDestination.ADVANCED_TOOLS)
            }

            val openFullscreenCamera: () -> Unit = {
                advancedTab = ViewerTab.LIVE
                advancedTabTrigger += 1
                fullscreenCameraTrigger += 1
                openDestination(ViewerDestination.ADVANCED_TOOLS)
            }

            val handleNavTab: (DashboardNavTab) -> Unit = { tab ->
                val destination = when (tab) {
                    DashboardNavTab.HOST -> ViewerDestination.DASHBOARD_HUB
                    DashboardNavTab.MONITOR -> ViewerDestination.LIVE_MONITOR
                    DashboardNavTab.ACTIVITY -> ViewerDestination.ACTIVITY_FORENSICS
                    DashboardNavTab.SETTINGS -> ViewerDestination.UNIFIED_SETTINGS
                }
                navigation = navigation.selectTopLevel(destination)
            }

            KonnectedTheme {
                when (activeDestination) {
                    ViewerDestination.DASHBOARD_HUB -> {
                        DashboardHubRoute(
                            onSelectNavTab = handleNavTab,
                            onOpenLiveView = { openDestination(ViewerDestination.LIVE_MONITOR) },
                            onOpenLandscapeSplitView = { openDestination(ViewerDestination.LANDSCAPE_SPLIT_VIEW) },
                            onOpenCameraControlDrawer = { showCameraDrawer = true },
                            onOpenSpeakerDiarization = {
                                speakerDiarizationCluster = uiState.latestStructuredTranscript?.speaker
                                    ?.ifBlank { "Speaker 1" }
                                    ?: uiState.detectedSessionSpeakers.firstOrNull()
                                    ?: "Speaker 1"
                            },
                            onOpenWatchdogTriage = {
                                val latest = uiState.monitorEvents.firstOrNull()
                                pendingWatchdogTriage = WatchdogTriagePayload(
                                    title = latest?.title?.ifBlank { "Watchdog Perimeter Alert" } ?: "Watchdog Perimeter Alert",
                                    body = latest?.detail?.ifBlank { "Motion and Bengali voice activity detected on Host." }
                                        ?: "Motion and Bengali voice activity detected on Host.",
                                    badge = "MOTION + SPEECH",
                                )
                            },
                            onOpenForensicRecordings = { openDestination(ViewerDestination.ACTIVITY_FORENSICS) },
                            onOpenTranscriptionSettings = { openDestination(ViewerDestination.UNIFIED_SETTINGS) },
                            onOpenMotionAlerts = { openDestination(ViewerDestination.ACTIVITY_FORENSICS) },
                            onOpenHostDetails = { openDestination(ViewerDestination.ACTIVITY_FORENSICS) },
                        )
                    }
                    ViewerDestination.LIVE_MONITOR -> {
                        BackHandler { navigateBack() }
                        LiveMonitorRoute(
                            onSelectNavTab = handleNavTab,
                            onOpenFullscreenCamera = openFullscreenCamera,
                            onOpenTelemetryDetails = { openDestination(ViewerDestination.ACTIVITY_FORENSICS) },
                            onOpenAudioSettings = { openDestination(ViewerDestination.UNIFIED_SETTINGS) },
                            onDisconnect = { client.disconnect() },
                            onBack = { navigateBack() },
                            onOpenCameraDrawer = { showCameraDrawer = true },
                            onOpenSpeakerDiarization = { speakerDiarizationCluster = it },
                        )
                    }
                    ViewerDestination.ACTIVITY_FORENSICS -> {
                        BackHandler { navigateBack() }
                        ActivityForensicsRoute(
                            onSelectNavTab = handleNavTab,
                            onOpenTranscriptionSettings = { openDestination(ViewerDestination.UNIFIED_SETTINGS) },
                            onOpenAlertTriage = { title, body, badge ->
                                pendingWatchdogTriage = WatchdogTriagePayload(title, body, badge)
                            },
                        )
                    }
                    ViewerDestination.UNIFIED_SETTINGS -> {
                        BackHandler { navigateBack() }
                        UnifiedSettingsRoute(
                            onSelectNavTab = handleNavTab,
                            onOpenForensicRecordings = { openDestination(ViewerDestination.ACTIVITY_FORENSICS) },
                            onOpenHostDetails = { openDestination(ViewerDestination.ACTIVITY_FORENSICS) },
                            onOpenMotionAlerts = { openDestination(ViewerDestination.ACTIVITY_FORENSICS) },
                            onOpenAdvancedTools = { openAdvancedTools(ViewerTab.AUDIO) },
                        )
                    }
                    ViewerDestination.HOST_DASHBOARD -> {
                        HostRoute(
                            onSelectNavTab = handleNavTab,
                            onOpenLiveView = {
                                openDestination(ViewerDestination.LIVE_CAPTIONS)
                            },
                            onOpenLandscapeSplitView = {
                                openDestination(ViewerDestination.LANDSCAPE_SPLIT_VIEW)
                            },
                            onOpenCameraControlDrawer = { showCameraDrawer = true },
                            onOpenSpeakerDiarization = {
                                val current = client.uiState.value
                                speakerDiarizationCluster =
                                    current.latestStructuredTranscript?.speaker?.ifBlank { "Speaker 1" }
                                        ?: current.detectedSessionSpeakers.firstOrNull()
                                        ?: "Speaker 1"
                            },
                            onOpenWatchdogTriage = {
                                val latest = client.uiState.value.monitorEvents.firstOrNull()
                                pendingWatchdogTriage = WatchdogTriagePayload(
                                    title = latest?.title?.ifBlank { "Watchdog Perimeter Alert" }
                                        ?: "Watchdog Perimeter Alert",
                                    body = latest?.detail?.ifBlank {
                                        "Motion and Bengali voice activity detected on Host."
                                    } ?: "Motion and Bengali voice activity detected on Host.",
                                    badge = "MOTION + SPEECH",
                                )
                            },
                            onOpenForensicRecordings = {
                                openDestination(ViewerDestination.FORENSIC_RECORDINGS)
                            },
                            onOpenTranscriptionSettings = {
                                openDestination(ViewerDestination.TRANSCRIPTION_SETTINGS)
                            },
                            onOpenMotionAlerts = {
                                openDestination(ViewerDestination.MOTION_ALERTS)
                            },
                            onOpenHostDetails = {
                                openDestination(ViewerDestination.HOST_DETAILS)
                            },
                        )
                    }

                    ViewerDestination.TELEMETRY -> {
                        BackHandler {
                            navigateBack()
                        }
                        TelemetryRoute(
                            onSelectNavTab = handleNavTab,
                            onOpenForensicRecordings = {
                                openDestination(ViewerDestination.FORENSIC_RECORDINGS)
                            },
                            onOpenTranscriptionSettings = {
                                openDestination(ViewerDestination.TRANSCRIPTION_SETTINGS)
                            },
                            onOpenHostDetails = {
                                openDestination(ViewerDestination.HOST_DETAILS)
                            },
                        )
                    }

                    ViewerDestination.ZONES -> {
                        BackHandler {
                            navigateBack()
                        }
                        ZonesRoute(
                            onBack = { navigateBack() },
                            onOpenLiveCaptions = {
                                openDestination(ViewerDestination.LIVE_CAPTIONS)
                            },
                            onOpenCameraControlDrawer = { showCameraDrawer = true },
                        )
                    }

                    ViewerDestination.DEVICES -> {
                        BackHandler {
                            navigateBack()
                        }
                        DevicesRoute(
                            showBottomNav = true,
                            onSelectNavTab = handleNavTab,
                            onOpenHost = { navigation = navigation.selectTopLevel(ViewerDestination.HOST_DASHBOARD) },
                            onOpenHostDetails = { openDestination(ViewerDestination.HOST_DETAILS) },
                            onOpenForensicRecordings = {
                                openDestination(ViewerDestination.FORENSIC_RECORDINGS)
                            },
                            onOpenTranscriptionSettings = {
                                openDestination(ViewerDestination.TRANSCRIPTION_SETTINGS)
                            },
                        )
                    }

                    ViewerDestination.SETTINGS -> {
                        BackHandler {
                            navigateBack()
                        }
                        SettingsRoute(
                            onSelectNavTab = handleNavTab,
                            onOpenTranscriptionSettings = {
                                openDestination(ViewerDestination.TRANSCRIPTION_SETTINGS)
                            },
                            onOpenForensicRecordings = {
                                openDestination(ViewerDestination.FORENSIC_RECORDINGS)
                            },
                            onOpenHostDetails = {
                                openDestination(ViewerDestination.HOST_DETAILS)
                            },
                            onOpenMotionAlerts = {
                                openDestination(ViewerDestination.MOTION_ALERTS)
                            },
                            onOpenAdvancedTools = { openAdvancedTools(ViewerTab.AUDIO) },
                        )
                    }

                    ViewerDestination.HOST_DETAILS -> {
                        BackHandler {
                            navigateBack()
                        }
                        HostDetailsRoute(
                            onBack = { navigateBack() },
                            onSelectNavTab = handleNavTab,
                            onOpenForensicRecordings = {
                                openDestination(ViewerDestination.FORENSIC_RECORDINGS)
                            },
                            onOpenTranscriptionSettings = {
                                openDestination(ViewerDestination.TRANSCRIPTION_SETTINGS)
                            },
                        )
                    }

                    ViewerDestination.MOTION_ALERTS -> {
                        BackHandler {
                            navigateBack()
                        }
                        MotionAlertsRoute(
                            onBack = { navigateBack() },
                            onSelectNavTab = handleNavTab,
                            onOpenForensicRecordings = {
                                openDestination(ViewerDestination.FORENSIC_RECORDINGS)
                            },
                            onOpenTranscriptionSettings = {
                                openDestination(ViewerDestination.TRANSCRIPTION_SETTINGS)
                            },
                            onOpenAlertTriage = { title, body, badge ->
                                pendingWatchdogTriage = WatchdogTriagePayload(title, body, badge)
                            },
                        )
                    }

                    ViewerDestination.LIVE_CAPTIONS -> {
                        BackHandler {
                            navigateBack()
                        }
                        LiveStreamBilingualCaptionsRoute(
                            onSelectNavTab = handleNavTab,
                            onOpenFullscreenCamera = openFullscreenCamera,
                            onOpenTelemetryDetails = {
                                openDestination(ViewerDestination.TELEMETRY)
                            },
                            onOpenAudioSettings = {
                                openDestination(ViewerDestination.TRANSCRIPTION_SETTINGS)
                            },
                            onDisconnect = { client.disconnect() },
                            onBack = { navigateBack() },
                            onOpenCameraDrawer = { showCameraDrawer = true },
                            onOpenSpeakerDiarization = { cluster ->
                                speakerDiarizationCluster = cluster
                            },
                        )
                    }

                    ViewerDestination.LANDSCAPE_SPLIT_VIEW -> {
                        BackHandler {
                            navigateBack()
                        }
                        val splitUiState by client.uiState.collectAsStateWithLifecycle()
                        LandscapeSplitViewScreen(
                            state = splitUiState,
                            cameraFrameFlow = client.cameraFrameFlow,
                            onBack = { navigateBack() },
                            onCommand = { action, payload -> client.sendCommand(action, payload) },
                            onToggleHostMic = client::toggleHostAmbientMic,
                            onOpenCameraDrawer = { showCameraDrawer = true },
                            onOpenSpeakerDiarization = { cluster ->
                                speakerDiarizationCluster = cluster
                            },
                            onOpenTranscriptionSettings = {
                                openDestination(ViewerDestination.TRANSCRIPTION_SETTINGS)
                            },
                            onRefreshFamily = client::refreshFamilyDirectory,
                            onLabelFace = { region, existingMemberId, newName, role ->
                                client.labelFaceFromVideo(
                                    trackId = region.id.takeIf { it > 0 },
                                    existingMemberId = existingMemberId,
                                    newMemberName = newName,
                                    newMemberRole = role,
                                    fallbackBox = region,
                                )
                            },
                        )
                    }

                    ViewerDestination.TRANSCRIPTION_SETTINGS -> {
                        BackHandler {
                            navigateBack()
                        }
                        TranscriptionSettingsRoute(
                            onBack = { navigateBack() },
                        )
                    }

                    ViewerDestination.FORENSIC_RECORDINGS -> {
                        BackHandler {
                            navigateBack()
                        }
                        ForensicRecordingsRoute(
                            onBack = { navigateBack() },
                        )
                    }

                    ViewerDestination.ADVANCED_TOOLS -> {
                        BackHandler {
                            navigateBack()
                        }
                        ViewerScreen(
                            openFullscreenCameraTrigger = fullscreenCameraTrigger,
                            initialTab = advancedTab,
                            initialTabTrigger = advancedTabTrigger,
                            allowInnerStitchDashboard = false,
                            onOpenDestination = ::openDestination,
                        )
                    }
                }

                // Phase B Modal Overlays
                if (showCameraDrawer) {
                    val drawerUiState by client.uiState.collectAsStateWithLifecycle()
                    CameraControlDrawerSheet(
                        state = drawerUiState,
                        onDismiss = { showCameraDrawer = false },
                        onCommand = { action, payload -> client.sendCommand(action, payload) },
                    )
                }

                speakerDiarizationCluster?.let { cluster ->
                    val speakerUiState by client.uiState.collectAsStateWithLifecycle()
                    SpeakerDiarizationSheet(
                        state = speakerUiState,
                        initialClusterLabel = cluster,
                        onDismiss = { speakerDiarizationCluster = null },
                        onReassignSpeaker = { clusterId, newName ->
                            client.enrollSessionSpeaker(clusterId, newName)
                        },
                        onToggleAudioPlayback = {
                            client.setAudioSpeakerMuted(!speakerUiState.audioSpeakerMuted)
                        },
                    )
                }

                pendingWatchdogTriage?.let { triage ->
                    val triageCameraFrame by client.cameraFrameFlow.collectAsStateWithLifecycle()
                    val triageUiState by client.uiState.collectAsStateWithLifecycle()
                    val latestFrame = triageCameraFrame ?: triageUiState.cameraFrame
                    WatchdogAlertTriageDialog(
                        title = triage.title,
                        body = triage.body,
                        badgeLabel = triage.badge,
                        snapshot = latestFrame,
                        onOpenFullscreenLiveView = {
                            pendingWatchdogTriage = null
                            if (client.uiState.value.telemetry?.cameraStreaming != true) {
                                client.sendCommand(CommandAction.START_CAMERA, "")
                            }
                            openDestination(ViewerDestination.LIVE_CAPTIONS)
                        },
                        onSnooze15m = {
                            client.snoozeAlertsForMinutes(15)
                            pendingWatchdogTriage = null
                        },
                        onDismiss = { pendingWatchdogTriage = null },
                    )
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putStringArrayList(STATE_NAVIGATION, ArrayList(navigation.stack.map { it.name }))
        outState.putString(STATE_ADVANCED_TAB, advancedTab.name)
        super.onSaveInstanceState(outState)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyIntent(intent)
    }

    private fun applyIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.getBooleanExtra(EXTRA_OPEN_WATCHDOG_TRIAGE, false)) {
            intent.removeExtra(EXTRA_OPEN_WATCHDOG_TRIAGE)
            val title = intent.getStringExtra(EXTRA_ALERT_TITLE).orEmpty().ifBlank { "Watchdog Perimeter Alert" }
            val body = intent.getStringExtra(EXTRA_ALERT_BODY).orEmpty().ifBlank { "Motion and speech detected on host." }
            val category = intent.getStringExtra(EXTRA_ALERT_CATEGORY).orEmpty().ifBlank { "MOTION + SPEECH" }
            intent.removeExtra(EXTRA_ALERT_TITLE)
            intent.removeExtra(EXTRA_ALERT_BODY)
            intent.removeExtra(EXTRA_ALERT_CATEGORY)
            pendingWatchdogTriage = WatchdogTriagePayload(title, body, category)
        }
        if (intent.action == ACTION_WIDGET_LIVE_VIEW ||
            intent.getBooleanExtra(EXTRA_OPEN_LIVE_VIEW, false)
        ) {
            if (intent.action == ACTION_WIDGET_LIVE_VIEW) {
                intent.action = null
            }
            intent.removeExtra(EXTRA_OPEN_LIVE_VIEW)
            pendingWatchdogTriage = null
            openDestination(ViewerDestination.LIVE_CAPTIONS)
        }
        if (intent.getBooleanExtra(EXTRA_OPEN_FULLSCREEN_CAMERA, false)) {
            intent.removeExtra(EXTRA_OPEN_FULLSCREEN_CAMERA)
            pendingWatchdogTriage = null
            advancedTab = ViewerTab.LIVE
            advancedTabTrigger += 1
            openDestination(ViewerDestination.ADVANCED_TOOLS)
            fullscreenCameraTrigger += 1
        }
        val host = intent.getStringExtra(EXTRA_HOST).orEmpty().trim()
        val port = intent.getIntExtra(EXTRA_PORT, MonitorProtocol.DEFAULT_PORT)
            .coerceIn(1, 65535)
        // Only allow ADB/debug harness PIN injection in debug builds; exported launcher
        // Activity must never let untrusted third-party apps inject credentials in release.
        val pin = if (BuildConfig.DEBUG) {
            intent.getStringExtra(EXTRA_PIN).orEmpty().trim()
                .filter { it.isDigit() }
                .take(12)
        } else {
            ""
        }
        intent.removeExtra(EXTRA_HOST)
        intent.removeExtra(EXTRA_PORT)
        intent.removeExtra(EXTRA_PIN)
        if (isValidHostTarget(host)) {
            if (pin.isNotEmpty()) {
                ViewerClient.getInstance(this).connect(host, port, pairingPin = pin)
            } else {
                launchTarget = LaunchTarget(
                    host = host,
                    port = port,
                    triggerId = launchTarget.triggerId + 1,
                )
            }
        }
    }

    private fun isValidHostTarget(host: String): Boolean {
        return !(host.isEmpty() || host.length > 253) && VALID_HOST_REGEX.matches(host)
    }

    companion object {
        private const val STATE_NAVIGATION = "viewer_navigation_stack"
        private const val STATE_ADVANCED_TAB = "viewer_advanced_tab"
        const val EXTRA_HOST = "host"
        const val EXTRA_PORT = "port"
        const val EXTRA_PIN = "pin"

        /** Tapping a watchdog alert jumps straight into fullscreen Camera + Live CC. */
        const val EXTRA_OPEN_FULLSCREEN_CAMERA = "open_fullscreen_camera"

        /** Deep-link from Glance 4x2 quick_status_widget_4x2 `Live View` button. */
        const val ACTION_WIDGET_LIVE_VIEW = "com.shamim.remotemonitor.viewer.ACTION_WIDGET_LIVE_VIEW"
        const val EXTRA_OPEN_LIVE_VIEW = "open_live_view"

        /** Deep-link from Watchdog alert notification to open WatchdogAlertTriageDialog. */
        const val EXTRA_OPEN_WATCHDOG_TRIAGE = "open_watchdog_triage"
        const val EXTRA_ALERT_TITLE = "alert_title"
        const val EXTRA_ALERT_BODY = "alert_body"
        const val EXTRA_ALERT_CATEGORY = "alert_category"

        private val VALID_HOST_REGEX = Regex("^[A-Za-z0-9._:\\[\\]-]{1,253}$")
    }
}
