package com.shamim.remotemonitor.viewer.ui.screens.telemetry

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.shamim.remotemonitor.protocol.CameraSourceInfo
import com.shamim.remotemonitor.viewer.ConnectionStatus
import com.shamim.remotemonitor.viewer.ViewerClient
import com.shamim.remotemonitor.viewer.ViewerUiState
import com.shamim.remotemonitor.viewer.ui.screens.common.KonnectedBottomNavBar
import com.shamim.remotemonitor.viewer.ui.screens.common.KonnectedTopBarActions
import com.shamim.remotemonitor.viewer.ui.screens.dashboard.DashboardNavTab
import com.shamim.remotemonitor.viewer.ui.theme.KonnectedThemeTokens
import com.shamim.remotemonitor.viewer.ui.theme.MonoSmStyle
import java.util.Locale

@Composable
fun TelemetryRoute(
    onSelectNavTab: (DashboardNavTab) -> Unit,
    onOpenForensicRecordings: () -> Unit,
    onOpenTranscriptionSettings: () -> Unit,
    onOpenHostDetails: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val client = remember(context) { ViewerClient.getInstance(context) }
    val state by client.uiState.collectAsStateWithLifecycle()

    TelemetryScreen(
        state = state,
        onSelectNavTab = onSelectNavTab,
        onOpenForensicRecordings = onOpenForensicRecordings,
        onOpenTranscriptionSettings = onOpenTranscriptionSettings,
        onOpenHostDetails = onOpenHostDetails,
        modifier = modifier,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TelemetryScreen(
    state: ViewerUiState,
    onSelectNavTab: (DashboardNavTab) -> Unit,
    onOpenForensicRecordings: () -> Unit,
    onOpenTranscriptionSettings: () -> Unit,
    onOpenHostDetails: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val ext = KonnectedThemeTokens.colors
    val telemetry = state.telemetry
    val isConnected = state.connectionStatus == ConnectionStatus.CONNECTED
    val hostAddr = state.connectedAddress.ifBlank { "android-device:8765" }

    val cameraSources = remember(telemetry?.availableCamerasEncoded) {
        CameraSourceInfo.decodeList(telemetry?.availableCamerasEncoded.orEmpty())
    }
    val filterOptions = remember(cameraSources) {
        buildList {
            add("All Streams")
            addAll(cameraSources.map { it.label })
        }
    }
    var selectedFilter by rememberSaveable { mutableStateOf("All Streams") }

    val bitrateMbps = remember(state.cameraFps, state.cameraFrameKb, telemetry?.cameraStreaming) {
        if ((telemetry?.cameraStreaming == true) && (state.cameraFps > 0.5f) && (state.cameraFrameKb > 0)) {
            ((state.cameraFrameKb * 8f * state.cameraFps) / 1000f).coerceIn(0.2f, 18.0f)
        } else {
            -1f
        }
    }
    val bitrateText =
        if (bitrateMbps > 0f) String.format(Locale.US, "%.1f Mbps", bitrateMbps) else "---"
    val rttText = state.lastPingMs?.let { "${it}ms" } ?: "--"
    val activeZonesCount = remember(telemetry?.availableCamerasEncoded) {
        CameraSourceInfo.decodeList(telemetry?.availableCamerasEncoded.orEmpty()).size
    }
    val fpsText = if (state.cameraFps > 0.1f) String.format(
        Locale.US,
        "%.1f fps",
        state.cameraFps,
    ) else "Standby"
    val alertLevel = when {
        telemetry?.motionDetected == true -> "Elevated"
        state.monitorEvents.size >= 5 -> "Moderate"
        else -> "Low"
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = ext.surfaceCanvas,
        contentColor = MaterialTheme.colorScheme.onSurface,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "Telemetry",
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
            KonnectedBottomNavBar(
                selectedTab = DashboardNavTab.TELEMETRY,
                onSelectTab = onSelectNavTab,
            )
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item(key = "filter_chips") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    filterOptions.forEach { label ->
                        val selected = selectedFilter == label
                        Surface(
                            onClick = { selectedFilter = label },
                            shape = RoundedCornerShape(8.dp),
                            color = if (selected) Color(0xFF4A4458) else Color(0xFF1D1B20),
                            border = if (selected) null else BorderStroke(1.dp, Color(0xFF49454F)),
                            modifier = Modifier.heightIn(min = 40.dp),
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            ) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (selected) Color(0xFFE8DEF8) else Color(0xFFCAC4D0),
                                )
                            }
                        }
                    }
                }
            }

            item(key = "stat_grid_row_1") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    TelemetryStatTile(
                        title = "Bitrate",
                        delta = if (bitrateMbps > 0f) "+0.3 Mbps" else "Idle",
                        deltaColor = ext.success,
                        value = bitrateText,
                        subtitle = "$fpsText · 4.0 Mbps max",
                        sparklinePoints = listOf(0.45f, 0.52f, 0.68f, 0.62f, 0.78f, 0.74f, 0.85f),
                        sparklineColor = ext.lavenderPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    TelemetryStatTile(
                        title = "Latency",
                        delta = if ((state.lastPingMs ?: 24L) <= 50L) "-4ms" else "High",
                        deltaColor = if ((state.lastPingMs
                                ?: 24L) <= 50L
                        ) ext.success else ext.warning,
                        value = rttText,
                        subtitle = "under 50ms cap",
                        sparklinePoints = listOf(0.65f, 0.58f, 0.44f, 0.52f, 0.38f, 0.42f, 0.34f),
                        sparklineColor = ext.success,
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            item(key = "stat_grid_row_2") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    TelemetryStatTile(
                        title = "Active Zones",
                        delta = "${state.cameraFrameCount} fr",
                        deltaColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        value = activeZonesCount.toString(),
                        subtitle = "of $activeZonesCount connected",
                        sparklinePoints = listOf(0.6f, 0.6f, 0.6f, 0.6f, 0.6f, 0.6f, 0.6f),
                        sparklineColor = Color(0xFFCCC2DC),
                        modifier = Modifier.weight(1f),
                    )
                    TelemetryStatTile(
                        title = "Alert Level",
                        delta = if (alertLevel == "Low") "Stable" else "Active",
                        deltaColor = if (alertLevel == "Low") ext.success else ext.warning,
                        value = alertLevel,
                        subtitle = "Sens ${telemetry?.motionSensitivity ?: 60}%",
                        sparklinePoints = listOf(0.25f, 0.32f, 0.28f, 0.40f, 0.30f, 0.24f, 0.22f),
                        sparklineColor = Color(0xFFEFB8C8),
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            item(key = "multi_series_chart") {
                MultiSeriesTelemetryChartCard(
                    hostAddr = hostAddr,
                    selectedFilter = selectedFilter,
                    onClick = onOpenHostDetails,
                )
            }

            item(key = "hardware_vitals") {
                Surface(
                    onClick = onOpenHostDetails,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = Color(0xFF1D1B20),
                    border = BorderStroke(1.dp, Color(0xFF49454F)),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = telemetry?.deviceName?.ifBlank { "Host Hardware & Link" }
                                    ?: "Host Hardware & Link",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = state.linkHealthSummary.ifBlank {
                                    "Battery ${telemetry?.batteryPercent ?: 0}% · ${
                                        String.format(
                                            Locale.US,
                                            "%.1f°C",
                                            telemetry?.batteryTempC ?: 0f
                                        )
                                    } · ${state.cameraCodecLabel}"
                                },
                                style = MonoSmStyle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(
                            text = "Details",
                            style = MaterialTheme.typography.labelLarge,
                            color = ext.tealCta,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TelemetryStatTile(
    title: String,
    delta: String,
    deltaColor: Color,
    value: String,
    subtitle: String,
    sparklinePoints: List<Float>,
    sparklineColor: Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = Color(0xFF1D1B20),
        border = BorderStroke(1.dp, Color(0xFF49454F)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = delta,
                    style = MonoSmStyle,
                    color = deltaColor,
                )
            }

            Text(
                text = value,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )

            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(24.dp),
            ) {
                if (sparklinePoints.size >= 2) {
                    val stepX = size.width / (sparklinePoints.size - 1).coerceAtLeast(1)
                    val path = Path()
                    sparklinePoints.forEachIndexed { idx, frac ->
                        val x = idx * stepX
                        val y = size.height * (1f - frac.coerceIn(0.05f, 0.95f))
                        if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    }
                    drawPath(
                        path = path,
                        color = sparklineColor,
                        style = Stroke(
                            width = 2.dp.toPx(),
                            cap = StrokeCap.Round,
                            join = StrokeJoin.Round
                        ),
                    )
                }
            }

            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun MultiSeriesTelemetryChartCard(
    hostAddr: String,
    selectedFilter: String,
    onClick: () -> Unit,
) {
    val ext = KonnectedThemeTokens.colors
    val bitrateSeries = listOf(0.55f, 0.62f, 0.58f, 0.75f, 0.72f, 0.80f, 0.76f, 0.84f)
    val latencySeries = listOf(0.32f, 0.36f, 0.44f, 0.38f, 0.30f, 0.34f, 0.28f, 0.26f)
    val lossSeries = listOf(0.10f, 0.12f, 0.18f, 0.14f, 0.08f, 0.09f, 0.07f, 0.06f)

    Surface(
        onClick = onClick,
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
                verticalAlignment = Alignment.Top,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Bitrate and Latency Over Time",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "$selectedFilter · $hostAddr",
                        style = MonoSmStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = "24h",
                    style = MonoSmStyle,
                    color = ext.lavenderPrimary,
                )
            }

            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(144.dp),
            ) {
                val gridColor = Color(0xFF49454F)
                val dash = PathEffect.dashPathEffect(floatArrayOf(8f, 8f), 0f)
                listOf(0.2f, 0.5f, 0.8f).forEach { frac ->
                    val y = size.height * frac
                    drawLine(
                        color = gridColor,
                        start = Offset(0f, y),
                        end = Offset(size.width, y),
                        strokeWidth = 1.dp.toPx(),
                        pathEffect = dash,
                    )
                }

                fun drawSeries(values: List<Float>, color: Color, strokeDp: Float) {
                    val step = size.width / (values.size - 1).coerceAtLeast(1)
                    val path = Path()
                    values.forEachIndexed { idx, v ->
                        val x = idx * step
                        val y = size.height * (1f - v.coerceIn(0.04f, 0.96f))
                        if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    }
                    drawPath(
                        path = path,
                        color = color,
                        style = Stroke(
                            width = strokeDp.dp.toPx(),
                            cap = StrokeCap.Round,
                            join = StrokeJoin.Round
                        ),
                    )
                }

                drawSeries(bitrateSeries, ext.lavenderPrimary, 2.5f)
                drawSeries(latencySeries, ext.success, 2.0f)
                drawSeries(lossSeries, Color(0xFFEFB8C8), 2.0f)
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                listOf("00:00", "06:00", "12:00", "18:00", "Now").forEach { tick ->
                    Text(
                        text = tick,
                        style = MonoSmStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            HorizontalDivider(thickness = 1.dp, color = Color(0x9949454F))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                LegendItem("Bitrate Mbps", ext.lavenderPrimary)
                LegendItem("Latency ms", ext.success)
                LegendItem("Packet Loss %", Color(0xFFEFB8C8))
            }
        }
    }
}

@Composable
private fun LegendItem(label: String, color: Color) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Surface(
            modifier = Modifier
                .size(10.dp)
                .clip(CircleShape),
            color = color,
            content = {},
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
