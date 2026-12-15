package com.shamim.remotemonitor.viewer.ui.screens.settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.shamim.remotemonitor.viewer.ViewerClient
import com.shamim.remotemonitor.viewer.ViewerUiState
import com.shamim.remotemonitor.viewer.ui.screens.common.KonnectedBottomNavBar
import com.shamim.remotemonitor.viewer.ui.screens.common.KonnectedIcons
import com.shamim.remotemonitor.viewer.ui.screens.common.KonnectedTopBarActions
import com.shamim.remotemonitor.viewer.ui.screens.dashboard.DashboardIcons
import com.shamim.remotemonitor.viewer.ui.screens.dashboard.DashboardNavTab
import com.shamim.remotemonitor.viewer.ui.theme.KonnectedThemeTokens
import com.shamim.remotemonitor.viewer.ui.theme.MonoSmStyle

@Composable
fun SettingsRoute(
    onSelectNavTab: (DashboardNavTab) -> Unit,
    onOpenTranscriptionSettings: () -> Unit,
    onOpenForensicRecordings: () -> Unit,
    onOpenHostDetails: () -> Unit,
    onOpenMotionAlerts: () -> Unit,
    onOpenAdvancedTools: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val client = remember(context) { ViewerClient.getInstance(context) }
    val state by client.uiState.collectAsStateWithLifecycle()

    SettingsScreen(
        state = state,
        onSelectNavTab = onSelectNavTab,
        onOpenTranscriptionSettings = onOpenTranscriptionSettings,
        onOpenForensicRecordings = onOpenForensicRecordings,
        onOpenHostDetails = onOpenHostDetails,
        onOpenMotionAlerts = onOpenMotionAlerts,
        onOpenAdvancedTools = onOpenAdvancedTools,
        onToggleBilingualCaptions = { enabled -> client.setLiveCaptionsEnabled(enabled) },
        onToggleAutoReconnect = client::setAutoReconnect,
        onToggleWatchdog = client::setWatchdogEnabled,
        onToggleHumFilter = client::setAudioHumFilterEnabled,
        modifier = modifier,
    )
}

@Composable
fun SettingsScreen(
    state: ViewerUiState,
    onSelectNavTab: (DashboardNavTab) -> Unit,
    onOpenTranscriptionSettings: () -> Unit,
    onOpenForensicRecordings: () -> Unit,
    onOpenHostDetails: () -> Unit,
    onOpenMotionAlerts: () -> Unit,
    onOpenAdvancedTools: () -> Unit,
    onToggleBilingualCaptions: (Boolean) -> Unit,
    onToggleAutoReconnect: (Boolean) -> Unit,
    onToggleWatchdog: (Boolean) -> Unit,
    onToggleHumFilter: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val hostAddr = state.connectedAddress.ifBlank { "android-device:8765" }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = KonnectedThemeTokens.colors.surfaceCanvas,
        contentColor = MaterialTheme.colorScheme.onSurface,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "Settings",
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
                    containerColor = KonnectedThemeTokens.colors.surfaceCanvas,
                    scrolledContainerColor = Color(0xFF1D1B20),
                ),
            )
        },
        bottomBar = {
            KonnectedBottomNavBar(
                selectedTab = DashboardNavTab.SETTINGS,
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
            item(key = "viewer_prefs_heading") {
                Text(
                    text = "Viewer Preferences",
                    style = MaterialTheme.typography.titleMedium,
                    color = KonnectedThemeTokens.colors.lavenderPrimary,
                    modifier = Modifier.semantics { heading() },
                )
            }

            item(key = "viewer_prefs_card") {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = Color(0xFF1D1B20),
                    border = BorderStroke(1.dp, Color(0xFF49454F)),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        SettingsNavRow(
                            icon = DashboardIcons.Mic,
                            title = "Audio Channels",
                            badge = if (state.audioHumFilterEnabled) "Two-way talk + Hum Filter" else "Two-way talk enabled",
                            badgeBg = KonnectedThemeTokens.colors.successContainer,
                            badgeFg = KonnectedThemeTokens.colors.onSuccessContainer,
                            subtitle = "Configure microphone sensitivity, AGC boost (${state.audioBoostMode.name}), and speaker output",
                        ) { onToggleHumFilter(!state.audioHumFilterEnabled) }
                        HorizontalDivider(thickness = 1.dp, color = Color(0x9949454F))
                        SettingsNavRow(
                            icon = KonnectedIcons.Lan,
                            title = "Tailscale IP Routing",
                            badge = hostAddr,
                            badgeBg = Color(0xFF211F26),
                            badgeFg = KonnectedThemeTokens.colors.lavenderPrimary,
                            subtitle = "Primary Tailscale secure connection mode (Port 8765)",
                            isMonoBadge = true,
                            onClick = onOpenHostDetails,
                        )
                        HorizontalDivider(thickness = 1.dp, color = Color(0x9949454F))
                        SettingsSwitchRow(
                            icon = DashboardIcons.Subtitles,
                            title = "Bilingual Captions",
                            badge = "English & Bengali",
                            subtitle = "Display real-time Bengali/English subtitles over the live stream",
                            checked = state.continuousTranscribe,
                            onCheckedChange = onToggleBilingualCaptions,
                            onRowClick = onOpenTranscriptionSettings,
                        )
                    }
                }
            }

            item(key = "ai_watchdog_heading") {
                Text(
                    text = "AI Engine & Watchdog",
                    style = MaterialTheme.typography.titleMedium,
                    color = KonnectedThemeTokens.colors.tealCta,
                    modifier = Modifier.semantics { heading() },
                )
            }

            item(key = "ai_watchdog_card") {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = Color(0xFF1D1B20),
                    border = BorderStroke(1.dp, Color(0xFF49454F)),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        SettingsNavRow(
                            icon = DashboardIcons.Subtitles,
                            title = "Transcription Engine",
                            badge = state.transcriberConfig.primaryProvider.shortLabel,
                            badgeBg = KonnectedThemeTokens.colors.navPillActive,
                            badgeFg = KonnectedThemeTokens.colors.navIconActive,
                            subtitle = "FreeLLMAPI (127.0.0.1:3001), Gemini API, Local Whisper, Verbatim & VAD",
                            onClick = onOpenTranscriptionSettings,
                        )
                        HorizontalDivider(thickness = 1.dp, color = Color(0x9949454F))
                        SettingsSwitchRow(
                            icon = KonnectedIcons.NotificationsActive,
                            title = "Background Watchdog",
                            badge = if (state.watchdogRunning) "ACTIVE" else "IDLE",
                            subtitle = "Keep foreground alert listener running for motion, speech & battery warnings",
                            checked = state.alertConfig.watchdogEnabled,
                            onCheckedChange = onToggleWatchdog,
                            onRowClick = onOpenMotionAlerts,
                        )
                        HorizontalDivider(thickness = 1.dp, color = Color(0x9949454F))
                        SettingsSwitchRow(
                            icon = KonnectedIcons.Refresh,
                            title = "Auto-Reconnect Socket",
                            badge = if (state.autoReconnectEnabled) "ON" else "OFF",
                            subtitle = "Automatically recover Tailscale or LAN link across Wi-Fi/cellular handoffs",
                            checked = state.autoReconnectEnabled,
                            onCheckedChange = onToggleAutoReconnect,
                            onRowClick = onOpenHostDetails,
                        )
                        HorizontalDivider(thickness = 1.dp, color = Color(0x9949454F))
                        SettingsNavRow(
                            icon = DashboardIcons.ReceiptLong,
                            title = "Forensic Recordings",
                            badge = "${state.forensicSegments.size} segments",
                            badgeBg = Color(0xFF2B2930),
                            badgeFg = MaterialTheme.colorScheme.onSurface,
                            subtitle = "Review Motion, Speech & Quarantined clips and export WAV/MP4 evidence",
                            onClick = onOpenForensicRecordings,
                        )
                        HorizontalDivider(thickness = 1.dp, color = Color(0x9949454F))
                        SettingsNavRow(
                            icon = DashboardIcons.DeveloperBoard,
                            title = "Advanced Host & Family Tools",
                            badge = "Classic",
                            badgeBg = Color(0xFF2B2930),
                            badgeFg = MaterialTheme.colorScheme.onSurfaceVariant,
                            subtitle = "Family enrollment directory, Host app inventory, remote commands & screen cast",
                            onClick = onOpenAdvancedTools,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsNavRow(
    icon: ImageVector,
    title: String,
    badge: String,
    badgeBg: Color,
    badgeFg: Color,
    subtitle: String,
    isMonoBadge: Boolean = false,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 72.dp)
            .clickable(onClick = onClick)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(Color(0xFF2B2930)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = KonnectedThemeTokens.colors.lavenderPrimary,
                modifier = Modifier.size(20.dp),
            )
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = badgeBg,
                ) {
                    Text(
                        text = badge,
                        style = if (isMonoBadge) MonoSmStyle else MaterialTheme.typography.labelSmall,
                        color = badgeFg,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Icon(
            imageVector = KonnectedIcons.ChevronRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun SettingsSwitchRow(
    icon: ImageVector,
    title: String,
    badge: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    onRowClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 72.dp)
            .clickable(onClick = onRowClick)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(Color(0xFF2B2930)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = KonnectedThemeTokens.colors.lavenderPrimary,
                modifier = Modifier.size(20.dp),
            )
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = Color(0xFF4A4458),
                ) {
                    Text(
                        text = badge,
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFFE8DEF8),
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = KonnectedThemeTokens.colors.onLavenderPrimary,
                checkedTrackColor = KonnectedThemeTokens.colors.lavenderPrimary,
                uncheckedThumbColor = Color(0xFFCAC4D0),
                uncheckedTrackColor = Color(0xFF36343B),
            ),
        )
    }
}
