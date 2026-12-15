package com.shamim.remotemonitor

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.shamim.remotemonitor.host.HostController
import com.shamim.remotemonitor.host.HostMonitorService
import com.shamim.remotemonitor.host.HostScreen
import com.shamim.remotemonitor.ui.screens.host.HostAgentDashboardScreen
import com.shamim.remotemonitor.ui.screens.host.HostControlPanelScreen
import com.shamim.remotemonitor.ui.screens.host.HostControlCenterScreen
import com.shamim.remotemonitor.ui.screens.host.HostDiagnosticsSetupScreen
import com.shamim.remotemonitor.ui.screens.host.HostTacticalTab
import com.shamim.remotemonitor.ui.screens.host.PairingPermissionsScreen
import com.shamim.remotemonitor.ui.screens.host.SensorFusionDiagnosticsScreen
import com.shamim.remotemonitor.ui.screens.host.ThermalBatterySurvivalSheet
import com.shamim.remotemonitor.ui.screens.streamhub.StreamHubRoute
import com.shamim.remotemonitor.ui.theme.KonnectedHostTheme

private enum class HostShellMode {
    TACTICAL_SUITE,
    STREAM_HUB,
    CLASSIC_CONTROLS,
}

class MainActivity : ComponentActivity() {
    override fun onResume() {
        super.onResume()
        if (HostMonitorService.isRunning) {
            HostMonitorService.refreshForeground(this)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val context = LocalContext.current
            val lifecycleOwner = LocalLifecycleOwner.current
            val controller = remember(context) { HostController.getInstance(context) }
            val hostState by controller.uiState.collectAsStateWithLifecycle()

            var shellMode by rememberSaveable { mutableStateOf(HostShellMode.TACTICAL_SUITE) }
            var activeTab by rememberSaveable { mutableStateOf(HostTacticalTab.CONTROL_CENTER) }
            var showSurvivalSheet by remember { mutableStateOf(value = false) }

            val cameraPermLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission(),
            ) { granted ->
                if (granted) {
                    HostMonitorService.refreshForeground(context)
                    controller.startCamera()
                }
            }

            val audioPermLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission(),
            ) { granted ->
                if (granted) {
                    HostMonitorService.refreshForeground(context)
                    controller.startAudio()
                }
            }

            val screenProjectionLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.StartActivityForResult(),
            ) { result ->
                val data = result.data
                if ((result.resultCode == RESULT_OK) && (data != null)) {
                    HostMonitorService.startScreenProjection(context, result.resultCode, data)
                }
            }

            DisposableEffect(lifecycleOwner) {
                controller.attachCameraLifecycle(lifecycleOwner)
                onDispose { controller.attachCameraLifecycle(null) }
            }

            // Apply OLED Blackout Dimmer + Keep Screen Awake while streaming
            val keepAwake = hostState.cameraStreaming || hostState.screenStreaming
            val blackoutDimmer = hostState.blackoutDimmerEnabled
            DisposableEffect(context, keepAwake, blackoutDimmer) {
                val window = (context as? Activity)?.window
                if (keepAwake) {
                    window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
                if (window != null) {
                    val attrs = window.attributes
                    attrs.screenBrightness = if (blackoutDimmer) 0.03f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                    window.attributes = attrs
                }
                onDispose {
                    window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }

            LaunchedEffect(Unit) {
                controller.startServer()
                HostMonitorService.startService(context)
            }

            KonnectedHostTheme(darkTheme = true) {
                when (shellMode) {
                    HostShellMode.CLASSIC_CONTROLS -> {
                        BackHandler { shellMode = HostShellMode.TACTICAL_SUITE }
                        HostScreen()
                    }

                    HostShellMode.STREAM_HUB -> {
                        BackHandler { shellMode = HostShellMode.TACTICAL_SUITE }
                        StreamHubRoute(
                            onOpenClassicControls = { shellMode = HostShellMode.CLASSIC_CONTROLS },
                        ) {
                            shellMode = HostShellMode.TACTICAL_SUITE
                        }
                    }

                    HostShellMode.TACTICAL_SUITE -> {
                        when (activeTab) {
                            HostTacticalTab.CONTROL_CENTER -> {
                                HostControlCenterScreen(
                                    state = hostState,
                                    onSelectTab = { activeTab = it },
                                    onToggleServer = { enabled ->
                                        if (enabled) {
                                            controller.startServer()
                                            HostMonitorService.startService(context)
                                        } else {
                                            controller.stopAll()
                                            HostMonitorService.stopService(context)
                                        }
                                    },
                                    onToggleCamera = { enabled ->
                                        if (enabled && (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)) {
                                            HostMonitorService.refreshForeground(context)
                                            controller.startCamera()
                                        } else if (enabled) cameraPermLauncher.launch(Manifest.permission.CAMERA) else controller.stopCamera()
                                    },
                                    onToggleAudio = { enabled ->
                                        if (enabled && (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)) {
                                            HostMonitorService.refreshForeground(context)
                                            controller.startAudio()
                                        } else if (enabled) audioPermLauncher.launch(Manifest.permission.RECORD_AUDIO) else controller.stopAudio()
                                    },
                                    onToggleScreen = { enabled ->
                                        if (enabled) {
                                            val manager = context.getSystemService(MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
                                            manager?.let { screenProjectionLauncher.launch(it.createScreenCaptureIntent()) }
                                        } else controller.stopScreenCapture()
                                    },
                                    onToggleForensicArchiver = controller::setForensicArchiveEnabled,
                                    onSelectQuality = controller::setStreamQuality,
                                    onSelectCodec = controller::setVideoCodecMode,
                                    onRestartDaemon = {
                                        controller.restartHostDaemon()
                                        HostMonitorService.startService(context)
                                    },
                                    onEmergencyStop = controller::stopAll,
                                    onOpenSurvivalSheet = { showSurvivalSheet = true },
                                    onOpenStreamHub = { shellMode = HostShellMode.STREAM_HUB },
                                )
                            }
                            HostTacticalTab.DIAGNOSTICS_SETUP -> {
                                HostDiagnosticsSetupScreen(
                                    state = hostState,
                                    onSelectTab = { activeTab = it },
                                    onRegeneratePin = controller::regeneratePairingPin,
                                    onToggleMotionTracking = controller::setMotionTracking,
                                    onExportDiagnostics = controller::exportDiagnosticSnapshot,
                                    onOpenSurvivalSheet = { showSurvivalSheet = true },
                                    onOpenStreamHub = { shellMode = HostShellMode.STREAM_HUB },
                                )
                            }
                            HostTacticalTab.AGENT -> {
                                HostAgentDashboardScreen(
                                    state = hostState,
                                    onSelectTab = { activeTab = it },
                                    onOpenControlPanel = { activeTab = HostTacticalTab.CONTROL },
                                    onOpenSurvivalSheet = { showSurvivalSheet = true },
                                    onOpenStreamHub = { shellMode = HostShellMode.STREAM_HUB },
                                )
                            }

                            HostTacticalTab.CONTROL -> {
                                BackHandler { activeTab = HostTacticalTab.AGENT }
                                HostControlPanelScreen(
                                    state = hostState,
                                    onSelectTab = { activeTab = it },
                                    onToggleServer = { enabled ->
                                        if (enabled) {
                                            controller.startServer()
                                            HostMonitorService.startService(context)
                                        } else {
                                            controller.stopAll()
                                            HostMonitorService.stopService(context)
                                        }
                                    },
                                    onToggleCamera = { enabled ->
                                        if (enabled) {
                                            val granted = ContextCompat.checkSelfPermission(
                                                context,
                                                Manifest.permission.CAMERA,
                                            ) == PackageManager.PERMISSION_GRANTED
                                            if (granted) {
                                                HostMonitorService.refreshForeground(context)
                                                controller.startCamera()
                                            } else {
                                                cameraPermLauncher.launch(Manifest.permission.CAMERA)
                                            }
                                        } else {
                                            controller.stopCamera()
                                        }
                                    },
                                    onToggleAudio = { enabled ->
                                        if (enabled) {
                                            val granted = ContextCompat.checkSelfPermission(
                                                context,
                                                Manifest.permission.RECORD_AUDIO,
                                            ) == PackageManager.PERMISSION_GRANTED
                                            if (granted) {
                                                HostMonitorService.refreshForeground(context)
                                                controller.startAudio()
                                            } else {
                                                audioPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                            }
                                        } else {
                                            controller.stopAudio()
                                        }
                                    },
                                    onToggleScreen = { enabled ->
                                        if (enabled) {
                                            val mgr = context.getSystemService(
                                                MEDIA_PROJECTION_SERVICE,
                                            ) as? MediaProjectionManager
                                            mgr?.let {
                                                screenProjectionLauncher.launch(it.createScreenCaptureIntent())
                                            }
                                        } else {
                                            controller.stopScreenCapture()
                                        }
                                    },
                                    onToggleForensicArchiver = controller::setForensicArchiveEnabled,
                                    onSelectQuality = controller::setStreamQuality,
                                    onSelectCodec = { mode -> controller.setVideoCodecMode(mode) },
                                    onRestartDaemon = {
                                        controller.restartHostDaemon()
                                        HostMonitorService.startService(context)
                                    },
                                    onEmergencyStop = {
                                        controller.stopAll()
                                    },
                                    onOpenSurvivalSheet = { showSurvivalSheet = true },
                                    onOpenStreamHub = { shellMode = HostShellMode.STREAM_HUB },
                                )
                            }

                            HostTacticalTab.PAIRING -> {
                                BackHandler { activeTab = HostTacticalTab.AGENT }
                                PairingPermissionsScreen(
                                    state = hostState,
                                    onSelectTab = { activeTab = it },
                                    onRegeneratePin = controller::regeneratePairingPin,
                                    onOpenSurvivalSheet = { showSurvivalSheet = true },
                                    onOpenStreamHub = { shellMode = HostShellMode.STREAM_HUB },
                                )
                            }

                            HostTacticalTab.SENSORS -> {
                                BackHandler { activeTab = HostTacticalTab.AGENT }
                                SensorFusionDiagnosticsScreen(
                                    state = hostState,
                                    onSelectTab = { activeTab = it },
                                    onToggleMotionTracking = controller::setMotionTracking,
                                    onExportDiagnostics = controller::exportDiagnosticSnapshot,
                                    onOpenSurvivalSheet = { showSurvivalSheet = true },
                                    onOpenStreamHub = { shellMode = HostShellMode.STREAM_HUB },
                                )
                            }
                        }

                        if (showSurvivalSheet) {
                            ThermalBatterySurvivalSheet(
                                state = hostState,
                                onDismiss = { showSurvivalSheet = false },
                            ) { stepDown, blackout, pauseTelemetry ->
                                controller.applySurvivalProfile(stepDown, blackout, pauseTelemetry)
                            }
                        }
                    }
                }
            }
        }
    }
}
