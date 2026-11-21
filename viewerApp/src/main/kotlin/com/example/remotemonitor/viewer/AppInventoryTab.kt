package com.example.remotemonitor.viewer

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.remotemonitor.protocol.AppInfo
import com.example.remotemonitor.protocol.CommandAction

@Composable
fun AppInventoryTab(
    state: ViewerUiState,
    onCommand: (CommandAction, String) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Button(
            onClick = { onCommand(CommandAction.REQUEST_APP_LIST, "") },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Request App Inventory")
        }

        val apps = state.appList
        if (apps == null) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("No app list received yet.")
            }
        } else {
            Text("Installed Apps (${apps.size})", style = MaterialTheme.typography.titleMedium)

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(apps) { app ->
                    AppItemCard(app, onCommand)
                }
            }
        }
    }
}

@Composable
fun AppItemCard(
    app: AppInfo,
    onCommand: (CommandAction, String) -> Unit
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(app.name, fontWeight = FontWeight.Bold)
                Text(app.packageName, style = MaterialTheme.typography.bodySmall)
                Text("Version: ${app.versionName}", style = MaterialTheme.typography.bodySmall)
                if (app.isSystemApp) {
                    Text("System App", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedButton(onClick = { onCommand(CommandAction.LAUNCH_APP, app.packageName) }) {
                    Text("Launch")
                }
                if (!app.isSystemApp) {
                    Button(onClick = { onCommand(CommandAction.UNINSTALL_APP, app.packageName) }) {
                        Text("Uninstall")
                    }
                }
            }
        }
    }
}
