package com.shamim.remotemonitor.viewer.ui.screens.captions

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.shamim.remotemonitor.viewer.ui.screens.dashboard.DashboardNavTab
import com.shamim.remotemonitor.viewer.ui.screens.zones.ZonesRoute

@Composable
fun LiveMonitorRoute(
    onSelectNavTab: (DashboardNavTab) -> Unit,
    onOpenFullscreenCamera: () -> Unit,
    onOpenTelemetryDetails: () -> Unit,
    onOpenAudioSettings: () -> Unit,
    onDisconnect: () -> Unit,
    onBack: () -> Unit,
    onOpenCameraDrawer: () -> Unit,
    onOpenSpeakerDiarization: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var selectedSection by rememberSaveable { mutableIntStateOf(0) }
    Column(modifier.fillMaxSize()) {
        PrimaryTabRow(selectedTabIndex = selectedSection, modifier = Modifier.fillMaxWidth()) {
            Tab(selected = selectedSection == 0, onClick = { selectedSection = 0 }, text = { Text("Live Monitor") })
            Tab(selected = selectedSection == 1, onClick = { selectedSection = 1 }, text = { Text("Motion Zones") })
        }
        if (selectedSection == 0) {
            LiveStreamBilingualCaptionsRoute(
                onSelectNavTab = onSelectNavTab,
                onOpenFullscreenCamera = onOpenFullscreenCamera,
                onOpenTelemetryDetails = onOpenTelemetryDetails,
                onOpenAudioSettings = onOpenAudioSettings,
                onDisconnect = onDisconnect,
                onBack = onBack,
                onOpenCameraDrawer = onOpenCameraDrawer,
                onOpenSpeakerDiarization = onOpenSpeakerDiarization,
                modifier = Modifier.weight(1f),
            )
        } else {
            ZonesRoute(
                onBack = { selectedSection = 0 },
                onOpenLiveCaptions = { selectedSection = 0 },
                onOpenCameraControlDrawer = onOpenCameraDrawer,
                modifier = Modifier.weight(1f),
            )
        }
    }
}
