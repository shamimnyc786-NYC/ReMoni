package com.shamim.remotemonitor.viewer.ui.screens.captions

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.shamim.remotemonitor.family.MemberRole
import com.shamim.remotemonitor.protocol.CommandAction
import com.shamim.remotemonitor.protocol.MonitorEventType
import com.shamim.remotemonitor.protocol.MotionSceneSummary
import com.shamim.remotemonitor.protocol.TrackedRegion
import com.shamim.remotemonitor.ui.formatLocalTime
import com.shamim.remotemonitor.viewer.MotionHudCanvasOverlay
import com.shamim.remotemonitor.viewer.ViewerUiState
import com.shamim.remotemonitor.viewer.parseLiveCaptionForOverlay
import com.shamim.remotemonitor.viewer.ui.screens.camera.FaceLabelDialog
import com.shamim.remotemonitor.viewer.ui.screens.camera.enrichMotionSummaryWithFaces
import com.shamim.remotemonitor.viewer.ui.screens.common.LiveCameraViewport
import com.shamim.remotemonitor.viewer.ui.screens.dashboard.DashboardIcons
import com.shamim.remotemonitor.viewer.ui.theme.BilingualCaptionPrimaryStyle
import com.shamim.remotemonitor.viewer.ui.theme.BilingualCaptionSecondaryStyle
import com.shamim.remotemonitor.viewer.ui.theme.KonnectedThemeTokens
import com.shamim.remotemonitor.viewer.ui.theme.MonoSmStyle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.time.Duration.Companion.milliseconds

/**
 * Stitch `s22_ultra_landscape_split_view`:
 * 60% 16:9 H.264 video viewport with floating 48x48 Back / CameraSwitch / MicTalk / CameraDrawer
 * controls + 40% `#0D0E11` scrolling Bengali/English transcript sidebar with tappable `#005046`
 * speaker pills and `Engine` link.
 */
@Composable
fun LandscapeSplitViewScreen(
    state: ViewerUiState,
    onBack: () -> Unit,
    onCommand: (CommandAction, String) -> Unit,
    onToggleHostMic: () -> Unit,
    onOpenCameraDrawer: () -> Unit,
    onOpenSpeakerDiarization: (String) -> Unit,
    onOpenTranscriptionSettings: () -> Unit,
    modifier: Modifier = Modifier,
    cameraFrameFlow: StateFlow<ImageBitmap?>? = null,
    onRefreshFamily: () -> Unit = {},
    onLabelFace: (suspend (TrackedRegion, String?, String?, MemberRole) -> Pair<Boolean, String>)? = null,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val ext = KonnectedThemeTokens.colors
    val telemetry = state.telemetry
    val camStreaming = telemetry?.cameraStreaming == true
    val micLive = telemetry?.audioStreaming == true
    val torchOn = telemetry?.flashlightOn == true
    val motionEnabled = telemetry?.motionTrackingEnabled == true
    val rawMotionSummary = remember(telemetry?.motionSummaryEncoded) {
        MotionSceneSummary.decode(telemetry?.motionSummaryEncoded.orEmpty())
    }
    val motionSummary = remember(rawMotionSummary, state.liveFaceTracks) {
        enrichMotionSummaryWithFaces(rawMotionSummary, state.liveFaceTracks)
    }
    var pendingFaceToLabel by remember { mutableStateOf<TrackedRegion?>(null) }
    var isLabelingFace by remember { mutableStateOf(false) }
    var faceStatusToast by remember { mutableStateOf<String?>(null) }
    val splitScope = rememberCoroutineScope()

    LaunchedEffect(faceStatusToast) {
        if (faceStatusToast != null) {
            delay(3_200.milliseconds)
            faceStatusToast = null
        }
    }
    val speechEntries =
        remember(state.structuredTranscriptLog, state.monitorEvents, state.latestTranscript) {
            if (state.structuredTranscriptLog.isNotEmpty()) {
                state.structuredTranscriptLog.take(20).mapIndexed { idx, ev ->
                    SplitTranscriptRow(
                        id = "${ev.timestamp}_${ev.speaker}_$idx",
                        timeLabel = ev.timestamp.ifBlank { "LIVE" },
                        speaker = ev.speaker.ifBlank { "Speaker 1" },
                        englishLine = ev.englishText.ifBlank { ev.originalText },
                        bengaliLine = ev.originalText,
                    )
                }
            } else {
                val fromEvents = state.monitorEvents
                    .filter { it.type == MonitorEventType.SPEECH && it.detail.isNotBlank() }
                    .take(15)
                    .mapIndexed { idx, ev ->
                        val parsed = parseLiveCaptionForOverlay(ev.detail)
                        SplitTranscriptRow(
                            id = "${ev.timestampMs}_$idx",
                            timeLabel = formatLocalTime(ev.timestampMs),
                            speaker = ev.title.ifBlank { "Speaker 1" },
                            englishLine = parsed.englishSubline.ifBlank { parsed.primaryText.ifBlank { ev.detail } },
                            bengaliLine = parsed.primaryText,
                        )
                    }
                if (fromEvents.isNotEmpty()) {
                    fromEvents
                } else if (state.latestTranscript.isNotBlank()) {
                    val parsed = parseLiveCaptionForOverlay(state.latestTranscript)
                    listOf(
                        SplitTranscriptRow(
                            id = "latest",
                            timeLabel = "LIVE",
                            speaker = state.latestStructuredTranscript?.speaker?.ifBlank { "Speaker 1" }
                                ?: "Speaker 1",
                            englishLine = parsed.englishSubline.ifBlank { parsed.primaryText.ifBlank { state.latestTranscript } },
                            bengaliLine = parsed.primaryText,
                        ),
                    )
                } else {
                    emptyList()
                }
            }
        }

    Row(
        modifier = modifier
            .fillMaxSize()
            .background(ext.dockSurface)
            .windowInsetsPadding(WindowInsets.safeDrawing),
    ) {
        // 60% H.264 Live Video Viewport
        Box(
            modifier = Modifier
                .weight(0.60f)
                .fillMaxHeight()
                .background(ext.dockSurface),
        ) {
            LiveCameraViewport(
                cameraFrameFlow = cameraFrameFlow,
                fallbackFrame = state.cameraFrame,
                contentDescription = "Live host H.264 video stream",
                contentScale = ContentScale.Fit,
                rotationDeg = state.cameraRotationDeg,
                modifier = Modifier.fillMaxSize(),
                overlayContent = { frameWidth, frameHeight ->
                    if (motionSummary != null && (motionEnabled || motionSummary.regions.isNotEmpty())) {
                        MotionHudCanvasOverlay(
                            frameWidth = frameWidth,
                            frameHeight = frameHeight,
                            summary = motionSummary,
                            hostHealthTelemetry = state.hostHealthTelemetry,
                            labelCounterRotationDegrees = -state.cameraRotationDeg.toFloat(),
                            onRegionClick = { region ->
                                if (region.kind.equals("face", ignoreCase = true) && onLabelFace != null) {
                                    onRefreshFamily()
                                    pendingFaceToLabel = region
                                } else {
                                    android.widget.Toast.makeText(context, "You clicked on ${region.label}", android.widget.Toast.LENGTH_SHORT).show()
                                }
                            },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                },
                emptyContent = {
                    Column(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = DashboardIcons.Videocam,
                            contentDescription = null,
                            tint = ext.tealCta,
                            modifier = Modifier.size(36.dp),
                        )
                        Text(
                            text = if (camStreaming) "Syncing H.264 stream..." else "Camera Standby",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
            )

            // Top floating HUD bar (48x48 Back + LIVE/FPS pill)
            Row(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .fillMaxWidth()
                    .padding(10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    shape = CircleShape,
                    color = ext.dockSurface.copy(alpha = 0.82f),
                ) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = DashboardIcons.ArrowBack,
                            contentDescription = "Exit landscape split view",
                            tint = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }

                Surface(
                    shape = CircleShape,
                    color = ext.dockSurface.copy(alpha = 0.84f),
                    border = BorderStroke(1.dp, ext.tealCta.copy(alpha = 0.45f)),
                ) {
                    Text(
                        text = String.format(
                            Locale.US,
                            "LIVE • %.1f fps • %s",
                            state.cameraFps,
                            telemetry?.activeCameraLabel?.ifBlank { "Wide" } ?: "Wide",
                        ),
                        style = MonoSmStyle,
                        color = ext.tealCta,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }

            // Bottom floating 48x48 quick controls (Camera Switch / Mic Talk / Torch / Camera Drawer)
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                FloatingHudCircleButton(
                    icon = DashboardIcons.FlipCamera,
                    contentDescription = "Switch lens",
                    active = false,
                    onClick = { onCommand(CommandAction.SWITCH_CAMERA, "") },
                )
                FloatingHudCircleButton(
                    icon = if (micLive) DashboardIcons.Mic else DashboardIcons.MicOff,
                    contentDescription = "Toggle host microphone",
                    active = micLive,
                    onClick = onToggleHostMic,
                )
                FloatingHudCircleButton(
                    icon = if (torchOn) DashboardIcons.FlashlightOn else DashboardIcons.FlashlightOff,
                    contentDescription = "Toggle torch",
                    active = torchOn,
                    onClick = { onCommand(CommandAction.TOGGLE_FLASHLIGHT, "") },
                )
                FloatingHudCircleButton(
                    icon = DashboardIcons.Tune,
                    contentDescription = "Open Camera Control Drawer",
                    active = false,
                    onClick = onOpenCameraDrawer,
                )
            }
        }

        // 40% #0D0E11 Scrolling Bilingual Transcript Sidebar
        Surface(
            modifier = Modifier
                .weight(0.40f)
                .fillMaxHeight(),
            color = ext.dockSurface,
            border = BorderStroke(
                1.dp,
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
            ),
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "LIVE TRANSCRIPT",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = ext.tealCta,
                        )
                        Text(
                            text = state.transcriberConfig.primaryProvider.shortLabel,
                            style = MonoSmStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(
                        onClick = onOpenTranscriptionSettings,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("Engine", color = ext.tealCta, fontWeight = FontWeight.SemiBold)
                    }
                }

                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (speechEntries.isEmpty()) {
                        item(key = "split_waiting") {
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(14.dp),
                                color = ext.telemetryCard,
                            ) {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Surface(
                                        onClick = { onOpenSpeakerDiarization("Speaker 1") },
                                        shape = CircleShape,
                                        color = ext.navPillActive,
                                    ) {
                                        Text(
                                            text = "Speaker 1 • Tap to Re-tag",
                                            style = MonoSmStyle,
                                            color = ext.onNavPillActive,
                                            modifier = Modifier.padding(
                                                horizontal = 10.dp,
                                                vertical = 5.dp
                                            ),
                                        )
                                    }
                                    Text(
                                        text = "Listening for Bengali / English speech...",
                                        style = BilingualCaptionPrimaryStyle,
                                        color = ext.captionPrimary,
                                    )
                                    Text(
                                        text = "বাংলা এবং ইংরেজি লাইভ ক্যাপশন এখানে দেখাবে।",
                                        style = BilingualCaptionSecondaryStyle,
                                        color = ext.captionSecondary,
                                    )
                                }
                            }
                        }
                    } else {
                        items(speechEntries, key = { it.id }) { row ->
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(14.dp),
                                color = ext.telemetryCard,
                            ) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Surface(
                                            onClick = { onOpenSpeakerDiarization(row.speaker) },
                                            modifier = Modifier.heightIn(min = 36.dp),
                                            shape = CircleShape,
                                            color = ext.navPillActive,
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(
                                                    horizontal = 10.dp,
                                                    vertical = 5.dp
                                                ),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                            ) {
                                                Text(
                                                    text = row.speaker,
                                                    style = MonoSmStyle,
                                                    fontWeight = FontWeight.Bold,
                                                    color = ext.onNavPillActive,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                        }
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = row.timeLabel,
                                            style = MonoSmStyle,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    Text(
                                        text = row.bengaliLine.ifBlank { row.englishLine },
                                        style = BilingualCaptionPrimaryStyle,
                                        color = ext.captionPrimary,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    faceStatusToast?.let { toastMsg ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(16.dp),
            contentAlignment = Alignment.TopCenter,
        ) {
            Surface(
                shape = CircleShape,
                color = ext.dockSurface.copy(alpha = 0.92f),
                border = BorderStroke(1.dp, ext.tealCta.copy(alpha = 0.7f)),
            ) {
                Text(
                    text = toastMsg,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }
    }

    val labelCallback = onLabelFace
    val tappedFace = pendingFaceToLabel
    if (tappedFace != null && labelCallback != null) {
        FaceLabelDialog(
            faceRegion = tappedFace,
            familyMembers = state.familyMembers,
            templateCounts = state.familyTemplateCounts,
            isSubmitting = isLabelingFace,
            onDismiss = { pendingFaceToLabel = null },
            onAssignExisting = { memberId ->
                isLabelingFace = true
                splitScope.launch {
                    val (_, msg) = labelCallback(tappedFace, memberId, null, MemberRole.PARENT)
                    isLabelingFace = false
                    pendingFaceToLabel = null
                    faceStatusToast = msg
                }
            },
            onCreateAndAssign = { newName, role ->
                isLabelingFace = true
                splitScope.launch {
                    val (_, msg) = labelCallback(tappedFace, null, newName, role)
                    isLabelingFace = false
                    pendingFaceToLabel = null
                    faceStatusToast = msg
                }
            },
        )
    }
}

private data class SplitTranscriptRow(
    val id: String,
    val timeLabel: String,
    val speaker: String,
    val englishLine: String,
    val bengaliLine: String,
)

@Composable
private fun FloatingHudCircleButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    val ext = KonnectedThemeTokens.colors
    Surface(
        onClick = onClick,
        modifier = Modifier.size(48.dp),
        shape = CircleShape,
        color = if (active) ext.tealCta else ext.dockSurface.copy(alpha = 0.84f),
        border = BorderStroke(
            1.dp,
            if (active) ext.tealCta else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
        ),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (active) ext.onTealCta else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(12.dp),
        )
    }
}
