package com.shamim.remotemonitor.host

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.compose.CameraXViewfinder
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.shamim.remotemonitor.analysis.AudioDsp
import com.shamim.remotemonitor.analysis.LowLightEnhancer
import com.shamim.remotemonitor.protocol.CameraBrightnessMode
import com.shamim.remotemonitor.protocol.CameraLens
import com.shamim.remotemonitor.protocol.StreamQuality
import com.shamim.remotemonitor.ui.ActivityLogCard
import com.shamim.remotemonitor.ui.RemoteMonitorTheme
import com.shamim.remotemonitor.ui.StatusPill
import com.shamim.remotemonitor.ui.TelemetryOverviewCard
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HostScreen() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val controller = remember(context) { HostController.getInstance(context) }
    val state by controller.uiState.collectAsState()
    val surfaceRequest by controller.cameraSurfaceRequest.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    val uiScope = rememberCoroutineScope()

    DisposableEffect(controller) {
        controller.setCameraPreviewConsumerAttached(attached = true)
        onDispose {
            controller.setCameraPreviewConsumerAttached(attached = false)
        }
    }

    var hasCameraPerm by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    var hasAudioPerm by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    var hasNotifPerm by remember {
        mutableStateOf(
            (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) ||
                    (ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.POST_NOTIFICATIONS,
                    ) ==
                            PackageManager.PERMISSION_GRANTED),
        )
    }
    var ignoringBatteryOpt by remember {
        mutableStateOf(
            (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)
                ?.isIgnoringBatteryOptimizations(context.packageName) ?: true,
        )
    }
    var pendingAutoStartAudio by remember { mutableStateOf(value = false) }

    val batteryOptLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) {
        ignoringBatteryOpt = (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)
            ?.isIgnoringBatteryOptimizations(context.packageName) ?: true
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasCameraPerm = granted
        if (granted) {
            HostMonitorService.refreshForeground(context)
            controller.startCamera()
        }
    }

    val audioPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasAudioPerm = granted
        val shouldStart = pendingAutoStartAudio
        pendingAutoStartAudio = false
        if (granted) {
            HostMonitorService.refreshForeground(context)
            if (shouldStart) {
                controller.startAudio()
            }
        }
    }

    val notifPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasNotifPerm = granted
    }

    val screenProjectionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val data = result.data
        if ((result.resultCode == Activity.RESULT_OK) && (data != null)) {
            HostMonitorService.startScreenProjection(context, result.resultCode, data)
        }
    }

    DisposableEffect(lifecycleOwner) {
        controller.attachCameraLifecycle(lifecycleOwner)
        onDispose {
            controller.attachCameraLifecycle(null)
        }
    }

    val keepScreenAwake = state.cameraStreaming || state.screenStreaming
    DisposableEffect(context, keepScreenAwake) {
        val window = (context as? Activity)?.window
        if (keepScreenAwake) {
            window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    LaunchedEffect(Unit) {
        controller.startServer()
        HostMonitorService.startService(context)
        if (!hasAudioPerm) {
            pendingAutoStartAudio = false
            audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    LaunchedEffect(controller) {
        controller.audioPermissionPromptRequests.collect {
            if (!hasAudioPerm) {
                // Consent prompts launched while backgrounded are dropped by the system;
                // surface the missed request instead of failing silently.
                if (!lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                    snackbarHostState.showSnackbar("Mic request arrived while Host was backgrounded — open the app to approve")
                    return@collect
                }
                pendingAutoStartAudio = true
                audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
    }

    LaunchedEffect(controller) {
        controller.screenSharePromptRequests.collect {
            if (!lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                snackbarHostState.showSnackbar("Screen-share request arrived while Host was backgrounded — open the app to approve")
                return@collect
            }
            val mpm = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE)
                as? MediaProjectionManager
            mpm?.let {
                screenProjectionLauncher.launch(it.createScreenCaptureIntent())
            }
        }
    }

    RemoteMonitorTheme {
        Scaffold(
            snackbarHost = { SnackbarHost(snackbarHostState) },
            topBar = {
                TopAppBar(
                    title = {
                        Text(
                            text = "RemoteMonitor Host",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                    ),
                    actions = {
                        StatusPill(
                            label = if (state.serverRunning) "Live :${state.port}" else "Stopped",
                            active = state.serverRunning,
                            modifier = Modifier.padding(end = 12.dp),
                        )
                    },
                )
            },
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ServerStatusCard(
                    state = state,
                    onStartServer = {
                        controller.startServer()
                        HostMonitorService.startService(context)
                    },
                    onStopServer = { HostMonitorService.stopService(context) },
                    onCopyAddress = { addr ->
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("Host Address", addr))
                        uiScope.launch {
                            snackbarHostState.showSnackbar("Copied $addr")
                        }
                    },
                    onCopyPin = { pin ->
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("Pairing PIN", pin))
                        uiScope.launch {
                            snackbarHostState.showSnackbar("Copied pairing PIN $pin")
                        }
                    },
                ) {
                    val pin = controller.regeneratePairingPin()
                    uiScope.launch {
                        snackbarHostState.showSnackbar("New pairing PIN: $pin")
                    }
                }

                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = "Ambient Mic, Camera & Motion",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )

                        if ((!hasNotifPerm) && (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)) {
                            OutlinedButton(
                                onClick = {
                                    notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Grant Notification Permission")
                            }
                        }

                        if (!ignoringBatteryOpt) {
                            OutlinedButton(
                                onClick = {
                                    @SuppressLint("BatteryLife")
                                    val intent = Intent(
                                        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                        "package:${context.packageName}".toUri(),
                                    )
                                    runCatching { batteryOptLauncher.launch(intent) }
                                        .onFailure {
                                            runCatching {
                                                batteryOptLauncher.launch(
                                                    Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
                                                )
                                            }
                                        }
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Disable Battery Optimization (Doze Exemption)")
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Local Forensic Audio Archive (60s WAV + SHA-256)",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                )
                                val arc = state.forensicArchive
                                val mb = arc.totalBytes / (1024f * 1024f)
                                val shaPreview = if (arc.lastCompletedSha256.isNotBlank()) {
                                    " • SHA ${arc.lastCompletedSha256.take(8)}"
                                } else {
                                    ""
                                }
                                Text(
                                    text = "${arc.segmentCount} segments (${"%.1f".format(mb)} MB)$shaPreview",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = state.forensicArchive.enabled,
                                onCheckedChange = { controller.setForensicArchiveEnabled(it) },
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Button(
                                onClick = {
                                    if (state.audioStreaming) {
                                        controller.stopAudio()
                                    } else if (hasAudioPerm) {
                                        controller.startAudio()
                                    } else {
                                        pendingAutoStartAudio = true
                                        audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                    }
                                },
                                colors = if (state.audioStreaming) {
                                    ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.error,
                                    )
                                } else {
                                    ButtonDefaults.buttonColors()
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(if (state.audioStreaming) "Stop Ambient Mic" else "Start Ambient Mic")
                            }

                            StatusPill(
                                label = if (state.audioStreaming) {
                                    "${state.audioLevelDb.roundToInt()} dBFS"
                                } else {
                                    "Mic Off"
                                },
                                active = state.audioStreaming && state.audioActive,
                            )
                        }

                        if (state.audioStreaming) {
                            LinearProgressIndicator(
                                progress = { AudioDsp.dbToMeterFraction(state.audioLevelDb) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(3.dp)),
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Quality:",
                                style = MaterialTheme.typography.labelLarge,
                                modifier = Modifier.weight(1f),
                            )
                            StreamQuality.entries.forEach { quality ->
                                FilterChip(
                                    selected = state.streamQuality == quality,
                                    onClick = { controller.setStreamQuality(quality) },
                                    label = { Text(quality.label) },
                                )
                            }
                        }

                        if (state.activeCameraLabel.isNotBlank()) {
                            Text(
                                text = "Active Lens: ${state.activeCameraLabel} (${"%.1f".format(state.cameraZoomRatio)}x)",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Medium,
                            )
                        }

                        if (state.availableCameras.isNotEmpty()) {
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                state.availableCameras.forEach { cam ->
                                    FilterChip(
                                        selected = state.activeCameraKey == cam.key,
                                        onClick = { controller.selectCameraSourceKey(cam.key) },
                                        label = { Text(cam.label) },
                                    )
                                }
                            }
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "Lens:",
                                    style = MaterialTheme.typography.labelLarge,
                                    modifier = Modifier.weight(1f),
                                )
                                CameraLens.entries.forEach { lens ->
                                    FilterChip(
                                        selected = state.cameraLens == lens,
                                        onClick = { controller.selectCameraLens(lens) },
                                        label = { Text(lens.label) },
                                    )
                                }
                            }
                        }

                        val activeCam = state.availableCameras.firstOrNull { it.key == state.activeCameraKey }
                        val zoomSteps = remember(activeCam) {
                            buildList {
                                val minZ = activeCam?.minZoom ?: 1f
                                val maxZ = activeCam?.maxZoom ?: 1f
                                if (minZ < 0.95f) add(minZ)
                                add(1f)
                                if (maxZ >= 2f) add(2f)
                            }
                        }
                        if (zoomSteps.size > 1) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "Zoom:",
                                    style = MaterialTheme.typography.labelLarge,
                                )
                                zoomSteps.forEach { z ->
                                    FilterChip(
                                        selected = abs(state.cameraZoomRatio - z) < 0.08f,
                                        onClick = { controller.setCameraZoom(z) },
                                        label = { Text("${"%.1f".format(z)}x") },
                                    )
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Brightness:",
                                style = MaterialTheme.typography.labelLarge,
                            )
                            val lightText = if (state.sceneBrightnessPercent > 0) {
                                "${LowLightEnhancer.classifyLighting(state.sceneBrightnessPercent * 2.55f)} · ${state.sceneBrightnessPercent}%"
                            } else {
                                state.cameraBrightnessMode.label
                            }
                            Text(
                                text = lightText,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Medium,
                            )
                        }

                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            CameraBrightnessMode.entries.forEach { mode ->
                                FilterChip(
                                    selected = state.cameraBrightnessMode == mode,
                                    onClick = { controller.setCameraBrightnessMode(mode) },
                                    label = { Text(mode.label) },
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "AI Motion & Scene Analyzer",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    text = when {
                                        state.motionTrackingEnabled && state.motionActivitySummary.isNotBlank() ->
                                            state.motionActivitySummary
                                        state.motionDetected ->
                                            "Moving (${state.motionScore}%) ${state.motionLocation}"
                                        state.motionTrackingEnabled ->
                                            "Watching camera feed for subjects & movement"
                                        else ->
                                            "Multi-target tracking, face/object ML & scene diff"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (state.motionDetected) {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                )
                            }
                            Switch(
                                checked = state.motionTrackingEnabled,
                                onCheckedChange = { controller.setMotionTracking(it) },
                            )
                        }

                        if (state.motionTrackingEnabled) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "Sensitivity:",
                                    style = MaterialTheme.typography.labelLarge,
                                    modifier = Modifier.weight(1f),
                                )
                                listOf("Low" to 35, "Med" to 60, "High" to 82).forEach { (lbl, value) ->
                                    FilterChip(
                                        selected = abs(state.motionSensitivity - value) <= 10,
                                        onClick = { controller.setMotionSensitivity(value) },
                                        label = { Text(lbl) },
                                    )
                                }
                            }

                            val labels = state.motionSummary.sceneLabels
                            val newLabels = state.motionSummary.newSceneLabels
                            if (labels.isNotEmpty() || newLabels.isNotEmpty()) {
                                val textSummary = buildString {
                                    if (newLabels.isNotEmpty()) {
                                        append("New: ")
                                        append(newLabels.joinToString(", "))
                                        if (labels.isNotEmpty()) append(" • ")
                                    }
                                    if (labels.isNotEmpty()) {
                                        append("Scene: ")
                                        append(labels.asSequence().take(4).joinToString(", "))
                                    }
                                }
                                Text(
                                    text = textSummary,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                onClick = {
                                    if (state.cameraStreaming) {
                                        controller.stopCamera()
                                    } else if (hasCameraPerm) {
                                        controller.startCamera()
                                    } else {
                                        cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                                    }
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .semantics(mergeDescendants = true) {},
                            ) {
                                Text(if (state.cameraStreaming) "Stop Camera" else "Start Camera")
                            }

                            FilledTonalButton(
                                onClick = { controller.toggleFlashlight() },
                            ) {
                                Text(if (state.flashlightOn) "Torch: ON" else "Torch: OFF")
                            }
                        }

                        surfaceRequest?.let { request ->
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(200.dp)
                                    .clip(RoundedCornerShape(12.dp)),
                                contentAlignment = Alignment.Center,
                            ) {
                                CameraXViewfinder(
                                    surfaceRequest = request,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                        }

                        Button(
                            onClick = {
                                if (state.screenStreaming) {
                                    HostMonitorService.stopScreenProjection(context)
                                } else {
                                    val mpm = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE)
                                        as? MediaProjectionManager
                                    mpm?.let {
                                        screenProjectionLauncher.launch(it.createScreenCaptureIntent())
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            colors = if (state.screenStreaming) {
                                ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.error,
                                )
                            } else {
                                ButtonDefaults.buttonColors()
                            },
                        ) {
                            Text(if (state.screenStreaming) "Stop Screen Share" else "Share Screen")
                        }
                    }
                }

                state.latestTelemetry?.let { snapshot ->
                    TelemetryOverviewCard(telemetry = snapshot)
                }

                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "Adaptive Stream & Diagnostics",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "Stream Policy: ${state.adaptiveStreamSummary}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (state.lastPresenceSummary.isNotBlank()) {
                            Text(
                                text = "Sensor Fusion: ${state.lastPresenceSummary}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                val result = controller.exportDiagnosticSnapshot()
                                val msg = result.second
                                uiScope.launch { snackbarHostState.showSnackbar(msg) }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Save Diagnostic Snapshot")
                        }
                    }
                }

                ActivityLogCard(
                    title = "Host Activity & Remote Commands",
                    entries = state.logs,
                )

                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun ServerStatusCard(
    state: HostUiState,
    onStartServer: () -> Unit,
    onStopServer: () -> Unit,
    onCopyAddress: (String) -> Unit,
    onCopyPin: (String) -> Unit,
    onRegeneratePin: () -> Unit,
) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "LAN & VPN Server",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                StatusPill(
                    label = "${state.connectedViewers} viewer(s)",
                    active = state.connectedViewers > 0,
                )
            }

            val ipSummary = if (state.localIps.isEmpty()) {
                "No Wi-Fi/VPN IP detected"
            } else {
                state.localIps.joinToString("\n") { "$it:${state.port}" }
            }
            Text(
                text = ipSummary,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
            )
            if (state.pairingPin.isNotBlank()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Pairing PIN: ${state.pairingPin}",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(onClick = { onCopyPin(state.pairingPin) }) {
                            Text("Copy PIN")
                        }
                        OutlinedButton(onClick = onRegeneratePin) {
                            Text("New PIN")
                        }
                    }
                }
            }
            Text(
                text = if (state.serverRunning) "LAN Discovery: UDP Beacon Active" else "LAN Discovery: Stopped",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (state.localIps.isNotEmpty()) {
                    FilledTonalButton(
                        onClick = { onCopyAddress("${state.localIps.first()}:${state.port}") },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Copy Address")
                    }
                }
                if (state.serverRunning) {
                    OutlinedButton(
                        onClick = onStopServer,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Stop Server")
                    }
                } else {
                    Button(
                        onClick = onStartServer,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Start Server")
                    }
                }
            }
        }
    }
}
