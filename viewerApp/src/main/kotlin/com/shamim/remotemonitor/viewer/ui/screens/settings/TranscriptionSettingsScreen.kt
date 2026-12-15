package com.shamim.remotemonitor.viewer.ui.screens.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.shamim.remotemonitor.analysis.TranscriberProviderId
import com.shamim.remotemonitor.viewer.ViewerClient
import com.shamim.remotemonitor.viewer.ViewerUiState
import com.shamim.remotemonitor.viewer.ui.screens.dashboard.DashboardIcons
import com.shamim.remotemonitor.viewer.ui.theme.KonnectedThemeTokens
import com.shamim.remotemonitor.viewer.ui.theme.MonoSmStyle
import kotlinx.coroutines.launch

/**
 * Stitch `transcription_settings` screen:
 * `#121316` background, 56dp provider radio cards for FreeLLMAPI (`127.0.0.1:3001`, `AUTH OK`),
 * Gemini API (`gemini-2.5-flash`, `KEY READY`), and Local Whisper (`whisper-small-bn`),
 * plus 64dp switches for Bengali-to-English Verbatim Mode & Strict Silence Gating (VAD).
 */
@Composable
fun TranscriptionSettingsRoute(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val client = remember(context) { ViewerClient.getInstance(context) }
    val state by client.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    TranscriptionSettingsScreen(
        state = state,
        snackbarHostState = snackbarHostState,
        onBack = onBack,
        onSelectProvider = { id ->
            client.setProviderEnabled(id, enabled = true)
            client.setPrimaryProvider(id)
        },
        onUpdateFreeLlmUrl = { url ->
            client.updateProviderBaseUrl(TranscriberProviderId.FREE_LLM_API, url)
            scope.launch { snackbarHostState.showSnackbar("Saved FreeLLMAPI endpoint: $url") }
        },
        onTestProvider = { id ->
            scope.launch {
                val msg = client.testTranscriberProvider(id).second
                snackbarHostState.showSnackbar(msg)
            }
        },
        onToggleVerbatimMode = { enabled ->
            client.setTranscriptContextCarryover(enabled)
        },
        onToggleStrictVad = { enabled ->
            client.setTranscriptVadTrim(enabled)
        },
        modifier = modifier,
    )
}

@Composable
fun TranscriptionSettingsScreen(
    state: ViewerUiState,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
    onSelectProvider: (TranscriberProviderId) -> Unit,
    onUpdateFreeLlmUrl: (String) -> Unit,
    onTestProvider: (TranscriberProviderId) -> Unit,
    onToggleVerbatimMode: (Boolean) -> Unit,
    onToggleStrictVad: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cfg = state.transcriberConfig
    val freeLlmCfg = cfg.provider(TranscriberProviderId.FREE_LLM_API)
    val geminiCfg = cfg.provider(TranscriberProviderId.GOOGLE_GEMINI)
    val whisperModel = cfg.provider(TranscriberProviderId.HUGGING_FACE).model

    var freeLlmUrlInput by remember(freeLlmCfg.baseUrl) {
        mutableStateOf(
            freeLlmCfg.baseUrl.ifBlank { "http://127.0.0.1:3001/v1" },
        )
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = KonnectedThemeTokens.colors.telemetryBg,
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
                    Text(
                        text = "Transcription & AI Engine",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.semantics { heading() },
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = KonnectedThemeTokens.colors.telemetryBg,
                    scrolledContainerColor = KonnectedThemeTokens.colors.telemetryCard,
                ),
            )
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item(key = "provider_cards_section") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "PRIMARY ASR & TRANSLATION ENGINE",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.semantics { heading() },
                    )

                    ProviderRadioCard(
                        title = "FreeLLMAPI Router",
                        endpoint = freeLlmCfg.baseUrl.ifBlank { "127.0.0.1:3001" },
                        badge = state.providerTestStatuses[TranscriberProviderId.FREE_LLM_API]?.take(
                            16,
                        )
                            ?: if (freeLlmCfg.isConfigured(TranscriberProviderId.FREE_LLM_API)) "AUTH OK" else "CONFIG",
                        selected = cfg.primaryProvider == TranscriberProviderId.FREE_LLM_API,
                        isTesting = state.testingProvider == TranscriberProviderId.FREE_LLM_API,
                        onSelect = { onSelectProvider(TranscriberProviderId.FREE_LLM_API) },
                    ) { onTestProvider(TranscriberProviderId.FREE_LLM_API) }

                    ProviderRadioCard(
                        title = "Gemini API",
                        endpoint = geminiCfg.model.ifBlank { "gemini-2.5-flash" },
                        badge = state.providerTestStatuses[TranscriberProviderId.GOOGLE_GEMINI]?.take(
                            16,
                        )
                            ?: if (geminiCfg.isConfigured(TranscriberProviderId.GOOGLE_GEMINI)) "KEY READY" else "ADD KEY",
                        selected = cfg.primaryProvider == TranscriberProviderId.GOOGLE_GEMINI,
                        isTesting = state.testingProvider == TranscriberProviderId.GOOGLE_GEMINI,
                        onSelect = { onSelectProvider(TranscriberProviderId.GOOGLE_GEMINI) },
                    ) { onTestProvider(TranscriberProviderId.GOOGLE_GEMINI) }

                    ProviderRadioCard(
                        title = "Local Whisper",
                        endpoint = "whisper-small-bn • ${whisperModel.ifBlank { "whisper-large-v3-turbo" }}",
                        badge = state.providerTestStatuses[TranscriberProviderId.HUGGING_FACE]?.take(
                            16,
                        ) ?: "ON-PREM",
                        selected = cfg.primaryProvider == TranscriberProviderId.HUGGING_FACE,
                        isTesting = state.testingProvider == TranscriberProviderId.HUGGING_FACE,
                        onSelect = { onSelectProvider(TranscriberProviderId.HUGGING_FACE) },
                    ) { onTestProvider(TranscriberProviderId.HUGGING_FACE) }
                }
            }

            item(key = "freellm_gateway_editor") {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = KonnectedThemeTokens.colors.telemetryCard,
                    border = BorderStroke(
                        1.dp,
                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                    ),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "FreeLLMAPI Tailscale Gateway",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        OutlinedTextField(
                            value = freeLlmUrlInput,
                            onValueChange = { freeLlmUrlInput = it },
                            label = { Text("Router Base URL") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            OutlinedButton(
                                onClick = {
                                    freeLlmUrlInput = "http://127.0.0.1:3001/v1"
                                    onUpdateFreeLlmUrl("http://127.0.0.1:3001/v1")
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp),
                                shape = RoundedCornerShape(12.dp),
                            ) {
                                Text(
                                    "Use Tailscale Default",
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Button(
                                onClick = { onUpdateFreeLlmUrl(freeLlmUrlInput.trim()) },
                                modifier = Modifier.heightIn(min = 48.dp),
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = KonnectedThemeTokens.colors.tealCta,
                                    contentColor = KonnectedThemeTokens.colors.onTealCta,
                                ),
                            ) {
                                Text("Save", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }

            item(key = "vad_and_verbatim_switches") {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = KonnectedThemeTokens.colors.telemetryCard,
                    border = BorderStroke(
                        1.dp,
                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                    ),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 64.dp)
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Bengali-to-English Verbatim Mode",
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                Text(
                                    text = "Preserve conversational context & exact Bengali script alongside English",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = cfg.contextCarryoverEnabled,
                                onCheckedChange = onToggleVerbatimMode,
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = KonnectedThemeTokens.colors.onTealCta,
                                    checkedTrackColor = KonnectedThemeTokens.colors.tealCta,
                                ),
                            )
                        }
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(
                                alpha = 0.35f,
                            ),
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 64.dp)
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Strict Silence Gating (VAD)",
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                Text(
                                    text = "Trim ambient fan/AC hum before uploading 16kHz PCM audio chunks",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = cfg.vadTrimEnabled,
                                onCheckedChange = onToggleStrictVad,
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = KonnectedThemeTokens.colors.onTealCta,
                                    checkedTrackColor = KonnectedThemeTokens.colors.tealCta,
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
private fun ProviderRadioCard(
    title: String,
    endpoint: String,
    badge: String,
    selected: Boolean,
    isTesting: Boolean,
    onSelect: () -> Unit,
    onTest: () -> Unit,
) {
    Surface(
        onClick = onSelect,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp),
        shape = RoundedCornerShape(16.dp),
        color = if (selected) KonnectedThemeTokens.colors.navPillActive.copy(alpha = 0.42f) else KonnectedThemeTokens.colors.telemetryCard,
        border = BorderStroke(
            width = if (selected) 1.5.dp else 1.dp,
            color = if (selected) KonnectedThemeTokens.colors.tealCta else MaterialTheme.colorScheme.outlineVariant.copy(
                alpha = 0.45f,
            ),
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(
                selected = selected,
                onClick = onSelect,
                colors = RadioButtonDefaults.colors(selectedColor = KonnectedThemeTokens.colors.tealCta),
            )
            Spacer(modifier = Modifier.width(4.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Surface(
                        shape = CircleShape,
                        color = KonnectedThemeTokens.colors.navPillActive,
                    ) {
                        Text(
                            text = if (isTesting) "TESTING..." else badge,
                            style = MonoSmStyle,
                            color = KonnectedThemeTokens.colors.tealConfidence,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        )
                    }
                }
                Text(
                    text = endpoint,
                    style = MonoSmStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            OutlinedButton(
                onClick = onTest,
                enabled = !isTesting,
                modifier = Modifier.heightIn(min = 48.dp),
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 10.dp),
            ) {
                Text("Ping", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}
