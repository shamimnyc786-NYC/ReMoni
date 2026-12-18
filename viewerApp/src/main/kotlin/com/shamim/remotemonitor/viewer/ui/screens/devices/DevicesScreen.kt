package com.shamim.remotemonitor.viewer.ui.screens.devices

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.shamim.remotemonitor.protocol.MonitorProtocol
import com.shamim.remotemonitor.viewer.ConnectionStatus
import com.shamim.remotemonitor.viewer.ViewerClient
import com.shamim.remotemonitor.viewer.FleetConfig
import com.shamim.remotemonitor.viewer.ViewerUiState
import com.shamim.remotemonitor.viewer.ui.screens.common.KonnectedBottomNavBar
import com.shamim.remotemonitor.viewer.ui.screens.common.KonnectedIcons
import com.shamim.remotemonitor.viewer.ui.screens.common.KonnectedTopBarActions
import com.shamim.remotemonitor.viewer.ui.screens.dashboard.DashboardIcons
import com.shamim.remotemonitor.viewer.ui.screens.dashboard.DashboardNavTab
import com.shamim.remotemonitor.viewer.ui.theme.KonnectedThemeTokens
import com.shamim.remotemonitor.viewer.ui.theme.MonoMdStyle
import com.shamim.remotemonitor.viewer.ui.theme.MonoSmStyle
import kotlinx.coroutines.launch

private enum class NodeStatus {
    ONLINE,
    STANDBY,
    OFFLINE,
}

private data class DeviceHostCardModel(
    val id: String,
    val name: String,
    val subtitle: String,
    val tailscaleAddress: String,
    val lanFallback: String,
    val connectHost: String,
    val connectPort: Int,
    val pairingPin: String?,
    val status: NodeStatus,
    val isCurrentlyConnected: Boolean,
)

@Composable
fun DevicesRoute(
    showBottomNav: Boolean,
    onSelectNavTab: (DashboardNavTab) -> Unit,
    onOpenHost: () -> Unit,
    onOpenHostDetails: () -> Unit,
    onOpenForensicRecordings: () -> Unit,
    onOpenTranscriptionSettings: () -> Unit,
    modifier: Modifier = Modifier,
    initialHost: String = "",
    initialPort: Int = MonitorProtocol.DEFAULT_PORT,
    connectTrigger: Int = 0,
) {
    val context = LocalContext.current
    val client = remember(context) { ViewerClient.getInstance(context) }
    val state by client.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val uiScope = rememberCoroutineScope()

    LaunchedEffect(initialHost, initialPort, connectTrigger) {
        if ((initialHost.isNotBlank()) && (connectTrigger > 0)) {
            client.connect(initialHost, initialPort)
        }
    }

    DevicesScreen(
        state = state,
        showBottomNav = showBottomNav,
        snackbarHostState = snackbarHostState,
        onSelectNavTab = onSelectNavTab,
        onConnectHost = { host, port, pin ->
            client.connect(host, port, pin)
            uiScope.launch { snackbarHostState.showSnackbar("Connecting to $host:$port...") }
        },
        onOpenConnectedHost = onOpenHost,
        onOpenHostDetails = onOpenHostDetails,
        onOpenForensicRecordings = onOpenForensicRecordings,
        onOpenTranscriptionSettings = onOpenTranscriptionSettings,
        onScanLan = {
            client.startDiscovery()
            uiScope.launch { snackbarHostState.showSnackbar("Scanning NSD...") }
        },
        onRemoveHost = client::removeSavedHost,
        modifier = modifier,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DevicesScreen(
    state: ViewerUiState,
    showBottomNav: Boolean,
    snackbarHostState: SnackbarHostState,
    onSelectNavTab: (DashboardNavTab) -> Unit,
    onConnectHost: (String, Int, String?) -> Unit,
    onOpenConnectedHost: () -> Unit,
    onOpenHostDetails: () -> Unit,
    onOpenForensicRecordings: () -> Unit,
    onOpenTranscriptionSettings: () -> Unit,
    onScanLan: () -> Unit,
    onRemoveHost: (String, Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val ext = KonnectedThemeTokens.colors
    var editMode by rememberSaveable { mutableStateOf(value = false) }
    var showPairDialog by rememberSaveable { mutableStateOf(false) }
    var manualHost by rememberSaveable { mutableStateOf(state.hostIpInput.ifBlank { "android-device" }) }
    var manualPort by rememberSaveable { mutableStateOf(state.hostPortInput.ifBlank { "8765" }) }
    var manualPin by rememberSaveable { mutableStateOf(state.pairingPinInput) }

    val fleet = FleetConfig.current
    val cards = remember(
        state.savedHosts,
        state.discoveredHosts,
        state.connectedAddress,
        state.connectionStatus,
        state.telemetry,
    ) {
        val list = mutableListOf<DeviceHostCardModel>()
        val isConnected = state.connectionStatus == ConnectionStatus.CONNECTED
        val connectedHost = state.connectedAddress.substringBefore(":")
        val connectedPort = state.connectedAddress.substringAfter(":", "8765").toIntOrNull() ?: 8765
        val lanFromTelemetry = state.telemetry?.allAddresses
            ?.split(',', ';', ' ', '\n')
            ?.asSequence()
            ?.map { it.trim() }
            ?.firstOrNull { ip -> ip.startsWith("192.168.") || ip.startsWith("10.") }
            ?.let { "$it:$connectedPort" }

        // 1. Saved hosts
        state.savedHosts.forEachIndexed { idx, saved ->
            val addr = "${saved.host}:${saved.port}"
            val matchedConnected =
                isConnected && connectedHost == saved.host && connectedPort == saved.port
            val discoveredLan =
                state.discoveredHosts.firstOrNull { !it.hostAddress.startsWith("100.") }
            list += DeviceHostCardModel(
                id = "saved_${saved.host}_${saved.port}_$idx",
                name = saved.label.ifBlank { if (fleet.isPrimaryHost(saved.host)) "Studio Milon Main Node (android-device)" else "KonnectedHost Node" },
                subtitle = if (matchedConnected) "4 zones · Connected" else "Saved host · Cached PIN",
                tailscaleAddress = addr,
                lanFallback = if (matchedConnected && lanFromTelemetry != null) {
                    lanFromTelemetry
                } else if (discoveredLan != null) {
                    "${discoveredLan.hostAddress}:${discoveredLan.port}"
                } else {
                    "Port 8765"
                },
                connectHost = saved.host,
                connectPort = saved.port,
                pairingPin = saved.pairingPin.ifBlank { null },
                status = if (matchedConnected) NodeStatus.ONLINE else NodeStatus.STANDBY,
                isCurrentlyConnected = matchedConnected,
            )
        }

        // 2. Discovered LAN hosts not already listed
        state.discoveredHosts.forEachIndexed { idx, disc ->
            if (list.none { it.connectHost == disc.hostAddress && it.connectPort == disc.port }) {
                val matchedConnected =
                    isConnected && connectedHost == disc.hostAddress && connectedPort == disc.port
                list += DeviceHostCardModel(
                    id = "disc_${disc.hostAddress}_${disc.port}_$idx",
                    name = disc.serviceName.ifBlank { "LAN Discovered Host" },
                    subtitle = "LAN · Live beacon",
                    tailscaleAddress = "${disc.hostAddress}:${disc.port}",
                    lanFallback = "${disc.hostAddress}:${disc.port}",
                    connectHost = disc.hostAddress,
                    connectPort = disc.port,
                    pairingPin = null,
                    status = NodeStatus.ONLINE,
                    isCurrentlyConnected = matchedConnected,
                )
            }
        }

        // 3. Always offer the primary Galaxy A56 Tailscale node if not already in savedHosts
        if (list.none { fleet.isPrimaryHost(it.connectHost) }) {
                    val matchedConnected = isConnected && fleet.isPrimaryHost(connectedHost)
            list.add(
                0,
                DeviceHostCardModel(
                    id = "primary_a56_tailscale",
                    name = state.telemetry?.deviceName?.ifBlank { "Studio Milon Main Node (android-device)" }
                                            ?: "Studio Milon Main Node (android-device)",
                    subtitle = if (matchedConnected) "4 zones · Connected" else "Galaxy A56 (android-device) · Tailscale Mesh",
                    tailscaleAddress = "android-device:8765",
                    lanFallback = lanFromTelemetry
                        ?: fleet.hostIp.takeIf { it.isNotEmpty() }?.let { "$it:8765" }
                        ?: "Port 8765",
                                        connectHost = "android-device",
                    connectPort = MonitorProtocol.DEFAULT_PORT,
                    pairingPin = state.pairingPinInput.ifBlank { null },
                    status = if (matchedConnected) NodeStatus.ONLINE else NodeStatus.STANDBY,
                    isCurrentlyConnected = matchedConnected,
                ),
            )
        }

        list
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = ext.surfaceCanvas,
        contentColor = MaterialTheme.colorScheme.onSurface,
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "Devices",
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.semantics { heading() },
                    )
                },
                actions = {
                    KonnectedTopBarActions(
                        onDiagnosticsClick = onOpenForensicRecordings,
                        onProfileClick = onOpenTranscriptionSettings,
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = ext.surfaceCanvas,
                    scrolledContainerColor = Color(0xFF1D1B20),
                ),
            )
        },
        bottomBar = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = ext.surfaceCanvas.copy(alpha = 0.96f),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        HorizontalDivider(thickness = 1.dp, color = Color(0x6649454F))
                        Button(
                            onClick = {
                                onScanLan()
                                showPairDialog = true
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 10.dp)
                                .heightIn(min = 48.dp),
                            shape = CircleShape,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = ext.lavenderPrimary,
                                contentColor = ext.onLavenderPrimary,
                            ),
                        ) {
                            Icon(
                                imageVector = KonnectedIcons.QrScanner,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = if (state.isScanning) "Scanning LAN · Pair PIN" else "Scan LAN / Pair PIN",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
                if (showBottomNav) {
                    KonnectedBottomNavBar(
                        selectedTab = DashboardNavTab.DEVICES,
                        onSelectTab = onSelectNavTab,
                    )
                }
            }
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item(key = "header") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "Saved Host Cards",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Surface(shape = CircleShape, color = Color(0xFF4A4458)) {
                            Text(
                                text = cards.size.toString(),
                                style = MaterialTheme.typography.labelMedium,
                                color = Color(0xFFE8DEF8),
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                    }
                    TextButton(
                        onClick = { editMode = !editMode },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(
                            text = if (editMode) "Done" else "Edit",
                            style = MaterialTheme.typography.labelLarge,
                            color = ext.lavenderPrimary,
                        )
                    }
                }
            }

            items(cards, key = { it.id }) { card ->
                DeviceHostCard(
                    model = card,
                    editMode = editMode,
                    onClickCard = onOpenHostDetails,
                    onConnect = {
                        if (card.isCurrentlyConnected) {
                            onOpenConnectedHost()
                        } else {
                            onConnectHost(card.connectHost, card.connectPort, card.pairingPin)
                        }
                    },
                    onRemove = { onRemoveHost(card.connectHost, card.connectPort) },
                )
            }
        }
    }

    if (showPairDialog) {
        AlertDialog(
            onDismissRequest = { showPairDialog = false },
            containerColor = ext.telemetrySheet,
            titleContentColor = MaterialTheme.colorScheme.onSurface,
            textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            title = {
                Text(
                    text = "Pair Host via IP & PIN",
                    style = MaterialTheme.typography.titleLarge,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Enter Tailscale (100.x) or LAN IP and the 6-digit PIN displayed on KonnectedHost.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedTextField(
                        value = manualHost,
                        onValueChange = { manualHost = it },
                        label = { Text("Host IP") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = manualPort,
                        onValueChange = { manualPort = it.filter(Char::isDigit).take(5) },
                        label = { Text("Port") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = manualPin,
                        onValueChange = { manualPin = it.filter(Char::isDigit).take(8) },
                        label = { Text("6-Digit Pairing PIN") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val port = manualPort.toIntOrNull()?.coerceIn(1, 65535)
                            ?: MonitorProtocol.DEFAULT_PORT
                        showPairDialog = false
                        onConnectHost(manualHost.trim(), port, manualPin.trim().ifBlank { null })
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ext.tealCta,
                        contentColor = ext.onTealCta,
                    ),
                ) {
                    Text("Connect")
                }
            },
            dismissButton = {
                TextButton(onClick = { showPairDialog = false }) {
                    Text("Close", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
        )
    }
}

@Composable
private fun DeviceHostCard(
    model: DeviceHostCardModel,
    editMode: Boolean,
    onClickCard: () -> Unit,
    onConnect: () -> Unit,
    onRemove: () -> Unit,
) {
    val ext = KonnectedThemeTokens.colors
    val (badgeBg, badgeText, iconColor) = when (model.status) {
        NodeStatus.ONLINE -> Triple(ext.successContainer, ext.onSuccessContainer, ext.success)
        NodeStatus.STANDBY -> Triple(ext.warningContainer, ext.onWarningContainer, ext.warning)
        NodeStatus.OFFLINE -> Triple(Color(0xFF8C1D18), Color(0xFFF9DEDC), Color(0xFFF2B8B5))
    }

    Surface(
        onClick = onClickCard,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = Color(0xFF1D1B20),
        border = BorderStroke(1.dp, Color(0xFF49454F)),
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
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(badgeBg),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = DashboardIcons.Dns,
                            contentDescription = null,
                            tint = iconColor,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = model.name,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = model.subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = badgeBg,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(iconColor),
                        )
                        Text(
                            text = when (model.status) {
                                NodeStatus.ONLINE -> "Online"
                                NodeStatus.STANDBY -> "Standby"
                                NodeStatus.OFFLINE -> "Offline"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = badgeText,
                        )
                    }
                }
            }

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(8.dp),
                color = Color(0xFF211F26),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "Tailscale IP",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = model.tailscaleAddress,
                            style = MonoMdStyle,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "LAN fallback",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = model.lanFallback,
                            style = MonoSmStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = onConnect,
                    enabled = model.status != NodeStatus.OFFLINE,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (model.isCurrentlyConnected) ext.navPillActive else ext.lavenderPrimary,
                        contentColor = if (model.isCurrentlyConnected) ext.navIconActive else ext.onLavenderPrimary,
                        disabledContainerColor = Color(0xFF36343B),
                        disabledContentColor = Color(0xFFCAC4D0),
                    ),
                ) {
                    Text(
                        text = if (model.isCurrentlyConnected) "Connected" else "Connect",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                }

                if (editMode) {
                    TextButton(
                        onClick = onRemove,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("Remove", color = ext.alertBorder)
                    }
                }
            }
        }
    }
}
