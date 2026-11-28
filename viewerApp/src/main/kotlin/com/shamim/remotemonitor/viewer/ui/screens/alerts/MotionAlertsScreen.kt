package com.shamim.remotemonitor.viewer.ui.screens.alerts

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.shamim.remotemonitor.protocol.MonitorEventType
import com.shamim.remotemonitor.ui.formatLocalTime
import com.shamim.remotemonitor.viewer.ViewerClient
import com.shamim.remotemonitor.viewer.ViewerUiState
import com.shamim.remotemonitor.viewer.ui.screens.common.KonnectedBottomNavBar
import com.shamim.remotemonitor.viewer.ui.screens.common.KonnectedIcons
import com.shamim.remotemonitor.viewer.ui.screens.common.KonnectedTopBarActions
import com.shamim.remotemonitor.viewer.ui.screens.common.KonnectedTopBarIconButton
import com.shamim.remotemonitor.viewer.ui.screens.dashboard.DashboardIcons
import com.shamim.remotemonitor.viewer.ui.screens.dashboard.DashboardNavTab
import com.shamim.remotemonitor.viewer.ui.theme.KonnectedThemeTokens
import com.shamim.remotemonitor.viewer.ui.theme.MonoMdStyle
import com.shamim.remotemonitor.viewer.ui.theme.MonoSmStyle
import java.util.Locale

private data class MotionAlertRow(
    val id: String,
    val title: String,
    val tag: String,
    val body: String,
    val metaLine: String,
    val metricValue: String,
    val metricSub: String,
    val type: MonitorEventType,
    val isLanNotice: Boolean = false,
)

@Composable
fun MotionAlertsRoute(
    onBack: () -> Unit,
    onSelectNavTab: (DashboardNavTab) -> Unit,
    onOpenForensicRecordings: () -> Unit,
    onOpenTranscriptionSettings: () -> Unit,
    onOpenAlertTriage: (title: String, body: String, badge: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val client = remember(context) { ViewerClient.getInstance(context) }
    val state by client.uiState.collectAsStateWithLifecycle()

    MotionAlertsScreen(
        state = state,
        onBack = onBack,
        onSelectNavTab = onSelectNavTab,
        onOpenForensicRecordings = onOpenForensicRecordings,
        onOpenTranscriptionSettings = onOpenTranscriptionSettings,
        onClearAll = client::clearMonitorEvents,
        onOpenAlertTriage = onOpenAlertTriage,
        modifier = modifier,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MotionAlertsScreen(
    state: ViewerUiState,
    onBack: () -> Unit,
    onSelectNavTab: (DashboardNavTab) -> Unit,
    onOpenForensicRecordings: () -> Unit,
    onOpenTranscriptionSettings: () -> Unit,
    onClearAll: () -> Unit,
    onOpenAlertTriage: (title: String, body: String, badge: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val ext = KonnectedThemeTokens.colors
    val hostAddr = state.connectedAddress.ifBlank { "Host unavailable" }
    val filters = listOf("All", "Motion", "Speech", "Sound", "Status")
    var selectedFilter by rememberSaveable { mutableStateOf("All") }

    val allRows = remember(state.monitorEvents, hostAddr, state.lastPingMs) {
        state.monitorEvents.mapIndexed { idx, ev ->
                val ts = if (ev.timestampMs > 0L) formatLocalTime(ev.timestampMs) else "--:--"
                val loc = ev.location.ifBlank { "Location unavailable" }
                val metric = when {
                    ev.motionScore > 0f -> String.format(Locale.US, "%.0f%%", ev.motionScore)
                    ev.audioLevelDb > -90f -> String.format(Locale.US, "%.0f dB", ev.audioLevelDb)
                    else -> state.lastPingMs?.let { "${it}ms" } ?: "—"
                }
                MotionAlertRow(
                    id = "ev_${ev.timestampMs}_$idx",
                    title = ev.title.ifBlank { "${ev.type.label} Event" },
                    tag = ev.type.label,
                    body = ev.detail.ifBlank { "Event details unavailable" },
                    metaLine = "$ts · $loc · $hostAddr",
                    metricValue = metric,
                    metricSub = if (ev.type == MonitorEventType.MOTION) "Tracked" else "Logged",
                    type = ev.type,
                )
        }
    }

    val filteredRows = remember(allRows, selectedFilter) {
        when (selectedFilter) {
            "Motion" -> allRows.filter { it.type == MonitorEventType.MOTION }
            "Speech" -> allRows.filter { it.type == MonitorEventType.SPEECH }
            "Sound" -> allRows.filter { it.type == MonitorEventType.SOUND }
            "Status" -> allRows.filter { it.type == MonitorEventType.STATUS || it.type == MonitorEventType.BOOKMARK }
            else -> allRows
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = ext.surfaceCanvas,
        contentColor = MaterialTheme.colorScheme.onSurface,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    KonnectedTopBarIconButton(
                        icon = DashboardIcons.ArrowBack,
                        contentDescription = "Back to Host",
                        onClick = onBack,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                },
                title = {
                    Text(
                        text = "Motion Alerts",
                        style = MaterialTheme.typography.titleLarge,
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
                selectedTab = DashboardNavTab.HOST,
                onSelectTab = onSelectNavTab,
            )
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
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
                            text = "Recent Motion Alerts",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Surface(shape = CircleShape, color = Color(0xFF4A4458)) {
                            Text(
                                text = filteredRows.size.toString(),
                                style = MaterialTheme.typography.labelMedium,
                                color = Color(0xFFE8DEF8),
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                    }

                    TextButton(
                        onClick = onClearAll,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(
                            text = "Clear All",
                            style = MaterialTheme.typography.labelLarge,
                            color = ext.lavenderPrimary,
                        )
                    }
                }
            }

            item(key = "filters") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    filters.forEach { label ->
                        val selected = selectedFilter == label
                        Surface(
                            onClick = { selectedFilter = label },
                            shape = CircleShape,
                            color = if (selected) ext.navPillActive else Color(0xFF1D1B20),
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
                                    color = if (selected) ext.navIconActive else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }

            if (filteredRows.isEmpty()) {
                item(key = "empty-alerts") {
                    Text(
                        text = if (allRows.isEmpty()) "No alerts yet" else "No alerts match this filter",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 16.dp),
                    )
                }
            }

            itemsIndexed(filteredRows, key = { _, item -> item.id }) { _, row ->
                MotionAlertCard(
                    row = row,
                    onClick = {
                        val badge = when (row.type) {
                            MonitorEventType.MOTION -> "MOTION DETECTED"
                            MonitorEventType.SPEECH -> "SPEECH DETECTED"
                            MonitorEventType.SOUND -> "ACOUSTIC ALERT"
                            else -> row.tag.uppercase(Locale.US)
                        }
                        onOpenAlertTriage(row.title, row.body, badge)
                    },
                )
            }
        }
    }
}

@Composable
private fun MotionAlertCard(
    row: MotionAlertRow,
    onClick: () -> Unit,
) {
    val ext = KonnectedThemeTokens.colors
    val iconBg = when {
        row.isLanNotice -> ext.warningContainer
        row.type == MonitorEventType.MOTION -> ext.dockSurface
        else -> Color(0xFF2B2930)
    }
    val iconTint = when {
        row.isLanNotice -> ext.warning
        row.type == MonitorEventType.MOTION -> ext.navIconActive
        row.type == MonitorEventType.SPEECH -> Color(0xFFEFB8C8)
        else -> ext.lavenderPrimary
    }
    val icon = when {
        row.isLanNotice -> KonnectedIcons.Lan
        row.type == MonitorEventType.SPEECH || row.type == MonitorEventType.SOUND -> KonnectedIcons.GraphicEq
        row.type == MonitorEventType.MOTION -> DashboardIcons.Sensors
        else -> DashboardIcons.Info
    }

    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = Color(0xFF1D1B20),
        border = BorderStroke(1.dp, Color(0xFF49454F)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                modifier = Modifier.size(40.dp),
                shape = CircleShape,
                color = iconBg,
                border = if (row.type == MonitorEventType.MOTION) BorderStroke(
                    1.dp,
                    ext.navPillActive
                ) else null,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = iconTint,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = row.title,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = if (row.isLanNotice) ext.warningContainer else Color(0xFF4A4458),
                    ) {
                        Text(
                            text = row.tag,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (row.isLanNotice) ext.onWarningContainer else Color(
                                0xFFE8DEF8
                            ),
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
                Text(
                    text = row.body,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = row.metaLine,
                    style = MonoSmStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = row.metricValue,
                    style = MonoMdStyle,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = row.metricSub,
                    style = MaterialTheme.typography.labelSmall,
                    color = ext.success,
                )
            }
        }
    }
}
