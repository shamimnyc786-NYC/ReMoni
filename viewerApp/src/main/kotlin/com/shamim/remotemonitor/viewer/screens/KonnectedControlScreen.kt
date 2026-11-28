package com.shamim.remotemonitor.viewer.screens

import android.content.res.Configuration
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.shamim.remotemonitor.ui.RemoteMonitorTheme
import com.shamim.remotemonitor.viewer.ViewerClient
import com.shamim.remotemonitor.viewer.ConnectionStatus
import com.shamim.remotemonitor.protocol.CommandAction

data class KonnectedControlUiState(
    val hostAddress: String = "android-device:8765",
    val isConnected: Boolean = true,
    val cameraStreaming: Boolean = true,
    val torchOn: Boolean = false,
    val fps: Float = 14.2f,
    val frameKb: Int = 32,
    val activeLens: String = "Main (Rear)",
)

sealed interface KonnectedControlAction {
    object ToggleCamera : KonnectedControlAction
    object ToggleTorch : KonnectedControlAction
    data class SelectLens(val lensName: String) : KonnectedControlAction
    object Disconnect : KonnectedControlAction
}

@Composable
fun KonnectedControlRoute(
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val viewerClient = ViewerClient.getInstance(context)
    val uiState by viewerClient.uiState.collectAsStateWithLifecycle()

    val screenState = KonnectedControlUiState(
        hostAddress = uiState.connectedAddress.ifBlank { "android-device:8765" },
        isConnected = uiState.connectionStatus == ConnectionStatus.CONNECTED,
        cameraStreaming = uiState.hasActiveSession,
        torchOn = uiState.telemetry?.flashlightOn == true,
        fps = uiState.cameraFps,
        frameKb = uiState.cameraFrameKb,
        activeLens = uiState.telemetry?.activeCameraLabel?.ifBlank { "Main (Rear)" }
            ?: "Main (Rear)",
    )

    KonnectedControlScreen(
        state = screenState,
        onAction = { action ->
            when (action) {
                is KonnectedControlAction.ToggleCamera -> {
                    if (screenState.cameraStreaming) {
                        viewerClient.sendCommand(CommandAction.STOP_CAMERA, "")
                    } else {
                        viewerClient.sendCommand(CommandAction.START_CAMERA, "")
                    }
                }

                is KonnectedControlAction.ToggleTorch -> {
                    viewerClient.sendCommand(CommandAction.TOGGLE_FLASHLIGHT, "")
                }

                is KonnectedControlAction.SelectLens -> {
                    viewerClient.sendCommand(CommandAction.SET_CAMERA_LENS, action.lensName)
                }

                is KonnectedControlAction.Disconnect -> {
                    viewerClient.disconnect()
                }
            }
        },
        modifier = modifier,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KonnectedControlScreen(
    state: KonnectedControlUiState,
    onAction: (KonnectedControlAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "Konnected Control Hub",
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
                            text = "Connected Node: ${state.hostAddress}",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                        Text(
                            text = if (state.isConnected) "Status: Securely Connected" else "Status: Disconnected",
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
                                onClick = { onAction(KonnectedControlAction.ToggleCamera) },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(if (state.cameraStreaming) "Stop Cam" else "Start Cam")
                            }
                            FilledTonalButton(
                                onClick = { onAction(KonnectedControlAction.ToggleTorch) },
                            ) {
                                Text(if (state.torchOn) "Torch ON" else "Torch")
                            }
                        }
                    }
                }
            }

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
                            text = "Stream Metrics",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = "FPS: ${state.fps} • Size: ${state.frameKb} KB",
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
        }
    }
}

@Preview(name = "Light", showBackground = true)
@Preview(name = "Dark", uiMode = Configuration.UI_MODE_NIGHT_YES, showBackground = true)
@Composable
private fun KonnectedControlPreview() {
    RemoteMonitorTheme {
        KonnectedControlScreen(
            state = KonnectedControlUiState(),
            onAction = {},
        )
    }
}
