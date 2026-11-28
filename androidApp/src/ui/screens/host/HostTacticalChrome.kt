package com.shamim.remotemonitor.ui.screens.host

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.shamim.remotemonitor.host.HostUiState
import com.shamim.remotemonitor.ui.screens.streamhub.StreamHubIcons
import com.shamim.remotemonitor.ui.theme.HostMonoSmStyle
import com.shamim.remotemonitor.ui.theme.SlateBackgroundDark
import com.shamim.remotemonitor.ui.theme.SlateOnPrimaryDark
import com.shamim.remotemonitor.ui.theme.SlateOnSurfaceDark
import com.shamim.remotemonitor.ui.theme.SlateOnSurfaceVariantDark
import com.shamim.remotemonitor.ui.theme.SlateOutlineVariantDark
import com.shamim.remotemonitor.ui.theme.SlatePrimaryDark
import com.shamim.remotemonitor.ui.theme.SlateSecondaryDark
import com.shamim.remotemonitor.ui.theme.SlateSurfaceContainerDark
import com.shamim.remotemonitor.ui.theme.SlateSurfaceContainerLowDark
import com.shamim.remotemonitor.ui.theme.SlateSurfaceContainerLowestDark
import com.shamim.remotemonitor.ui.theme.SlateTertiaryDark

enum class HostTacticalTab(val label: String) {
    AGENT("Agent"),
    CONTROL("Control"),
    PAIRING("Pairing"),
    SENSORS("Sensors"),
}

internal object TacticalPalette {
    val Canvas = SlateBackgroundDark // #0B1326
    val Card = SlateSurfaceContainerDark // #171F33
    val Row = SlateSurfaceContainerLowDark // #131B2E
    val Terminal = SlateSurfaceContainerLowestDark // #060E20
    val Border = SlateOutlineVariantDark // #3E484F
    val Primary = SlatePrimaryDark // #8ED5FF
    val OnPrimary = SlateOnPrimaryDark // #00354A
    val Listening = SlateSecondaryDark // #4DE082
    val Warning = SlateTertiaryDark // #FFC42F
    val DangerBg = Color(0xFF93000A)
    val DangerText = Color(0xFFFFDAD6)
    val TextPrimary = SlateOnSurfaceDark // #DAE2FD
    val TextSecondary = SlateOnSurfaceVariantDark // #BDC8D1
}

internal fun HostUiState.resolveTailscaleAddress(): String {
    val tunIp = runCatching {
        java.net.NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { iface ->
                val n = iface.name.lowercase()
                iface.isUp && (n.startsWith("tun") || n.contains("tailscale") || n.startsWith("utun"))
            }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<java.net.Inet4Address>()
            .mapNotNull { it.hostAddress }
            .firstOrNull { it.startsWith("100.") }
    }.getOrNull()
    val ts = tunIp ?: localIps.firstOrNull { it.startsWith("100.") }
    return if (ts != null) {
        "$ts:$port"
    } else {
        localIps.firstOrNull { !it.startsWith("127.") }?.let { "$it:$port" } ?: resolveLanAddress()
    }
}

internal fun HostUiState.resolveLanAddress(): String {
    val wifiIp = runCatching {
        java.net.NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { iface ->
                val n = iface.name.lowercase()
                iface.isUp && (n.startsWith("wlan") || n.startsWith("eth") || n.startsWith("ap"))
            }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<java.net.Inet4Address>()
            .mapNotNull { it.hostAddress }
            .firstOrNull { !it.startsWith("127.") }
    }.getOrNull()
    val lan = wifiIp ?: localIps.firstOrNull {
        it.startsWith("192.168.") || it.startsWith("10.") || it.startsWith("172.")
    } ?: localIps.firstOrNull()
    return if (lan != null) "$lan:$port" else "0.0.0.0:$port"
}

internal fun copyHostTextToClipboard(context: Context, label: String, value: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    if (cm != null) {
        cm.setPrimaryClip(ClipData.newPlainText(label, value))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HostTacticalTopBar(
    title: String,
    subtitle: String,
    survivalActive: Boolean,
    thermalTempC: Float?,
    onOpenSurvivalSheet: () -> Unit,
    onOpenStreamHub: () -> Unit,
) {
    val isWarm = (thermalTempC ?: 0f) >= 40f || survivalActive
    TopAppBar(
        title = {
            Column {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    color = TacticalPalette.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = subtitle,
                    style = HostMonoSmStyle,
                    color = TacticalPalette.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
        actions = {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(end = 8.dp),
            ) {
                TacticalIconButton(
                    icon = StreamHubIcons.Thermostat,
                    contentDescription = "Open Thermal & Battery Survival Controls",
                    tint = if (isWarm) TacticalPalette.Warning else TacticalPalette.Primary,
                    borderColor = if (isWarm) TacticalPalette.Warning else TacticalPalette.Border,
                    onClick = onOpenSurvivalSheet,
                )
                TacticalIconButton(
                    icon = StreamHubIcons.Videocam,
                    contentDescription = "Open Stream Hub Viewfinder",
                    tint = TacticalPalette.TextPrimary,
                    borderColor = TacticalPalette.Border,
                    onClick = onOpenStreamHub,
                )
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = TacticalPalette.Canvas,
            scrolledContainerColor = TacticalPalette.Row,
        ),
    )
}

@Composable
fun TacticalIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = TacticalPalette.Primary,
    containerColor: Color = TacticalPalette.Card,
    borderColor: Color = TacticalPalette.Border,
) {
    Surface(
        onClick = onClick,
        modifier = modifier.size(48.dp),
        shape = CircleShape,
        color = containerColor,
        border = BorderStroke(1.dp, borderColor),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = tint,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

@Composable
fun HostTacticalBottomBar(
    selectedTab: HostTacticalTab,
    onSelectTab: (HostTacticalTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = TacticalPalette.Row,
        contentColor = TacticalPalette.TextPrimary,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            HorizontalDivider(thickness = 1.dp, color = TacticalPalette.Border)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                HostTacticalTab.entries.forEach { tab ->
                    val isSelected = tab == selectedTab
                    val icon = when (tab) {
                        HostTacticalTab.AGENT -> StreamHubIcons.Hub
                        HostTacticalTab.CONTROL -> StreamHubIcons.Tune
                        HostTacticalTab.PAIRING -> StreamHubIcons.Lock
                        HostTacticalTab.SENSORS -> StreamHubIcons.Sensors
                    }
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .semantics {
                                role = Role.Tab
                                selected = isSelected
                                contentDescription = "${tab.label} tab"
                            }
                            .clickable { onSelectTab(tab) }
                            .padding(vertical = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .width(60.dp)
                                .height(30.dp)
                                .clip(CircleShape)
                                .background(
                                    if (isSelected) TacticalPalette.Primary.copy(alpha = 0.18f) else Color.Transparent,
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = icon,
                                contentDescription = null,
                                tint = if (isSelected) TacticalPalette.Primary else TacticalPalette.TextSecondary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        Text(
                            text = tab.label,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            color = if (isSelected) TacticalPalette.Primary else TacticalPalette.TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}
