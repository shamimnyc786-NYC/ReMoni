package com.shamim.remotemonitor.ui.screens.host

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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import com.shamim.remotemonitor.analysis.UnifiedHudState
import kotlin.math.roundToInt

/**
 * Compact collapsible multimodal HUD strip for the Android host control center.
 * Displays real-time audio levels, active vocalization/correlation alerts,
 * and quick layer toggle switches (Motion, Audio, Captions) without blocking viewport.
 */
@Composable
fun HostMultimodalHudStrip(
    hudState: UnifiedHudState,
    onToggleLayer: (HudLayerVisibility) -> Unit,
    modifier: Modifier = Modifier,
) {
    var isExpanded by remember { mutableStateOf(false) }
    val visibility = hudState.hudLayerVisibility

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp),
        shape = RoundedCornerShape(12.dp),
        color = Color(0xEE0F172A),
        tonalElevation = 4.dp,
        border = androidx.compose.foundation.BorderStroke(1.dp, Color(0x3338BDF8)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            // Header row: Collapsed status bar with audio meter and expand/collapse toggle
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { isExpanded = !isExpanded },
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val audioState = hudState.audioState
                    val meterColor = when {
                        audioState.levelDb >= -18f -> Color(0xFFFF4444)
                        audioState.vadActive -> Color(0xFFFFC107)
                        audioState.levelDb >= -42f -> Color(0xFF00BCD4)
                        else -> Color.White.copy(alpha = 0.35f)
                    }
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(meterColor),
                    )
                    Text(
                        text = hudState.activeCorrelation?.correlationSummary
                            ?: audioState.latestVocalization?.let { "${it.category.iconEmoji} ${it.label}" }
                            ?: if (audioState.vadActive) "VAD Active" else "HUD Standby",
                        style = MaterialTheme.typography.labelSmall.copy(
                            color = Color.White,
                            fontWeight = FontWeight.Medium,
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }

                Text(
                    text = if (isExpanded) "▲ Less" else "▼ Layers (${listOf(visibility.showMotion, visibility.showAudioVocalization, visibility.showCaptions).count { it }}/3)",
                    style = MaterialTheme.typography.labelSmall.copy(
                        color = Color(0xFF38BDF8),
                        fontSize = 11.sp,
                    ),
                )
            }

            // Expanded panel: Layer toggles and detailed status
            if (isExpanded) {
                Spacer(modifier = Modifier.height(2.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    HudChipToggle(
                        label = "Motion",
                        active = visibility.showMotion,
                        onClick = { onToggleLayer(visibility.copy(showMotion = !visibility.showMotion)) },
                    )
                    HudChipToggle(
                        label = "Audio",
                        active = visibility.showAudioVocalization,
                        onClick = { onToggleLayer(visibility.copy(showAudioVocalization = !visibility.showAudioVocalization)) },
                    )
                    HudChipToggle(
                        label = "Captions",
                        active = visibility.showCaptions,
                        onClick = { onToggleLayer(visibility.copy(showCaptions = !visibility.showCaptions)) },
                    )
                }

                // Recent correlation summary pills
                hudState.activeCorrelation?.let { cue ->
                    Spacer(modifier = Modifier.height(2.dp))
                    Surface(
                        color = if (cue.isUrgent) Color(0xEE881337) else Color(0xEB1E293B),
                        shape = RoundedCornerShape(6.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 6.dp, vertical = 3.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = cue.correlationSummary,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    color = Color.White,
                                    fontSize = 10.sp,
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${(cue.confidence * 100f).roundToInt()}%",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    color = Color.White.copy(alpha = 0.8f),
                                    fontSize = 10.sp,
                                ),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun HudChipToggle(
    label: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier.clickable(onClick = onClick),
        shape = RoundedCornerShape(8.dp),
        color = if (active) Color(0xFF0284C7) else Color(0xFF334155),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                color = Color.White,
                fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                fontSize = 11.sp,
            ),
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}
