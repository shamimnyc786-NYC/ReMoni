package com.shamim.remotemonitor.viewer

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Button
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import com.shamim.remotemonitor.analysis.FusionJudgePreference
import com.shamim.remotemonitor.analysis.AudioDsp
import com.shamim.remotemonitor.analysis.EnsembleTranscriptionResult
import com.shamim.remotemonitor.analysis.OpenAiAudioTransport
import com.shamim.remotemonitor.analysis.TranscriberProviderId
import com.shamim.remotemonitor.analysis.TranscriptLanguageMode
import com.shamim.remotemonitor.analysis.TranscriptionCombineMode
import com.shamim.remotemonitor.ui.StatusPill
import java.util.Locale

private enum class ConfigTab(val label: String) {
    GOOGLE("Google"),
    MUSE_AI("Muse AI"),
    FREE_LLM_API("FreeLLMAPI"),
    HUGGING_FACE("HuggingFace"),
    NVIDIA("NVIDIA"),
    PIPELINE("Pipeline"),
}

/**
 * Stable, video-frame-independent state slice for [GoldStandardTranscriberCard] so 30 FPS
 * camera frames and audio waveform ticks never trigger unnecessary recompositions here.
 */
@Immutable
data class TranscriberCardUiState(
    val transcriberConfig: TranscriberConfig = TranscriberConfig(),
    val isTranscribing: Boolean = false,
    val continuousTranscribe: Boolean = false,
    val latestTranscript: String = "",
    val lastTranscriptionResult: EnsembleTranscriptionResult? = null,
    val testingProvider: TranscriberProviderId? = null,
    val providerTestStatuses: Map<TranscriberProviderId, String> = emptyMap(),
) {
    companion object {
        fun fromViewerState(state: ViewerUiState): TranscriberCardUiState = TranscriberCardUiState(
            transcriberConfig = state.transcriberConfig,
            isTranscribing = state.isTranscribing,
            continuousTranscribe = state.continuousTranscribe,
            latestTranscript = state.latestTranscript,
            lastTranscriptionResult = state.lastTranscriptionResult,
            testingProvider = state.testingProvider,
            providerTestStatuses = state.providerTestStatuses,
        )
    }
}

@Composable
fun GoldStandardTranscriberCard(
    state: ViewerUiState,
    micLive: Boolean,
    onCombineModeChange: (TranscriptionCombineMode) -> Unit,
    onToggleProviderChip: (TranscriberProviderId) -> Unit,
    onSetPrimaryProvider: (TranscriberProviderId) -> Unit,
    onSetProviderEnabled: (TranscriberProviderId, Boolean) -> Unit,
    onProviderApiKeyChange: (TranscriberProviderId, String) -> Unit,
    onProviderBaseUrlChange: (TranscriberProviderId, String) -> Unit,
    onProviderModelChange: (TranscriberProviderId, String) -> Unit,
    onProviderTransportChange: (TranscriberProviderId, OpenAiAudioTransport) -> Unit,
    onTestProvider: (TranscriberProviderId) -> Unit,
    onFusionJudgeChange: (FusionJudgePreference) -> Unit,
    onLanguageModeChange: (TranscriptLanguageMode) -> Unit,
    onClipSecondsChange: (Int) -> Unit,
    onVadTrimChange: (Boolean) -> Unit,
    onContextCarryoverChange: (Boolean) -> Unit,
    onTranscribeNow: () -> Unit,
    onContinuousTranscribeChange: (Boolean) -> Unit,
) {
    val cardState = remember(
        state.transcriberConfig,
        state.isTranscribing,
        state.continuousTranscribe,
        state.latestTranscript,
        state.lastTranscriptionResult,
        state.testingProvider,
        state.providerTestStatuses,
    ) {
        TranscriberCardUiState.fromViewerState(state)
    }
    GoldStandardTranscriberCard(
        state = cardState,
        micLive = micLive,
        onCombineModeChange = onCombineModeChange,
        onToggleProviderChip = onToggleProviderChip,
        onSetPrimaryProvider = onSetPrimaryProvider,
        onSetProviderEnabled = onSetProviderEnabled,
        onProviderApiKeyChange = onProviderApiKeyChange,
        onProviderBaseUrlChange = onProviderBaseUrlChange,
        onProviderModelChange = onProviderModelChange,
        onProviderTransportChange = onProviderTransportChange,
        onTestProvider = onTestProvider,
        onFusionJudgeChange = onFusionJudgeChange,
        onLanguageModeChange = onLanguageModeChange,
        onClipSecondsChange = onClipSecondsChange,
        onVadTrimChange = onVadTrimChange,
        onContextCarryoverChange = onContextCarryoverChange,
        onTranscribeNow = onTranscribeNow,
        onContinuousTranscribeChange = onContinuousTranscribeChange,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GoldStandardTranscriberCard(
    state: TranscriberCardUiState,
    micLive: Boolean,
    onCombineModeChange: (TranscriptionCombineMode) -> Unit,
    onToggleProviderChip: (TranscriberProviderId) -> Unit,
    onSetPrimaryProvider: (TranscriberProviderId) -> Unit,
    onSetProviderEnabled: (TranscriberProviderId, Boolean) -> Unit,
    onProviderApiKeyChange: (TranscriberProviderId, String) -> Unit,
    onProviderBaseUrlChange: (TranscriberProviderId, String) -> Unit,
    onProviderModelChange: (TranscriberProviderId, String) -> Unit,
    onProviderTransportChange: (TranscriberProviderId, OpenAiAudioTransport) -> Unit,
    onTestProvider: (TranscriberProviderId) -> Unit,
    onFusionJudgeChange: (FusionJudgePreference) -> Unit,
    @Suppress("UNUSED_PARAMETER") onLanguageModeChange: (TranscriptLanguageMode) -> Unit,
    onClipSecondsChange: (Int) -> Unit,
    onVadTrimChange: (Boolean) -> Unit,
    onContextCarryoverChange: (Boolean) -> Unit,
    onTranscribeNow: () -> Unit,
    onContinuousTranscribeChange: (Boolean) -> Unit,
) {
    val cfg = state.transcriberConfig
    val readyProviders = remember(cfg) { cfg.activeReadyProviders() }
    val hasReady = readyProviders.isNotEmpty()

    var showConfig by remember { mutableStateOf(!hasReady) }
    var activeConfigTab by remember { mutableStateOf(ConfigTab.GOOGLE) }
    var revealKeys by remember { mutableStateOf(value = false) }
    var showEngineBreakdown by remember { mutableStateOf(value = false) }

    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "AI Audio Transcriber",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = cfg.combineMode.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(onClick = { showConfig = !showConfig }) {
                    Text(if (showConfig) "Hide Setup" else "Configure APIs")
                }
            }

            // Status summary pill row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StatusPill(
                    label = if (hasReady) {
                        "${cfg.combineMode.label} • ${readyProviders.size} ready"
                    } else {
                        "Configure an API"
                    },
                    active = hasReady,
                )
                if (hasReady) {
                    Text(
                        text = readyProviders.joinToString(" + ") { it.shortLabel },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            // Combine / Execution Mode selector
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                TranscriptionCombineMode.entries.forEach { mode ->
                    FilterChip(
                        selected = cfg.combineMode == mode,
                        onClick = { onCombineModeChange(mode) },
                        label = { Text(mode.label) },
                    )
                }
            }

            // Active Provider toggle chips (combine any subset or switch primary in Single mode)
            Text(
                text = if (cfg.combineMode == TranscriptionCombineMode.SINGLE) {
                    "Active Engine (tap to switch)"
                } else {
                    "Combined Engines (tap to include/exclude)"
                },
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                TranscriberProviderId.entries.forEach { id ->
                    val p = cfg.provider(id)
                    val configured = p.isConfigured(id)
                    val isSelected = if (cfg.combineMode == TranscriptionCombineMode.SINGLE) {
                        cfg.primaryProvider == id
                    } else {
                        p.enabled
                    }
                    val prefix = when {
                        (cfg.primaryProvider == id) && isSelected && configured -> "★ "
                        isSelected && configured -> "✓ "
                        isSelected && !configured -> "! "
                        else -> ""
                    }
                    FilterChip(
                        selected = isSelected,
                        onClick = {
                            onToggleProviderChip(id)
                            if (!configured) {
                                showConfig = true
                                activeConfigTab = id.toConfigTab()
                            }
                        },
                        label = { Text("$prefix${id.shortLabel}") },
                    )
                }
            }

            // Multi-Provider Configuration Modal Sheet
            if (showConfig) {
                ModalBottomSheet(
                    onDismissRequest = { showConfig = false },
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "Transcriber Settings & API Configuration",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            ConfigTab.entries.forEach { tab ->
                                FilterChip(
                                    selected = activeConfigTab == tab,
                                    onClick = { activeConfigTab = tab },
                                    label = { Text(tab.label, maxLines = 1) },
                                )
                            }
                        }

                        HorizontalDivider()

                        if (activeConfigTab == ConfigTab.PIPELINE) {
                            PipelineSettingsPanel(
                                cfg = cfg,
                                onFusionJudgeChange = onFusionJudgeChange,
                                onClipSecondsChange = onClipSecondsChange,
                                onVadTrimChange = onVadTrimChange,
                                onContextCarryoverChange = onContextCarryoverChange,
                            )
                        } else {
                            val providerId = activeConfigTab.toProviderId()
                            ProviderConfigEditor(
                                id = providerId,
                                cfg = cfg.provider(providerId),
                                isPrimary = cfg.primaryProvider == providerId,
                                revealKeys = revealKeys,
                                onToggleRevealKeys = { revealKeys = !revealKeys },
                                isTesting = state.testingProvider == providerId,
                                testStatus = state.providerTestStatuses[providerId].orEmpty(),
                                onEnabledChange = { onSetProviderEnabled(providerId, it) },
                                onSetPrimary = { onSetPrimaryProvider(providerId) },
                                onApiKeyChange = { onProviderApiKeyChange(providerId, it) },
                                onBaseUrlChange = { onProviderBaseUrlChange(providerId, it) },
                                onModelChange = { onProviderModelChange(providerId, it) },
                                onTransportChange = { onProviderTransportChange(providerId, it) },
                            ) { onTestProvider(providerId) }
                        }
                    }
                }
            }

            // Language & Clip duration quick selectors
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilterChip(
                    selected = true,
                    onClick = {},
                    enabled = false,
                    label = { Text("বাংলা (Bengali only)") },
                )
                listOf(6, 10, 15, 20).forEach { sec ->
                    FilterChip(
                        selected = cfg.clipSeconds == sec,
                        onClick = { onClipSecondsChange(sec) },
                        label = { Text("${sec}s") },
                    )
                }
            }

            // Action row: Transcribe Now + Auto Continuous Switch
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = onTranscribeNow,
                    enabled = micLive && hasReady && !state.isTranscribing,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        if (state.isTranscribing) {
                            "Transcribing (${readyProviders.size})..."
                        } else {
                            "Transcribe Last ${cfg.clipSeconds}s"
                        },
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Auto", style = MaterialTheme.typography.labelMedium)
                    Switch(
                        checked = state.continuousTranscribe,
                        onCheckedChange = onContinuousTranscribeChange,
                        enabled = hasReady,
                    )
                }
            }

            // Latest Transcript + Engine Comparison Breakdown
            val lastRes = state.lastTranscriptionResult
            if (state.latestTranscript.isNotBlank() || (lastRes != null)) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (lastRes != null) {
                            val secStr = String.format(Locale.US, "%.1fs", lastRes.totalLatencyMs / 1000f)
                            val meta = buildList {
                                if (lastRes.summary.isNotBlank()) add(lastRes.summary)
                                if (!lastRes.isNoSpeech && lastRes.ok) {
                                    add(lastRes.qualityFlag.name)
                                    if (lastRes.avgDbfs > AudioDsp.SILENCE_DB + 1f) {
                                        add(String.format(Locale.US, "%.1f dBFS", lastRes.avgDbfs))
                                    }
                                }
                                add(secStr)
                            }.joinToString(" • ")
                            Text(
                                text = meta,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (lastRes.ok) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.error
                                },
                                fontWeight = FontWeight.SemiBold,
                            )
                        }

                        if (state.latestTranscript.isNotBlank()) {
                            val (soundCueSummary, primaryText, englishSubline) = remember(state.latestTranscript) {
                                parseLiveCaptionForOverlay(state.latestTranscript)
                            }
                            if (soundCueSummary.isNotBlank()) {
                                Text(
                                    text = soundCueSummary,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (primaryText.isNotBlank()) {
                                Text(
                                    text = primaryText,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                            if (englishSubline.isNotBlank()) {
                                Text(
                                    text = englishSubline,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }

                        if ((lastRes != null) && lastRes.providerResults.isNotEmpty()) {
                            TextButton(
                                onClick = { showEngineBreakdown = !showEngineBreakdown },
                            ) {
                                Text(
                                    if (showEngineBreakdown) {
                                        "Hide Engine Comparison"
                                    } else {
                                        "Compare Engines (${lastRes.providerResults.size})"
                                    },
                                )
                            }

                            if (showEngineBreakdown) {
                                HorizontalDivider()
                                lastRes.providerResults.forEach { (provider, ok, text, latencyMs, model, error, isNoSpeech) ->
                                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                        ) {
                                            Text(
                                                text = "${provider.shortLabel} ($model)",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.SemiBold,
                                                modifier = Modifier.weight(1f),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                text = "${latencyMs}ms",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.outline,
                                            )
                                        }
                                        val bodyText = when {
                                            !ok -> "Error: $error"
                                            isNoSpeech -> "[No speech]"
                                            else -> text
                                        }
                                        Text(
                                            text = bodyText,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = if (ok) {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            } else {
                                                MaterialTheme.colorScheme.error
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProviderConfigEditor(
    id: TranscriberProviderId,
    cfg: ProviderEndpointConfig,
    isPrimary: Boolean,
    revealKeys: Boolean,
    onToggleRevealKeys: () -> Unit,
    isTesting: Boolean,
    testStatus: String,
    onEnabledChange: (Boolean) -> Unit,
    onSetPrimary: () -> Unit,
    onApiKeyChange: (String) -> Unit,
    onBaseUrlChange: (String) -> Unit,
    onModelChange: (String) -> Unit,
    onTransportChange: (OpenAiAudioTransport) -> Unit,
    onTest: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = id.displayName,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = if (isPrimary) "Primary priority engine" else "Secondary / ensemble engine",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = cfg.enabled,
                onCheckedChange = onEnabledChange,
            )
        }

        // API Key / Token field
        val keyLabel = when (id) {
            TranscriberProviderId.GOOGLE_GEMINI -> "Google Gemini API Key"
            TranscriberProviderId.MUSE_AI -> "Meta Muse API Key (LLM_...)"
            TranscriberProviderId.FREE_LLM_API -> "FreeLLMAPI Key (Bearer token)"
            TranscriberProviderId.HUGGING_FACE -> "Hugging Face Token (hf_...)"
            TranscriberProviderId.NVIDIA -> "NVIDIA API Key (nvapi-...)"
        }
        val keyHint = when (id) {
            TranscriberProviderId.GOOGLE_GEMINI -> "AIza..."
            TranscriberProviderId.MUSE_AI -> "LLM_..."
            TranscriberProviderId.FREE_LLM_API -> "FREELLMAPI_API_KEY (optional if auth off)"
            TranscriberProviderId.HUGGING_FACE -> "hf_..."
            TranscriberProviderId.NVIDIA -> "nvapi-..."
        }
        @Suppress("DEPRECATION")
        val visTransform = if (revealKeys) VisualTransformation.None else PasswordVisualTransformation()
        OutlinedTextField(
            value = cfg.apiKey,
            onValueChange = onApiKeyChange,
            label = { Text(keyLabel) },
            placeholder = { Text(keyHint) },
            visualTransformation = visTransform,
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        // Base URL field (for Muse AI, FreeLLMAPI, NVIDIA, Hugging Face, and custom Gemini proxy)
        val urlPlaceholder = when (id) {
            TranscriberProviderId.MUSE_AI -> "https://api.meta.ai/v1"
            TranscriberProviderId.FREE_LLM_API -> "http://127.0.0.1:3001/v1"
            TranscriberProviderId.NVIDIA -> "https://integrate.api.nvidia.com/v1"
            TranscriberProviderId.HUGGING_FACE -> "https://router.huggingface.co/hf-inference/models"
            TranscriberProviderId.GOOGLE_GEMINI -> "https://generativelanguage.googleapis.com"
        }
        OutlinedTextField(
            value = cfg.baseUrl,
            onValueChange = onBaseUrlChange,
            label = { Text("Base URL") },
            placeholder = { Text(urlPlaceholder) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        if (id == TranscriberProviderId.FREE_LLM_API) {
            Text(
                text = "Tip: your PC's Tailscale IP works directly over http:// (encrypted by Tailscale). " +
                    "For LAN IPs use an https:// relay or forward to 127.0.0.1 (Tailscale Serve / adb reverse).",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        // Model field + 1-tap preset chips
        OutlinedTextField(
            value = cfg.model,
            onValueChange = onModelChange,
            label = { Text("Model ID") },
            placeholder = { Text(id.defaultModel) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            id.presetModels.forEach { preset ->
                FilterChip(
                    selected = cfg.resolvedModel(id).equals(preset, ignoreCase = true),
                    onClick = { onModelChange(preset) },
                    label = { Text(preset, maxLines = 1) },
                )
            }
        }

        // Audio transport selector for OpenAI-compatible endpoints (FreeLLMAPI & NVIDIA)
        if ((id == TranscriberProviderId.FREE_LLM_API) || (id == TranscriberProviderId.NVIDIA)) {
            Text(
                text = "Audio Endpoint Mode",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                OpenAiAudioTransport.entries.forEach { transport ->
                    FilterChip(
                        selected = cfg.transport == transport,
                        onClick = { onTransportChange(transport) },
                        label = { Text(transport.label) },
                    )
                }
            }
        }

        // Action row: Test Connection, Set Primary, Show/Hide Keys
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilledTonalButton(
                onClick = onTest,
                enabled = !isTesting,
            ) {
                Text(if (isTesting) "Testing..." else "Test API")
            }
            if (!isPrimary) {
                OutlinedButton(onClick = onSetPrimary) {
                    Text("Set Primary")
                }
            }
            TextButton(onClick = onToggleRevealKeys) {
                Text(if (revealKeys) "Hide" else "Show")
            }
        }

        if (testStatus.isNotBlank()) {
            Text(
                text = testStatus,
                style = MaterialTheme.typography.bodySmall,
                color = if (testStatus.startsWith("OK")) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.error
                },
            )
        }
    }
}

@Composable
private fun PipelineSettingsPanel(
    cfg: TranscriberConfig,
    onFusionJudgeChange: (FusionJudgePreference) -> Unit,
    onClipSecondsChange: (Int) -> Unit,
    onVadTrimChange: (Boolean) -> Unit,
    onContextCarryoverChange: (Boolean) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = "Gold Fusion Arbiter Judge",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = "Reconciles transcripts when 2+ engines run together. Auto prefers NVIDIA -> Google -> FreeLLMAPI -> Vote (Google with audio on disagreements).",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            FusionJudgePreference.entries.forEach { pref ->
                FilterChip(
                    selected = cfg.fusionJudge == pref,
                    onClick = { onFusionJudgeChange(pref) },
                    label = { Text(pref.label) },
                )
            }
        }

        HorizontalDivider()

        Text(
            text = "Audio Clip Window",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Medium,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(6, 10, 15, 20).forEach { sec ->
                FilterChip(
                    selected = cfg.clipSeconds == sec,
                    onClick = { onClipSecondsChange(sec) },
                    label = { Text("${sec}s") },
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("VAD Silence Gate & Trimmer", style = MaterialTheme.typography.bodyMedium)
                Text(
                    "Skips pure dead air & trims silence edges to prevent Whisper hallucinations",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = cfg.vadTrimEnabled,
                onCheckedChange = onVadTrimChange,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Rolling Context Carryover", style = MaterialTheme.typography.bodyMedium)
                Text(
                    "Feeds last 2 lines into prompts for consistent names & bilingual continuity",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = cfg.contextCarryoverEnabled,
                onCheckedChange = onContextCarryoverChange,
            )
        }
    }
}

private fun TranscriberProviderId.toConfigTab(): ConfigTab = when (this) {
    TranscriberProviderId.GOOGLE_GEMINI -> ConfigTab.GOOGLE
    TranscriberProviderId.MUSE_AI -> ConfigTab.MUSE_AI
    TranscriberProviderId.FREE_LLM_API -> ConfigTab.FREE_LLM_API
    TranscriberProviderId.HUGGING_FACE -> ConfigTab.HUGGING_FACE
    TranscriberProviderId.NVIDIA -> ConfigTab.NVIDIA
}

private fun ConfigTab.toProviderId(): TranscriberProviderId = when (this) {
    ConfigTab.GOOGLE -> TranscriberProviderId.GOOGLE_GEMINI
    ConfigTab.MUSE_AI -> TranscriberProviderId.MUSE_AI
    ConfigTab.FREE_LLM_API -> TranscriberProviderId.FREE_LLM_API
    ConfigTab.HUGGING_FACE -> TranscriberProviderId.HUGGING_FACE
    ConfigTab.NVIDIA -> TranscriberProviderId.NVIDIA
    ConfigTab.PIPELINE -> TranscriberProviderId.GOOGLE_GEMINI
}

private const val FACE_SIMILARITY_THRESHOLD_MIN = 0.5f
private const val FACE_SIMILARITY_THRESHOLD_MAX = 0.95f
private const val FACE_SIMILARITY_THRESHOLD_STEP = 0.01f

@Composable
fun FaceRecognitionCard(
    currentThreshold: Float,
    onThresholdChange: (Float) -> Unit,
) {
    val thresholdPercent = (currentThreshold * 100).roundToInt()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "Face Recognition Sensitivity",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = "Adjust similarity threshold for face matching. Lower = more lenient, higher = stricter. " +
                "Currently: ${thresholdPercent}% (${String.format("%.2f", currentThreshold)})",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "50% (Lenient)",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "95% (Strict)",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Slider(
            value = currentThreshold,
            onValueChange = onThresholdChange,
            valueRange = FACE_SIMILARITY_THRESHOLD_MIN..FACE_SIMILARITY_THRESHOLD_MAX,
            steps = ((FACE_SIMILARITY_THRESHOLD_MAX - FACE_SIMILARITY_THRESHOLD_MIN) / FACE_SIMILARITY_THRESHOLD_STEP).toInt() - 1,
        )
        Text(
            text = "${thresholdPercent}%",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}
