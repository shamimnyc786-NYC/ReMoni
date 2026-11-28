package com.shamim.remotemonitor.viewer.ui.screens.common

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.shamim.remotemonitor.viewer.ui.screens.dashboard.DashboardIcons
import com.shamim.remotemonitor.viewer.ui.screens.dashboard.DashboardNavTab
import com.shamim.remotemonitor.viewer.ui.theme.KonnectedThemeTokens

/**
 * Shared 5-tab bottom navigation bar synced with `konnectedmilon_design_system.md`
 * (`#211F26` container, `1.dp #49454F` top border, `#005046` active pill, `#66FFE6` active icon).
 */
@Composable
fun KonnectedBottomNavBar(
    selectedTab: DashboardNavTab,
    onSelectTab: (DashboardNavTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val ext = KonnectedThemeTokens.colors
    val orderedTabs = listOf(
        DashboardNavTab.HOST,
        DashboardNavTab.TELEMETRY,
        DashboardNavTab.DEVICES,
        DashboardNavTab.SETTINGS,
        DashboardNavTab.ZONES,
    )

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = Color(0xFF211F26),
        contentColor = Color(0xFFE6E0E9),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            HorizontalDivider(thickness = 1.dp, color = Color(0x9949454F))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 4.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                orderedTabs.forEach { tab ->
                    val isSelected = tab == selectedTab
                    val icon = when (tab) {
                        DashboardNavTab.HOST -> KonnectedIcons.Home
                        DashboardNavTab.TELEMETRY -> DashboardIcons.MonitorHeart
                        DashboardNavTab.DEVICES -> DashboardIcons.Router
                        DashboardNavTab.SETTINGS -> DashboardIcons.Tune
                        DashboardNavTab.ZONES -> DashboardIcons.GridView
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
                                .width(64.dp)
                                .height(32.dp)
                                .clip(CircleShape)
                                .background(if (isSelected) ext.navPillActive else Color.Transparent),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = icon,
                                contentDescription = null,
                                tint = if (isSelected) ext.navIconActive else Color(0xFFCAC4D0),
                                modifier = Modifier.size(22.dp),
                            )
                        }
                        Text(
                            text = tab.label,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (isSelected) Color(0xFFE6E0E9) else Color(0xFFCAC4D0),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Shared 48.dp circular top app bar action button (`#2B2930` fill).
 */
@Composable
fun KonnectedTopBarIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    containerColor: Color = Color(0xFF2B2930),
    iconTint: Color = Color(0xFFE6E0E9),
    borderColor: Color? = null,
) {
    Surface(
        onClick = onClick,
        modifier = modifier.size(48.dp),
        shape = CircleShape,
        color = containerColor,
        border = borderColor?.let { BorderStroke(1.dp, it) },
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = iconTint,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

/**
 * Shared Diagnostics + Profile top bar actions matching Stitch Phase A header chrome.
 */
@Composable
fun KonnectedTopBarActions(
    onDiagnosticsClick: () -> Unit,
    onProfileClick: () -> Unit,
    alertCount: Int = 0,
    onAlertsClick: (() -> Unit)? = null,
) {
    val ext = KonnectedThemeTokens.colors
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(end = 8.dp),
    ) {
        if (onAlertsClick != null) {
            Box {
                KonnectedTopBarIconButton(
                    icon = KonnectedIcons.NotificationsActive,
                    contentDescription = "Open Motion Alerts",
                    onClick = onAlertsClick,
                    iconTint = if (alertCount > 0) ext.alertBorder else Color(0xFFE6E0E9),
                )
                if (alertCount > 0) {
                    Surface(
                        shape = CircleShape,
                        color = ext.alertBadge,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(2.dp),
                    ) {
                        Text(
                            text = if (alertCount > 9) "9+" else alertCount.toString(),
                            style = MaterialTheme.typography.labelSmall,
                            color = ext.onAlertBadge,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                        )
                    }
                }
            }
        }
        KonnectedTopBarIconButton(
            icon = DashboardIcons.MonitorHeart,
            contentDescription = "Open Forensic Recordings & Diagnostics",
            onClick = onDiagnosticsClick,
        )
        Surface(
            onClick = onProfileClick,
            modifier = Modifier.size(48.dp),
            shape = CircleShape,
            color = ext.navPillActive,
            border = BorderStroke(1.dp, Color(0xFF49454F)),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    text = "RM",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = ext.navIconActive,
                )
            }
        }
    }
}

/**
 * Additional crisp 24dp Material-style vector icons used across Phase A & Phase B screens.
 */
internal object KonnectedIcons {
    private val Fill = SolidColor(Color.Black)

    val Home: ImageVector by lazy {
        icon("Home") {
            path(
                stroke = Fill,
                strokeLineWidth = 2f,
                strokeLineJoin = StrokeJoin.Round,
                strokeLineCap = StrokeCap.Round,
            ) {
                moveTo(3f, 10.5f)
                lineTo(12f, 3.5f)
                lineTo(21f, 10.5f)
                moveTo(5.5f, 9f)
                verticalLineTo(20f)
                horizontalLineTo(18.5f)
                verticalLineTo(9f)
                moveTo(9.5f, 20f)
                verticalLineTo(14f)
                horizontalLineTo(14.5f)
                verticalLineTo(20f)
            }
        }
    }

    val SwapHoriz: ImageVector by lazy {
        icon("SwapHoriz") {
            path(
                stroke = Fill,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(7f, 16f)
                lineTo(3f, 12f)
                lineTo(7f, 8f)
                moveTo(3f, 12f)
                horizontalLineTo(16f)
                moveTo(17f, 8f)
                lineTo(21f, 12f)
                lineTo(17f, 16f)
                moveTo(21f, 12f)
                horizontalLineTo(12f)
            }
        }
    }

    val Lan: ImageVector by lazy {
        icon("Lan") {
            path(
                stroke = Fill,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(9f, 3f)
                horizontalLineTo(15f)
                verticalLineTo(8f)
                horizontalLineTo(9f)
                close()
                moveTo(3f, 16f)
                horizontalLineTo(9f)
                verticalLineTo(21f)
                horizontalLineTo(3f)
                close()
                moveTo(15f, 16f)
                horizontalLineTo(21f)
                verticalLineTo(21f)
                horizontalLineTo(15f)
                close()
                moveTo(12f, 8f)
                verticalLineTo(12f)
                moveTo(6f, 12f)
                horizontalLineTo(18f)
                moveTo(6f, 12f)
                verticalLineTo(16f)
                moveTo(18f, 12f)
                verticalLineTo(16f)
            }
        }
    }

    val Close: ImageVector by lazy {
        icon("Close") {
            path(
                stroke = Fill,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
            ) {
                moveTo(6f, 6f)
                lineTo(18f, 18f)
                moveTo(18f, 6f)
                lineTo(6f, 18f)
            }
        }
    }

    val Check: ImageVector by lazy {
        icon("Check") {
            path(
                stroke = Fill,
                strokeLineWidth = 2.2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(5f, 12.5f)
                lineTo(9.5f, 17f)
                lineTo(19f, 7.5f)
            }
        }
    }

    val ChevronRight: ImageVector by lazy {
        icon("ChevronRight") {
            path(
                stroke = Fill,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(9f, 6f)
                lineTo(15f, 12f)
                lineTo(9f, 18f)
            }
        }
    }

    val Download: ImageVector by lazy {
        icon("Download") {
            path(
                stroke = Fill,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 4f)
                verticalLineTo(15f)
                moveTo(7.5f, 10.5f)
                lineTo(12f, 15f)
                lineTo(16.5f, 10.5f)
                moveTo(5f, 19f)
                horizontalLineTo(19f)
            }
        }
    }

    val Pause: ImageVector by lazy {
        icon("Pause") {
            path(fill = Fill) {
                moveTo(7f, 5f)
                horizontalLineTo(10.5f)
                verticalLineTo(19f)
                horizontalLineTo(7f)
                close()
                moveTo(13.5f, 5f)
                horizontalLineTo(17f)
                verticalLineTo(19f)
                horizontalLineTo(13.5f)
                close()
            }
        }
    }

    val NotificationsActive: ImageVector by lazy {
        icon("NotificationsActive") {
            path(
                stroke = Fill,
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(18f, 15f)
                verticalLineTo(10f)
                arcTo(6f, 6f, 0f, false, false, 6f, 10f)
                verticalLineTo(15f)
                lineTo(4f, 17f)
                horizontalLineTo(20f)
                close()
                moveTo(10f, 19f)
                arcTo(2f, 2f, 0f, false, false, 14f, 19f)
            }
        }
    }

    val Snooze: ImageVector by lazy {
        icon("Snooze") {
            path(
                stroke = Fill,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 4f)
                arcTo(8f, 8f, 0f, true, true, 11.99f, 4f)
                close()
                moveTo(9f, 9.5f)
                horizontalLineTo(14.5f)
                lineTo(9.5f, 14.5f)
                horizontalLineTo(15f)
            }
        }
    }

    val Refresh: ImageVector by lazy {
        icon("Refresh") {
            path(
                stroke = Fill,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(19f, 9f)
                curveTo(17.9f, 5.9f, 15f, 4f, 11.8f, 4f)
                curveTo(7.5f, 4f, 4f, 7.5f, 4f, 11.8f)
                curveTo(4f, 16.1f, 7.5f, 19.6f, 11.8f, 19.6f)
                curveTo(15.2f, 19.6f, 18.1f, 17.4f, 19.2f, 14.4f)
                moveTo(19f, 4.5f)
                verticalLineTo(9f)
                horizontalLineTo(14.5f)
            }
        }
    }

    val Lock: ImageVector by lazy {
        icon("Lock") {
            path(
                stroke = Fill,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(6f, 11f)
                horizontalLineTo(18f)
                verticalLineTo(20f)
                horizontalLineTo(6f)
                close()
                moveTo(8.5f, 11f)
                verticalLineTo(7.5f)
                arcTo(3.5f, 3.5f, 0f, false, true, 15.5f, 7.5f)
                verticalLineTo(11f)
            }
        }
    }

    val LockOpen: ImageVector by lazy {
        icon("LockOpen") {
            path(
                stroke = Fill,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(6f, 11f)
                horizontalLineTo(18f)
                verticalLineTo(20f)
                horizontalLineTo(6f)
                close()
                moveTo(8.5f, 11f)
                verticalLineTo(7.5f)
                arcTo(3.5f, 3.5f, 0f, false, true, 15.2f, 6.2f)
            }
        }
    }

    val QrScanner: ImageVector by lazy {
        icon("QrScanner") {
            path(
                stroke = Fill,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(4f, 8f)
                verticalLineTo(4f)
                horizontalLineTo(8f)
                moveTo(16f, 4f)
                horizontalLineTo(20f)
                verticalLineTo(8f)
                moveTo(20f, 16f)
                verticalLineTo(20f)
                horizontalLineTo(16f)
                moveTo(8f, 20f)
                horizontalLineTo(4f)
                verticalLineTo(16f)
                moveTo(8f, 12f)
                horizontalLineTo(16f)
            }
        }
    }

    val Favorite: ImageVector by lazy {
        icon("Favorite") {
            path(fill = Fill) {
                moveTo(12f, 20f)
                lineTo(10.6f, 18.7f)
                curveTo(5.6f, 14.2f, 2.5f, 11.4f, 2.5f, 8f)
                curveTo(2.5f, 5.2f, 4.7f, 3f, 7.5f, 3f)
                curveTo(9.1f, 3f, 10.6f, 3.7f, 12f, 5f)
                curveTo(13.4f, 3.7f, 14.9f, 3f, 16.5f, 3f)
                curveTo(19.3f, 3f, 21.5f, 5.2f, 21.5f, 8f)
                curveTo(21.5f, 11.4f, 18.4f, 14.2f, 13.4f, 18.7f)
                close()
            }
        }
    }

    val Share: ImageVector by lazy {
        icon("Share") {
            path(
                stroke = Fill,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(16f, 6f)
                lineTo(8f, 11f)
                moveTo(8f, 13f)
                lineTo(16f, 18f)
            }
            path(fill = Fill) {
                moveTo(18f, 3.5f)
                arcTo(2.5f, 2.5f, 0f, true, true, 17.99f, 3.5f)
                close()
                moveTo(6f, 9.5f)
                arcTo(2.5f, 2.5f, 0f, true, true, 5.99f, 9.5f)
                close()
                moveTo(18f, 15.5f)
                arcTo(2.5f, 2.5f, 0f, true, true, 17.99f, 15.5f)
                close()
            }
        }
    }

    val Terminal: ImageVector by lazy {
        icon("Terminal") {
            path(
                stroke = Fill,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(4f, 5f)
                horizontalLineTo(20f)
                verticalLineTo(19f)
                horizontalLineTo(4f)
                close()
                moveTo(8f, 10f)
                lineTo(10.5f, 12.2f)
                lineTo(8f, 14.5f)
                moveTo(12.5f, 14.5f)
                horizontalLineTo(16f)
            }
        }
    }

    val GraphicEq: ImageVector by lazy {
        icon("GraphicEq") {
            path(
                stroke = Fill,
                strokeLineWidth = 2.2f,
                strokeLineCap = StrokeCap.Round,
            ) {
                moveTo(4f, 10f)
                verticalLineTo(14f)
                moveTo(8f, 6f)
                verticalLineTo(18f)
                moveTo(12f, 3f)
                verticalLineTo(21f)
                moveTo(16f, 7f)
                verticalLineTo(17f)
                moveTo(20f, 10f)
                verticalLineTo(14f)
            }
        }
    }

    val BrightnessHigh: ImageVector by lazy {
        icon("BrightnessHigh") {
            path(
                stroke = Fill,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
            ) {
                moveTo(12f, 8f)
                arcTo(4f, 4f, 0f, true, true, 11.99f, 8f)
                close()
                moveTo(12f, 2.5f)
                verticalLineTo(5f)
                moveTo(12f, 19f)
                verticalLineTo(21.5f)
                moveTo(2.5f, 12f)
                horizontalLineTo(5f)
                moveTo(19f, 12f)
                horizontalLineTo(21.5f)
                moveTo(5.2f, 5.2f)
                lineTo(7f, 7f)
                moveTo(17f, 17f)
                lineTo(18.8f, 18.8f)
                moveTo(18.8f, 5.2f)
                lineTo(17f, 7f)
                moveTo(7f, 17f)
                lineTo(5.2f, 18.8f)
            }
        }
    }

    private fun icon(name: String, block: ImageVector.Builder.() -> Unit): ImageVector =
        ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply(block).build()
}
