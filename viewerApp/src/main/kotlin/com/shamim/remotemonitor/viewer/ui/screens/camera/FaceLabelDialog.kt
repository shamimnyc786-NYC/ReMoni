package com.shamim.remotemonitor.viewer.ui.screens.camera

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.shamim.remotemonitor.family.BiometricModality
import com.shamim.remotemonitor.family.FamilyMember
import com.shamim.remotemonitor.family.MemberRole
import com.shamim.remotemonitor.analysis.PostureHeuristic
import com.shamim.remotemonitor.protocol.MotionSceneSummary
import com.shamim.remotemonitor.protocol.TrackedRegion
import com.shamim.remotemonitor.viewer.LiveFaceTrack
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Merges live host [LiveFaceTrack] recognition results onto [MotionSceneSummary] face regions
 * so recognized family member names appear directly on face boxes in the video HUD, and
 * ensures freshly reported faces remain visible and tappable even if absent from the last
 * motion summary frame.
 */
fun enrichMotionSummaryWithFaces(
    summary: MotionSceneSummary?,
    liveFaceTracks: Map<Int, LiveFaceTrack>,
    nowMs: Long = System.currentTimeMillis(),
    maxAgeMs: Long = 10_000L,
): MotionSceneSummary? {
    val freshTracks = liveFaceTracks.values.filter { (nowMs - it.receivedAtMs) <= maxAgeMs }
    if ((summary == null) && freshTracks.isEmpty()) return null

    val base = summary ?: MotionSceneSummary()
    if (freshTracks.isEmpty()) return base

    val usedTrackIds = HashSet<Int>()
    val enrichedRegions = base.regions.asSequence().map { region ->
        if (!region.kind.equals("face", ignoreCase = true)) {
            region
        } else {
            val matched = freshTracks.firstOrNull { (it.trackId == region.id) && (it.trackId > 0) }
                ?: freshTracks.maxByOrNull { t ->
                    faceBoxIoU(
                        region.left,
                        region.top,
                        region.right,
                        region.bottom,
                        t.boxLeft,
                        t.boxTop,
                        t.boxRight,
                        t.boxBottom,
                    )
                }?.takeIf { t ->
                    faceBoxIoU(
                        region.left,
                        region.top,
                        region.right,
                        region.bottom,
                        t.boxLeft,
                        t.boxTop,
                        t.boxRight,
                        t.boxBottom,
                    ) >= 0.30f
                }
            if (matched != null) {
                usedTrackIds.add(matched.trackId)
                if (matched.displayName.isNotBlank()) {
                    val postureLabel = when {
                        region.label.contains("laying down", ignoreCase = true) ->
                            "${matched.displayName} (laying down)"

                        PostureHeuristic.isRestingOrLayingDownLabel(region.label) ->
                            "${matched.displayName} (resting)"

                        else -> matched.displayName
                    }
                    region.copy(
                        id = if (matched.trackId > 0) matched.trackId else region.id,
                        label = postureLabel,
                        confidence = if (matched.similarity > 0f) matched.similarity else region.confidence,
                    )
                } else {
                    region
                }
            } else {
                region
            }
        }
    }.toMutableList()

    // Append any fresh face track not already represented in the motion summary
    for (track in freshTracks) {
        if (track.trackId in usedTrackIds) continue
        val w = (track.boxRight - track.boxLeft).coerceAtLeast(0f)
        val h = (track.boxBottom - track.boxTop).coerceAtLeast(0f)
        if ((w <= 0.01f) || (h <= 0.01f)) continue
        val alreadyCovered = enrichedRegions.any { r ->
            r.kind.equals("face", ignoreCase = true) &&
                    (faceBoxIoU(
                        r.left,
                        r.top,
                        r.right,
                        r.bottom,
                        track.boxLeft,
                        track.boxTop,
                        track.boxRight,
                        track.boxBottom,
                    ) >= 0.35f)
        }
        if (!alreadyCovered) {
            enrichedRegions.add(
                TrackedRegion(
                    id = track.trackId,
                    kind = "face",
                    label = track.displayName.ifBlank { "Face" },
                    confidence = if (track.similarity > 0f) track.similarity else track.qualityScore.coerceAtLeast(
                        0.75f,
                    ),
                    left = track.boxLeft,
                    top = track.boxTop,
                    right = track.boxRight,
                    bottom = track.boxBottom,
                ),
            )
        }
    }

    return base.copy(
        regions = enrichedRegions,
        faceCount = enrichedRegions.count { it.kind.equals("face", ignoreCase = true) },
    )
}

/**
 * Pure hit-test mapping a local canvas tap ([tapOffset]) onto the ContentScale.Fit display rect
 * of a video frame to find the tapped [TrackedRegion], including generous touch padding
 * around the box and its floating label pill above the box.
 */
fun hitTestRegion(
    tapOffset: Offset,
    canvasSize: IntSize,
    frameWidth: Int,
    frameHeight: Int,
    regions: List<TrackedRegion>,
    touchPaddingPx: Float = 24f,
    topLabelPaddingPx: Float = 42f,
): TrackedRegion? {
    if ((frameWidth <= 0) || (frameHeight <= 0) || (canvasSize.width <= 0) || (canvasSize.height <= 0)) {
        return null
    }
    if (regions.isEmpty()) return null

    val fitScale = min(
        canvasSize.width.toFloat() / frameWidth.toFloat(),
        canvasSize.height.toFloat() / frameHeight.toFloat(),
    )
    val dispW = frameWidth * fitScale
    val dispH = frameHeight * fitScale
    val originX = (canvasSize.width - dispW) / 2f
    val originY = (canvasSize.height - dispH) / 2f

    var bestRegion: TrackedRegion? = null
    var bestArea = Float.MAX_VALUE
    var bestDistance = Float.MAX_VALUE
    for (region in regions) {
        val regLeft = if (region.left.isFinite()) region.left.coerceIn(0f, 1f) else 0f
        val regTop = if (region.top.isFinite()) region.top.coerceIn(0f, 1f) else 0f
        val regRight = if (region.right.isFinite()) region.right.coerceIn(0f, 1f) else 0f
        val regBottom = if (region.bottom.isFinite()) region.bottom.coerceIn(0f, 1f) else 0f

        val left = originX + regLeft * dispW
        val top = originY + regTop * dispH
        val right = originX + regRight * dispW
        val bottom = originY + regBottom * dispH
        if (right <= left || bottom <= top) continue

        // Fit's centered display rect is the exact same transform used by the video surface.
        // Keep a modest touch target around small boxes and their label pills.
        val hitLeft = left - touchPaddingPx
        val hitTop = top - max(touchPaddingPx, topLabelPaddingPx)
        val hitRight = right + touchPaddingPx
        val hitBottom = bottom + touchPaddingPx
        if (tapOffset.x !in hitLeft..hitRight || tapOffset.y !in hitTop..hitBottom) continue

        val area = (right - left) * (bottom - top)
        val cx = (left + right) * 0.5f
        val cy = (top + bottom) * 0.5f
        val distance = hypot((tapOffset.x - cx).toDouble(), (tapOffset.y - cy).toDouble()).toFloat()
        if (area < bestArea || (area == bestArea && distance < bestDistance)) {
            bestArea = area
            bestDistance = distance
            bestRegion = region
        }
    }
    return bestRegion
}

private fun faceBoxIoU(
    l1: Float, t1: Float, r1: Float, b1: Float,
    l2: Float, t2: Float, r2: Float, b2: Float,
): Float {
    val interL = max(l1, l2)
    val interT = max(t1, t2)
    val interR = min(r1, r2)
    val interB = min(b1, b2)
    val interW = (interR - interL).coerceAtLeast(0f)
    val interH = (interB - interT).coerceAtLeast(0f)
    val interArea = interW * interH
    if (interArea <= 0f) return 0f
    val area1 = ((r1 - l1).coerceAtLeast(0f)) * ((b1 - t1).coerceAtLeast(0f))
    val area2 = ((r2 - l2).coerceAtLeast(0f)) * ((b2 - t2).coerceAtLeast(0f))
    val union = area1 + area2 - interArea
    return if (union > 0f) interArea / union else 0f
}

/**
 * Compact modal dialog opened when the user taps a face bounding box on the full or live video
 * screen. Lets the user assign an existing family member or create and enroll a new person in
 * one step without leaving fullscreen video.
 */
@Composable
fun FaceLabelDialog(
    faceRegion: TrackedRegion,
    familyMembers: List<FamilyMember>,
    templateCounts: Map<String, Map<BiometricModality, Int>>,
    isSubmitting: Boolean,
    onDismiss: () -> Unit,
    onAssignExisting: (memberId: String) -> Unit,
    onCreateAndAssign: (name: String, role: MemberRole) -> Unit,
) {
    var selectedMemberId by remember(faceRegion.id, familyMembers) {
        mutableStateOf(
            familyMembers.firstOrNull {
                it.displayName.equals(faceRegion.label, ignoreCase = true)
            }?.memberId,
        )
    }
    var newPersonName by remember(faceRegion.id) { mutableStateOf("") }
    var newPersonRole by remember(faceRegion.id) { mutableStateOf(MemberRole.PARENT) }

    val trimmedNewName = newPersonName.trim()
    val canSubmit =
        !isSubmitting && (trimmedNewName.isNotEmpty() || !selectedMemberId.isNullOrBlank())

    AlertDialog(
        onDismissRequest = { if (!isSubmitting) onDismiss() },
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = if (faceRegion.id > 0) "Label Face #${faceRegion.id}" else "Label Face",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "Detected: ${faceRegion.label.ifBlank { "Face" }}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (familyMembers.isNotEmpty()) {
                    Text(
                        text = "Assign to family member",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        familyMembers.forEach { member ->
                            val isSelected =
                                selectedMemberId == member.memberId && trimmedNewName.isEmpty()
                            val faceCount = templateCounts[member.memberId]
                                ?.get(BiometricModality.FACE_ARCFACE) ?: 0
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = if (isSelected) {
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                                },
                                border = BorderStroke(
                                    width = 1.dp,
                                    color = if (isSelected) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.outlineVariant
                                    },
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = !isSubmitting) {
                                        selectedMemberId = member.memberId
                                        newPersonName = ""
                                    },
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    RadioButton(
                                        selected = isSelected,
                                        onClick = {
                                            if (!isSubmitting) {
                                                selectedMemberId = member.memberId
                                                newPersonName = ""
                                            }
                                        },
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = member.displayName,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = "${member.role.name} • $faceCount face sample${if (faceCount == 1) "" else "s"}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }
                    HorizontalDivider()
                }

                Text(
                    text = if (familyMembers.isEmpty()) "Add person & label face" else "Or add a new person",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    val quickFacePresets = listOf(
                        "Front Camera" to MemberRole.GUEST,
                        "Mother" to MemberRole.PARENT,
                        "Father" to MemberRole.PARENT,
                        "Brother" to MemberRole.CHILD,
                    )
                    quickFacePresets.forEach { preset ->
                        val presetName = preset.first
                        val presetRole = preset.second
                        FilterChip(
                            selected = newPersonName.equals(presetName, ignoreCase = true),
                            onClick = {
                                if (!isSubmitting) {
                                    newPersonName = presetName
                                    newPersonRole = presetRole
                                    selectedMemberId = null
                                }
                            },
                            label = {
                                Text(
                                    presetName,
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            },
                        )
                    }
                }
                OutlinedTextField(
                    value = newPersonName,
                    onValueChange = {
                        newPersonName = it
                        if (it.isNotBlank()) selectedMemberId = null
                    },
                    label = { Text("Person name (e.g. Mother, Father, Brother)") },
                    singleLine = true,
                    enabled = !isSubmitting,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (trimmedNewName.isNotEmpty() || familyMembers.isEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        MemberRole.entries.forEach { role ->
                            FilterChip(
                                selected = newPersonRole == role,
                                onClick = { if (!isSubmitting) newPersonRole = role },
                                label = {
                                    Text(
                                        role.name,
                                        style = MaterialTheme.typography.labelSmall,
                                    )
                                },
                            )
                        }
                    }
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isSubmitting,
            ) {
                Text("Cancel")
            }
        },
        confirmButton = {
            Button(
                enabled = canSubmit,
                onClick = {
                    if (trimmedNewName.isNotEmpty()) {
                        onCreateAndAssign(trimmedNewName, newPersonRole)
                    } else {
                        selectedMemberId?.let(onAssignExisting)
                    }
                },
            ) {
                if (isSubmitting) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Labeling…")
                } else {
                    Text(if (trimmedNewName.isNotEmpty()) "Add & Label Face" else "Label Face")
                }
            }
        },
    )
}
