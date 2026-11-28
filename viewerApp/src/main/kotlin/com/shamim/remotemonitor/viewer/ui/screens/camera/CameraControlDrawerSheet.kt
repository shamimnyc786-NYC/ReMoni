package com.shamim.remotemonitor.viewer.ui.screens.camera

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.shamim.remotemonitor.protocol.CameraBrightnessMode
import com.shamim.remotemonitor.protocol.CameraLens
import com.shamim.remotemonitor.protocol.CameraSourceInfo
import com.shamim.remotemonitor.protocol.CommandAction
import com.shamim.remotemonitor.protocol.VideoCodecMode
import com.shamim.remotemonitor.viewer.ViewerUiState
import com.shamim.remotemonitor.viewer.ui.screens.dashboard.DashboardIcons
import com.shamim.remotemonitor.viewer.ui.theme.KonnectedThemeTokens
import com.shamim.remotemonitor.viewer.ui.theme.MonoMdStyle
import com.shamim.remotemonitor.viewer.ui.theme.MonoSmStyle
import kotlin.math.roundToInt

/**
 * Stitch `camera_control_drawer` ModalBottomSheet:
 * `#1F1F23` surface, 24dp top corners, `H.264 LOCKED` pill, 48dp segmented `Front`/`Wide`/`Ultrawide`
 * lens hot-swap buttons (`#00E5C9` active fill), 48dp Low-Light Gain slider (0..24 dB),
 * and two 52dp circular toggles for Torch & H.264 Bitrate Lock.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CameraControlDrawerSheet(
    state: ViewerUiState,
    onDismiss: () -> Unit,
    onCommand: (CommandAction, String) -> Unit,
) {
    val ext = KonnectedThemeTokens.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val telemetry = state.telemetry
    val torchOn = telemetry?.flashlightOn == true
    val isH264Locked = (telemetry?.videoCodecMode ?: VideoCodecMode.H264) == VideoCodecMode.H264
    val activeLens = telemetry?.cameraLens ?: CameraLens.BACK
    val activeKey = telemetry?.activeCameraKey.orEmpty()
    val availableCameras = remember(telemetry?.availableCamerasEncoded) {
        CameraSourceInfo.decodeList(telemetry?.availableCamerasEncoded.orEmpty())
    }

    val initialGainDb = when (telemetry?.cameraBrightnessMode ?: CameraBrightnessMode.AUTO) {
        CameraBrightnessMode.NORMAL -> 0f
        CameraBrightnessMode.AUTO -> 8f
        CameraBrightnessMode.BRIGHT -> 16f
        CameraBrightnessMode.NIGHT -> 24f
    }
    var gainDb by remember(initialGainDb) { mutableFloatStateOf(initialGainDb) }

    val frontSource = availableCameras.firstOrNull {
        it.label.contains("front", ignoreCase = true) || it.key.contains("front", ignoreCase = true)
    }
    val ultraSource = availableCameras.firstOrNull {
        it.label.contains("ultra", ignoreCase = true) || it.label.contains(
            "0.5",
            ignoreCase = true
        ) ||
                it.label.contains("0.6", ignoreCase = true)
    }
    val wideSource = availableCameras.firstOrNull {
        it != frontSource && it != ultraSource
    }

    val selectedLensIndex = when {
        activeLens == CameraLens.FRONT || (frontSource != null && activeKey == frontSource.key) -> 0
        ultraSource != null && activeKey == ultraSource.key -> 2
        else -> 1
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = ext.telemetryCard,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text(
                        text = "Camera Control Drawer",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = telemetry?.activeCameraLabel?.ifBlank { "Galaxy A56 Camera2" }
                            ?: "Galaxy A56 Camera2",
                        style = MonoSmStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Surface(
                    shape = CircleShape,
                    color = if (isH264Locked) ext.navPillActive else ext.failoverBg,
                ) {
                    Text(
                        text = if (isH264Locked) "H.264 LOCKED" else "JPEG FALLBACK",
                        style = MonoSmStyle,
                        fontWeight = FontWeight.Bold,
                        color = if (isH264Locked) ext.onNavPillActive else ext.failoverText,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }

            // Segmented Front / Wide / Ultrawide Lens Hot-Swap (48dp height)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "LENS HOT-SWAP",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val lenses = listOf(
                        Triple("Front", 0) {
                            onCommand(
                                CommandAction.SET_CAMERA_LENS,
                                frontSource?.key ?: CameraLens.FRONT.name,
                            )
                        },
                        Triple("Wide", 1) {
                            onCommand(
                                CommandAction.SET_CAMERA_LENS,
                                wideSource?.key ?: CameraLens.BACK.name,
                            )
                        },
                        Triple("Ultrawide", 2) {
                            if (ultraSource != null) {
                                onCommand(CommandAction.SET_CAMERA_LENS, ultraSource.key)
                            } else {
                                onCommand(CommandAction.SET_CAMERA_ZOOM, "0.6")
                            }
                        },
                    )
                    lenses.forEach { (label, idx, action) ->
                        val active = selectedLensIndex == idx
                        if (active) {
                            Button(
                                onClick = action,
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp),
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = ext.tealCta,
                                    contentColor = ext.onTealCta,
                                ),
                                contentPadding = PaddingValues(horizontal = 8.dp),
                            ) {
                                Text(label, fontWeight = FontWeight.Bold, maxLines = 1)
                            }
                        } else {
                            OutlinedButton(
                                onClick = action,
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp),
                                shape = RoundedCornerShape(14.dp),
                                border = BorderStroke(
                                    1.dp,
                                    MaterialTheme.colorScheme.outlineVariant
                                ),
                                contentPadding = PaddingValues(horizontal = 8.dp),
                            ) {
                                Text(
                                    label,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }

            // Low-Light Gain Slider (0..24 dB)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "LOW-LIGHT GAIN",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "+${gainDb.roundToInt()} dB",
                        style = MonoMdStyle,
                        color = ext.tealCta,
                    )
                }
                Slider(
                    value = gainDb,
                    onValueChange = { gainDb = it },
                    onValueChangeFinished = {
                        val mode = when {
                            gainDb < 4f -> CameraBrightnessMode.NORMAL
                            gainDb < 12f -> CameraBrightnessMode.AUTO
                            gainDb < 20f -> CameraBrightnessMode.BRIGHT
                            else -> CameraBrightnessMode.NIGHT
                        }
                        onCommand(CommandAction.SET_CAMERA_BRIGHTNESS, mode.name)
                    },
                    valueRange = 0f..24f,
                    steps = 3,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                    colors = SliderDefaults.colors(
                        thumbColor = ext.tealCta,
                        activeTrackColor = ext.tealCta,
                    ),
                )
            }

            // Two 52dp Circular Hardware Toggles: Torch & H.264 Bitrate Lock
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularHardwareToggle(
                    icon = if (torchOn) DashboardIcons.FlashlightOn else DashboardIcons.FlashlightOff,
                    label = if (torchOn) "Torch ON" else "Torch OFF",
                    active = torchOn,
                    onClick = { onCommand(CommandAction.TOGGLE_FLASHLIGHT, "") },
                )

                CircularHardwareToggle(
                    icon = if (isH264Locked) DashboardIcons.Lock else DashboardIcons.LockOpen,
                    label = if (isH264Locked) "H.264 Lock" else "Auto Codec",
                    active = isH264Locked,
                    onClick = {
                        val nextCodec =
                            if (isH264Locked) VideoCodecMode.JPEG else VideoCodecMode.H264
                        onCommand(CommandAction.SET_VIDEO_CODEC, nextCodec.name)
                    },
                )
            }

            Spacer(modifier = Modifier.height(4.dp))
        }
    }
}

@Composable
private fun CircularHardwareToggle(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    val ext = KonnectedThemeTokens.colors
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Surface(
            onClick = onClick,
            modifier = Modifier.size(52.dp),
            shape = CircleShape,
            color = if (active) ext.tealCta else ext.telemetrySheet,
            border = BorderStroke(
                1.dp,
                if (active) ext.tealCta else MaterialTheme.colorScheme.outlineVariant,
            ),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (active) ext.onTealCta else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(14.dp),
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = if (active) ext.tealCta else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
