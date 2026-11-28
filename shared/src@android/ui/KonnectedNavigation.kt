package com.shamim.remotemonitor.ui.navigation

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.shamim.remotemonitor.network.ConnectionState
import com.shamim.remotemonitor.network.TransportDisplayMode
import com.shamim.remotemonitor.network.TransportTelemetry
import com.shamim.remotemonitor.ui.theme.KonnectedThemeTokens
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

// ============================================================================
// Type-Safe Navigation Compose 2.8+ Routes (@Serializable)
// ============================================================================
@Serializable
data object DashboardRoute

@Serializable
data object DevicesRoute

@Serializable
data class DeviceDetailRoute(val peerId: String)

@Serializable
data class DiagnosticLogsRoute(val filter: String = "ALL")

@Serializable
data object SettingsRoute

sealed interface AppUiEvent {
    data class ShowSnackbar(val message: String) : AppUiEvent
    data class OpenPeerDetail(val peerId: String) : AppUiEvent
    data class OpenLogs(val filter: String) : AppUiEvent
}

internal object ShellIcons {
    private val Fill = SolidColor(Color.White)

    val Dashboard: ImageVector by lazy {
        ImageVector.Builder("Dashboard", 24.dp, 24.dp, 24f, 24f)
            .path(fill = Fill) {
                moveTo(3f, 13f)
                lineTo(11f, 13f)
                lineTo(11f, 3f)
                lineTo(3f, 3f)
                close()
                moveTo(3f, 21f)
                lineTo(11f, 21f)
                lineTo(11f, 15f)
                lineTo(3f, 15f)
                close()
                moveTo(13f, 21f)
                lineTo(21f, 21f)
                lineTo(21f, 11f)
                lineTo(13f, 11f)
                close()
                moveTo(13f, 3f)
                lineTo(13f, 9f)
                lineTo(21f, 9f)
                lineTo(21f, 3f)
                close()
            }.build()
    }

    val Devices: ImageVector by lazy {
        ImageVector.Builder("Devices", 24.dp, 24.dp, 24f, 24f)
            .path(fill = Fill) {
                moveTo(4f, 6f)
                lineTo(20f, 6f)
                lineTo(20f, 16f)
                lineTo(4f, 16f)
                close()
                moveTo(2f, 18f)
                lineTo(22f, 18f)
                lineTo(22f, 20f)
                lineTo(2f, 20f)
                close()
            }.build()
    }

    val BugReport: ImageVector by lazy {
        ImageVector.Builder("BugReport", 24.dp, 24.dp, 24f, 24f)
            .path(fill = Fill) {
                moveTo(19f, 8f)
                lineTo(16.82f, 8f)
                lineTo(18.22f, 5.61f)
                lineTo(16.8f, 4.79f)
                lineTo(15f, 7.88f)
                lineTo(9f, 7.88f)
                lineTo(7.2f, 4.79f)
                lineTo(5.78f, 5.61f)
                lineTo(7.18f, 8f)
                lineTo(5f, 8f)
                lineTo(5f, 10f)
                lineTo(7f, 10f)
                lineTo(7f, 12f)
                lineTo(5f, 12f)
                lineTo(5f, 14f)
                lineTo(7f, 14f)
                lineTo(7f, 16f)
                lineTo(17f, 16f)
                lineTo(17f, 14f)
                lineTo(19f, 14f)
                lineTo(19f, 12f)
                lineTo(17f, 12f)
                lineTo(17f, 10f)
                lineTo(19f, 10f)
                close()
            }.build()
    }

    val Settings: ImageVector by lazy {
        ImageVector.Builder("Settings", 24.dp, 24.dp, 24f, 24f)
            .path(fill = Fill) {
                moveTo(19.14f, 12.94f)
                lineTo(19.18f, 12f)
                lineTo(19.14f, 11.06f)
                lineTo(21.17f, 9.48f)
                lineTo(19.25f, 6.16f)
                lineTo(16.86f, 7.12f)
                lineTo(14.88f, 5.44f)
                lineTo(14.52f, 2.9f)
                lineTo(10.52f, 2.9f)
                lineTo(10.16f, 5.44f)
                lineTo(8.18f, 7.12f)
                lineTo(5.79f, 6.16f)
                lineTo(3.87f, 9.48f)
                lineTo(5.9f, 11.06f)
                lineTo(5.86f, 12f)
                lineTo(5.9f, 12.94f)
                lineTo(3.87f, 14.52f)
                lineTo(5.79f, 17.84f)
                lineTo(8.18f, 16.88f)
                lineTo(10.16f, 18.56f)
                lineTo(10.52f, 21.1f)
                lineTo(14.52f, 21.1f)
                lineTo(14.88f, 18.56f)
                lineTo(16.86f, 16.88f)
                lineTo(19.25f, 17.84f)
                lineTo(21.17f, 14.52f)
                close()
                moveTo(12f, 15.5f)
                lineTo(12f, 8.5f)
                lineTo(15.5f, 12f)
                close()
            }.build()
    }

    val ArrowBack: ImageVector by lazy {
        ImageVector.Builder("ArrowBack", 24.dp, 24.dp, 24f, 24f)
            .path(fill = Fill) {
                moveTo(20f, 11f)
                lineTo(7.83f, 11f)
                lineTo(13.42f, 5.41f)
                lineTo(12f, 4f)
                lineTo(4f, 12f)
                lineTo(12f, 20f)
                lineTo(13.41f, 18.59f)
                lineTo(7.83f, 13f)
                lineTo(20f, 13f)
                close()
            }.build()
    }
}

private data class TopLevelDestination(
    val label: String,
    val icon: ImageVector,
    val route: Any
)

private val TopLevelDestinations = listOf(
    TopLevelDestination("Dashboard", ShellIcons.Dashboard, DashboardRoute),
    TopLevelDestination("Devices", ShellIcons.Devices, DevicesRoute),
    TopLevelDestination("Logs", ShellIcons.BugReport, DiagnosticLogsRoute(filter = "ALL")),
    TopLevelDestination("Settings", ShellIcons.Settings, SettingsRoute)
)

/**
 * Adaptive Material 3 App Shell:
 * - Compact (< 600.dp): Bottom NavigationBar
 * - Medium / Expanded (>= 600.dp): Left NavigationRail
 * - Edge-to-edge WindowInsets.safeDrawing compliance
 * - Unified TopAppBar with contextual back navigation & live transport status badge
 * - Zero dead-end views: every route has active triggers and clean back-stack restoration
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KonnectedAppShell(
    appTitle: String,
    telemetryFlow: StateFlow<TransportTelemetry>,
    uiEvents: Flow<AppUiEvent>,
    dashboardContent: @Composable (
        telemetry: TransportTelemetry,
        onOpenPeer: (String) -> Unit,
        onOpenErrorLogs: () -> Unit
    ) -> Unit,
    devicesContent: @Composable (
        telemetry: TransportTelemetry,
        onOpenPeer: (String) -> Unit
    ) -> Unit,
    deviceDetailContent: @Composable (
        peerId: String,
        telemetry: TransportTelemetry,
        onOpenLogsForPeer: (String) -> Unit
    ) -> Unit,
    logsContent: @Composable (
        initialFilter: String,
        telemetry: TransportTelemetry
    ) -> Unit,
    settingsContent: @Composable (
        telemetry: TransportTelemetry,
        onOpenLogs: () -> Unit
    ) -> Unit,
    navController: NavHostController = rememberNavController()
) {
    val telemetry by telemetryFlow.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDest = backStackEntry?.destination

    val isSecondaryScreen = currentDest?.hasRoute<DeviceDetailRoute>() == true
    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    val useNavigationRail = screenWidthDp >= 600

    LaunchedEffect(uiEvents) {
        uiEvents.collect { event ->
            when (event) {
                is AppUiEvent.ShowSnackbar -> snackbarHostState.showSnackbar(event.message)
                is AppUiEvent.OpenPeerDetail -> navController.navigateSingleTop(DeviceDetailRoute(event.peerId))
                is AppUiEvent.OpenLogs -> navController.navigateSingleTop(DiagnosticLogsRoute(event.filter))
            }
        }
    }

    val navigateTopLevel: (Any) -> Unit = { route ->
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = if (isSecondaryScreen) "Peer Telemetry" else appTitle,
                        style = MaterialTheme.typography.titleMedium
                    )
                },
                navigationIcon = {
                    if (isSecondaryScreen) {
                        IconButton(
                            onClick = { navController.navigateUp() },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                imageVector = ShellIcons.ArrowBack,
                                contentDescription = "Navigate back"
                            )
                        }
                    }
                },
                actions = {
                    TransportStatusBadge(
                        telemetry = telemetry,
                        onClick = {
                            if (telemetry.mode == TransportDisplayMode.OFFLINE ||
                                telemetry.state is ConnectionState.Reconnecting
                            ) {
                                navController.navigateSingleTop(DiagnosticLogsRoute(filter = "ERROR"))
                            } else {
                                navController.navigateSingleTop(DevicesRoute)
                            }
                        }
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                }
            )
        },
        bottomBar = {
            if (!useNavigationRail) {
                NavigationBar {
                    TopLevelDestinations.forEach { dest ->
                        val selected = isTopLevelSelected(currentDest, dest.route)
                        NavigationBarItem(
                            selected = selected,
                            onClick = { navigateTopLevel(dest.route) },
                            icon = { Icon(dest.icon, contentDescription = dest.label) },
                            label = { Text(dest.label) }
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (useNavigationRail) {
                NavigationRail {
                    TopLevelDestinations.forEach { dest ->
                        val selected = isTopLevelSelected(currentDest, dest.route)
                        NavigationRailItem(
                            selected = selected,
                            onClick = { navigateTopLevel(dest.route) },
                            icon = { Icon(dest.icon, contentDescription = dest.label) },
                            label = { Text(dest.label) }
                        )
                    }
                }
            }

            NavHost(
                navController = navController,
                startDestination = DashboardRoute,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxSize()
            ) {
                composable<DashboardRoute> {
                    dashboardContent(
                        telemetry,
                        { peerId -> navController.navigateSingleTop(DeviceDetailRoute(peerId)) },
                        { navController.navigateSingleTop(DiagnosticLogsRoute(filter = "ERROR")) }
                    )
                }
                composable<DevicesRoute> {
                    devicesContent(telemetry) { peerId ->
                        navController.navigateSingleTop(DeviceDetailRoute(peerId))
                    }
                }
                composable<DeviceDetailRoute> { entry ->
                    val args = entry.toRoute<DeviceDetailRoute>()
                    deviceDetailContent(args.peerId, telemetry) { filter ->
                        navController.navigateSingleTop(DiagnosticLogsRoute(filter = filter))
                    }
                }
                composable<DiagnosticLogsRoute> { entry ->
                    val args = entry.toRoute<DiagnosticLogsRoute>()
                    logsContent(args.filter, telemetry)
                }
                composable<SettingsRoute> {
                    settingsContent(telemetry) {
                        navController.navigateSingleTop(DiagnosticLogsRoute(filter = "ALL"))
                    }
                }
            }
        }
    }
}

@Composable
fun TransportStatusBadge(
    telemetry: TransportTelemetry,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val statusColors = KonnectedThemeTokens.statusColors
    val (fg, bg) = when {
        telemetry.state is ConnectionState.Reconnecting ->
            statusColors.reconnecting to statusColors.reconnectingContainer
        telemetry.mode == TransportDisplayMode.TAILSCALE_DIRECT ->
            statusColors.tailscaleDirect to statusColors.tailscaleDirectContainer
        telemetry.mode == TransportDisplayMode.TAILSCALE_VPN_DERP ->
            statusColors.tailscaleDerp to statusColors.tailscaleDerpContainer
        telemetry.mode == TransportDisplayMode.LAN_FALLBACK ->
            statusColors.fallbackActive to statusColors.fallbackActiveContainer
        else ->
            statusColors.offline to statusColors.offlineContainer
    }

    val label = buildString {
        append(
            if (telemetry.state is ConnectionState.Reconnecting) "Reconnecting"
            else telemetry.mode.displayLabel
        )
        telemetry.rttMs?.let { append(" ${it}ms") }
    }

    Surface(
        color = bg,
        shape = RoundedCornerShape(999.dp),
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(999.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = "Transport status: $label. Tap to inspect." }
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(fg)
            )
            Text(
                text = label,
                color = fg,
                style = MaterialTheme.typography.labelMedium
            )
        }
    }
}

private fun NavHostController.navigateSingleTop(route: Any) {
    navigate(route) {
        launchSingleTop = true
        restoreState = true
    }
}

private fun isTopLevelSelected(
    dest: androidx.navigation.NavDestination?,
    route: Any
): Boolean {
    return dest != null && when (route) {
        is DashboardRoute -> dest.hasRoute<DashboardRoute>()
        is DevicesRoute -> dest.hasRoute<DevicesRoute>() || dest.hasRoute<DeviceDetailRoute>()
        is DiagnosticLogsRoute -> dest.hasRoute<DiagnosticLogsRoute>()
        is SettingsRoute -> dest.hasRoute<SettingsRoute>()
        else -> false
    }
}
