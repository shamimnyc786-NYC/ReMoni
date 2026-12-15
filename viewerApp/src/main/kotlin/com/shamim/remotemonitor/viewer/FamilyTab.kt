package com.shamim.remotemonitor.viewer

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import com.shamim.remotemonitor.ui.StatusPill
import com.shamim.remotemonitor.viewer.ui.screens.dashboard.DashboardIcons
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.shamim.remotemonitor.family.BiometricModality
import com.shamim.remotemonitor.family.MemberRole

@Composable
fun FamilyTab(
    state: ViewerUiState,
    onCreateMember: (String, MemberRole, String) -> Unit,
    onDeleteMember: (String) -> Unit,
    onSaveAliases: (String, String) -> Unit,
    onEnrollVoice: (String) -> Unit,
    onEnrollFace: (String) -> Unit,
    onWipe: (String) -> Unit,
    onSearchQuery: (String) -> Unit,
    onSearch: () -> Unit,
    onMatrixRange: (Int) -> Unit,
    onRetention: (Int) -> Unit,
    onRefresh: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Family & Interactions", style = MaterialTheme.typography.titleLarge)
                OutlinedButton(onClick = onRefresh) { Text("Refresh") }
            }
            if (state.familyStatus.isNotBlank()) {
                Text(
                    state.familyStatus,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
        item {
            MembersCard(
                state = state,
                onDeleteMember = onDeleteMember,
                onSaveAliases = onSaveAliases,
                onEnrollVoice = onEnrollVoice,
                onEnrollFace = onEnrollFace,
                onWipe = onWipe,
            )
        }
        item { AddMemberCard(onCreateMember = onCreateMember) }
        item {
            TimelineCard(
                state = state,
                onSearchQuery = onSearchQuery,
                onSearch = onSearch,
            )
        }
        item { PresenceCard(state = state) }
        item {
            MatrixCard(
                state = state,
                onMatrixRange = onMatrixRange,
            )
        }
        item {
            RetentionCard(
                retentionDays = state.retentionDays,
                onRetention = onRetention,
            )
        }
    }
}

@Composable
private fun MembersCard(
    state: ViewerUiState,
    onDeleteMember: (String) -> Unit,
    onSaveAliases: (String, String) -> Unit,
    onEnrollVoice: (String) -> Unit,
    onEnrollFace: (String) -> Unit,
    onWipe: (String) -> Unit,
) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                "Members (${state.familyMembers.size})",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            if (state.familyMembers.isEmpty()) {
                Text(
                    "No members yet — add one below, then enroll voice and face.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            state.familyMembers.forEach { member ->
                MemberRow(
                    memberId = member.memberId,
                    displayName = member.displayName,
                    role = member.role,
                    aliases = member.aliases,
                    voiceCount = state.familyTemplateCounts[member.memberId]?.get(BiometricModality.VOICE_SPEAKER) ?: 0,
                    faceCount = state.familyTemplateCounts[member.memberId]?.get(BiometricModality.FACE_ARCFACE) ?: 0,
                    onDeleteMember = onDeleteMember,
                    onSaveAliases = onSaveAliases,
                    onEnrollVoice = onEnrollVoice,
                    onEnrollFace = onEnrollFace,
                    onWipe = onWipe,
                )
            }
        }
    }
}

@Composable
private fun MemberRow(
    memberId: String,
    displayName: String,
    role: MemberRole,
    aliases: List<String>,
    voiceCount: Int,
    faceCount: Int,
    onDeleteMember: (String) -> Unit,
    onSaveAliases: (String, String) -> Unit,
    onEnrollVoice: (String) -> Unit,
    onEnrollFace: (String) -> Unit,
    onWipe: (String) -> Unit,
) {
    var aliasesText by remember(memberId) { mutableStateOf(aliases.joinToString(", ")) }
    var showMenu by remember { mutableStateOf(value = false) }
    var showConfirmDelete by remember { mutableStateOf(value = false) }
    var showConfirmWipe by remember { mutableStateOf(value = false) }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(displayName, fontWeight = FontWeight.Bold)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(role.name, style = MaterialTheme.typography.labelMedium)
                    Box {
                        IconButton(onClick = { showMenu = true }) {
                            Icon(
                                imageVector = DashboardIcons.Tune,
                                contentDescription = "Member options",
                            )
                        }
                        DropdownMenu(
                            expanded = showMenu,
                            onDismissRequest = { showMenu = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text("Wipe Biometrics", color = MaterialTheme.colorScheme.error) },
                                onClick = {
                                    showMenu = false
                                    showConfirmWipe = true
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Delete Member", color = MaterialTheme.colorScheme.error) },
                                onClick = {
                                    showMenu = false
                                    showConfirmDelete = true
                                },
                            )
                        }
                    }
                }
            }

            // Status Badges
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StatusPill(
                    label = if (voiceCount > 0) "Voice: Enrolled ($voiceCount)" else "Voice: Not Enrolled",
                    active = voiceCount > 0,
                )
                StatusPill(
                    label = if (faceCount > 0) "Face: Enrolled ($faceCount)" else "Face: Not Enrolled",
                    active = faceCount > 0,
                )
            }

            OutlinedTextField(
                value = aliasesText,
                onValueChange = { aliasesText = it },
                label = { Text("Aliases (comma separated, bilingual ok)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                OutlinedButton(onClick = { onEnrollVoice(memberId) }) { Text("Enroll Voice") }
                OutlinedButton(onClick = { onEnrollFace(memberId) }) { Text("Enroll Face") }
                OutlinedButton(onClick = { onSaveAliases(memberId, aliasesText) }) { Text("Save Aliases") }
            }
        }
    }

    if (showConfirmWipe) {
        AlertDialog(
            onDismissRequest = { showConfirmWipe = false },
            title = { Text("Wipe Biometrics for $displayName?") },
            text = { Text("This will delete all enrolled voice and face templates for $displayName.") },
            confirmButton = {
                Button(
                    colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                    ),
                    onClick = {
                        onWipe(memberId)
                        showConfirmWipe = false
                    },
                ) {
                    Text("Wipe Biometrics")
                }
            },
            dismissButton = {
                TextButton(onClick = { showConfirmWipe = false }) { Text("Cancel") }
            },
        )
    }

    if (showConfirmDelete) {
        AlertDialog(
            onDismissRequest = { showConfirmDelete = false },
            title = { Text("Delete Member $displayName?") },
            text = { Text("This will permanently delete $displayName and all associated biometric profiles.") },
            confirmButton = {
                Button(
                    colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                    ),
                    onClick = {
                        onDeleteMember(memberId)
                        showConfirmDelete = false
                    },
                ) {
                    Text("Delete Member")
                }
            },
            dismissButton = {
                TextButton(onClick = { showConfirmDelete = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun AddMemberCard(
    onCreateMember: (String, MemberRole, String) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var role by remember { mutableStateOf(MemberRole.PARENT) }
    var aliases by remember { mutableStateOf("") }
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                "Add Member",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Display name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                MemberRole.entries.forEach { entry ->
                    FilterChip(
                        selected = role == entry,
                        onClick = { role = entry },
                        label = { Text(entry.name) },
                    )
                }
            }
            OutlinedTextField(
                value = aliases,
                onValueChange = { aliases = it },
                label = { Text("Aliases (comma separated)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                onClick = {
                    onCreateMember(name, role, aliases)
                    name = ""
                    aliases = ""
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Add")
            }
        }
    }
}

@Composable
private fun TimelineCard(
    state: ViewerUiState,
    onSearchQuery: (String) -> Unit,
    onSearch: () -> Unit,
) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                "Interaction Timeline",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = state.familySearchQuery,
                    onValueChange = onSearchQuery,
                    label = { Text("Search transcripts (EN/বাং)") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Button(onClick = onSearch) { Text("Go") }
            }
            if (state.familySearchHits.isNotEmpty()) {
                Text(
                    "Results (${state.familySearchHits.size})",
                    style = MaterialTheme.typography.labelLarge,
                )
                state.familySearchHits.take(10).forEach { hit ->
                    val snippet = state.familySearchSnippets[hit.interactionId]
                    Text(
                        "• ${(snippet?.summaryText.orEmpty().ifBlank { snippet?.transcriptText.orEmpty() }).take(120)}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            if (state.familyTimeline.isEmpty()) {
                Text(
                    "No interactions logged yet.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                state.familyTimeline.take(15).forEach { interaction ->
                    Text(
                        "• ${interaction.interactionType.name} • ${formatTime(interaction.startedAtMs)}" +
                            (interaction.summaryText.take(100).takeIf { it.isNotBlank() }?.let { " — $it" }.orEmpty()),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }
}

@Composable
private fun PresenceCard(state: ViewerUiState) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                "Now Present (${state.familyPresence.size})",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            if (state.familyPresence.isEmpty()) {
                Text(
                    "Nobody currently detected.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                state.familyPresence.forEach { session ->
                    val name = state.familyPresenceNames[session.memberId] ?: session.memberId.take(8)
                    val room = session.roomId?.takeIf { it.isNotBlank() }?.let { " • $it" }.orEmpty()
                    Text(
                        "• $name — ${session.recognitionSource.name}$room • since ${formatTime(session.enteredAtMs)}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }
}

@Composable
private fun MatrixCard(
    state: ViewerUiState,
    onMatrixRange: (Int) -> Unit,
) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Interaction Matrix",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(7, 30).forEach { days ->
                        FilterChip(
                            selected = state.familyMatrixDays == days,
                            onClick = { onMatrixRange(days) },
                            label = { Text("${days}d") },
                        )
                    }
                }
            }
            if (state.familyMatrix.isEmpty()) {
                Text(
                    "No edges in range yet.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                val names = state.familyMembers.associateBy({ it.memberId }) { it.displayName }
                state.familyMatrix.groupBy { it.dayStartMs }.toSortedMap().forEach { entry ->
                    val day = entry.key
                    val cells = entry.value
                    Text(
                        formatDay(day),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.secondary,
                    )
                    cells.asSequence().sortedByDescending { it.totalWeight }.take(12).forEach { cell ->
                        val from = names[cell.fromMemberId] ?: cell.fromMemberId.take(8)
                        val to = names[cell.toMemberId] ?: cell.toMemberId.take(8)
                        Text(
                            "$from → $to: ${cell.edgeType.name} ×${cell.edgeCount}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RetentionCard(
    retentionDays: Int,
    onRetention: (Int) -> Unit,
) {
    var sliderValue by remember(retentionDays) { mutableFloatStateOf(retentionDays.toFloat()) }
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                "Privacy & Retention",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                "Keep forensic media for ${sliderValue.toInt()} days (structured metadata is always kept).",
                style = MaterialTheme.typography.bodySmall,
            )
            @Suppress("DEPRECATION")
            Slider(
                value = sliderValue,
                onValueChange = { sliderValue = it },
                valueRange = 1f..365f,
                onValueChangeFinished = { onRetention(sliderValue.toInt()) },
            )
        }
    }
}

private fun formatTime(epochMs: Long): String =
    DateFormat.format("MM-dd HH:mm", epochMs).toString()

private fun formatDay(dayStartMs: Long): String =
    DateFormat.format("MM-dd (EEE)", dayStartMs).toString()
