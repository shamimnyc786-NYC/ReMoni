package com.shamim.remotemonitor.viewer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.shamim.remotemonitor.protocol.AppInfo
import com.shamim.remotemonitor.protocol.CommandAction
import com.shamim.remotemonitor.viewer.ui.screens.dashboard.DashboardIcons

@Composable
fun AppInventoryTab(
    state: ViewerUiState,
    onCommand: (CommandAction, String) -> Unit,
) {
    var searchQuery by remember { mutableStateOf("") }
    var userAppsOnly by remember { mutableStateOf(value = true) }

    LaunchedEffect(state.connectionStatus, state.appList) {
        if ((state.connectionStatus == ConnectionStatus.CONNECTED) && (state.appList == null)) {
            onCommand(CommandAction.REQUEST_APP_LIST, "")
        }
    }

    val allApps = state.appList.orEmpty()
    val filteredApps = remember(allApps, searchQuery, userAppsOnly) {
        allApps.filter { app ->
            val matchesUserFilter = !userAppsOnly || !app.isSystemApp
            val matchesQuery = searchQuery.isBlank() ||
                app.name.contains(searchQuery, ignoreCase = true) ||
                app.packageName.contains(searchQuery, ignoreCase = true)
            matchesUserFilter && matchesQuery
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Search & Refresh Row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("Search apps or packages...") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            IconButton(
                onClick = { onCommand(CommandAction.REQUEST_APP_LIST, "") },
            ) {
                Icon(
                    imageVector = DashboardIcons.Refresh,
                    contentDescription = "Refresh App Inventory",
                )
            }
        }

        // Filter chips row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilterChip(
                selected = userAppsOnly,
                onClick = { userAppsOnly = !userAppsOnly },
                label = { Text("User Apps Only") },
            )
            Text(
                text = "${filteredApps.size} of ${allApps.size} apps",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (state.appList == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = 32.dp),
                contentAlignment = Alignment.TopCenter,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = "Requesting installed app inventory from Host...",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(onClick = { onCommand(CommandAction.REQUEST_APP_LIST, "") }) {
                        Text("Fetch Apps Now")
                    }
                }
            }
        } else if (filteredApps.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = 32.dp),
                contentAlignment = Alignment.TopCenter,
            ) {
                Text(
                    text = if (searchQuery.isNotBlank()) "No apps matching '$searchQuery'" else "No user apps found (toggle filter to show system apps)",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(filteredApps, key = { app -> app.packageName }) { app ->
                    AppItemCard(app, onCommand)
                }
            }
        }
    }
}

@Composable
fun AppItemCard(
    app: AppInfo,
    onCommand: (CommandAction, String) -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = app.name,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = app.packageName,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "v${app.versionName}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (app.isSystemApp) {
                    Text(
                        text = "System App",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary,
                    )
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = { onCommand(CommandAction.LAUNCH_APP, app.packageName) },
                ) {
                    Text("Launch")
                }
                if (!app.isSystemApp) {
                    Button(
                        onClick = { onCommand(CommandAction.UNINSTALL_APP, app.packageName) },
                    ) {
                        Text("Uninstall")
                    }
                }
            }
        }
    }
}
