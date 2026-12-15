package com.shamim.remotemonitor.viewer.ui.screens.dashboard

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
import com.shamim.remotemonitor.viewer.ui.screens.devices.DevicesRoute
import com.shamim.remotemonitor.viewer.ui.screens.host.HostRoute

@Composable
fun DashboardHubRoute(
    onSelectNavTab: (DashboardNavTab) -> Unit,
    onOpenLiveView: () -> Unit,
    onOpenLandscapeSplitView: () -> Unit,
    onOpenCameraControlDrawer: () -> Unit,
    onOpenSpeakerDiarization: () -> Unit,
    onOpenWatchdogTriage: () -> Unit,
    onOpenForensicRecordings: () -> Unit,
    onOpenTranscriptionSettings: () -> Unit,
    onOpenMotionAlerts: () -> Unit,
    onOpenHostDetails: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    Column(modifier.fillMaxSize()) {
        PrimaryTabRow(selectedTabIndex = selectedTab, modifier = Modifier.fillMaxWidth()) {
            Tab(selected = selectedTab == 0, onClick = { selectedTab = 0 }, text = { Text("Host") })
            Tab(selected = selectedTab == 1, onClick = { selectedTab = 1 }, text = { Text("Devices & Quick Connect") })
        }
        if (selectedTab == 0) {
            HostRoute(
                onSelectNavTab = onSelectNavTab,
                onOpenLiveView = onOpenLiveView,
                onOpenLandscapeSplitView = onOpenLandscapeSplitView,
                onOpenCameraControlDrawer = onOpenCameraControlDrawer,
                onOpenSpeakerDiarization = onOpenSpeakerDiarization,
                onOpenWatchdogTriage = onOpenWatchdogTriage,
                onOpenForensicRecordings = onOpenForensicRecordings,
                onOpenTranscriptionSettings = onOpenTranscriptionSettings,
                onOpenMotionAlerts = onOpenMotionAlerts,
                onOpenHostDetails = onOpenHostDetails,
                modifier = Modifier.weight(1f),
            )
        } else {
            DevicesRoute(
                showBottomNav = false,
                onSelectNavTab = onSelectNavTab,
                onOpenHost = { selectedTab = 0 },
                onOpenHostDetails = onOpenHostDetails,
                onOpenForensicRecordings = onOpenForensicRecordings,
                onOpenTranscriptionSettings = onOpenTranscriptionSettings,
                modifier = Modifier.weight(1f),
            )
        }
    }
}
