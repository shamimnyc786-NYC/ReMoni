package com.shamim.remotemonitor.ui.screens.host

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.shamim.remotemonitor.host.HostUiState
import com.shamim.remotemonitor.host.KonnectedDeviceAdminReceiver
import com.shamim.remotemonitor.host.KonnectedKeepAliveAccessibilityService
import com.shamim.remotemonitor.ui.screens.streamhub.StreamHubIcons
import com.shamim.remotemonitor.ui.theme.HostMonoSmStyle
import com.shamim.remotemonitor.ui.theme.HostMonoXlStyle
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

/**
 * Phase C `pairing_permissions` (Tactical Slate Glass for Galaxy A56):
 * - 6-digit Pairing PIN terminal card on `#060E20` with 48dp Copy & Rotate actions
 * - 56dp Runtime Permission rows (Camera2, Ambient Mic, Foreground Notifications, Battery Exemption)
 * - System Persistence rows (Device Admin Access, Accessibility Stay-Alive)
 */
@Composable
fun PairingPermissionsScreen(
    state: HostUiState,
    onSelectTab: (HostTacticalTab) -> Unit,
    onRegeneratePin: () -> String,
    onOpenSurvivalSheet: () -> Unit,
    onOpenStreamHub: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    var hasCamera by remember { mutableStateOf(hasPermission(context, Manifest.permission.CAMERA)) }
    var hasMic by remember {
        mutableStateOf(
            hasPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            )
        )
    }
    var hasNotifications by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || hasPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ),
        )
    }
    var batteryExempt by remember { mutableStateOf(isIgnoringBatteryOptimizations(context)) }
    var deviceAdminGranted by remember {
        mutableStateOf(KonnectedDeviceAdminReceiver.isAdminActive(context))
    }
    var accessibilityKeepAliveEnabled by remember {
        mutableStateOf(KonnectedKeepAliveAccessibilityService.isServiceEnabled(context))
    }

    fun refreshAllGrants() {
        hasCamera = hasPermission(context, Manifest.permission.CAMERA)
        hasMic = hasPermission(context, Manifest.permission.RECORD_AUDIO)
        hasNotifications = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || hasPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS,
        )
        batteryExempt = isIgnoringBatteryOptimizations(context)
        deviceAdminGranted = KonnectedDeviceAdminReceiver.isAdminActive(context)
        accessibilityKeepAliveEnabled =
            KonnectedKeepAliveAccessibilityService.isServiceEnabled(context)
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshAllGrants()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val cameraLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasCamera = granted
        scope.launch {
            snackbarHostState.showSnackbar(if (granted) "Camera2 permission granted" else "Camera permission denied")
        }
    }

    val micLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasMic = granted
        scope.launch {
            snackbarHostState.showSnackbar(if (granted) "Microphone permission granted" else "Mic permission denied")
        }
    }

    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasNotifications = granted
    }

    val deviceAdminLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) {
        deviceAdminGranted = KonnectedDeviceAdminReceiver.isAdminActive(context)
        scope.launch {
            snackbarHostState.showSnackbar(
                if (deviceAdminGranted) {
                    "KonnectedHost Device Admin access granted"
                } else {
                    "Device Admin not active — enable KonnectedHost in Device admin apps"
                },
            )
        }
    }

    val formattedPin = remember(state.pairingPin) {
        val raw = state.pairingPin.filter { it.isDigit() }.padStart(6, '0').take(6)
        "${raw.substring(0, 3)} - ${raw.substring(3, 6)}"
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.tacticalCanvas,
        contentColor = MaterialTheme.colorScheme.tacticalTextPrimary,
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            HostTacticalTopBar(
                title = "Pairing & Permissions",
                subtitle = "AUTH HANDSHAKE & HARDWARE GRANTS",
                survivalActive = state.survivalProfileActive,
                thermalTempC = state.latestTelemetry?.batteryTempC,
                onOpenSurvivalSheet = onOpenSurvivalSheet,
                onOpenStreamHub = onOpenStreamHub,
            )
        },
        bottomBar = {
            HostTacticalBottomBar(
                selectedTab = HostTacticalTab.PAIRING,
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
            // 6-Digit Pairing PIN Terminal Card
            item(key = "pairing_pin_card") {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.tacticalCard,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.tacticalBorder),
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
                                text = "HOST PAIRING PIN",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.tacticalTextSecondary,
                            )
                            Text(
                                text = "HMAC-SHA256 AUTH",
                                style = HostMonoSmStyle,
                                color = MaterialTheme.colorScheme.tacticalListening,
                            )
                        }

                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.tacticalTerminal,
                            border = BorderStroke(
                                1.dp,
                                MaterialTheme.colorScheme.tacticalPrimary.copy(alpha = 0.45f)
                            ),
                        ) {
                            Text(
                                text = formattedPin,
                                style = HostMonoXlStyle,
                                color = MaterialTheme.colorScheme.tacticalPrimary,
                                textAlign = TextAlign.Center,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 18.dp)
                                    .semantics {
                                        contentDescription = "Pairing PIN: $formattedPin"
                                    },
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Button(
                                onClick = {
                                    copyHostTextToClipboard(
                                        context,
                                        "Host Pairing PIN",
                                        com.shamim.remotemonitor.network.AuthHandshake.normalizePin(state.pairingPin),
                                    )
                                    scope.launch { snackbarHostState.showSnackbar("Copied pairing PIN") }
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp),
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.tacticalPrimary,
                                    contentColor = MaterialTheme.colorScheme.tacticalOnPrimary,
                                ),
                            ) {
                                Icon(
                                    StreamHubIcons.Copy,
                                    contentDescription = "Copy pairing PIN",
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Copy PIN", fontWeight = FontWeight.Bold)
                            }
                            OutlinedButton(
                                onClick = {
                                    val rotated = onRegeneratePin()
                                    scope.launch { snackbarHostState.showSnackbar("Rotated pairing PIN to $rotated") }
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp),
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(
                                    1.dp,
                                    MaterialTheme.colorScheme.tacticalBorder
                                ),
                            ) {
                                Icon(
                                    StreamHubIcons.Sync,
                                    contentDescription = "Rotate pairing PIN",
                                    tint = MaterialTheme.colorScheme.tacticalTextPrimary,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    "Rotate PIN",
                                    color = MaterialTheme.colorScheme.tacticalTextPrimary
                                )
                            }
                        }
                    }
                }
            }

            // 56dp Runtime Permissions Checklist
            item(key = "permissions_section") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "RUNTIME HARDWARE PERMISSIONS",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.tacticalTextSecondary,
                    )

                    PermissionChecklistRow(
                        icon = StreamHubIcons.Videocam,
                        title = "Camera2 Capture",
                        subtitle = "H.264 video streaming & lens hot-swap",
                        granted = hasCamera,
                        onGrant = { cameraLauncher.launch(Manifest.permission.CAMERA) },
                    )

                    PermissionChecklistRow(
                        icon = StreamHubIcons.Mic,
                        title = "Ambient Microphone",
                        subtitle = "16kHz PCM audio + Edge Acoustic VAD",
                        granted = hasMic,
                        onGrant = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                    )

                    PermissionChecklistRow(
                        icon = StreamHubIcons.Verified,
                        title = "Foreground Service Alerts",
                        subtitle = "Persistent HostMonitorService notification",
                        granted = hasNotifications,
                        onGrant = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            } else {
                                hasNotifications = true
                            }
                        },
                    )

                    PermissionChecklistRow(
                        icon = StreamHubIcons.BatteryCharging,
                        title = "Battery Exemption",
                        subtitle = "Prevent Android Doze from killing TCP 8765",
                        granted = batteryExempt,
                        onGrant = {
                            runCatching {
                                context.startActivity(buildBatteryExemptionIntent(context.packageName))
                            }.onFailure {
                                scope.launch {
                                    snackbarHostState.showSnackbar("Open System Settings -> Battery to allow Unrestricted")
                                }
                            }
                            batteryExempt = isIgnoringBatteryOptimizations(context)
                        },
                    )
                }
            }

            // System Persistence & Admin Protection
            item(key = "persistence_admin_section") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "SYSTEM PERSISTENCE & ADMIN",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.tacticalTextSecondary,
                    )

                    PermissionChecklistRow(
                        icon = StreamHubIcons.Lock,
                        title = "Device Admin Access",
                        subtitle = "Active Device Admin protection for KonnectedHost",
                        granted = deviceAdminGranted,
                        onGrant = {
                            runCatching {
                                deviceAdminLauncher.launch(
                                    KonnectedDeviceAdminReceiver.buildEnableAdminIntent(context)
                                )
                            }.onFailure {
                                runCatching {
                                    context.startActivity(
                                        Intent(Settings.ACTION_SECURITY_SETTINGS).apply {
                                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        }
                                    )
                                }
                                scope.launch {
                                    snackbarHostState.showSnackbar("Open Settings -> Security -> Device admin apps -> KonnectedHost")
                                }
                            }
                        },
                    )

                    PermissionChecklistRow(
                        icon = StreamHubIcons.MonitorHeart,
                        title = "Accessibility Stay-Alive",
                        subtitle = "Always-on system-bound host watchdog",
                        granted = accessibilityKeepAliveEnabled,
                        onGrant = {
                            runCatching {
                                context.startActivity(
                                    KonnectedKeepAliveAccessibilityService.buildOpenAccessibilitySettingsIntent()
                                )
                                scope.launch {
                                    snackbarHostState.showSnackbar("Enable KonnectedHost Stay-Alive under Installed apps")
                                }
                            }.onFailure {
                                scope.launch {
                                    snackbarHostState.showSnackbar("Open System Settings -> Accessibility -> Installed apps")
                                }
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun PermissionChecklistRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    granted: Boolean,
    onGrant: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.tacticalRow,
        border = BorderStroke(
            1.dp,
            if (granted) MaterialTheme.colorScheme.tacticalListening.copy(alpha = 0.55f) else MaterialTheme.colorScheme.tacticalWarning.copy(
                alpha = 0.65f
            ),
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
                color = if (granted) MaterialTheme.colorScheme.tacticalListening.copy(alpha = 0.16f) else MaterialTheme.colorScheme.tacticalWarning.copy(
                    alpha = 0.16f
                ),
                modifier = Modifier.size(40.dp),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (granted) MaterialTheme.colorScheme.tacticalListening else MaterialTheme.colorScheme.tacticalWarning,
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
                    color = MaterialTheme.colorScheme.tacticalTextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tacticalTextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (granted) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.tacticalListening.copy(alpha = 0.18f),
                ) {
                    Text(
                        text = "GRANTED",
                        style = HostMonoSmStyle,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.tacticalListening,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            } else {
                Button(
                    onClick = onGrant,
                    modifier = Modifier.heightIn(min = 48.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.tacticalPrimary,
                        contentColor = MaterialTheme.colorScheme.tacticalOnPrimary,
                    ),
                    contentPadding = PaddingValues(horizontal = 14.dp),
                ) {
                    Text("Grant", fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

private fun hasPermission(context: Context, permission: String): Boolean =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

private fun isIgnoringBatteryOptimizations(context: Context): Boolean {
    val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
    return pm.isIgnoringBatteryOptimizations(context.packageName)
}

// Sideload/enterprise host distribution intentionally requests Doze exemption for TCP 8765.
@SuppressLint("BatteryLife")
private fun buildBatteryExemptionIntent(packageName: String): Intent =
    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
        data = "package:$packageName".toUri()
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

/* ============================ Previews ============================ */

@Preview(showBackground = true, name = "PairingPermissionsScreen — Dark")
@Composable
private fun PreviewPairingPermissionsScreen() {
    KonnectedHostTheme(darkTheme = true) {
        PairingPermissionsScreen(
            state = HostUiState(
                serverRunning = false,
                port = 8765,
                pairingPin = "123456",
                survivalProfileActive = false,
                latestTelemetry = null,
            ),
            onSelectTab = {},
            onRegeneratePin = { "789012" },
            onOpenSurvivalSheet = {},
            onOpenStreamHub = {},
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
        )
    }
}
