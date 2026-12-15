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
import com.shamim.remotemonitor.ui.theme.tacticalBorder
import com.shamim.remotemonitor.ui.theme.tacticalCanvas
import com.shamim.remotemonitor.ui.theme.tacticalCard
import com.shamim.remotemonitor.ui.theme.tacticalPrimary
import com.shamim.remotemonitor.ui.theme.tacticalRow
import com.shamim.remotemonitor.ui.theme.tacticalTextPrimary
import com.shamim.remotemonitor.ui.theme.tacticalTextSecondary
import com.shamim.remotemonitor.ui.theme.tacticalWarning

enum class HostTacticalTab(val label: String) {
    CONTROL_CENTER("Control"),
    DIAGNOSTICS_SETUP("Diagnostics"),
    AGENT("Agent"),
    CONTROL("Control"),
    PAIRING("Pairing"),
    SENSORS("Sensors"),
}

internal fun HostUiState.resolveTailscaleAddress(): String {
    val tunIp = runCatching {
        java.net.NetworkInterface.getNetworkInterfaces()?.asSequence().orEmpty()
            .filter { iface ->
                val n = iface.name.lowercase()
                iface.isUp && (n.startsWith("tun") || n.contains("tailscale") || n.startsWith("utun"))
            }
            .flatMap { it.inetAddresses.asSequence() }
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
        java.net.NetworkInterface.getNetworkInterfaces()?.asSequence().orEmpty()
            .filter { iface ->
                val n = iface.name.lowercase()
                iface.isUp && (n.startsWith("wlan") || n.startsWith("eth") || n.startsWith("ap"))
            }
            .flatMap { it.inetAddresses.asSequence() }
            .filterIsInstance<java.net.Inet4Address>()
            .mapNotNull { it.hostAddress }
            .firstOrNull { !it.startsWith("127.") }
    }.getOrNull()
    val lan = wifiIp ?: localIps.firstOrNull {
        it.startsWith("192.168.") || it.startsWith("10.") || it.startsWith("172.")
    } ?: localIps.firstOrNull()
    return if (lan != null) "$lan:$port" else "0.0.0.0:$port"
}

@Suppress("UsePropertyAccessSyntax")
internal fun copyHostTextToClipboard(context: Context, label: String, value: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    cm?.setPrimaryClip(ClipData.newPlainText(label, value))
}

@Composable
fun HostTacticalTopBar(
    title: String,
    subtitle: String,
    survivalActive: Boolean,
    thermalTempC: Float?,
    onOpenSurvivalSheet: () -> Unit,
    onOpenStreamHub: () -> Unit,
) {
    val isWarm = ((thermalTempC ?: 0f) >= 40f) || survivalActive
    TopAppBar(
        title = {
            Column {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.tacticalTextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = subtitle,
                    style = HostMonoSmStyle,
                    color = MaterialTheme.colorScheme.tacticalTextSecondary,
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
                    tint = if (isWarm) MaterialTheme.colorScheme.tacticalWarning else MaterialTheme.colorScheme.tacticalPrimary,
                    borderColor = if (isWarm) MaterialTheme.colorScheme.tacticalWarning else MaterialTheme.colorScheme.tacticalBorder,
                    onClick = onOpenSurvivalSheet,
                )
                TacticalIconButton(
                    icon = StreamHubIcons.Videocam,
                    contentDescription = "Open Stream Hub Viewfinder",
                    tint = MaterialTheme.colorScheme.tacticalTextPrimary,
                    borderColor = MaterialTheme.colorScheme.tacticalBorder,
                    onClick = onOpenStreamHub,
                )
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.tacticalCanvas,
            scrolledContainerColor = MaterialTheme.colorScheme.tacticalRow,
        ),
    )
}

@Composable
fun TacticalIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.tacticalPrimary,
    containerColor: Color = MaterialTheme.colorScheme.tacticalCard,
    borderColor: Color = MaterialTheme.colorScheme.tacticalBorder,
) {
    Surface(
        onClick = onClick,
        modifier = modifier
            .size(48.dp)
            .semantics {
                role = Role.Button
                this.contentDescription = contentDescription
            },
        shape = CircleShape,
        color = containerColor,
        border = BorderStroke(1.dp, borderColor),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = null,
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
        color = MaterialTheme.colorScheme.tacticalRow,
        contentColor = MaterialTheme.colorScheme.tacticalTextPrimary,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.tacticalBorder)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                listOf(HostTacticalTab.CONTROL_CENTER, HostTacticalTab.DIAGNOSTICS_SETUP).forEach { tab ->
                    val isSelected = tab == selectedTab
                    val icon = when (tab) {
                        HostTacticalTab.CONTROL_CENTER -> StreamHubIcons.Tune
                        HostTacticalTab.DIAGNOSTICS_SETUP -> StreamHubIcons.Sensors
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
                                this.contentDescription = "${tab.label} tab"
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
                                    if (isSelected) MaterialTheme.colorScheme.tacticalPrimary.copy(
                                        alpha = 0.18f,
                                    ) else Color.Transparent,
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = icon,
                                contentDescription = null,
                                tint = if (isSelected) MaterialTheme.colorScheme.tacticalPrimary else MaterialTheme.colorScheme.tacticalTextSecondary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        Text(
                            text = tab.label,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            color = if (isSelected) MaterialTheme.colorScheme.tacticalPrimary else MaterialTheme.colorScheme.tacticalTextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}
