package com.shamim.remotemonitor.viewer.ui.screens.forensic

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.shamim.remotemonitor.protocol.ForensicSegmentInfo
import com.shamim.remotemonitor.ui.formatLocalTime
import com.shamim.remotemonitor.viewer.ViewerClient
import com.shamim.remotemonitor.viewer.ViewerUiState
import com.shamim.remotemonitor.viewer.ui.screens.dashboard.DashboardIcons
import com.shamim.remotemonitor.viewer.ui.theme.KonnectedThemeTokens
import com.shamim.remotemonitor.viewer.ui.theme.MonoSmStyle
import kotlinx.coroutines.launch
import java.util.Locale

private enum class ForensicFilter(val label: String) {
    ALL("All"),
    MOTION("Motion"),
    SPEECH("Speech"),
    QUARANTINED("Quarantined"),
}

/**
 * Stitch `forensic_recordings` screen:
 * 48dp filter chips (`All`/`Motion`/`Speech`/`Quarantined` with `#005046` selected fill),
 * 16dp `#1F1F23` cards with Play/Download progress and WAV/MP4 export actions wired to [ViewerClient].
 */
@Composable
fun ForensicRecordingsRoute(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val client = remember(context) { ViewerClient.getInstance(context) }
    val state by client.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        client.refreshForensicSegments()
    }

    ForensicRecordingsScreen(
        state = state,
        snackbarHostState = snackbarHostState,
        onBack = onBack,
        onRefresh = client::refreshForensicSegments,
        onDownloadSegment = { segId ->
            client.downloadForensicSegment(segId)
        },
        onExportSegment = { segId ->
            scope.launch {
                val (_, msg) = client.exportForensicSegment(segId)
                snackbarHostState.showSnackbar(msg)
            }
        },
        onExportLiveAudioWav = {
            scope.launch {
                val (_, msg) = client.saveRecentAudioClip(seconds = 30)
                snackbarHostState.showSnackbar(msg)
            }
        },
        modifier = modifier,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ForensicRecordingsScreen(
    state: ViewerUiState,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onDownloadSegment: (String) -> Unit,
    onExportSegment: (String) -> Unit,
    onExportLiveAudioWav: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val ext = KonnectedThemeTokens.colors
    var activeFilter by rememberSaveable { mutableStateOf(ForensicFilter.ALL) }

    val filteredSegments =
        remember(state.forensicSegments, state.verifiedSegmentIds, activeFilter) {
            when (activeFilter) {
                ForensicFilter.ALL -> state.forensicSegments
                ForensicFilter.MOTION -> state.forensicSegments.filter { it.fps > 0f || it.cameraId.isNotBlank() }
                ForensicFilter.SPEECH -> state.forensicSegments.filter { it.audioSampleRate > 0 }
                ForensicFilter.QUARANTINED -> state.forensicSegments.filter { it.segmentId in state.verifiedSegmentIds }
            }
        }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = ext.telemetryBg,
        contentColor = MaterialTheme.colorScheme.onSurface,
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.minimumInteractiveComponentSize(),
                    ) {
                        Icon(
                            imageVector = DashboardIcons.ArrowBack,
                            contentDescription = "Back",
                            tint = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                },
                title = {
                    Column {
                        Text(
                            text = "Forensic Recordings",
                            style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier.semantics { heading() },
                        )
                        if (state.forensicSyncStatus.isNotBlank()) {
                            Text(
                                text = state.forensicSyncStatus,
                                style = MonoSmStyle,
                                color = ext.tealCta,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
                actions = {
                    IconButton(
                        onClick = onRefresh,
                        modifier = Modifier.minimumInteractiveComponentSize(),
                    ) {
                        Icon(
                            imageVector = DashboardIcons.Refresh,
                            contentDescription = "Refresh sealed forensic segments",
                            tint = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = ext.telemetryBg,
                    scrolledContainerColor = ext.telemetryCard,
                ),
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
            item(key = "forensic_filter_chips") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ForensicFilter.entries.forEach { filter ->
                        val selected = activeFilter == filter
                        FilterChip(
                            selected = selected,
                            onClick = { activeFilter = filter },
                            label = {
                                Text(
                                    filter.label,
                                    style = MaterialTheme.typography.labelMedium
                                )
                            },
                            modifier = Modifier.heightIn(min = 48.dp),
                            shape = RoundedCornerShape(12.dp),
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = ext.navPillActive,
                                selectedLabelColor = ext.onNavPillActive,
                                containerColor = ext.telemetryCard,
                                labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            ),
                            border = FilterChipDefaults.filterChipBorder(
                                enabled = true,
                                selected = selected,
                                borderColor = MaterialTheme.colorScheme.outlineVariant,
                                selectedBorderColor = ext.tealCta.copy(alpha = 0.5f),
                            ),
                        )
                    }
                }
            }

            item(key = "quick_wav_export") {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = ext.telemetryCard,
                    border = BorderStroke(
                        1.dp,
                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                    ),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Rolling 30s Ring Buffer",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "Lossless 16kHz PCM WAV from live audio stream",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Button(
                            onClick = onExportLiveAudioWav,
                            modifier = Modifier.heightIn(min = 48.dp),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = ext.tealCta,
                                contentColor = ext.onTealCta,
                            ),
                        ) {
                            Icon(
                                imageVector = DashboardIcons.Download,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Export WAV", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            if (filteredSegments.isEmpty()) {
                item(key = "empty_segments") {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        color = ext.telemetryCard,
                        border = BorderStroke(
                            1.dp,
                            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
                        ),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = "No Sealed Forensic Segments",
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text(
                                text = "Enable Forensic Archiver on Galaxy A56 Host to record SHA-256 sealed 60s clips.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            FilledTonalButton(
                                onClick = onRefresh,
                                modifier = Modifier.heightIn(min = 48.dp),
                                shape = RoundedCornerShape(12.dp),
                            ) {
                                Text("Sync Vault Index")
                            }
                        }
                    }
                }
            } else {
                items(
                    items = filteredSegments,
                    key = { it.segmentId },
                ) { segment ->
                    ForensicSegmentCard(
                        segment = segment,
                        isVerified = segment.segmentId in state.verifiedSegmentIds,
                        isDownloading = state.activeDownloadSegmentId == segment.segmentId,
                        progress = if (state.activeDownloadSegmentId == segment.segmentId) state.downloadProgress else 0f,
                        onDownload = { onDownloadSegment(segment.segmentId) },
                        onExport = { onExportSegment(segment.segmentId) },
                    )
                }
            }
        }
    }
}

@Composable
private fun ForensicSegmentCard(
    segment: ForensicSegmentInfo,
    isVerified: Boolean,
    isDownloading: Boolean,
    progress: Float,
    onDownload: () -> Unit,
    onExport: () -> Unit,
) {
    val ext = KonnectedThemeTokens.colors
    val durationSec = ((segment.endUtcMs - segment.startUtcMs) / 1000L).coerceAtLeast(1L)
    val sizeKb = (segment.sizeBytes / 1024L).coerceAtLeast(1L)

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = ext.telemetryCard,
        border = BorderStroke(
            1.dp,
            if (isVerified) ext.tealCta.copy(alpha = 0.5f) else MaterialTheme.colorScheme.outlineVariant.copy(
                alpha = 0.45f
            ),
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${formatLocalTime(segment.startUtcMs)} • ${durationSec}s Clip",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = String.format(
                            Locale.US,
                            "%d KB • %dHz • SHA %s",
                            sizeKb,
                            segment.audioSampleRate,
                            segment.sha256.take(8),
                        ),
                        style = MonoSmStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Surface(
                    shape = CircleShape,
                    color = if (isVerified) ext.navPillActive else ext.telemetrySheet,
                ) {
                    Text(
                        text = if (isVerified) "VERIFIED" else "HOST VAULT",
                        style = MonoSmStyle,
                        color = if (isVerified) ext.tealConfidence else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }

            if (isDownloading) {
                LinearProgressIndicator(
                    progress = { progress.coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                        .clip(CircleShape),
                    color = ext.tealCta,
                    trackColor = ext.dockSurface,
                    strokeCap = StrokeCap.Round,
                    drawStopIndicator = {},
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = onDownload,
                    enabled = !isDownloading,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Icon(
                        imageVector = if (isVerified) DashboardIcons.CheckCircle else DashboardIcons.Download,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(if (isVerified) "Re-Sync" else "Fetch Clip")
                }

                Button(
                    onClick = onExport,
                    enabled = isVerified,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ext.tealCta,
                        contentColor = ext.onTealCta,
                    ),
                ) {
                    Icon(
                        imageVector = DashboardIcons.Share,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        "Export WAV/MP4",
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
