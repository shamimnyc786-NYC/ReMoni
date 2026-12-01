package com.shamim.remotemonitor.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shamim.remotemonitor.protocol.ActivityLogEntry
import com.shamim.remotemonitor.protocol.WireMessage
import kotlin.math.roundToInt

val TelemetryTabularTextStyle = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontWeight = FontWeight.Medium,
    fontSize = 14.sp,
    lineHeight = 18.sp,
    fontFeatureSettings = "tnum",
)

@Composable
fun StatusPill(
    label: String,
    active: Boolean,
    modifier: Modifier = Modifier,
) {
    val container = if (active) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    val dotColor = if (active) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.outline
    }
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(50),
        color = container,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

@Composable
fun TelemetryOverviewCard(
    telemetry: WireMessage.TelemetrySnapshot,
    modifier: Modifier = Modifier,
) {
    ElevatedCard(
        modifier = modifier.fillMaxWidth(),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 2.dp),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = telemetry.deviceName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "${telemetry.manufacturer} ${telemetry.model} • Android ${telemetry.androidVersion} (API ${telemetry.sdkInt})",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                StatusPill(
                    label = telemetry.networkType,
                    active = telemetry.networkType != "Offline",
                )
            }

            HorizontalDivider()

            val batteryFraction = (telemetry.batteryPercent.coerceIn(0, 100)) / 100f
            val tempRounded = (telemetry.batteryTempC * 10f).roundToInt() / 10f
            val chargingSuffix = if (telemetry.isCharging) " • Charging" else ""
            MetricProgressBar(
                label = "Battery",
                valueText = "${telemetry.batteryPercent}% (${tempRounded}°C)$chargingSuffix",
                fraction = batteryFraction,
            )

            val ramFraction = if (telemetry.ramTotalMb > 0L) {
                (telemetry.ramUsedMb.toFloat() / telemetry.ramTotalMb.toFloat()).coerceIn(0f, 1f)
            } else {
                0f
            }
            MetricProgressBar(
                label = "Memory (RAM)",
                valueText = "${telemetry.ramUsedMb} / ${telemetry.ramTotalMb} MB",
                fraction = ramFraction,
            )

            val storageFraction = if (telemetry.storageTotalGb > 0f) {
                (telemetry.storageUsedGb / telemetry.storageTotalGb).coerceIn(0f, 1f)
            } else {
                0f
            }
            val usedGb = (telemetry.storageUsedGb * 10f).roundToInt() / 10f
            val totalGb = (telemetry.storageTotalGb * 10f).roundToInt() / 10f
            MetricProgressBar(
                label = "Internal Storage",
                valueText = "$usedGb / $totalGb GB",
                fraction = storageFraction,
            )

            HorizontalDivider()

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                StatusPill(
                    label = if (telemetry.cameraStreaming) "Cam: ${telemetry.cameraLens.label}" else "Cam Off",
                    active = telemetry.cameraStreaming,
                )
                StatusPill(
                    label = if (telemetry.audioStreaming) {
                        "Mic: ${telemetry.audioLevelDb.roundToInt()} dB"
                    } else {
                        "Mic Off"
                    },
                    active = telemetry.audioStreaming,
                )
                if (telemetry.motionTrackingEnabled) {
                    val mLabel = if (telemetry.motionDetected) {
                        val pct = (telemetry.motionScore * 10f).roundToInt() / 10f
                        "Motion: $pct%"
                    } else {
                        "Motion: Still"
                    }
                    StatusPill(label = mLabel, active = telemetry.motionDetected)
                }
                StatusPill(
                    label = if (telemetry.screenStreaming) "Screen Live" else "Screen Off",
                    active = telemetry.screenStreaming,
                )
                StatusPill(
                    label = if (telemetry.flashlightOn) "Torch On" else "Torch Off",
                    active = telemetry.flashlightOn,
                )
                StatusPill(
                    label = if (telemetry.screenOn) "Display On" else "Display Sleep",
                    active = telemetry.screenOn,
                )
                StatusPill(
                    label = "Quality: ${telemetry.streamQuality.label}",
                    active = true,
                )
            }

            val addressesText = telemetry.allAddresses.ifBlank { telemetry.ipAddress }
            if (addressesText.isNotBlank()) {
                Text(
                    text = "IP: $addressesText",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (telemetry.uptimeMinutes > 0L) {
                Text(
                    text = "Device Uptime: ${formatUptime(telemetry.uptimeMinutes)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
fun MetricProgressBar(
    label: String,
    valueText: String,
    fraction: Float,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
            )
            Text(
                text = valueText,
                style = TelemetryTabularTextStyle,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(modifier = Modifier.height(4.dp))
        LinearProgressIndicator(
            progress = { fraction },
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(3.dp)),
        )
    }
}

@Composable
fun ActivityLogCard(
    title: String,
    entries: List<ActivityLogEntry>,
    modifier: Modifier = Modifier,
) {
    ElevatedCard(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            if (entries.isEmpty()) {
                Text(
                    text = "No events yet.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                entries.take(15).forEach { (timestampMs, title, detail, isError) ->
                    Column {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = title,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (isError) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = formatLocalTime(timestampMs),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.outline,
                            )
                        }
                        if (detail.isNotBlank()) {
                            Text(
                                text = detail,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun formatUptime(totalMinutes: Long): String {
    val days = totalMinutes / (24 * 60)
    val hours = (totalMinutes % (24 * 60)) / 60
    val mins = totalMinutes % 60
    return buildString {
        if (days > 0) append("${days}d ")
        if ((hours > 0) || (days > 0)) append("${hours}h ")
        append("${mins}m")
    }
}
