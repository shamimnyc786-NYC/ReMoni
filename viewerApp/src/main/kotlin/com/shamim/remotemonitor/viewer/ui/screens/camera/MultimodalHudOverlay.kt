package com.shamim.remotemonitor.viewer.ui.screens.camera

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shamim.remotemonitor.analysis.HudLayerVisibility
import com.shamim.remotemonitor.analysis.MultimodalAudioState
import com.shamim.remotemonitor.analysis.MultimodalCorrelationCue
import com.shamim.remotemonitor.analysis.MultimodalMotionTrack
import com.shamim.remotemonitor.analysis.NonVerbalVocalizationCategory
import com.shamim.remotemonitor.analysis.NonVerbalVocalizationEvent
import com.shamim.remotemonitor.analysis.UnifiedHudState
import com.shamim.remotemonitor.ui.formatLocalTime
import java.util.Locale
import kotlin.math.roundToInt

private val HUD_GLASS_BG = Color(0xEB0F172A) // Deep Slate Translucent
private val HUD_GLASS_BORDER = Color(0x3338BDF8) // Sky Blue Subtle Border
private val HUD_ACCENT_ROSE = Color(0xFFFB7185)
private val HUD_ACCENT_AMBER = Color(0xFFFBBF24)
private val HUD_ACCENT_CYAN = Color(0xFF38BDF8)
private val HUD_ACCENT_GREEN = Color(0xFF4ADE80)

/**
 * Compact floating correlation pill displayed when motion and vocalization / audio spikes co-occur.
 */
@Composable
fun MultimodalCorrelationPill(
    correlationCue: MultimodalCorrelationCue,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    onDismiss: (() -> Unit)? = null,
) {
    val pillBg = if (correlationCue.isUrgent) Color(0xEE881337) else HUD_GLASS_BG
    val borderColor = if (correlationCue.isUrgent) HUD_ACCENT_ROSE else HUD_GLASS_BORDER

    Surface(
        color = pillBg,
        shape = RoundedCornerShape(24.dp),
        border = BorderStroke(1.dp, borderColor),
        modifier = modifier
            .widthIn(max = 380.dp)
            .clickable(enabled = onClick != null) { onClick?.invoke() },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(if (correlationCue.isUrgent) HUD_ACCENT_ROSE else HUD_ACCENT_AMBER),
            )
            Text(
                text = correlationCue.correlationSummary.ifBlank { "Multimodal Event Aligned" },
                style = MaterialTheme.typography.labelMedium.copy(
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.5.sp,
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Surface(
                color = Color.White.copy(alpha = 0.15f),
                shape = RoundedCornerShape(10.dp),
            ) {
                Text(
                    text = "${(correlationCue.confidence * 100f).roundToInt()}%",
                    style = MaterialTheme.typography.labelSmall.copy(
                        color = Color.White.copy(alpha = 0.90f),
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
            if (onDismiss != null) {
                Text(
                    text = "✕",
                    style = MaterialTheme.typography.labelSmall.copy(color = Color.White.copy(alpha = 0.60f)),
                    modifier = Modifier
                        .clip(CircleShape)
                        .clickable { onDismiss() }
                        .padding(2.dp),
                )
            }
        }
    }
}

/**
 * Compact audio level & vocalization HUD status strip.
 */
@Composable
fun MultimodalAudioMeterBar(
    audioState: MultimodalAudioState,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val levelNorm = ((audioState.levelDb + 60f) / 60f).coerceIn(0f, 1f)
    val meterColor = when {
        audioState.levelDb >= -18f -> HUD_ACCENT_ROSE
        audioState.vadActive -> HUD_ACCENT_AMBER
        audioState.levelDb >= -42f -> HUD_ACCENT_CYAN
        else -> Color.White.copy(alpha = 0.35f)
    }

    Surface(
        color = HUD_GLASS_BG,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, HUD_GLASS_BORDER),
        modifier = modifier.clickable(enabled = onClick != null) { onClick?.invoke() },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(meterColor),
            )

            // Micro audio level meter bar
            Box(
                modifier = Modifier
                    .width(36.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(Color.White.copy(alpha = 0.15f)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(levelNorm)
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(meterColor),
                )
            }

            val latestVoc = audioState.latestVocalization
            val audioLabel = when {
                latestVoc != null && (System.currentTimeMillis() - latestVoc.timestampMs < 4000L) ->
                    "${latestVoc.category.iconEmoji} ${latestVoc.label}"
                audioState.vadActive -> "🗣️ Voice Active (${(audioState.vadProbability * 100f).roundToInt()}%)"
                audioState.levelDb >= -45f -> "Mic ${audioState.levelDb.roundToInt()} dBFS"
                else -> "Mic Standby"
            }

            Text(
                text = audioLabel,
                style = MaterialTheme.typography.labelSmall.copy(
                    color = Color.White.copy(alpha = 0.90f),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            audioState.activeSpeaker?.takeIf { it.isNotBlank() }?.let { speaker ->
                Surface(
                    color = HUD_ACCENT_CYAN.copy(alpha = 0.20f),
                    shape = RoundedCornerShape(8.dp),
                ) {
                    Text(
                        text = speaker,
                        style = MaterialTheme.typography.labelSmall.copy(
                            color = HUD_ACCENT_CYAN,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                    )
                }
            }
        }
    }
}

/**
 * Full inspectability & control sheet for Multimodal HUD events.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MultimodalHudInspectorSheet(
    hudState: UnifiedHudState,
    onDismissRequest: () -> Unit,
    onToggleLayer: (HudLayerVisibility) -> Unit,
    onTeachTrack: ((MultimodalMotionTrack) -> Unit)? = null,
    onPauseToggle: ((Boolean) -> Unit)? = null,
) {
    var selectedTab by remember { mutableIntStateOf(0) }

    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        containerColor = Color(0xFF0F172A),
        contentColor = Color.White,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Unified Multimodal HUD Inspector",
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                    ),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (hudState.isPaused) "Paused" else "Live",
                        style = MaterialTheme.typography.labelSmall.copy(
                            color = if (hudState.isPaused) HUD_ACCENT_AMBER else HUD_ACCENT_GREEN,
                        ),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Switch(
                        checked = !hudState.isPaused,
                        onCheckedChange = { onPauseToggle?.invoke(!it) },
                    )
                }
            }

            PrimaryTabRow(
                selectedTabIndex = selectedTab,
                containerColor = Color.Transparent,
                contentColor = HUD_ACCENT_CYAN,
            ) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = { Text("Motion (${hudState.motionTracks.size})") },
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    text = { Text("Vocalizations") },
                )
                Tab(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    text = { Text("Correlations (${hudState.recentCorrelationEvents.size})") },
                )
                Tab(
                    selected = selectedTab == 3,
                    onClick = { selectedTab = 3 },
                    text = { Text("Layers") },
                )
            }

            when (selectedTab) {
                0 -> MotionTracksTabContent(
                    tracks = hudState.motionTracks,
                    onTeachTrack = onTeachTrack,
                )
                1 -> VocalizationsTabContent(audioState = hudState.audioState)
                2 -> CorrelationTimelineTabContent(cues = hudState.recentCorrelationEvents)
                3 -> LayerVisibilityTabContent(
                    visibility = hudState.hudLayerVisibility,
                    onToggleLayer = onToggleLayer,
                )
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun MotionTracksTabContent(
    tracks: List<MultimodalMotionTrack>,
    onTeachTrack: ((MultimodalMotionTrack) -> Unit)? = null,
) {
    if (tracks.isEmpty()) {
        Text(
            text = "No active motion tracks in camera view.",
            style = MaterialTheme.typography.bodyMedium.copy(color = Color.White.copy(alpha = 0.60f)),
            modifier = Modifier.padding(vertical = 24.dp),
        )
    } else {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .height(280.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(tracks, key = { it.trackId }) { track ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color.White.copy(alpha = 0.08f)),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "Track #${track.trackId} • ${track.label}",
                                    style = MaterialTheme.typography.titleSmall.copy(
                                        color = Color.White,
                                        fontWeight = FontWeight.Bold,
                                    ),
                                )
                                Surface(
                                    color = when (track.labelSource) {
                                        "USER_TAUGHT" -> HUD_ACCENT_AMBER.copy(alpha = 0.25f)
                                        "CLOUD_LIVE" -> Color(0xFF8B5CF6).copy(alpha = 0.25f)
                                        else -> HUD_ACCENT_CYAN.copy(alpha = 0.25f)
                                    },
                                    shape = RoundedCornerShape(6.dp),
                                ) {
                                    Text(
                                        text = track.labelSource,
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            color = Color.White,
                                            fontSize = 8.5.sp,
                                        ),
                                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                                    )
                                }
                            }
                            Text(
                                text = "State: ${track.movementState.label} • Conf: ${(track.confidence * 100f).roundToInt()}% • Dwell: ${String.format(Locale.US, "%.1fs", track.dwellSec)}",
                                style = MaterialTheme.typography.bodySmall.copy(color = Color.White.copy(alpha = 0.70f)),
                            )
                            if (track.attributes.isNotEmpty()) {
                                Text(
                                    text = "Attributes: ${track.attributes.joinToString(", ")}",
                                    style = MaterialTheme.typography.labelSmall.copy(color = HUD_ACCENT_AMBER),
                                )
                            }
                        }
                        if (onTeachTrack != null) {
                            TextButton(onClick = { onTeachTrack(track) }) {
                                Text("Teach", color = HUD_ACCENT_CYAN)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VocalizationsTabContent(audioState: MultimodalAudioState) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(280.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Card(
            colors = CardDefaults.cardColors(containerColor = Color.White.copy(alpha = 0.08f)),
            shape = RoundedCornerShape(10.dp),
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                Text(
                    text = "Acoustic & VAD Telemetry",
                    style = MaterialTheme.typography.titleSmall.copy(color = Color.White, fontWeight = FontWeight.Bold),
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Level: ${audioState.levelDb.roundToInt()} dBFS • VAD: ${if (audioState.vadActive) "Speech (${(audioState.vadProbability * 100f).roundToInt()}%)" else "Quiet"} • Source: ${audioState.sourceType?.label ?: "Unknown"}",
                    style = MaterialTheme.typography.bodySmall.copy(color = Color.White.copy(alpha = 0.80f)),
                )
                audioState.latestCaptionSnippet?.takeIf { it.isNotBlank() }?.let { snippet ->
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Latest Caption: \"$snippet\"",
                        style = MaterialTheme.typography.labelSmall.copy(color = HUD_ACCENT_CYAN),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        Text(
            text = "Recent Non-Verbal Vocalization Events",
            style = MaterialTheme.typography.labelMedium.copy(color = Color.White.copy(alpha = 0.80f)),
        )

        if (audioState.recentVocalizations.isEmpty()) {
            Text(
                text = "No non-verbal vocalization events detected recently.",
                style = MaterialTheme.typography.bodySmall.copy(color = Color.White.copy(alpha = 0.50f)),
            )
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(audioState.recentVocalizations, key = { it.id }) { voc ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color.White.copy(alpha = 0.05f), RoundedCornerShape(8.dp))
                            .padding(8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(voc.category.iconEmoji, fontSize = 16.sp)
                            Column {
                                Text(
                                    text = voc.label,
                                    style = MaterialTheme.typography.labelMedium.copy(color = Color.White, fontWeight = FontWeight.Bold),
                                )
                                voc.associatedSpeaker?.let { speaker ->
                                    Text(
                                        text = "Speaker: $speaker",
                                        style = MaterialTheme.typography.labelSmall.copy(color = HUD_ACCENT_CYAN),
                                    )
                                }
                            }
                        }
                        Text(
                            text = formatLocalTime(voc.timestampMs),
                            style = MaterialTheme.typography.labelSmall.copy(color = Color.White.copy(alpha = 0.50f)),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CorrelationTimelineTabContent(cues: List<MultimodalCorrelationCue>) {
    if (cues.isEmpty()) {
        Text(
            text = "No motion + vocalization co-occurrence events recorded yet.",
            style = MaterialTheme.typography.bodyMedium.copy(color = Color.White.copy(alpha = 0.60f)),
            modifier = Modifier.padding(vertical = 24.dp),
        )
    } else {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .height(280.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(cues, key = { it.id }) { cue ->
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = if (cue.isUrgent) Color(0x66881337) else Color.White.copy(alpha = 0.08f),
                    ),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = cue.correlationSummary,
                                style = MaterialTheme.typography.labelMedium.copy(
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold,
                                ),
                            )
                            Text(
                                text = "Confidence: ${(cue.confidence * 100f).roundToInt()}% • Time: ${formatLocalTime(cue.timestampMs)}",
                                style = MaterialTheme.typography.labelSmall.copy(color = Color.White.copy(alpha = 0.70f)),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LayerVisibilityTabContent(
    visibility: HudLayerVisibility,
    onToggleLayer: (HudLayerVisibility) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(280.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Motion Tracking & Bounding Boxes", color = Color.White)
            Switch(
                checked = visibility.showMotion,
                onCheckedChange = { onToggleLayer(visibility.copy(showMotion = it)) },
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Audio & Non-Verbal Vocalizations", color = Color.White)
            Switch(
                checked = visibility.showAudioVocalization,
                onCheckedChange = { onToggleLayer(visibility.copy(showAudioVocalization = it)) },
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Live Captions & Subtitles", color = Color.White)
            Switch(
                checked = visibility.showCaptions,
                onCheckedChange = { onToggleLayer(visibility.copy(showCaptions = it)) },
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Host Telemetry & Health Details", color = Color.White)
            Switch(
                checked = visibility.showTelemetryDetails,
                onCheckedChange = { onToggleLayer(visibility.copy(showTelemetryDetails = it)) },
            )
        }
    }
}
