package com.shamim.remotemonitor.ui.screens.host

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.shamim.remotemonitor.host.HostUiState
import com.shamim.remotemonitor.protocol.StreamQuality
import com.shamim.remotemonitor.ui.screens.streamhub.StreamHubIcons
import com.shamim.remotemonitor.ui.theme.HostMonoMdStyle
import com.shamim.remotemonitor.ui.theme.HostMonoSmStyle
import java.util.Locale

/**
 * Phase C `thermal_battery_survival` ModalBottomSheet (Tactical Slate Glass for Galaxy A56):
 * - `#FFC42F` warning header with live battery & thermal readout
 * - Three 56dp survival switches: Auto Step-Down to 720p, Blackout OLED Dimmer, Pause Background Telemetry
 * - 48dp `#8ED5FF` `Apply Survival Profile` CTA
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ThermalBatterySurvivalSheet(
    state: HostUiState,
    onDismiss: () -> Unit,
    onApplySurvivalProfile: (stepDown720p: Boolean, blackoutDimmer: Boolean, pauseTelemetry: Boolean) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var stepDown720p by remember(state.streamQuality, state.survivalProfileActive) {
        mutableStateOf(state.streamQuality == StreamQuality.LOW || state.survivalProfileActive)
    }
    var blackoutDimmer by remember(state.blackoutDimmerEnabled) {
        mutableStateOf(state.blackoutDimmerEnabled)
    }
    var pauseTelemetry by remember(state.survivalProfileActive) {
        mutableStateOf(state.survivalProfileActive)
    }

    val tel = state.latestTelemetry
    val tempLabel = tel?.batteryTempC?.let { String.format(Locale.US, "%.1f°C", it) } ?: "--°C"
    val battLabel = tel?.batteryPercent?.let { "$it%" } ?: "--%"

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = TacticalPalette.Card,
        contentColor = TacticalPalette.TextPrimary,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // #FFC42F Warning Header
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = TacticalPalette.Warning.copy(alpha = 0.14f),
                border = BorderStroke(1.dp, TacticalPalette.Warning),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Surface(
                        shape = CircleShape,
                        color = TacticalPalette.Warning.copy(alpha = 0.22f),
                        modifier = Modifier.size(40.dp),
                    ) {
                        Icon(
                            imageVector = StreamHubIcons.Thermostat,
                            contentDescription = null,
                            tint = TacticalPalette.Warning,
                            modifier = Modifier.padding(9.dp),
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Thermal & Battery Survival",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = TacticalPalette.Warning,
                        )
                        Text(
                            text = "TEMP $tempLabel • BATT $battLabel • ${if (state.survivalProfileActive) "SURVIVAL ON" else "NOMINAL"}",
                            style = HostMonoSmStyle,
                            color = TacticalPalette.TextPrimary,
                        )
                    }
                }
            }

            // Three 56dp Survival Switches
            SurvivalSwitchRow(
                title = "Auto Step-Down to 720p",
                subtitle = "Drop H.264 encoder target to low-power 720p stream",
                checked = stepDown720p,
                onCheckedChange = { stepDown720p = it },
            )
            SurvivalSwitchRow(
                title = "Blackout OLED Dimmer",
                subtitle = "Dim Galaxy A56 Super AMOLED display to minimum brightness",
                checked = blackoutDimmer,
                onCheckedChange = { blackoutDimmer = it },
            )
            SurvivalSwitchRow(
                title = "Pause Background Telemetry",
                subtitle = "Throttle non-critical sensor polling to conserve battery",
                checked = pauseTelemetry,
                onCheckedChange = { pauseTelemetry = it },
            )

            Spacer(modifier = Modifier.height(2.dp))

            // 48dp #8ED5FF Apply Survival Profile CTA
            Button(
                onClick = {
                    onApplySurvivalProfile(stepDown720p, blackoutDimmer, pauseTelemetry)
                    onDismiss()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 50.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = TacticalPalette.Primary,
                    contentColor = TacticalPalette.OnPrimary,
                ),
            ) {
                Icon(
                    StreamHubIcons.BatteryCharging,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Apply Survival Profile",
                    style = HostMonoMdStyle,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

@Composable
private fun SurvivalSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = TacticalPalette.Row,
        border = BorderStroke(
            1.dp,
            if (checked) TacticalPalette.Warning.copy(alpha = 0.7f) else TacticalPalette.Border,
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
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = TacticalPalette.TextPrimary,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = TacticalPalette.TextSecondary,
                )
            }
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                modifier = Modifier.heightIn(min = 48.dp),
                colors = SwitchDefaults.colors(
                    checkedThumbColor = TacticalPalette.OnPrimary,
                    checkedTrackColor = TacticalPalette.Warning,
                    uncheckedThumbColor = TacticalPalette.TextSecondary,
                    uncheckedTrackColor = TacticalPalette.Card,
                    uncheckedBorderColor = TacticalPalette.Border,
                ),
            )
        }
    }
}
