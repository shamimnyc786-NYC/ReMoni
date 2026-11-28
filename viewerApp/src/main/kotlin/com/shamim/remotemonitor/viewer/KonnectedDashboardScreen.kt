package com.shamim.remotemonitor.viewer

import android.content.res.Configuration
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp

/**
 * Immutable UI state for KonnectedDashboardScreen.
 */
data class KonnectedDashboardUiState(
    val hostName: String = "A56 Host (Galaxy A56)",
    val hostIp: String = "android-device:8765",
    val isConnected: Boolean = true,
    val cameraStreaming: Boolean = true,
    val audioStreaming: Boolean = true,
    val torchOn: Boolean = false,
    val activeLens: String = "Main (Rear)",
    val fps: Float = 14.2f,
    val frameKb: Int = 32,
    val recentDevices: List<ConnectedDeviceItem> = listOf(
        ConnectedDeviceItem("A56 Host (android-device)", "android-device:8765", true),
        ConnectedDeviceItem("Viewer Controller", "100.85.157.74:8765", false),
    ),
)

data class ConnectedDeviceItem(
    val name: String,
    val address: String,
    val isOnline: Boolean,
)

/**
 * Sealed interface for all UI actions in KonnectedDashboardScreen.
 */
sealed interface KonnectedDashboardAction {
    data class ConnectDevice(val address: String) : KonnectedDashboardAction
    object ToggleCamera : KonnectedDashboardAction
    object ToggleTorch : KonnectedDashboardAction
    object OpenSettings : KonnectedDashboardAction
}

/**
 * Stateless Jetpack Compose screen implementation for Konnected Dashboard matching Material 3.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KonnectedDashboardScreen(
    state: KonnectedDashboardUiState,
    onAction: (KonnectedDashboardAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "Konnected Control",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    titleContentColor = MaterialTheme.colorScheme.onSurface,
                ),
            )
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Host Connection Status Card
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                    ),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = state.hostName,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                        Text(
                            text = "IP: ${state.hostIp} • ${if (state.isConnected) "Connected" else "Disconnected"}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f),
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            FilledTonalButton(
                                onClick = { onAction(KonnectedDashboardAction.ToggleCamera) },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(if (state.cameraStreaming) "Stop Cam" else "Start Cam")
                            }
                            FilledTonalButton(
                                onClick = { onAction(KonnectedDashboardAction.ToggleTorch) },
                            ) {
                                Text(if (state.torchOn) "Torch ON" else "Torch")
                            }
                        }
                    }
                }
            }

            // Stream Performance Card
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    ),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "Stream Statistics",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = "Frame Rate: ${state.fps} FPS • Size: ${state.frameKb} KB",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = "Active Lens: ${state.activeLens}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            // Connected Devices Header
            item {
                Text(
                    text = "Konnected Nodes",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }

            // Devices List
            items(state.recentDevices) { device ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                    ),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column {
                            Text(
                                text = device.name,
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = device.address,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        FilledTonalButton(
                            onClick = { onAction(KonnectedDashboardAction.ConnectDevice(device.address)) },
                        ) {
                            Text(if (device.isOnline) "Connected" else "Connect")
                        }
                    }
                }
            }
        }
    }
}

@Preview(name = "Light", showBackground = true)
@Preview(name = "Dark", uiMode = Configuration.UI_MODE_NIGHT_YES, showBackground = true)
@Composable
private fun KonnectedDashboardPreview() {
    Surface(color = MaterialTheme.colorScheme.background) {
        KonnectedDashboardScreen(
            state = KonnectedDashboardUiState(),
            onAction = {},
        )
    }
}
