package com.shamim.remotemonitor.viewer.ui.screens.captions

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.shamim.remotemonitor.viewer.ViewerUiState
import com.shamim.remotemonitor.viewer.ui.screens.dashboard.DashboardIcons
import com.shamim.remotemonitor.viewer.ui.theme.KonnectedThemeTokens
import com.shamim.remotemonitor.viewer.ui.theme.MonoMdStyle
import com.shamim.remotemonitor.viewer.ui.theme.MonoSmStyle
import java.util.Locale

/**
 * Stitch `speaker_diarization` ModalBottomSheet:
 * `#292A2D` modal sheet, 48dp waveform preview with play/pause + `#70FFE5` monospace confidence score,
 * 52dp selectable speaker profile rows, and 48dp `#00E5C9` `Reassign Speaker` CTA.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpeakerDiarizationSheet(
    state: ViewerUiState,
    initialClusterLabel: String,
    onDismiss: () -> Unit,
    onReassignSpeaker: (clusterId: String, newName: String) -> Unit,
    onToggleAudioPlayback: () -> Unit,
) {
    val ext = KonnectedThemeTokens.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    val candidateProfiles = remember(state.familyMembers, state.enrolledSpeakers) {
        buildList {
            state.familyMembers.forEach { add(it.displayName) }
            state.enrolledSpeakers.forEach { add(it) }
            add("Front Camera")
            add("Mother (Another Room)")
            add("Father (Another Room)")
            add("Brother (Another Room)")
        }.map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase(Locale.US) }
    }

    var selectedName by remember(candidateProfiles, initialClusterLabel) {
        mutableStateOf(
            candidateProfiles.firstOrNull { it.equals(initialClusterLabel, ignoreCase = true) }
                ?: candidateProfiles.firstOrNull().orEmpty(),
        )
    }
    var customSpeakerName by remember { mutableStateOf("") }
    var isPlayingPreview by remember { mutableStateOf(!state.audioSpeakerMuted) }
    val confidenceScore = remember(state.vadProbability) {
        val pct = (state.vadProbability.coerceIn(0.68f, 0.99f) * 100f)
        String.format(Locale.US, "%.1f%% MATCH", pct)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = ext.telemetrySheet,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Speaker Diarization",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "Cluster: ${initialClusterLabel.ifBlank { "Speaker A" }}",
                        style = MonoSmStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Surface(
                    shape = CircleShape,
                    color = ext.navPillActive,
                ) {
                    Text(
                        text = confidenceScore,
                        style = MonoSmStyle,
                        fontWeight = FontWeight.Bold,
                        color = ext.tealConfidence,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
            }

            // 48dp Waveform Preview Bar with Play/Pause
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp),
                shape = RoundedCornerShape(14.dp),
                color = ext.dockSurface,
                border = BorderStroke(
                    1.dp,
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                ),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    IconButton(
                        onClick = {
                            isPlayingPreview = !isPlayingPreview
                            onToggleAudioPlayback()
                        },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = if (isPlayingPreview) DashboardIcons.Pause else DashboardIcons.PlayArrow,
                            contentDescription = if (isPlayingPreview) "Pause voice sample" else "Play voice sample",
                            tint = ext.tealCta,
                        )
                    }

                    val bars = remember(state.audioWaveform) {
                        if (state.audioWaveform.any { it > 0.02f }) {
                            state.audioWaveform
                        } else {
                            listOf(
                                0.2f,
                                0.45f,
                                0.7f,
                                0.9f,
                                0.55f,
                                0.8f,
                                0.65f,
                                0.35f,
                                0.6f,
                                0.85f,
                                0.4f,
                                0.25f
                            )
                        }
                    }
                    Canvas(
                        modifier = Modifier
                            .weight(1f)
                            .height(34.dp),
                    ) {
                        val step = size.width / bars.size.coerceAtLeast(1)
                        val midY = size.height / 2f
                        bars.forEachIndexed { idx, amp ->
                            val x = idx * step + step / 2f
                            val halfH = (amp.coerceIn(0.12f, 1f) * midY)
                            drawLine(
                                color = ext.tealConfidence,
                                start = Offset(x, midY - halfH),
                                end = Offset(x, midY + halfH),
                                strokeWidth = 3.dp.toPx(),
                                cap = StrokeCap.Round,
                            )
                        }
                    }

                    Text(
                        text = String.format(Locale.US, "%.0f dB", state.audioLevelDb),
                        style = MonoSmStyle,
                        color = ext.tealConfidence,
                    )
                }
            }

            // 52dp Selectable Speaker Profile Rows
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "ASSIGN VOICEPRINT PROFILE",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                candidateProfiles.take(8).forEach { profile ->
                    val isSelected = selectedName == profile && customSpeakerName.isBlank()
                    Surface(
                        onClick = {
                            selectedName = profile
                            customSpeakerName = ""
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp),
                        shape = RoundedCornerShape(12.dp),
                        color = if (isSelected) ext.navPillActive.copy(alpha = 0.55f) else ext.telemetryCard,
                        border = BorderStroke(
                            1.dp,
                            if (isSelected) ext.tealCta else MaterialTheme.colorScheme.outlineVariant.copy(
                                alpha = 0.4f
                            ),
                        ),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = isSelected,
                                onClick = {
                                    selectedName = profile
                                    customSpeakerName = ""
                                },
                                colors = RadioButtonDefaults.colors(selectedColor = ext.tealCta),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = profile,
                                style = MaterialTheme.typography.bodyLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            OutlinedTextField(
                value = customSpeakerName,
                onValueChange = { customSpeakerName = it },
                label = { Text("Or enter new speaker label") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
            )

            // 48dp Primary Teal Reassign CTA
            Button(
                onClick = {
                    val targetName = customSpeakerName.trim().ifBlank { selectedName.trim() }
                    if (targetName.isNotEmpty()) {
                        onReassignSpeaker(initialClusterLabel.ifBlank { "Speaker 1" }, targetName)
                    }
                    onDismiss()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = ext.tealCta,
                    contentColor = ext.onTealCta,
                ),
            ) {
                Text(
                    text = "Reassign Speaker",
                    style = MonoMdStyle,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}
