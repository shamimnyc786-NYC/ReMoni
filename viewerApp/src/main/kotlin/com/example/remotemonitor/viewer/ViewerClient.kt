package com.example.remotemonitor.viewer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.edit
import com.example.remotemonitor.analysis.AdaptiveMemoryEngine
import com.example.remotemonitor.analysis.AdaptiveMemorySnapshot
import com.example.remotemonitor.analysis.AlertCategory
import com.example.remotemonitor.analysis.AlertRuleEngine
import com.example.remotemonitor.analysis.AlertTrigger
import com.example.remotemonitor.analysis.AmbientBoostMode
import com.example.remotemonitor.analysis.AmbientDriftEvent
import com.example.remotemonitor.analysis.AmbientDriftObserver
import com.example.remotemonitor.analysis.AudioDsp
import com.example.remotemonitor.analysis.AudioSourceType
import com.example.remotemonitor.analysis.EnsembleTranscriptionResult
import com.example.remotemonitor.analysis.FusionJudgePreference
import com.example.remotemonitor.analysis.HysteresisSpeechVad
import com.example.remotemonitor.analysis.OpenAiAudioTransport
import com.example.remotemonitor.analysis.StructuredTranscriptEvent
import com.example.remotemonitor.analysis.TemporalLabelTracker
import com.example.remotemonitor.analysis.TranscriberProviderId
import com.example.remotemonitor.analysis.TranscriptLanguageMode
import com.example.remotemonitor.analysis.TranscriptionCombineMode
import com.example.remotemonitor.analysis.VadUtterance
import com.example.remotemonitor.analysis.ViewerAlertConfig
import com.example.remotemonitor.network.AuthHandshake
import com.example.remotemonitor.network.FrameSocket
import com.example.remotemonitor.network.UdpHostScanner
import com.example.remotemonitor.protocol.ActivityLogEntry
import com.example.remotemonitor.protocol.AppInfo
import com.example.remotemonitor.protocol.CommandAction
import com.example.remotemonitor.protocol.DiscoveredHost
import com.example.remotemonitor.protocol.ForensicChunkFrame
import com.example.remotemonitor.protocol.ForensicSegmentInfo
import com.example.remotemonitor.protocol.ForensicSyncProtocol
import com.example.remotemonitor.protocol.FrameType
import com.example.remotemonitor.protocol.MonitorEventType
import com.example.remotemonitor.protocol.MonitorProtocol
import com.example.remotemonitor.protocol.MotionSceneSummary
import com.example.remotemonitor.protocol.WireCodec
import com.example.remotemonitor.protocol.WireMessage
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

enum class ConnectionStatus(val label: String) {
    DISCONNECTED("Disconnected"),
    CONNECTING("Connecting..."),
    CONNECTED("Connected"),
}

data class ViewerUiState(
    val connectionStatus: ConnectionStatus = ConnectionStatus.DISCONNECTED,
    val connectedAddress: String = "",
    val hostIpInput: String = "",
    val hostPortInput: String = MonitorProtocol.DEFAULT_PORT.toString(),
    val pairingPinInput: String = "",
    val isScanning: Boolean = false,
    val discoveredHosts: List<DiscoveredHost> = emptyList(),
    val savedHosts: List<SavedHost> = emptyList(),
    val autoReconnectEnabled: Boolean = true,
    val isReconnecting: Boolean = false,
    val hasActiveSession: Boolean = false,
    val reconnectingNote: String = "",
    val telemetry: WireMessage.TelemetrySnapshot? = null,
    val lastTelemetryReceivedMs: Long = 0L,
    val lastPingMs: Long? = null,
    val cameraFrame: ImageBitmap? = null,
    val cameraFrameCount: Long = 0L,
    val cameraFps: Float = 0f,
    val cameraFrameKb: Int = 0,
    val cameraCodecLabel: String = "H.264 HW",
    val cameraRotationDeg: Int = 0,
    val screenFrame: ImageBitmap? = null,
    val screenFrameCount: Long = 0L,
    val screenFps: Float = 0f,
    val screenFrameKb: Int = 0,
    val audioSpeakerMuted: Boolean = false,
    val audioBoostMode: AmbientBoostMode = AmbientBoostMode.BOOST_8DB,
    val audioCompressorEnabled: Boolean = true,
    val audioHumFilterEnabled: Boolean = true,
    val audioLevelDb: Float = AudioDsp.SILENCE_DB,
    val audioWaveform: List<Float> = List(28) { 0f },
    val audioPacketsReceived: Long = 0L,
    val audioRecording: Boolean = false,
    val audioRecordingSec: Int = 0,
    val vadSpeechActive: Boolean = false,
    val vadProbability: Float = 0f,
    val transcriberConfig: TranscriberConfig = TranscriberConfig(),
    val isTranscribing: Boolean = false,
    val continuousTranscribe: Boolean = false,
    val latestTranscript: String = "",
    val latestStructuredTranscript: StructuredTranscriptEvent? = null,
    val structuredTranscriptLog: List<StructuredTranscriptEvent> = emptyList(),
    val ambientDriftEvents: List<AmbientDriftEvent> = emptyList(),
    val enrolledSpeakers: List<String> = emptyList(),
    val detectedSessionSpeakers: List<String> = emptyList(),
    val voiceEnrollmentStatus: String = "",
    val lastTranscriptionResult: EnsembleTranscriptionResult? = null,
    val testingProvider: TranscriberProviderId? = null,
    val providerTestStatuses: Map<TranscriberProviderId, String> = emptyMap(),
    val monitorEvents: List<WireMessage.MonitorEvent> = emptyList(),
    val logs: List<ActivityLogEntry> = emptyList(),
    val appList: List<AppInfo>? = null,
    val forensicSegments: List<ForensicSegmentInfo> = emptyList(),
    val activeDownloadSegmentId: String? = null,
    val downloadProgress: Float = 0f,
    val verifiedSegmentIds: Set<String> = emptySet(),
    val partialSegmentBytes: Map<String, Long> = emptyMap(),
    val forensicSyncStatus: String = "",
    val deleteHostAfterVerify: Boolean = false,
    val autoSyncForensicEnabled: Boolean = true,
    val adaptiveMemory: AdaptiveMemorySnapshot = AdaptiveMemoryEngine().snapshot(),
    val adaptiveMemoryStatus: String = "",
    val alertConfig: ViewerAlertConfig = ViewerAlertConfig(),
    val watchdogRunning: Boolean = false,
)

class ViewerClient private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(
        SupervisorJob() + CoroutineExceptionHandler { _, t ->
            Log.e(TAG, "ViewerClient uncaught: ${t.message}", t)
        } + Dispatchers.IO,
    )
    private val discovery = NsdHostDiscovery(appContext)
    private val udpScanner = UdpHostScanner(appContext)
    private val viewerPrefs = appContext.getSharedPreferences(VIEWER_PREFS, Context.MODE_PRIVATE)
    private val savedHostStore = SavedHostStore(appContext)
    private val audioPlayer = AudioPlayer()
    private val h264Decoder = H264HardwareDecoder()
    private val multiTranscriber = MultiProviderTranscriber(appContext)
    private val adaptiveMemoryStore = AdaptiveMemoryStore(appContext, scope)
    private val adaptiveMemory: AdaptiveMemoryEngine = adaptiveMemoryStore.load()
    private val ambientDriftObserver = AmbientDriftObserver(sampleRate = MonitorProtocol.AUDIO_SAMPLE_RATE)
    private val hysteresisVad = HysteresisSpeechVad(sampleRate = MonitorProtocol.AUDIO_SAMPLE_RATE)
    private val alertRuleEngine = AlertRuleEngine()
    private val alertNotifier = ViewerAlertNotifier(appContext)
    private var lastWatchdogLabel: String = ""
    @Volatile
    private var latestMotionSummary: MotionSceneSummary? = null
    @Volatile
    private var latestMotionSummaryMs: Long = 0L
    @Volatile
    private var lastBaselineSavedMs: Long = 0L
    private val audioAnalysisQueue = Channel<ShortArray>(capacity = 32, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val vadUtteranceQueue = Channel<VadUtterance>(capacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val forensicChunkQueue = Channel<ByteArray>(capacity = 32)
    private val forensicSyncDir = File(appContext.filesDir, "forensic_synced")
    private val downloadingSegmentMeta = ConcurrentHashMap<String, ForensicSegmentInfo>()
    private val forensicAutoRetryCounts = ConcurrentHashMap<String, Int>()
    private val discoveredMap = ConcurrentHashMap<String, DiscoveredHost>()
    private val pendingCommandTimes = ConcurrentHashMap<String, Long>()
    private val silentPingIds = ConcurrentHashMap.newKeySet<String>()
    private val writeMutex = Mutex()
    private val sessionSeq = AtomicLong(0L)
    private val transcribeInFlight = AtomicBoolean(false)
    private val fpsLock = Any()

    @Volatile
    private var lastRttUpdatedMs: Long = 0L

    @Volatile
    private var lastProbePingSentMs: Long = 0L

    @Volatile
    private var activeSessionId: Long = 0L

    @Volatile
    private var activePairingPin: String = ""

    @Volatile
    private var sessionAuthenticated: Boolean = false

    // Stream recovery state preserved across transient Tailscale/Wi-Fi disconnects
    @Volatile
    private var resumeCameraOnReconnect: Boolean = false

    @Volatile
    private var resumeAudioOnReconnect: Boolean = false

    @Volatile
    private var resumeMotionOnReconnect: Boolean = false

    @Volatile
    private var pendingStreamRecovery: Boolean = false

    private var socket: Socket? = null
    private var output: DataOutputStream? = null
    private var readerJob: Job? = null
    private var heartbeatJob: Job? = null
    private var reconnectJob: Job? = null
    private var continuousTranscribeJob: Job? = null
    private val trackedNetworks = ConcurrentHashMap.newKeySet<Network>()
    private val trackedCapabilities = ConcurrentHashMap<Network, NetworkCapabilities>()
    private val trackedLinkProperties = ConcurrentHashMap<Network, LinkProperties>()

    private var uiInForeground = false
    private var discoveryRunning = false
    private var loggedFirstTelemetry = false
    private var userInitiatedDisconnect = false
    private var reconnectAttempt = 0
    private var currentTarget: Pair<String, Int>? = null
    private var recordedHostLabelForSession = false
    private var lastAudioUiUpdateMs = 0L

    private val cameraTimestamps = ArrayDeque<Long>()
    private val screenTimestamps = ArrayDeque<Long>()
    private val waveformRing = ArrayDeque<Float>(28)

    @Volatile
    private var lastCameraJpeg: ByteArray? = null

    @Volatile
    private var lastCameraBitmap: Bitmap? = null

    @Volatile
    private var lastScreenJpeg: ByteArray? = null

    @Volatile
    private var requestedForensicListForSession: Boolean = false

    private val _uiState = MutableStateFlow(buildInitialUiState())
    val uiState: StateFlow<ViewerUiState> = _uiState.asStateFlow()

    init {
        repeat(28) { waveformRing.addLast(0f) }
        registerNetworkCallback()
        scope.launch {
            delay(250.milliseconds)
            logNetworkDiagnostics()
        }
        scope.launch {
            discovery.hosts.collect { hosts ->
                hosts.forEach { host ->
                    discoveredMap["${host.hostAddress}:${host.port}"] = host
                }
                publishDiscoveredHosts()
            }
        }
        scope.launch {
            discovery.isScanning.collect { scanning ->
                _uiState.update { it.copy(isScanning = scanning) }
            }
        }
        hydrateDriftObserverForActiveRoom()
        startBackgroundAudioAnalysisWorker()
        startForensicChunkWorker()
        scope.launch(Dispatchers.IO) {
            scanLocalForensicCache()
        }
    }

    private fun hydrateDriftObserverForActiveRoom() {
        val baseline = adaptiveMemory.activeRoom().acousticBaselineDb
        if (baseline.isNotEmpty()) {
            ambientDriftObserver.seedBaseline(baseline)
        } else {
            ambientDriftObserver.reset()
        }
    }

    private fun publishAdaptiveMemoryState(status: String? = null) {
        val snap = adaptiveMemory.snapshot()
        _uiState.update { st ->
            st.copy(
                adaptiveMemory = snap,
                adaptiveMemoryStatus = status ?: st.adaptiveMemoryStatus,
            )
        }
    }

    /**
     * Dedicated background worker processing **Path A (raw untouched PCM)** on Galaxy S22 Ultra
     * for 3-band FFT ambient drift detection and Hysteresis VAD utterance gating so the socket
     * reader thread and Main thread never stall.
     */
    private fun startBackgroundAudioAnalysisWorker() {
        scope.launch(Dispatchers.Default) {
            for (rawSamples in audioAnalysisQueue) {
                val nowMs = System.currentTimeMillis()
                // Path A -> 3-band FFT Ambient Drift Observer
                val driftEvents = runCatching {
                    ambientDriftObserver.processRawPcm(rawSamples, rawSamples.size, nowMs)
                }.getOrDefault(emptyList())
                if (driftEvents.isNotEmpty()) {
                    _uiState.update { st ->
                        st.copy(ambientDriftEvents = (driftEvents + st.ambientDriftEvents).take(40))
                    }
                    driftEvents.forEach { ev ->
                        val title = "Ambient Drift (${ev.band.label})"
                        val detail = "${ev.acousticClass.replace('_', ' ')} • +${"%.1f".format(ev.deltaDb)} dB (z=${"%.1f".format(ev.zScore)})"
                        appendMonitorEvent(
                            WireMessage.MonitorEvent(
                                type = MonitorEventType.SOUND,
                                title = title,
                                detail = detail,
                                audioLevelDb = ev.currentDb,
                                timestampMs = ev.timestampUtcMs,
                            ),
                        )
                        addLog(title, detail)
                        maybeFireAlert(
                            alertRuleEngine.evaluateAmbientDrift(
                                ev,
                                _uiState.value.alertConfig,
                                ev.timestampUtcMs,
                            ),
                        )
                    }
                }
                if (ambientDriftObserver.isCalibrated() && (nowMs - lastBaselineSavedMs) >= 12_000L) {
                    lastBaselineSavedMs = nowMs
                    val calibrated = ambientDriftObserver.calibratedBaselinesDb()
                    if (adaptiveMemory.updateActiveRoomBaseline(calibrated, nowMs)) {
                        adaptiveMemoryStore.scheduleDebouncedSave(adaptiveMemory)
                        publishAdaptiveMemoryState()
                    }
                }

                // Path A -> Hysteresis VAD (computes Path B speech-boosted internally for ASR)
                if (_uiState.value.continuousTranscribe) {
                    val utterances = runCatching {
                        hysteresisVad.processRawPcm(rawSamples, rawSamples.size, nowMs)
                    }.getOrDefault(emptyList())
                    val prob = hysteresisVad.lastFrameProbability
                    val active = hysteresisVad.isSpeechActive
                    if (active != _uiState.value.vadSpeechActive || kotlin.math.abs(prob - _uiState.value.vadProbability) >= 0.08f) {
                        _uiState.update { it.copy(vadSpeechActive = active, vadProbability = prob) }
                    }
                    utterances.forEach { utt ->
                        vadUtteranceQueue.trySend(utt)
                    }
                }
            }
        }
    }

    private fun buildInitialUiState(): ViewerUiState {
        val saved = savedHostStore.loadHosts()
        val first = saved.firstOrNull()
        return ViewerUiState(
            hostIpInput = first?.host.orEmpty(),
            hostPortInput = (first?.port ?: MonitorProtocol.DEFAULT_PORT).toString(),
            pairingPinInput = first?.pairingPin.orEmpty(),
            savedHosts = saved,
            autoReconnectEnabled = savedHostStore.isAutoReconnectEnabled(),
            autoSyncForensicEnabled = viewerPrefs.getBoolean(KEY_AUTO_SYNC_FORENSIC, true),
            enrolledSpeakers = multiTranscriber.getEnrolledVoiceprintNames(),
            detectedSessionSpeakers = multiTranscriber.getDetectedSessionSpeakerNames(),
            transcriberConfig = multiTranscriber.loadConfig(),
            adaptiveMemory = adaptiveMemory.snapshot(),
            alertConfig = loadAlertConfig(),
        )
    }

    // -------------------------------------------------------------------------
    // Background watchdog & bilingual push alerts
    // -------------------------------------------------------------------------

    private fun loadAlertConfig(): ViewerAlertConfig {
        val defaults = ViewerAlertConfig()
        // Each pref read is independently guarded: a corrupt prefs file (wrong value
        // type after an upgrade) throws ClassCastException per key, so one bad entry
        // must fall back to its default instead of crashing startup.
        val savedKeywords = runCatching { viewerPrefs.getStringSet(KEY_ALERT_KEYWORDS, null) }
            .getOrNull()
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.distinct()
        fun getFlag(key: String, fallback: Boolean): Boolean =
            runCatching { viewerPrefs.getBoolean(key, fallback) }.getOrDefault(fallback)
        return ViewerAlertConfig(
            watchdogEnabled = getFlag(KEY_WATCHDOG_ENABLED, defaults.watchdogEnabled),
            alertOnLivePerson = getFlag(KEY_ALERT_LIVE_PERSON, defaults.alertOnLivePerson),
            alertOnAmbientDrift = getFlag(KEY_ALERT_AMBIENT_DRIFT, defaults.alertOnAmbientDrift),
            alertOnLowHostBattery = getFlag(KEY_ALERT_LOW_BATTERY, defaults.alertOnLowHostBattery),
            keywords = savedKeywords ?: defaults.keywords,
            cooldownSeconds = runCatching { viewerPrefs.getInt(KEY_ALERT_COOLDOWN, defaults.cooldownSeconds) }
                .getOrDefault(defaults.cooldownSeconds)
                .coerceIn(MIN_ALERT_COOLDOWN_SEC, MAX_ALERT_COOLDOWN_SEC),
        )
    }

    private fun persistAlertConfig(config: ViewerAlertConfig) {
        viewerPrefs.edit {
            putBoolean(KEY_WATCHDOG_ENABLED, config.watchdogEnabled)
            putBoolean(KEY_ALERT_LIVE_PERSON, config.alertOnLivePerson)
            putBoolean(KEY_ALERT_AMBIENT_DRIFT, config.alertOnAmbientDrift)
            putBoolean(KEY_ALERT_LOW_BATTERY, config.alertOnLowHostBattery)
            putStringSet(KEY_ALERT_KEYWORDS, config.keywords.toSet())
            putInt(KEY_ALERT_COOLDOWN, config.cooldownSeconds)
        }
    }

    fun setWatchdogEnabled(enabled: Boolean) {
        val next = _uiState.value.alertConfig.copy(watchdogEnabled = enabled)
        persistAlertConfig(next)
        _uiState.update { it.copy(alertConfig = next, watchdogRunning = enabled) }
        if (enabled) {
            lastWatchdogLabel = currentHostLabel()
            ViewerWatchdogService.start(appContext, lastWatchdogLabel)
            addLog("Watchdog", "Background watchdog started (linked to $lastWatchdogLabel)")
        } else {
            ViewerWatchdogService.stop(appContext)
            alertRuleEngine.resetCooldowns()
            lastWatchdogLabel = ""
            addLog("Watchdog", "Background watchdog stopped")
        }
    }

    fun updateAlertConfig(config: ViewerAlertConfig) {
        val sanitized = config.copy(
            keywords = config.keywords.map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .take(MAX_ALERT_KEYWORDS),
            cooldownSeconds = config.cooldownSeconds
                .coerceIn(MIN_ALERT_COOLDOWN_SEC, MAX_ALERT_COOLDOWN_SEC),
        )
        persistAlertConfig(sanitized)
        _uiState.update { it.copy(alertConfig = sanitized) }
    }

    fun addAlertKeyword(keyword: String): Pair<Boolean, String> {
        val trimmed = keyword.trim()
        if (trimmed.isEmpty()) return false to "Keyword is empty"
        if (trimmed.length > MAX_ALERT_KEYWORD_CHARS) {
            return false to "Keyword too long (max $MAX_ALERT_KEYWORD_CHARS chars)"
        }
        val current = _uiState.value.alertConfig.keywords
        if (current.any { it.equals(trimmed, ignoreCase = true) }) {
            return false to "Keyword already watched"
        }
        if (current.size >= MAX_ALERT_KEYWORDS) {
            return false to "Keyword limit reached ($MAX_ALERT_KEYWORDS)"
        }
        updateAlertConfig(_uiState.value.alertConfig.copy(keywords = current + trimmed))
        return true to "Watching \"$trimmed\""
    }

    fun removeAlertKeyword(keyword: String): Pair<Boolean, String> {
        val current = _uiState.value.alertConfig.keywords
        val next = current.filterNot { it.equals(keyword.trim(), ignoreCase = true) }
        if (next.size == current.size) return false to "Keyword not found"
        updateAlertConfig(_uiState.value.alertConfig.copy(keywords = next))
        return true to "Removed \"$keyword\""
    }

    private fun currentHostLabel(): String {
        val state = _uiState.value
        val device = state.telemetry?.deviceName?.trim().orEmpty()
        if (device.isNotEmpty()) return device
        val address = state.connectedAddress.trim()
        if (address.isNotEmpty()) return address
        return currentTarget?.first ?: "Host"
    }

    private fun maybeFireAlert(trigger: AlertTrigger?) {
        if (trigger == null) return
        addLog("Alert (${trigger.category.name})", "${trigger.title} — ${trigger.body}".take(160))
        if ((!uiInForeground) ||
            trigger.category == AlertCategory.KEYWORD ||
            trigger.category == AlertCategory.LOW_BATTERY
        ) {
            alertNotifier.notify(trigger)
        }
    }

    private fun registerNetworkCallback() {
        val cm = appContext.getSystemService(ConnectivityManager::class.java)
            ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                trackedNetworks.add(network)
                val (targetHost, targetPort) = currentTarget ?: return
                if ((!userInitiatedDisconnect) &&
                    _uiState.value.autoReconnectEnabled &&
                    (_uiState.value.connectionStatus == ConnectionStatus.DISCONNECTED) &&
                    (reconnectJob?.isActive == true)
                ) {
                    reconnectJob?.cancel()
                    reconnectJob = null
                    scope.launch {
                        delay(400.milliseconds)
                        if ((!userInitiatedDisconnect) &&
                            (_uiState.value.connectionStatus == ConnectionStatus.DISCONNECTED)
                        ) {
                            addLog("Network Restored", "Retrying $targetHost:$targetPort...")
                            connectInternal(targetHost, targetPort)
                        }
                    }
                }
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                trackedNetworks.add(network)
                trackedCapabilities[network] = networkCapabilities
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                trackedNetworks.add(network)
                trackedLinkProperties[network] = linkProperties
            }

            override fun onLost(network: Network) {
                trackedNetworks.remove(network)
                trackedCapabilities.remove(network)
                trackedLinkProperties.remove(network)
            }
        }
        val request = NetworkRequest.Builder()
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        runCatching {
            cm.registerNetworkCallback(request, cb)
        }
    }

    private fun snapshotKnownNetworks(cm: ConnectivityManager): List<Network> {
        val networks = LinkedHashSet<Network>(trackedNetworks)
        cm.activeNetwork?.let { networks.add(it) }
        return networks.toList()
    }

    private fun networkCapabilitiesFor(cm: ConnectivityManager, network: Network): NetworkCapabilities? =
        trackedCapabilities[network] ?: cm.getNetworkCapabilities(network)

    private fun linkPropertiesFor(cm: ConnectivityManager, network: Network): LinkProperties? =
        trackedLinkProperties[network] ?: cm.getLinkProperties(network)

    private fun logNetworkDiagnostics() {
        val ifaces = runCatching { FrameSocket.getLocalInterfaceIps() }.getOrDefault(emptyList())
            .joinToString { (interfaceName, ipAddress) -> "$interfaceName=$ipAddress" }
            .ifBlank { "none" }
        Log.i(TAG, "Viewer local interfaces: $ifaces")

        val cm = appContext.getSystemService(ConnectivityManager::class.java)
            ?: return
        val active = cm.activeNetwork
        Log.i(TAG, "Active network: $active")
        for (net in snapshotKnownNetworks(cm)) {
            val caps = networkCapabilitiesFor(cm, net)
            val lp = linkPropertiesFor(cm, net)
            val transports = buildList {
                if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) add("WIFI")
                if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true) add("CELL")
                if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) add("VPN")
                if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true) add("ETH")
            }.joinToString("+").ifBlank { "OTHER" }
            val addrs = lp?.linkAddresses?.joinToString().orEmpty()
            Log.i(TAG, "Network $net [$transports] iface=${lp?.interfaceName} addrs=[$addrs]")
        }
    }

    private fun findTailscaleVpnNetwork(): Network? {
        val cm = appContext.getSystemService(ConnectivityManager::class.java)
            ?: return null
        val vpnNetworks = snapshotKnownNetworks(cm).filter { net ->
            networkCapabilitiesFor(cm, net)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        }
        val exactTailscale = vpnNetworks.firstOrNull { net ->
            linkPropertiesFor(cm, net)?.linkAddresses?.any { linkAddr ->
                val addr = linkAddr.address
                (addr is Inet4Address) && isTailscaleCgnatIp(addr.hostAddress.orEmpty())
            } == true
        }
        return exactTailscale ?: vpnNetworks.firstOrNull()
    }

    private fun findWifiNetwork(): Network? {
        val cm = appContext.getSystemService(ConnectivityManager::class.java)
            ?: return null
        return snapshotKnownNetworks(cm).firstOrNull { net ->
            val caps = networkCapabilitiesFor(cm, net)
            (caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) &&
                (!caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN))
        }
    }

    private fun isTailscaleCgnatIp(host: String): Boolean {
        val parts = host.split('.')
        if (parts.size != 4) return false
        val first = parts[0].toIntOrNull() ?: return false
        val second = parts[1].toIntOrNull() ?: return false
        return (first == 100) && (second in (64..127))
    }

    private fun isPrivateLanIp(host: String): Boolean {
        val parts = host.split('.')
        if (parts.size != 4) return false
        val a = parts[0].toIntOrNull() ?: return false
        val b = parts[1].toIntOrNull() ?: return false
        return (a == 10) || ((a == 192) && (b == 168)) || ((a == 172) && (b in (16..31)))
    }

    private fun publishDiscoveredHosts() {
        val sorted = discoveredMap.values.sortedWith(
            compareBy(DiscoveredHost::serviceName, DiscoveredHost::hostAddress),
        )
        _uiState.update { it.copy(discoveredHosts = sorted) }
    }

    fun setUiForeground(inForeground: Boolean) {
        uiInForeground = inForeground
        if (inForeground) {
            if (_uiState.value.alertConfig.watchdogEnabled && !_uiState.value.watchdogRunning) {
                lastWatchdogLabel = currentHostLabel()
                _uiState.update { it.copy(watchdogRunning = true) }
                ViewerWatchdogService.start(appContext, lastWatchdogLabel)
            }
            if ((_uiState.value.connectionStatus == ConnectionStatus.DISCONNECTED) && (!discoveryRunning)) {
                startDiscovery()
            }
        } else {
            stopDiscovery()
        }
    }

    fun startDiscovery() {
        discoveryRunning = true
        discoveredMap.clear()
        publishDiscoveredHosts()
        runCatching {
            discovery.startDiscovery { msg ->
                addLog("NSD Discovery", msg)
            }
        }.onFailure { e ->
            addLog("NSD Discovery", "Failed to start: ${e.message ?: "error"}", isError = true)
        }
        runCatching {
            udpScanner.start { host ->
                val key = "${host.hostAddress}:${host.port}"
                val isNew = discoveredMap.put(key, host) == null
                publishDiscoveredHosts()
                if (isNew) {
                    addLog("LAN Discovery", "Found ${host.serviceName} at $key")
                }
            }
        }.onFailure { e ->
            addLog("LAN Discovery", "Failed to start: ${e.message ?: "error"}", isError = true)
        }
    }

    fun stopDiscovery() {
        discoveryRunning = false
        discovery.stopDiscovery()
        udpScanner.stop()
    }

    fun updateHostIp(value: String) {
        _uiState.update { it.copy(hostIpInput = value) }
    }

    fun updateHostPort(value: String) {
        _uiState.update { it.copy(hostPortInput = value.filter { ch -> ch.isDigit() }) }
    }

    fun updatePairingPin(value: String) {
        _uiState.update { it.copy(pairingPinInput = value.filter { ch -> ch.isDigit() }.take(12)) }
    }

    fun removeSavedHost(host: String, port: Int) {
        val updated = savedHostStore.removeHost(host, port)
        _uiState.update { it.copy(savedHosts = updated) }
    }

    fun setAutoReconnect(enabled: Boolean) {
        savedHostStore.setAutoReconnectEnabled(enabled)
        _uiState.update { it.copy(autoReconnectEnabled = enabled) }
        if (!enabled) cancelAutoReconnect()
    }

    fun cancelAutoReconnect() {
        reconnectJob?.cancel()
        reconnectJob = null
        reconnectAttempt = 0
        _uiState.update { it.copy(reconnectingNote = "") }
    }

    fun rotateCameraQuarterTurn() {
        _uiState.update { it.copy(cameraRotationDeg = (it.cameraRotationDeg + 90) % 360) }
    }

    fun setAudioSpeakerMuted(muted: Boolean) {
        audioPlayer.speakerMuted = muted
        _uiState.update { it.copy(audioSpeakerMuted = muted) }
    }

    fun setAudioBoostMode(mode: AmbientBoostMode) {
        audioPlayer.boostMode = mode
        _uiState.update { it.copy(audioBoostMode = mode) }
    }

    fun setAudioCompressorEnabled(enabled: Boolean) {
        audioPlayer.compressorEnabled = enabled
        _uiState.update { it.copy(audioCompressorEnabled = enabled) }
    }

    fun setAudioHumFilterEnabled(enabled: Boolean) {
        audioPlayer.humFilterEnabled = enabled
        _uiState.update { it.copy(audioHumFilterEnabled = enabled) }
    }

    fun toggleHostAmbientMic() {
        val streaming = _uiState.value.telemetry?.audioStreaming == true
        if (streaming) {
            sendCommand(CommandAction.STOP_AUDIO, "")
        } else {
            setAudioSpeakerMuted(muted = false)
            sendCommand(CommandAction.START_AUDIO, "")
        }
    }

    suspend fun saveRecentAudioClip(seconds: Int = 15): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val pcm = audioPlayer.getRecentSamples(seconds)
        val result = MotionAndAudioExport.saveWavClip(appContext, pcm, prefix = "ambient_${seconds}s")
        addLog("Audio Clip", result.second, isError = !result.first)
        result
    }

    suspend fun toggleAudioRecording(): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        if (!_uiState.value.audioRecording) {
            audioPlayer.startRecording()
            _uiState.update { it.copy(audioRecording = true, audioRecordingSec = 0) }
            addLog("Audio Recorder", "Recording live ambient WAV...")
            true to "Started recording ambient audio"
        } else {
            val samples = audioPlayer.stopRecordingAndDrain()
            _uiState.update { it.copy(audioRecording = false, audioRecordingSec = 0) }
            val result = MotionAndAudioExport.saveWavClip(appContext, samples, prefix = "recording")
            addLog("Audio Recorder", result.second, isError = !result.first)
            result
        }
    }

    private fun updateTranscriberConfig(transform: (TranscriberConfig) -> TranscriberConfig) {
        val updated = transform(_uiState.value.transcriberConfig)
        multiTranscriber.saveConfig(updated)
        _uiState.update { it.copy(transcriberConfig = updated) }
    }

    fun setCombineMode(mode: TranscriptionCombineMode) {
        updateTranscriberConfig { it.copy(combineMode = mode) }
    }

    fun setPrimaryProvider(id: TranscriberProviderId) {
        updateTranscriberConfig { cfg ->
            val current = cfg.provider(id)
            cfg.copy(
                primaryProvider = id,
                providers = cfg.providers + (id to current.copy(enabled = true)),
            )
        }
    }

    fun toggleProviderChip(id: TranscriberProviderId) {
        updateTranscriberConfig { cfg ->
            val current = cfg.provider(id)
            if (cfg.combineMode == TranscriptionCombineMode.SINGLE) {
                // In Single mode, tapping a provider chip switches directly to it
                cfg.copy(
                    primaryProvider = id,
                    providers = cfg.providers + (id to current.copy(enabled = true)),
                )
            } else {
                val nowEnabled = !current.enabled
                val nextProviders = cfg.providers + (id to current.copy(enabled = nowEnabled))
                val nextPrimary = if (nowEnabled && (!cfg.provider(cfg.primaryProvider).enabled)) {
                    id
                } else {
                    cfg.primaryProvider
                }
                cfg.copy(
                    primaryProvider = nextPrimary,
                    providers = nextProviders,
                )
            }
        }
    }

    fun setFusionJudge(pref: FusionJudgePreference) {
        updateTranscriberConfig { it.copy(fusionJudge = pref) }
    }

    fun setTranscriptLanguageMode(mode: TranscriptLanguageMode) {
        updateTranscriberConfig { it.copy(languageMode = mode) }
    }

    fun setTranscriptClipSeconds(seconds: Int) {
        updateTranscriberConfig { it.copy(clipSeconds = seconds.coerceIn(6, 20)) }
    }

    fun setTranscriptVadTrim(enabled: Boolean) {
        updateTranscriberConfig { it.copy(vadTrimEnabled = enabled) }
    }

    fun setTranscriptContextCarryover(enabled: Boolean) {
        if (!enabled) multiTranscriber.clearContextHistory()
        updateTranscriberConfig { it.copy(contextCarryoverEnabled = enabled) }
    }

    fun updateProviderApiKey(id: TranscriberProviderId, apiKey: String) {
        updateTranscriberConfig { cfg ->
            val cur = cfg.provider(id)
            val autoEnable = cur.enabled || (apiKey.isNotBlank() && cur.apiKey.isBlank())
            cfg.copy(providers = cfg.providers + (id to cur.copy(apiKey = apiKey, enabled = autoEnable)))
        }
    }

    fun updateProviderBaseUrl(id: TranscriberProviderId, baseUrl: String) {
        updateTranscriberConfig { cfg ->
            val cur = cfg.provider(id)
            cfg.copy(providers = cfg.providers + (id to cur.copy(baseUrl = baseUrl)))
        }
    }

    fun updateProviderModel(id: TranscriberProviderId, model: String) {
        updateTranscriberConfig { cfg ->
            val cur = cfg.provider(id)
            cfg.copy(providers = cfg.providers + (id to cur.copy(model = model)))
        }
    }

    fun updateProviderTransport(id: TranscriberProviderId, transport: OpenAiAudioTransport) {
        updateTranscriberConfig { cfg ->
            val cur = cfg.provider(id)
            cfg.copy(providers = cfg.providers + (id to cur.copy(transport = transport)))
        }
    }

    fun setProviderEnabled(id: TranscriberProviderId, enabled: Boolean) {
        updateTranscriberConfig { cfg ->
            val cur = cfg.provider(id)
            cfg.copy(providers = cfg.providers + (id to cur.copy(enabled = enabled)))
        }
    }

    suspend fun testTranscriberProvider(id: TranscriberProviderId): Pair<Boolean, String> {
        _uiState.update { it.copy(testingProvider = id) }
        return try {
            val result = multiTranscriber.testProvider(_uiState.value.transcriberConfig, id)
            _uiState.update { state ->
                state.copy(providerTestStatuses = state.providerTestStatuses + (id to result.second))
            }
            addLog("Test ${id.shortLabel}", result.second, isError = !result.first)
            result
        } finally {
            _uiState.update { it.copy(testingProvider = null) }
        }
    }

    suspend fun transcribeRecentAudio(seconds: Int = _uiState.value.transcriberConfig.clipSeconds): Pair<Boolean, String> {
        val pcm = audioPlayer.getRecentSamples(seconds)
        if (pcm.isEmpty()) {
            return false to "Start Ambient Mic first to buffer audio"
        }
        return transcribePcmWindow(
            pcm = pcm,
            windowSeconds = seconds,
            suppressShortBufferError = false,
        )
    }

    private suspend fun transcribePcmWindow(
        pcm: ShortArray,
        windowSeconds: Int,
        suppressShortBufferError: Boolean,
        vadPeakProb: Float = 1.0f,
        rawPathASamples: ShortArray? = null,
        onAcquired: () -> Unit = {},
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        if (!transcribeInFlight.compareAndSet(false, true)) {
            return@withContext false to "Transcription already in progress"
        }
        onAcquired()
        try {
            val transcriberConfig = _uiState.value.transcriberConfig
            if (pcm.size < (MonitorProtocol.AUDIO_SAMPLE_RATE / 2)) {
                return@withContext if (suppressShortBufferError) {
                    true to "Buffering ambient audio..."
                } else {
                    false to "Not enough ambient audio buffered yet"
                }
            }
            _uiState.update { it.copy(isTranscribing = true) }
            val adaptiveHints = adaptiveMemory.buildAdaptiveContextHints()
            val vocabularyKeywords = adaptiveMemory.getVocabularyEntries()
                .map { it.term.trim() }
                .filter { it.isNotBlank() }
                .distinct()
                .take(25)
            val res = multiTranscriber.transcribePcm(
                config = transcriberConfig,
                pcmSamples = pcm,
                vadPeakProb = vadPeakProb,
                rawPathASamples = rawPathASamples,
                adaptiveHints = adaptiveHints,
                vocabularyKeywords = vocabularyKeywords,
                onSpeakerCentroidAdapted = {
                    adaptiveMemory.recordSpeakerRefinement()
                    adaptiveMemoryStore.scheduleDebouncedSave(adaptiveMemory)
                    publishAdaptiveMemoryState()
                },
            )
            val acousticSuffix =
                if (res.acousticNotes.isNotBlank()) "\n\n[Acoustic environment: ${res.acousticNotes}]" else ""
            if (res.ok) {
                if (res.isNoSpeech || res.finalText.contains("[NO_SPEECH]", ignoreCase = true)) {
                    val note = if (res.acousticNotes.isNotBlank()) {
                        "(No speech detected in last ${windowSeconds}s — acoustic: ${res.acousticNotes})"
                    } else {
                        "(No speech detected in last ${windowSeconds}s)"
                    }
                    _uiState.update {
                        it.copy(
                            latestTranscript = note,
                            lastTranscriptionResult = res,
                        )
                    }
                    true to res.summary.ifBlank { "No speech detected in clip" }
                } else {
                    val nowMs = System.currentTimeMillis()
                    val db = AudioDsp.computeSpeechBandRmsDb(pcm, pcm.size)
                    val rawStructured = res.structuredEvent
                    val corroboration = if (rawStructured != null) {
                        adaptiveMemory.corroborateEvent(
                            sourceType = rawStructured.sourceType,
                            baseConfidence = rawStructured.confidence,
                            audioTimestampMs = nowMs,
                            latestMotionSummary = latestMotionSummary,
                            lastMotionTimestampMs = latestMotionSummaryMs,
                        )
                    } else {
                        null
                    }
                    val structured = if (rawStructured != null && corroboration != null) {
                        rawStructured.copy(confidence = corroboration.adjustedConfidence)
                    } else {
                        rawStructured
                    }
                    if (corroboration?.corroborated == true) {
                        adaptiveMemoryStore.scheduleDebouncedSave(adaptiveMemory)
                    }
                    val sourcePrefix = when {
                        corroboration?.downgradedToAmbientMedia == true -> "[Ambient Media] "
                        structured?.sourceType == AudioSourceType.TV_MEDIA -> "[TV/Media] "
                        structured?.sourceType == AudioSourceType.LIVE_PERSON -> "[${structured.speaker}] "
                        else -> ""
                    }
                    val baseTitleTag = if (res.providerResults.size > 1) {
                        "${sourcePrefix}${res.modeUsed.label} (${res.agreementPercent}%)"
                    } else {
                        "${sourcePrefix}${res.judgeLabel.ifBlank { res.modeUsed.label }} (${windowSeconds}s)"
                    }
                    val titleTag = if (corroboration != null && corroboration.tag.isNotBlank()) {
                        "$baseTitleTag • ${corroboration.tag}"
                    } else {
                        baseTitleTag
                    }
                    val ev = WireMessage.MonitorEvent(
                        type = MonitorEventType.SPEECH,
                        title = titleTag,
                        detail = res.finalText,
                        audioLevelDb = db,
                        timestampMs = nowMs,
                    )
                    appendMonitorEvent(ev)
                    _uiState.update { state ->
                        val nextLog: List<StructuredTranscriptEvent> = if (structured != null) {
                            (listOf(structured) + state.structuredTranscriptLog).take(60)
                        } else {
                            state.structuredTranscriptLog
                        }
                        state.copy(
                            latestTranscript = res.finalText + acousticSuffix,
                            latestStructuredTranscript = structured ?: state.latestStructuredTranscript,
                            structuredTranscriptLog = nextLog,
                            enrolledSpeakers = multiTranscriber.getEnrolledVoiceprintNames(),
                            detectedSessionSpeakers = multiTranscriber.getDetectedSessionSpeakerNames(),
                            adaptiveMemory = adaptiveMemory.snapshot(),
                            lastTranscriptionResult = res,
                        )
                    }
                    addLog("Transcript (${res.summary})", "$sourcePrefix${res.finalText}".take(120))
                    if (structured != null) {
                        maybeFireAlert(
                            alertRuleEngine.evaluateTranscript(
                                structured,
                                _uiState.value.alertConfig,
                                nowMs,
                            ),
                        )
                    }
                    true to res.summary.ifBlank { "Transcribed last ${windowSeconds}s" }
                }
            } else {
                _uiState.update {
                    it.copy(
                        latestTranscript = "(No transcription: ${res.error.ifBlank { res.summary }})",
                        lastTranscriptionResult = res,
                    )
                }
                addLog("Transcriber", res.error, isError = true)
                false to res.error
            }
        } finally {
            transcribeInFlight.set(false)
            _uiState.update { it.copy(isTranscribing = false) }
        }
    }

    fun setContinuousTranscribe(enabled: Boolean) {
        continuousTranscribeJob?.cancel()
        continuousTranscribeJob = null
        hysteresisVad.reset()
        while (vadUtteranceQueue.tryReceive().isSuccess) {
            // drain stale queued utterances
        }
        _uiState.update {
            it.copy(
                continuousTranscribe = enabled,
                vadSpeechActive = false,
                vadProbability = 0f,
            )
        }
        if (!enabled) return
        continuousTranscribeJob = scope.launch {
            // Utterance-gated transcription driven by HysteresisSpeechVad (0.32 start / 0.18 end,
            // 250ms min speech, 700ms min silence, 400ms pre/post pad, 15s max utterance).
            for (utterance in vadUtteranceQueue) {
                if (!isActive || !_uiState.value.continuousTranscribe) break
                val canRun = _uiState.value.run {
                    connectionStatus == ConnectionStatus.CONNECTED &&
                        telemetry?.audioStreaming == true &&
                        transcriberConfig.hasAnyReadyProvider()
                }
                if (!canRun) continue

                val windowSec = utterance.durationSeconds.toInt().coerceAtLeast(1)
                transcribePcmWindow(
                    pcm = utterance.rawPcmPathA,
                    windowSeconds = windowSec,
                    suppressShortBufferError = true,
                    vadPeakProb = utterance.vadPeakProb,
                    rawPathASamples = utterance.rawPcmPathA,
                )
            }
        }
    }

    /**
     * Convenience entry point for Fullscreen Camera live captions:
     * ensures the Host ambient microphone is streaming and starts continuous AI transcription.
     */
    fun setLiveCaptionsEnabled(enabled: Boolean): Boolean {
        if (!enabled) {
            setContinuousTranscribe(enabled = false)
            return true
        }
        return _uiState.value.run {
            if (!transcriberConfig.hasAnyReadyProvider()) {
                return false
            }
            if ((connectionStatus == ConnectionStatus.CONNECTED) &&
                (telemetry?.audioStreaming != true)
            ) {
                sendCommand(CommandAction.START_AUDIO, "")
            }
            if (!continuousTranscribe) {
                setContinuousTranscribe(enabled = true)
            }
            true
        }
    }

    fun addBookmark(note: String = "") {
        val telemetry = _uiState.value.telemetry
        val audioLevelDb = _uiState.value.audioLevelDb
        val detail = note.trim().ifBlank {
            val dbStr = if (telemetry?.audioStreaming == true) {
                "Mic ${audioLevelDb.toInt()} dBFS"
            } else {
                "Manual checkpoint"
            }
            val motionStr = if ((telemetry != null) && telemetry.motionDetected) {
                " • Motion ${telemetry.motionScore}%"
            } else {
                ""
            }
            "$dbStr$motionStr"
        }
        val ev = WireMessage.MonitorEvent(
            type = MonitorEventType.BOOKMARK,
            title = "Bookmark",
            detail = detail,
            audioLevelDb = audioLevelDb,
            motionScore = telemetry?.motionScore ?: 0f,
            timestampMs = System.currentTimeMillis(),
        )
        appendMonitorEvent(ev)
        addLog("Bookmark", detail)
    }

    suspend fun exportSessionReport(): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val result = _uiState.value.run {
            val hostName = telemetry?.deviceName?.ifBlank { "Host" } ?: "Host"
            MotionAndAudioExport.exportSessionReport(
                context = appContext,
                hostName = hostName,
                hostAddress = connectedAddress,
                events = monitorEvents,
                logs = logs,
                structuredTranscripts = structuredTranscriptLog,
                ambientDriftEvents = ambientDriftEvents,
            )
        }
        addLog("Export Report", result.second, isError = !result.first)
        result
    }

    fun connect(host: String, port: Int, pairingPin: String? = null) {
        val trimmedHost = host.trim()
        if (trimmedHost.isBlank() || (port !in (1..65535))) {
            addLog("Connection", "Enter a valid host IP and port (1-65535)", isError = true)
            return
        }
        val resolvedPin = pairingPin?.trim()
            ?: _uiState.value.savedHosts.firstOrNull { (savedHost, savedPort) ->
                (savedHost == trimmedHost) && (savedPort == port)
            }?.pairingPin
                ?.takeIf { it.isNotBlank() }
            ?: _uiState.value.pairingPinInput.trim()
        activePairingPin = resolvedPin
        _uiState.update { it.copy(pairingPinInput = resolvedPin) }
        cancelAutoReconnect()
        userInitiatedDisconnect = false
        reconnectAttempt = 0
        connectInternal(trimmedHost, port)
    }

    private fun connectInternal(trimmedHost: String, port: Int, preserveActiveSession: Boolean = false) {
        val mySessionId = sessionSeq.incrementAndGet()
        activeSessionId = mySessionId
        sessionAuthenticated = false
        closeSocketOnly()
        if (!preserveActiveSession) {
            audioPlayer.stopAndReset()
            multiTranscriber.clearContextHistory()
            hydrateDriftObserverForActiveRoom()
            hysteresisVad.reset()
            lastCameraJpeg = null
            lastScreenJpeg = null
        } else {
            audioPlayer.stopPlayback()
        }
        currentTarget = trimmedHost to port
        loggedFirstTelemetry = false
        recordedHostLabelForSession = false
        synchronized(fpsLock) {
            cameraTimestamps.clear()
            screenTimestamps.clear()
        }
        pendingCommandTimes.clear()
        silentPingIds.clear()
        lastRttUpdatedMs = 0L
        lastProbePingSentMs = 0L

        _uiState.update { state ->
            state.copy(
                connectionStatus = ConnectionStatus.CONNECTING,
                connectedAddress = "$trimmedHost:$port",
                hostIpInput = trimmedHost,
                hostPortInput = port.toString(),
                isReconnecting = preserveActiveSession,
                hasActiveSession = preserveActiveSession && state.hasActiveSession,
                reconnectingNote = if (preserveActiveSession) state.reconnectingNote else "",
                lastTelemetryReceivedMs = if (preserveActiveSession) state.lastTelemetryReceivedMs else 0L,
                lastPingMs = null,
                cameraFrame = if (preserveActiveSession) state.cameraFrame else null,
                screenFrame = if (preserveActiveSession) state.screenFrame else null,
                cameraFrameCount = if (preserveActiveSession) state.cameraFrameCount else 0L,
                screenFrameCount = if (preserveActiveSession) state.screenFrameCount else 0L,
                cameraFps = 0f,
                screenFps = 0f,
                cameraFrameKb = if (preserveActiveSession) state.cameraFrameKb else 0,
                screenFrameKb = if (preserveActiveSession) state.screenFrameKb else 0,
                audioLevelDb = AudioDsp.SILENCE_DB,
                audioPacketsReceived = if (preserveActiveSession) state.audioPacketsReceived else 0L,
                audioRecording = if (preserveActiveSession) state.audioRecording else false,
                audioRecordingSec = if (preserveActiveSession) state.audioRecordingSec else 0,
            )
        }
        addLog("Connecting", "$trimmedHost:$port")

        readerJob = scope.launch(Dispatchers.IO) {
            var vpnBlockedReason: String? = null
            var tcpConnected = false
            try {
                val (sock, vpnNote) = connectSocketWithFallback(trimmedHost, port)
                vpnBlockedReason = vpnNote
                tcpConnected = true
                if ((activeSessionId != mySessionId) || (!isActive)) {
                    runCatching { sock.close() }
                    return@launch
                }

                sock.tcpNoDelay = true
                sock.keepAlive = true
                sock.soTimeout = READ_TIMEOUT_MS
                val input = DataInputStream(BufferedInputStream(sock.getInputStream()))
                val out = DataOutputStream(BufferedOutputStream(sock.getOutputStream()))
                socket = sock
                output = out
                reconnectAttempt = 0

                stopDiscovery()

                val updatedSaved = savedHostStore.recordHost(
                    host = trimmedHost,
                    port = port,
                    pairingPin = activePairingPin,
                )
                _uiState.update {
                    it.copy(
                        connectionStatus = ConnectionStatus.CONNECTED,
                        connectedAddress = "$trimmedHost:$port",
                        savedHosts = updatedSaved,
                        isReconnecting = false,
                        hasActiveSession = true,
                        reconnectingNote = "",
                    )
                }
                addLog("Connected", "Linked to $trimmedHost:$port via ${sock.localAddress?.hostAddress}")

                startHeartbeatLoop(mySessionId, out)

                while (isActive && (activeSessionId == mySessionId) && (!sock.isClosed)) {
                    val (type, payload) = FrameSocket.readFrame(input) ?: break
                    when (type) {
                        FrameType.MESSAGE -> handleWireMessage(mySessionId, out, payload)
                        FrameType.CAMERA_JPEG -> handleCameraFrame(payload)
                        FrameType.CAMERA_H264 -> handleCameraH264Frame(payload)
                        FrameType.SCREEN_JPEG -> handleScreenFrame(payload)
                        FrameType.AUDIO_PCM -> handleAudioFrame(payload)
                        FrameType.FORENSIC_CHUNK -> forensicChunkQueue.send(payload)
                        FrameType.HEARTBEAT -> Unit
                    }
                }
                if ((activeSessionId == mySessionId) && isActive) {
                    handleDisconnect(mySessionId, "Connection closed by host")
                }
            } catch (_: SocketTimeoutException) {
                if ((activeSessionId == mySessionId) && isActive) {
                    val timeoutMsg = if (!tcpConnected) {
                        "Connect timed out after ${CONNECT_TIMEOUT_MS / 1000}s (Host unreachable or slow VPN)"
                    } else {
                        "Connection timed out (no data from host for ${READ_TIMEOUT_MS / 1000}s)"
                    }
                    handleDisconnect(
                        mySessionId,
                        timeoutMsg,
                        isError = true,
                    )
                }
            } catch (e: Exception) {
                if ((activeSessionId == mySessionId) && isActive) {
                    val detail = "${e.javaClass.simpleName}: ${e.message ?: "unreachable"}"
                    val hintSuffix = vpnBlockedReason?.let { " - $it" }.orEmpty()
                    handleDisconnect(
                        mySessionId,
                        "Connection failed to $trimmedHost:$port ($detail)$hintSuffix",
                        isError = true,
                    )
                }
            }
        }
    }

    private fun handleAudioFrame(payload: ByteArray) {
        val db = audioPlayer.enqueuePcmBytes(payload)
        // Dispatch untouched Path A PCM16 samples to background FFT drift + Hysteresis VAD worker
        val rawPathA = AudioDsp.pcm16LeBytesToShorts(payload)
        if (rawPathA.isNotEmpty()) {
            audioAnalysisQueue.trySend(rawPathA)
        }
        val now = SystemClock.elapsedRealtime()
        if ((now - lastAudioUiUpdateMs) >= 80L) {
            lastAudioUiUpdateMs = now
            val bar = AudioDsp.dbToMeterFraction(db)
            synchronized(waveformRing) {
                if (waveformRing.size >= 28) waveformRing.removeFirst()
                waveformRing.addLast(bar)
            }
            val waveCopy = synchronized(waveformRing) { waveformRing.toList() }
            val recSec = if (_uiState.value.audioRecording) audioPlayer.currentRecordingSeconds() else 0
            _uiState.update { state ->
                state.copy(
                    audioLevelDb = db,
                    audioWaveform = waveCopy,
                    audioPacketsReceived = state.audioPacketsReceived + 1,
                    audioRecordingSec = recSec,
                )
            }
        } else {
            _uiState.update { it.copy(audioPacketsReceived = it.audioPacketsReceived + 1) }
        }
    }

    private fun startHeartbeatLoop(sessionId: Long, out: DataOutputStream) {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch(Dispatchers.IO) {
            while (isActive && (activeSessionId == sessionId)) {
                delay(HEARTBEAT_INTERVAL)
                if (activeSessionId != sessionId) break
                try {
                    writeMutex.withLock {
                        FrameSocket.writeFrame(out, FrameType.HEARTBEAT, EMPTY_BYTES)
                    }
                    if (sessionAuthenticated && _uiState.value.connectionStatus == ConnectionStatus.CONNECTED) {
                        val now = System.currentTimeMillis()
                        val rttDeferred = (_uiState.value.lastPingMs ?: 0L) > FORENSIC_AUTO_SYNC_MAX_PING_MS
                        val probeIntervalMs = if (rttDeferred) {
                            RTT_PROBE_DEFERRED_INTERVAL_MS
                        } else {
                            RTT_PROBE_NORMAL_INTERVAL_MS
                        }
                        if ((now - lastRttUpdatedMs >= probeIntervalMs) &&
                            (now - lastProbePingSentMs >= probeIntervalMs)
                        ) {
                            lastProbePingSentMs = now
                            sendCommand(CommandAction.PING, "", logSend = false, silentAck = true)
                        }
                    }
                } catch (e: Exception) {
                    if (activeSessionId == sessionId) {
                        handleDisconnect(
                            sessionId,
                            "Heartbeat failed: ${e.message ?: "socket closed"}",
                            isError = true,
                        )
                    }
                    break
                }
            }
        }
    }

    private fun connectSocketWithFallback(host: String, port: Int): Pair<Socket, String?> {
        if (isTailscaleCgnatIp(host)) {
            val vpnNet = findTailscaleVpnNetwork()
            if (vpnNet != null) {
                Log.i(TAG, "Binding socket to VPN network $vpnNet for $host")
                val sock = try {
                    vpnNet.socketFactory.createSocket()
                } catch (e: Exception) {
                    Log.w(TAG, "VPN socketFactory failed: ${e.message}")
                    val note = if (e.message?.contains("EPERM", ignoreCase = true) == true) {
                        "VPN excluded this app (EPERM). In Tailscale -> App Split Tunneling, allow RemoteMonitor Viewer."
                    } else {
                        "VPN bind failed (${e.message})."
                    }
                    val fallback = Socket()
                    return try {
                        fallback.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
                        fallback to note
                    } catch (connectErr: Exception) {
                        runCatching { fallback.close() }
                        throw connectErr
                    }
                }
                return try {
                    sock.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
                    sock to null
                } catch (connectErr: Exception) {
                    runCatching { sock.close() }
                    throw connectErr
                }
            } else {
                Log.w(TAG, "No TRANSPORT_VPN network visible to Viewer for Tailscale IP $host")
                val sock = Socket()
                return try {
                    sock.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
                    sock to "Tailscale VPN is not active for this app."
                } catch (connectErr: Exception) {
                    runCatching { sock.close() }
                    throw connectErr
                }
            }
        }

        val defaultSock = Socket()
        return try {
            defaultSock.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
            defaultSock to null
        } catch (firstErr: Exception) {
            runCatching { defaultSock.close() }
            if (isPrivateLanIp(host)) {
                val wifiNet = findWifiNetwork()
                if (wifiNet != null) {
                    Log.i(TAG, "Default LAN connect failed (${firstErr.message}); retrying via Wi-Fi network $wifiNet")
                    val wifiSock = wifiNet.socketFactory.createSocket()
                    try {
                        wifiSock.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
                        return wifiSock to null
                    } catch (_: Exception) {
                        runCatching { wifiSock.close() }
                    }
                }
            }
            throw firstErr
        }
    }

    private fun handleCameraFrame(payload: ByteArray) {
        if (payload.isEmpty() || (payload.size > MonitorProtocol.MAX_FRAME_BYTES)) {
            Log.w(TAG, "Dropping camera frame with invalid size ${payload.size}")
            return
        }
        lastCameraJpeg = payload
        val bmp = try {
            // Bounds-first decode to avoid OOM on malicious/oversized JPEGs
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(payload, 0, payload.size, opts)
            if ((opts.outWidth <= 0) || (opts.outHeight <= 0) || ((opts.outWidth * opts.outHeight) > 8_000_000)) {
                Log.w(TAG, "Camera frame bounds rejected ${opts.outWidth}x${opts.outHeight}")
                return
            }
            BitmapFactory.decodeByteArray(payload, 0, payload.size)
        } catch (oom: OutOfMemoryError) {
            Log.w(TAG, "Camera frame OOM: ${oom.message}")
            null
        } catch (e: Throwable) {
            Log.w(TAG, "Camera frame decode failed: ${e.message}")
            null
        } ?: return
        lastCameraBitmap = bmp
        val fps = recordAndComputeFps(cameraTimestamps)
        val kb = ((payload.size + 512) / 1024).coerceAtLeast(1)
        val bitmap = try {
            bmp.asImageBitmap()
        } catch (e: Throwable) {
            Log.w(TAG, "Camera bitmap conversion failed: ${e.message}")
            return
        }
        _uiState.update { state ->
            state.copy(
                cameraFrame = bitmap,
                cameraFrameCount = state.cameraFrameCount + 1,
                cameraFps = fps,
                cameraFrameKb = kb,
                cameraCodecLabel = "JPEG",
            )
        }
    }

    private fun handleCameraH264Frame(payload: ByteArray) {
        if (payload.isEmpty() || (payload.size > MonitorProtocol.MAX_FRAME_BYTES)) {
            Log.w(TAG, "Dropping H.264 camera frame with invalid size ${payload.size}")
            return
        }
        val bmp = try {
            h264Decoder.decodePacket(payload)
        } catch (oom: OutOfMemoryError) {
            Log.w(TAG, "H.264 camera frame OOM: ${oom.message}")
            null
        } catch (e: Throwable) {
            Log.w(TAG, "H.264 camera decode failed: ${e.message}")
            null
        } ?: return

        lastCameraJpeg = null
        lastCameraBitmap = bmp
        val fps = recordAndComputeFps(cameraTimestamps)
        val kb = ((payload.size + 512) / 1024).coerceAtLeast(1)
        val bitmap = try {
            bmp.asImageBitmap()
        } catch (e: Throwable) {
            Log.w(TAG, "H.264 bitmap conversion failed: ${e.message}")
            return
        }
        _uiState.update { state ->
            state.copy(
                cameraFrame = bitmap,
                cameraFrameCount = state.cameraFrameCount + 1,
                cameraFps = fps,
                cameraFrameKb = kb,
                cameraCodecLabel = "H.264 HW",
            )
        }
    }

    private fun handleScreenFrame(payload: ByteArray) {
        if (payload.isEmpty() || (payload.size > MonitorProtocol.MAX_FRAME_BYTES)) {
            Log.w(TAG, "Dropping screen frame with invalid size ${payload.size}")
            return
        }
        lastScreenJpeg = payload
        val bmp = try {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(payload, 0, payload.size, opts)
            if ((opts.outWidth <= 0) || (opts.outHeight <= 0) || ((opts.outWidth * opts.outHeight) > 8_000_000)) {
                Log.w(TAG, "Screen frame bounds rejected ${opts.outWidth}x${opts.outHeight}")
                return
            }
            BitmapFactory.decodeByteArray(payload, 0, payload.size)
        } catch (oom: OutOfMemoryError) {
            Log.w(TAG, "Screen frame OOM: ${oom.message}")
            null
        } catch (e: Throwable) {
            Log.w(TAG, "Screen frame decode failed: ${e.message}")
            null
        } ?: return
        val fps = recordAndComputeFps(screenTimestamps)
        val kb = ((payload.size + 512) / 1024).coerceAtLeast(1)
        val bitmap = try {
            bmp.asImageBitmap()
        } catch (e: Throwable) {
            Log.w(TAG, "Screen bitmap conversion failed: ${e.message}")
            return
        }
        _uiState.update { state ->
            state.copy(
                screenFrame = bitmap,
                screenFrameCount = state.screenFrameCount + 1,
                screenFps = fps,
                screenFrameKb = kb,
            )
        }
    }

    private fun recordAndComputeFps(window: ArrayDeque<Long>): Float = synchronized(fpsLock) {
        val now = System.currentTimeMillis()
        window.addLast(now)
        val cutoff = now - 2000L
        while (window.isNotEmpty() && (window.first() < cutoff)) {
            window.removeFirst()
        }
        if (window.size < 2) return@synchronized window.size.toFloat()
        val spanMs = (now - window.first()).coerceAtLeast(250L)
        (((window.size - 1) * 1000f) / spanMs).coerceAtMost(60f)
    }

    suspend fun saveSnapshot(isScreen: Boolean): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val bytes = if (isScreen) {
            lastScreenJpeg
        } else {
            lastCameraJpeg ?: lastCameraBitmap?.let { bmp ->
                runCatching {
                    val out = ByteArrayOutputStream(32 * 1024)
                    bmp.compress(Bitmap.CompressFormat.JPEG, 92, out)
                    out.toByteArray()
                }.getOrNull()
            }
        }
        if (bytes == null) {
            val msg = if (isScreen) "No screen frame received yet" else "No camera frame received yet"
            addLog("Snapshot", msg, isError = true)
            return@withContext false to msg
        }
        val prefix = if (isScreen) "screen" else "camera"
        val result = SnapshotSaver.saveJpeg(appContext, bytes, prefix)
        addLog("Snapshot", result.second, isError = !result.first)
        result
    }

    private suspend fun handleWireMessage(sessionId: Long, out: DataOutputStream, payload: ByteArray) {
        val message = runCatching { WireCodec.decodeMessage(payload) }.getOrNull() ?: return
        when (message) {
            is WireMessage.AuthChallenge -> {
                val pin = activePairingPin.trim()
                val response = WireMessage.AuthResponse(
                    hmacHex = if (pin.isNotEmpty()) AuthHandshake.computeHmacHex(pin, message.nonce) else "",
                )
                writeMutex.withLock {
                    FrameSocket.writeMessage(out, response)
                }
            }

            is WireMessage.AuthResult -> {
                if (message.authenticated) {
                    sessionAuthenticated = true
                    sendCommand(CommandAction.PING, "", logSend = false)
                } else {
                    userInitiatedDisconnect = true
                    handleDisconnect(
                        sessionId,
                        "Authentication failed: ${message.detail.ifBlank { "Invalid pairing PIN" }}",
                        isError = true,
                    )
                }
            }

            is WireMessage.TelemetrySnapshot -> {
                if (!sessionAuthenticated) {
                    sessionAuthenticated = true
                    sendCommand(CommandAction.PING, "", logSend = false)
                }
                // Zero-click stream recovery after transient Tailscale/Wi-Fi reconnect:
                // if camera/mic/motion were active prior to drop and host stopped them, restore automatically.
                if (pendingStreamRecovery) {
                    pendingStreamRecovery = false
                    if (resumeCameraOnReconnect && !message.cameraStreaming) {
                        sendCommand(CommandAction.START_CAMERA, "", logSend = false)
                    }
                    if (resumeAudioOnReconnect && !message.audioStreaming) {
                        sendCommand(CommandAction.START_AUDIO, "", logSend = false)
                    }
                    if (resumeMotionOnReconnect && !message.motionTrackingEnabled) {
                        sendCommand(CommandAction.TOGGLE_MOTION, "on", logSend = false)
                    }
                }
                val now = System.currentTimeMillis()
                if (!loggedFirstTelemetry) {
                    loggedFirstTelemetry = true
                    addLog(
                        "Telemetry Active",
                        "${message.deviceName} • ${message.networkType} • Battery ${message.batteryPercent}%",
                    )
                }
                if ((!recordedHostLabelForSession) && message.deviceName.isNotBlank()) {
                    recordedHostLabelForSession = true
                    currentTarget?.let { (host, port) ->
                        val updatedSaved = savedHostStore.recordHost(
                            host = host,
                            port = port,
                            label = message.deviceName,
                            pairingPin = activePairingPin,
                        )
                        _uiState.update { it.copy(savedHosts = updatedSaved) }
                    }
                }
                if (!requestedForensicListForSession && _uiState.value.autoSyncForensicEnabled) {
                    requestedForensicListForSession = true
                    sendCommand(CommandAction.LIST_FORENSIC_SEGMENTS, "", logSend = false)
                }
                if (!message.cameraStreaming) {
                    lastCameraJpeg = null
                    lastCameraBitmap = null
                    h264Decoder.reset()
                    synchronized(fpsLock) { cameraTimestamps.clear() }
                }
                if (!message.screenStreaming) {
                    lastScreenJpeg = null
                    synchronized(fpsLock) { screenTimestamps.clear() }
                }
                if (!message.audioStreaming) {
                    // Stop live speaker playback only; preserve 30s rolling ring buffer & active WAV recordings.
                    audioPlayer.stopPlayback()
                }
                val decodedMotion = MotionSceneSummary.decode(message.motionSummaryEncoded)
                var adaptiveUpdated = false
                if (decodedMotion != null) {
                    latestMotionSummary = decodedMotion
                    latestMotionSummaryMs = now
                    val labelConfMap = parseSceneLabelConfidenceMap(decodedMotion.sceneLabels)
                    if (labelConfMap.isNotEmpty()) {
                        val (_, mutated) = adaptiveMemory.processActiveRoomSceneLabels(
                            labelsWithConfidence = labelConfMap,
                            isMoving = message.motionDetected,
                            nowMs = now,
                        )
                        if (mutated) {
                            adaptiveMemoryStore.scheduleDebouncedSave(adaptiveMemory)
                            adaptiveUpdated = true
                        }
                    }
                }
                _uiState.update { state ->
                    state.copy(
                        telemetry = message,
                        adaptiveMemory = if (adaptiveUpdated) adaptiveMemory.snapshot() else state.adaptiveMemory,
                        lastTelemetryReceivedMs = now,
                        cameraFrame = if (message.cameraStreaming) state.cameraFrame else null,
                        cameraFps = if (message.cameraStreaming) state.cameraFps else 0f,
                        cameraCodecLabel = if (message.cameraStreaming && state.cameraFrame != null) {
                            state.cameraCodecLabel
                        } else {
                            message.videoCodecMode.label
                        },
                        screenFrame = if (message.screenStreaming) state.screenFrame else null,
                        screenFps = if (message.screenStreaming) state.screenFps else 0f,
                        audioLevelDb = if (message.audioStreaming) state.audioLevelDb else AudioDsp.SILENCE_DB,
                    )
                }
                maybeFireAlert(
                    alertRuleEngine.evaluateHostBattery(
                        batteryPercent = message.batteryPercent,
                        isCharging = message.isCharging,
                        config = _uiState.value.alertConfig,
                        nowMs = now,
                    ),
                )
                if (_uiState.value.watchdogRunning) {
                    val watchdogLabel = currentHostLabel()
                    if (watchdogLabel != lastWatchdogLabel) {
                        lastWatchdogLabel = watchdogLabel
                        ViewerWatchdogService.start(appContext, watchdogLabel)
                    }
                }
                val postState = _uiState.value
                if (postState.autoSyncForensicEnabled &&
                    postState.activeDownloadSegmentId == null &&
                    postState.forensicSegments.isNotEmpty()
                ) {
                    maybeTriggerNextForensicAutoSync()
                }
            }

            is WireMessage.CommandAck -> {
                val sentAt = pendingCommandTimes.remove(message.commandId)
                val isSilentPing = silentPingIds.remove(message.commandId)
                val rttMs = sentAt?.let { (System.currentTimeMillis() - it).coerceAtLeast(1L) }
                if (rttMs != null) {
                    lastRttUpdatedMs = System.currentTimeMillis()
                    _uiState.update { it.copy(lastPingMs = rttMs) }
                }
                if (isSilentPing && message.success) {
                    Log.i(TAG, "RTT probe: ${rttMs ?: -1}ms (${message.detail})")
                } else {
                    val rttSuffix = rttMs?.let { " (${it}ms)" }.orEmpty()
                    addLog(
                        title = "ACK: ${message.action.label}$rttSuffix",
                        detail = message.detail,
                        isError = !message.success,
                    )
                }
                if (rttMs != null && rttMs <= FORENSIC_AUTO_SYNC_MAX_PING_MS) {
                    val postState = _uiState.value
                    if (postState.autoSyncForensicEnabled &&
                        postState.activeDownloadSegmentId == null &&
                        postState.forensicSegments.isNotEmpty()
                    ) {
                        maybeTriggerNextForensicAutoSync()
                    }
                }
            }

            is WireMessage.HostStatusEvent -> {
                addLog("Host Event", message.message)
            }

            is WireMessage.AppListSnapshot -> {
                _uiState.update { it.copy(appList = message.apps) }
                addLog("App Inventory", "Received ${message.apps.size} installed apps")
            }

            is WireMessage.ForensicSegmentListSnapshot -> {
                message.segments.forEach { seg ->
                    downloadingSegmentMeta[seg.segmentId] = seg
                }
                scanLocalForensicCache()
                _uiState.update { state ->
                    state.copy(
                        forensicSegments = message.segments,
                        forensicSyncStatus = if (message.segments.isEmpty()) {
                            "No sealed 60s segments on Host yet"
                        } else {
                            "${message.segments.size} sealed segment${if (message.segments.size == 1) "" else "s"} ready on Host"
                        },
                    )
                }
                addLog("Forensic Sync", "Received ${message.segments.size} sealed segments from Host")
                maybeTriggerNextForensicAutoSync()
            }

            is WireMessage.MonitorEvent -> {
                appendMonitorEvent(message)
                addLog(message.type.label, "${message.title}: ${message.detail}")
            }

            is WireMessage.RemoteCommand,
            is WireMessage.AuthResponse,
            -> Unit
        }
    }

    fun enrollSessionSpeaker(clusterId: String, name: String): Pair<Boolean, String> {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return false to "Enter a speaker name first"
        val ok = multiTranscriber.promoteSessionSpeaker(clusterId, cleanName)
        if (!ok) {
            val msg = "Could not enroll $clusterId — speak again to refresh session voiceprint"
            _uiState.update { it.copy(voiceEnrollmentStatus = msg) }
            return false to msg
        }
        val status = "Enrolled \"$cleanName\" ✓ (saved on S22 Ultra)"
        _uiState.update { state ->
            val renamedLog = state.structuredTranscriptLog.map { entry ->
                if (entry.speaker.equals(clusterId, ignoreCase = true)) {
                    entry.copy(speaker = cleanName)
                } else {
                    entry
                }
            }
            val renamedLatest = state.latestStructuredTranscript?.let { latest ->
                if (latest.speaker.equals(clusterId, ignoreCase = true)) {
                    latest.copy(speaker = cleanName)
                } else {
                    latest
                }
            }
            state.copy(
                enrolledSpeakers = multiTranscriber.getEnrolledVoiceprintNames(),
                detectedSessionSpeakers = multiTranscriber.getDetectedSessionSpeakerNames(),
                structuredTranscriptLog = renamedLog,
                latestStructuredTranscript = renamedLatest,
                voiceEnrollmentStatus = status,
            )
        }
        addLog("Voiceprint", "Named $clusterId -> $cleanName")
        return true to status
    }

    fun enrollLiveVoiceprint(name: String): Pair<Boolean, String> {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return false to "Enter a speaker name first"
        var ok = multiTranscriber.enrollLastLiveSpeaker(cleanName)
        if (!ok) {
            val recent = audioPlayer.getRecentSamples(4)
            if (recent.size >= (MonitorProtocol.AUDIO_SAMPLE_RATE * 8 / 10)) {
                ok = multiTranscriber.enrollVoiceprintFromPcm(cleanName, recent)
            }
        }
        if (!ok) {
            val msg = "Not enough live speech buffered yet — listen for 2–4s of speech and try again"
            _uiState.update { it.copy(voiceEnrollmentStatus = msg) }
            return false to msg
        }
        val status = "Enrolled live voiceprint \"$cleanName\" ✓"
        _uiState.update {
            it.copy(
                enrolledSpeakers = multiTranscriber.getEnrolledVoiceprintNames(),
                detectedSessionSpeakers = multiTranscriber.getDetectedSessionSpeakerNames(),
                voiceEnrollmentStatus = status,
            )
        }
        addLog("Voiceprint", "Enrolled live voiceprint for $cleanName")
        return true to status
    }

    fun deleteEnrolledSpeaker(name: String): Pair<Boolean, String> {
        val ok = multiTranscriber.removeEnrolledVoiceprint(name)
        val status = if (ok) "Removed voiceprint \"$name\"" else "Voiceprint \"$name\" not found"
        _uiState.update {
            it.copy(
                enrolledSpeakers = multiTranscriber.getEnrolledVoiceprintNames(),
                voiceEnrollmentStatus = status,
            )
        }
        if (ok) addLog("Voiceprint", status)
        return ok to status
    }

    // ---- Multi-Room Adaptive Memory Engine Controls (S22 Ultra) ----

    fun switchRoomProfile(roomId: String): Pair<Boolean, String> {
        val ok = adaptiveMemory.switchRoom(roomId)
        if (!ok) return false to "Room profile not found"
        val room = adaptiveMemory.activeRoom()
        hydrateDriftObserverForActiveRoom()
        lastBaselineSavedMs = 0L
        adaptiveMemoryStore.saveImmediately(adaptiveMemory)
        val baselineNote = if (room.isAcousticBaselineReady) "baseline restored" else "calibrating room tone"
        val status = "Switched to ${room.displayName} ($baselineNote)"
        publishAdaptiveMemoryState(status)
        addLog("Adaptive Memory", status)
        return true to status
    }

    fun createRoomProfile(displayName: String): Pair<Boolean, String> {
        val created = adaptiveMemory.createRoom(displayName)
            ?: return false to "Enter a valid room name"
        hydrateDriftObserverForActiveRoom()
        lastBaselineSavedMs = 0L
        adaptiveMemoryStore.saveImmediately(adaptiveMemory)
        val status = "Created room \"${created.displayName}\" & switched active profile"
        publishAdaptiveMemoryState(status)
        addLog("Adaptive Memory", status)
        return true to status
    }

    fun deleteRoomProfile(roomId: String): Pair<Boolean, String> {
        val targetName = adaptiveMemory.getRoom(roomId)?.displayName ?: roomId
        val ok = adaptiveMemory.deleteRoom(roomId)
        if (!ok) return false to "At least one room profile must remain"
        hydrateDriftObserverForActiveRoom()
        lastBaselineSavedMs = 0L
        adaptiveMemoryStore.saveImmediately(adaptiveMemory)
        val status = "Deleted room \"$targetName\" (active: ${adaptiveMemory.activeRoom().displayName})"
        publishAdaptiveMemoryState(status)
        addLog("Adaptive Memory", status)
        return true to status
    }

    fun markTranscriptAsTvOrNoise(event: WireMessage.MonitorEvent): Pair<Boolean, String> {
        adaptiveMemory.recordFalseSpeechFeedback(event.detail)
        adaptiveMemoryStore.saveImmediately(adaptiveMemory)
        _uiState.update { st ->
            val updatedEvents = st.monitorEvents.map { existing ->
                if (existing.timestampMs == event.timestampMs && existing.detail == event.detail) {
                    val taggedTitle = if (existing.title.contains("Marked TV/Noise", ignoreCase = true)) {
                        existing.title
                    } else {
                        "[Marked TV/Noise] ${existing.title}"
                    }
                    existing.copy(title = taggedTitle)
                } else {
                    existing
                }
            }
            st.copy(
                monitorEvents = updatedEvents,
                adaptiveMemory = adaptiveMemory.snapshot(),
                adaptiveMemoryStatus = "Marked clip as TV/Noise for adaptive suppression",
            )
        }
        addLog("Adaptive Memory", "Marked transcript as TV/Noise: ${event.detail.take(60)}")
        return true to "Marked as TV/Noise — adaptive memory updated"
    }

    fun addVocabularyCorrection(
        term: String,
        mistakenAs: String = "",
        translationHint: String = "",
    ): Pair<Boolean, String> {
        val ok = adaptiveMemory.addVocabularyEntry(term, mistakenAs, translationHint)
        if (!ok) return false to "Enter a bilingual term or household name"
        adaptiveMemoryStore.saveImmediately(adaptiveMemory)
        val status = "Saved adaptive term \"${term.trim()}\""
        publishAdaptiveMemoryState(status)
        addLog("Adaptive Memory", status)
        return true to status
    }

    fun removeVocabularyCorrection(term: String): Pair<Boolean, String> {
        val ok = adaptiveMemory.removeVocabularyEntry(term)
        if (!ok) return false to "Term not found"
        adaptiveMemoryStore.saveImmediately(adaptiveMemory)
        val status = "Removed adaptive term \"$term\""
        publishAdaptiveMemoryState(status)
        return true to status
    }

    fun ignoreStaticSceneObject(label: String): Pair<Boolean, String> {
        val ok = adaptiveMemory.ignoreStaticObject(label)
        if (!ok) return false to "\"$label\" is already suppressed in ${adaptiveMemory.activeRoom().displayName}"
        adaptiveMemoryStore.saveImmediately(adaptiveMemory)
        val status = "Suppressed static object \"$label\" in ${adaptiveMemory.activeRoom().displayName}"
        publishAdaptiveMemoryState(status)
        addLog("Adaptive Memory", status)
        return true to status
    }

    fun removeIgnoredStaticObject(label: String): Pair<Boolean, String> {
        val ok = adaptiveMemory.removeStaticObject(label)
        if (!ok) return false to "Static object not found"
        adaptiveMemoryStore.saveImmediately(adaptiveMemory)
        val status = "Re-enabled \"$label\" in ${adaptiveMemory.activeRoom().displayName}"
        publishAdaptiveMemoryState(status)
        return true to status
    }

    fun resetActiveRoomMemory(): Pair<Boolean, String> {
        val cleared = adaptiveMemory.resetActiveRoomMemory()
        ambientDriftObserver.reset()
        lastBaselineSavedMs = 0L
        adaptiveMemoryStore.saveImmediately(adaptiveMemory)
        val status = "Reset ${cleared.displayName} acoustic & static memory (global terms & voices preserved)"
        publishAdaptiveMemoryState(status)
        addLog("Adaptive Memory", status)
        return true to status
    }

    private fun parseSceneLabelConfidenceMap(sceneLabels: List<String>): Map<String, Float> {
        if (sceneLabels.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, Float>(sceneLabels.size)
        for (raw in sceneLabels) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) continue
            val pctMatch = Regex("(\\d{1,3})%$").find(trimmed)
            val conf = pctMatch?.groupValues?.getOrNull(1)?.toFloatOrNull()?.div(100f)?.coerceIn(0.1f, 1f) ?: 0.70f
            val clean = TemporalLabelTracker.stripConfidenceSuffix(trimmed)
            if (clean.isNotEmpty()) {
                out[clean] = conf
            }
        }
        return out
    }

    fun refreshForensicSegments() {
        if (_uiState.value.connectionStatus != ConnectionStatus.CONNECTED) {
            _uiState.update { it.copy(forensicSyncStatus = "Connect to Host to browse forensic archive") }
            return
        }
        _uiState.update { it.copy(forensicSyncStatus = "Fetching sealed segment catalog from Host...") }
        sendCommand(CommandAction.LIST_FORENSIC_SEGMENTS, "")
    }

    fun setDeleteHostAfterVerify(enabled: Boolean) {
        _uiState.update { it.copy(deleteHostAfterVerify = enabled) }
    }

    fun setAutoSyncForensicEnabled(enabled: Boolean) {
        viewerPrefs.edit { putBoolean(KEY_AUTO_SYNC_FORENSIC, enabled) }
        _uiState.update { it.copy(autoSyncForensicEnabled = enabled) }
        if (enabled && _uiState.value.connectionStatus == ConnectionStatus.CONNECTED) {
            if (_uiState.value.forensicSegments.isEmpty()) {
                requestedForensicListForSession = true
                sendCommand(CommandAction.LIST_FORENSIC_SEGMENTS, "", logSend = false)
            } else {
                maybeTriggerNextForensicAutoSync()
            }
        }
    }

    private fun maybeTriggerNextForensicAutoSync() {
        val state = _uiState.value
        if (!state.autoSyncForensicEnabled ||
            state.connectionStatus != ConnectionStatus.CONNECTED ||
            state.activeDownloadSegmentId != null
        ) {
            return
        }
        val telemetry = state.telemetry
        val hostOnCellular = telemetry?.networkType?.contains("Cellular", ignoreCase = true) == true
        val liveStreamsActive = telemetry?.let {
            it.cameraStreaming || it.audioStreaming || it.screenStreaming
        } == true
        val highLatencyLink = (state.lastPingMs ?: 0L) > FORENSIC_AUTO_SYNC_MAX_PING_MS
        if ((hostOnCellular && liveStreamsActive) || highLatencyLink) {
            val reason = if (hostOnCellular && liveStreamsActive) {
                "Auto-sync paused on Cellular while live stream active (protects live audio/video)"
            } else {
                "Auto-sync deferred (RTT ${state.lastPingMs}ms > ${FORENSIC_AUTO_SYNC_MAX_PING_MS}ms)"
            }
            if (state.forensicSyncStatus != reason) {
                _uiState.update { it.copy(forensicSyncStatus = reason) }
                addLog("Forensic Sync", reason)
            }
            return
        }
        val next = state.forensicSegments.firstOrNull { seg ->
            (seg.segmentId !in state.verifiedSegmentIds) &&
                ((forensicAutoRetryCounts[seg.segmentId] ?: 0) < MAX_FORENSIC_AUTO_RETRIES)
        } ?: return

        scope.launch(Dispatchers.IO) {
            delay(250.milliseconds)
            val current = _uiState.value
            val curTel = current.telemetry
            val stillCellularLive = curTel?.networkType?.contains("Cellular", ignoreCase = true) == true &&
                (curTel.cameraStreaming || curTel.audioStreaming || curTel.screenStreaming)
            val stillHighRtt = (current.lastPingMs ?: 0L) > FORENSIC_AUTO_SYNC_MAX_PING_MS
            if (current.autoSyncForensicEnabled &&
                current.connectionStatus == ConnectionStatus.CONNECTED &&
                current.activeDownloadSegmentId == null &&
                !stillCellularLive &&
                !stillHighRtt &&
                next.segmentId !in current.verifiedSegmentIds
            ) {
                downloadForensicSegment(next.segmentId)
            }
        }
    }

    fun downloadForensicSegment(segmentId: String) {
        if (!ForensicSyncProtocol.isValidSegmentId(segmentId)) {
            _uiState.update { it.copy(forensicSyncStatus = "Invalid segment ID") }
            return
        }
        if (_uiState.value.connectionStatus != ConnectionStatus.CONNECTED) {
            _uiState.update { it.copy(forensicSyncStatus = "Not connected to Host") }
            return
        }
        val info = _uiState.value.forensicSegments.firstOrNull { it.segmentId == segmentId }
            ?: downloadingSegmentMeta[segmentId]
        if (info == null) {
            _uiState.update { it.copy(forensicSyncStatus = "Refresh segment list before downloading $segmentId") }
            return
        }
        downloadingSegmentMeta[segmentId] = info
        scope.launch(Dispatchers.IO) {
            forensicSyncDir.mkdirs()
            val partFile = safeForensicFile("$segmentId.wav.part")
            if (partFile == null) {
                _uiState.update { it.copy(forensicSyncStatus = "Invalid local storage path for $segmentId") }
                return@launch
            }
            val offsetBytes = if (partFile.isFile && partFile.length() in 1L until info.sizeBytes) {
                partFile.length()
            } else {
                if (partFile.exists()) runCatching { partFile.delete() }
                0L
            }
            val initialProgress = if (info.sizeBytes > 0L) {
                (offsetBytes.toFloat() / info.sizeBytes.toFloat()).coerceIn(0f, 1f)
            } else {
                0f
            }
            _uiState.update {
                it.copy(
                    activeDownloadSegmentId = segmentId,
                    downloadProgress = initialProgress,
                    forensicSyncStatus = if (offsetBytes > 0L) {
                        "Resuming $segmentId from ${offsetBytes / 1024} KB..."
                    } else {
                        "Downloading $segmentId (${info.sizeBytes / 1024} KB)..."
                    },
                )
            }
            sendCommand(
                CommandAction.FETCH_FORENSIC_SEGMENT,
                ForensicSyncProtocol.encodeFetchPayload(segmentId, offsetBytes),
            )
        }
    }

    suspend fun exportForensicSegment(segmentId: String): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        if (!ForensicSyncProtocol.isValidSegmentId(segmentId)) {
            return@withContext false to "Invalid forensic segment ID"
        }
        val wavFile = safeForensicFile("$segmentId.wav")
        if (wavFile == null || !wavFile.isFile) {
            return@withContext false to "Download and verify $segmentId before exporting"
        }
        val sidecarFile = safeForensicFile("$segmentId.json")?.takeIf { it.isFile }
        val result = MotionAndAudioExport.exportVerifiedForensicSegment(
            context = appContext,
            wavFile = wavFile,
            sidecarFile = sidecarFile,
        )
        _uiState.update { it.copy(forensicSyncStatus = result.second) }
        addLog("Forensic Export", result.second, isError = !result.first)
        result
    }

    private fun startForensicChunkWorker() {
        scope.launch(Dispatchers.IO) {
            for (payload in forensicChunkQueue) {
                val chunk = WireCodec.decodeForensicChunk(payload) ?: continue
                processForensicChunk(chunk)
            }
        }
    }

    private fun processForensicChunk(chunk: ForensicChunkFrame) {
        if (!ForensicSyncProtocol.isValidSegmentId(chunk.segmentId)) return
        forensicSyncDir.mkdirs()
        val partFile = safeForensicFile("${chunk.segmentId}.wav.part") ?: return
        try {
            RandomAccessFile(partFile, "rw").use { raf ->
                raf.seek(chunk.offsetBytes)
                raf.write(chunk.data)
            }
        } catch (e: Exception) {
            _uiState.update {
                it.copy(
                    activeDownloadSegmentId = null,
                    forensicSyncStatus = "Write failed for ${chunk.segmentId}: ${e.message ?: "I/O error"}",
                )
            }
            addLog("Forensic Sync", "Chunk write failed for ${chunk.segmentId}: ${e.message}", isError = true)
            return
        }

        val receivedBytes = (chunk.offsetBytes + chunk.data.size.toLong()).coerceAtMost(chunk.totalBytes)
        val progress = if (chunk.totalBytes > 0L) {
            (receivedBytes.toFloat() / chunk.totalBytes.toFloat()).coerceIn(0f, 1f)
        } else {
            1f
        }
        _uiState.update { state ->
            state.copy(
                activeDownloadSegmentId = chunk.segmentId,
                downloadProgress = progress,
                partialSegmentBytes = state.partialSegmentBytes + (chunk.segmentId to receivedBytes),
            )
        }

        if (chunk.totalBytes > 0L && receivedBytes >= chunk.totalBytes) {
            finalizeDownloadedForensicSegment(chunk.segmentId, partFile)
        }
    }

    private fun finalizeDownloadedForensicSegment(segmentId: String, partFile: File) {
        val meta = _uiState.value.forensicSegments.firstOrNull { it.segmentId == segmentId }
            ?: downloadingSegmentMeta[segmentId]
        val expectedSha = meta?.sha256?.trim()?.lowercase(Locale.US).orEmpty()
        val actualSha = runCatching { computeFileSha256(partFile) }.getOrNull().orEmpty()

        if (expectedSha.isBlank() || !actualSha.equals(expectedSha, ignoreCase = true)) {
            runCatching { partFile.delete() }
            scanLocalForensicCache()
            val retryCount = (forensicAutoRetryCounts[segmentId] ?: 0) + 1
            forensicAutoRetryCounts[segmentId] = retryCount
            val willRetry = _uiState.value.autoSyncForensicEnabled && retryCount < MAX_FORENSIC_AUTO_RETRIES
            val detail = if (willRetry) {
                "SHA-256 mismatch on $segmentId — auto-retrying ($retryCount/$MAX_FORENSIC_AUTO_RETRIES)…"
            } else {
                "SHA-256 mismatch on $segmentId — corrupt partial deleted; tap Download to retry"
            }
            _uiState.update {
                it.copy(
                    activeDownloadSegmentId = null,
                    downloadProgress = 0f,
                    forensicSyncStatus = detail,
                )
            }
            addLog("Forensic Sync", detail, isError = true)
            if (willRetry) {
                maybeTriggerNextForensicAutoSync()
            }
            return
        }

        val finalWav = safeForensicFile("$segmentId.wav")
        if (finalWav == null) {
            runCatching { partFile.delete() }
            return
        }
        val moved = try {
            if (finalWav.exists()) finalWav.delete()
            if (!partFile.renameTo(finalWav)) {
                partFile.copyTo(finalWav, overwrite = true)
                partFile.delete()
            }
            true
        } catch (e: Exception) {
            Log.w(TAG, "Failed finalizing forensic WAV $segmentId: ${e.message}")
            false
        }

        if (!moved) {
            _uiState.update {
                it.copy(
                    activeDownloadSegmentId = null,
                    forensicSyncStatus = "Failed to finalize verified file for $segmentId",
                )
            }
            return
        }

        // Write verified metadata sidecar JSON alongside the WAV
        safeForensicFile("$segmentId.json")?.let { sidecar ->
            val json = buildString {
                append("{\n")
                append("  \"segment_id\": \"").append(segmentId).append("\",\n")
                append("  \"start_utc_ms\": ").append(meta?.startUtcMs ?: 0L).append(",\n")
                append("  \"end_utc_ms\": ").append(meta?.endUtcMs ?: 0L).append(",\n")
                append("  \"sha256\": \"").append(actualSha).append("\",\n")
                append("  \"camera_id\": \"").append((meta?.cameraId ?: "none").replace("\"", "")).append("\",\n")
                append("  \"fps\": ").append(String.format(Locale.US, "%.1f", meta?.fps ?: 0f)).append(",\n")
                append("  \"audio_sample_rate\": ").append(meta?.audioSampleRate ?: MonitorProtocol.AUDIO_SAMPLE_RATE).append(",\n")
                append("  \"size_bytes\": ").append(finalWav.length()).append(",\n")
                append("  \"verified_on_viewer\": true\n")
                append("}\n")
            }
            runCatching { sidecar.writeText(json, Charsets.UTF_8) }
        }

        forensicAutoRetryCounts.remove(segmentId)
        scanLocalForensicCache()
        val deleteAfter = _uiState.value.deleteHostAfterVerify
        _uiState.update {
            it.copy(
                activeDownloadSegmentId = null,
                downloadProgress = 1f,
                forensicSyncStatus = "Verified ✓ $segmentId (${actualSha.take(10)}…)",
            )
        }
        addLog("Forensic Sync", "SHA-256 verified ✓ $segmentId (${finalWav.length() / 1024} KB)")
        sendCommand(
            CommandAction.ACK_FORENSIC_SEGMENT,
            ForensicSyncProtocol.encodeAckPayload(segmentId, actualSha, deleteAfter),
        )
        if (deleteAfter) {
            scope.launch(Dispatchers.IO) {
                delay(400.milliseconds)
                if (_uiState.value.connectionStatus == ConnectionStatus.CONNECTED) {
                    sendCommand(CommandAction.LIST_FORENSIC_SEGMENTS, "", logSend = false)
                }
            }
        } else {
            maybeTriggerNextForensicAutoSync()
        }
    }

    private fun scanLocalForensicCache() {
        forensicSyncDir.mkdirs()
        val files = forensicSyncDir.listFiles().orEmpty()
        val verified = mutableSetOf<String>()
        val partials = mutableMapOf<String, Long>()
        for (file in files) {
            if (!file.isFile) continue
            val name = file.name
            when {
                name.endsWith(".wav.part") -> {
                    val segId = name.removeSuffix(".wav.part")
                    if (ForensicSyncProtocol.isValidSegmentId(segId) && file.length() > 0L) {
                        partials[segId] = file.length()
                    }
                }
                name.endsWith(".wav") -> {
                    val segId = name.removeSuffix(".wav")
                    if (ForensicSyncProtocol.isValidSegmentId(segId) && file.length() > 44L) {
                        verified.add(segId)
                    }
                }
            }
        }
        _uiState.update { state ->
            state.copy(
                verifiedSegmentIds = verified,
                partialSegmentBytes = partials,
            )
        }
    }

    private fun safeForensicFile(fileName: String): File? {
        val canonicalDir = runCatching { forensicSyncDir.canonicalFile }.getOrNull() ?: return null
        val target = File(forensicSyncDir, fileName)
        val canonicalTarget = runCatching { target.canonicalFile }.getOrNull() ?: return null
        return if (canonicalTarget.parentFile == canonicalDir) target else null
    }

    private fun computeFileSha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(16 * 1024)
        file.inputStream().use { input ->
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                md.update(buf, 0, read)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun appendMonitorEvent(event: WireMessage.MonitorEvent) {
        _uiState.update { state ->
            state.copy(monitorEvents = (listOf(event) + state.monitorEvents).take(120))
        }
    }

    fun sendCommand(
        action: CommandAction,
        message: String = "",
        logSend: Boolean = true,
        silentAck: Boolean = false,
    ) {
        val out = output
        val sessionId = activeSessionId
        if ((out == null) || (_uiState.value.connectionStatus != ConnectionStatus.CONNECTED)) {
            if (!silentAck) {
                addLog("Command", "Not connected to a Host", isError = true)
            }
            return
        }
        val commandId = UUID.randomUUID().toString().take(8)
        val command = WireMessage.RemoteCommand(
            id = commandId,
            action = action,
            message = message,
        )
        if (pendingCommandTimes.size > 64) {
            pendingCommandTimes.clear()
        }
        if (silentPingIds.size > 64) {
            silentPingIds.clear()
        }
        pendingCommandTimes[commandId] = System.currentTimeMillis()
        if (silentAck) {
            silentPingIds.add(commandId)
        }
        if (logSend) {
            addLog("Sent: ${action.label}", message.ifBlank { "Waiting for host ACK..." })
        }
        scope.launch(Dispatchers.IO) {
            try {
                writeMutex.withLock {
                    FrameSocket.writeMessage(out, command)
                }
            } catch (e: Exception) {
                handleDisconnect(sessionId, "Send failed: ${e.message ?: "socket closed"}", isError = true)
            }
        }
    }

    fun disconnect(silent: Boolean = false) {
        userInitiatedDisconnect = true
        pendingStreamRecovery = false
        resumeCameraOnReconnect = false
        resumeAudioOnReconnect = false
        resumeMotionOnReconnect = false
        activeSessionId = sessionSeq.incrementAndGet()
        cancelAutoReconnect()
        setContinuousTranscribe(enabled = false)
        closeSocketOnly()
        audioPlayer.stopAndReset()
        h264Decoder.release()
        lastCameraJpeg = null
        lastCameraBitmap = null
        requestedForensicListForSession = false
        forensicAutoRetryCounts.clear()
        multiTranscriber.clearContextHistory()
        hydrateDriftObserverForActiveRoom()
        hysteresisVad.reset()
        latestMotionSummary = null
        latestMotionSummaryMs = 0L
        _uiState.update {
            it.copy(
                connectionStatus = ConnectionStatus.DISCONNECTED,
                connectedAddress = "",
                isReconnecting = false,
                hasActiveSession = false,
                reconnectingNote = "",
                telemetry = null,
                lastTelemetryReceivedMs = 0L,
                lastPingMs = null,
                cameraFrame = null,
                screenFrame = null,
                cameraFrameCount = 0L,
                screenFrameCount = 0L,
                cameraFps = 0f,
                screenFps = 0f,
                cameraFrameKb = 0,
                screenFrameKb = 0,
                audioLevelDb = AudioDsp.SILENCE_DB,
                audioPacketsReceived = 0L,
                audioRecording = false,
                audioRecordingSec = 0,
                detectedSessionSpeakers = emptyList(),
                activeDownloadSegmentId = null,
                forensicSyncStatus = if (it.activeDownloadSegmentId != null) {
                    "Transfer paused — tap Resume after reconnecting"
                } else {
                    it.forensicSyncStatus
                },
            )
        }
        if (uiInForeground && (!discoveryRunning)) {
            startDiscovery()
        }
        if (!silent) {
            addLog("Disconnected", "Closed viewer session")
        }
    }

    private fun closeSocketOnly() {
        heartbeatJob?.cancel()
        heartbeatJob = null
        readerJob?.cancel()
        readerJob = null
        output = null
        runCatching { socket?.close() }
        socket = null
    }

    private fun handleDisconnect(sessionId: Long, reason: String, isError: Boolean = false) {
        if (activeSessionId != sessionId) return
        activeSessionId = sessionSeq.incrementAndGet()
        heartbeatJob?.cancel()
        heartbeatJob = null
        output = null
        runCatching { socket?.close() }
        socket = null

        val prevState = _uiState.value
        val willAutoReconnect = (!userInitiatedDisconnect) &&
            prevState.autoReconnectEnabled &&
            (currentTarget != null)

        if (willAutoReconnect && prevState.hasActiveSession) {
            // Preserve last frame + fullscreen mount during transient Tailscale/Wi-Fi drops
            // and remember which streams were live so reconnect restores them with zero clicks.
            prevState.telemetry?.let { tel ->
                if (!pendingStreamRecovery) {
                    resumeCameraOnReconnect = tel.cameraStreaming
                    resumeAudioOnReconnect = tel.audioStreaming
                    resumeMotionOnReconnect = tel.motionTrackingEnabled
                }
                pendingStreamRecovery = true
            }
            audioPlayer.stopPlayback()
            h264Decoder.reset()
            requestedForensicListForSession = false
            synchronized(fpsLock) {
                cameraTimestamps.clear()
                screenTimestamps.clear()
            }
            _uiState.update { state ->
                state.copy(
                    connectionStatus = ConnectionStatus.DISCONNECTED,
                    isReconnecting = true,
                    hasActiveSession = true,
                    cameraFps = 0f,
                    screenFps = 0f,
                    audioLevelDb = AudioDsp.SILENCE_DB,
                    activeDownloadSegmentId = null,
                    forensicSyncStatus = if (state.activeDownloadSegmentId != null) {
                        "Link dropped — partial file saved; tap Resume after reconnect"
                    } else {
                        state.forensicSyncStatus
                    },
                )
            }
        } else {
            audioPlayer.stopAndReset()
            h264Decoder.reset()
            requestedForensicListForSession = false
            lastCameraJpeg = null
            lastCameraBitmap = null
            lastScreenJpeg = null
            synchronized(fpsLock) {
                cameraTimestamps.clear()
                screenTimestamps.clear()
            }
            _uiState.update {
                it.copy(
                    connectionStatus = ConnectionStatus.DISCONNECTED,
                    connectedAddress = "",
                    isReconnecting = false,
                    hasActiveSession = false,
                    telemetry = null,
                    lastTelemetryReceivedMs = 0L,
                    lastPingMs = null,
                    cameraFrame = null,
                    screenFrame = null,
                    cameraFrameCount = 0L,
                    screenFrameCount = 0L,
                    cameraFps = 0f,
                    screenFps = 0f,
                    cameraFrameKb = 0,
                    screenFrameKb = 0,
                    audioLevelDb = AudioDsp.SILENCE_DB,
                    audioPacketsReceived = 0L,
                    audioRecording = false,
                    audioRecordingSec = 0,
                )
            }
        }
        addLog("Disconnected", reason, isError = isError)
        if ((!userInitiatedDisconnect) && _uiState.value.alertConfig.watchdogEnabled) {
            maybeFireAlert(
                alertRuleEngine.evaluateHostOffline(
                    currentHostLabel(),
                    _uiState.value.alertConfig,
                    System.currentTimeMillis(),
                ),
            )
        }
        if (uiInForeground && (!discoveryRunning) && !willAutoReconnect) {
            startDiscovery()
        }
        maybeScheduleAutoReconnect()
    }

    private fun maybeScheduleAutoReconnect() {
        val (targetHost, targetPort) = currentTarget ?: return
        if (userInitiatedDisconnect || (!_uiState.value.autoReconnectEnabled)) return
        reconnectAttempt += 1
        // Exponential backoff capped at 15s (1s -> 2s -> 4s -> 8s -> 15s) — never abandons monitoring!
        val delaySec = when (reconnectAttempt) {
            1 -> 1
            2 -> 2
            3 -> 4
            4 -> 8
            else -> 15
        }
        val attemptNumber = reconnectAttempt
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            var remainingSec = delaySec
            while ((remainingSec > 0) && isActive) {
                _uiState.update {
                    it.copy(
                        isReconnecting = true,
                        reconnectingNote = "Reconnecting to $targetHost:$targetPort in ${remainingSec}s (attempt #$attemptNumber)...",
                    )
                }
                delay(1.seconds)
                remainingSec -= 1
            }
            if (isActive && (!userInitiatedDisconnect) && _uiState.value.autoReconnectEnabled) {
                connectInternal(
                    trimmedHost = targetHost,
                    port = targetPort,
                    preserveActiveSession = _uiState.value.hasActiveSession,
                )
            }
        }
    }

    private fun addLog(title: String, detail: String, isError: Boolean = false) {
        if (isError) {
            Log.w(TAG, "$title: $detail")
        } else {
            Log.i(TAG, "$title: $detail")
        }
        val entry = ActivityLogEntry(
            timestampMs = System.currentTimeMillis(),
            title = title,
            detail = detail,
            isError = isError,
        )
        _uiState.update { state ->
            state.copy(logs = (listOf(entry) + state.logs).take(30))
        }
    }

    companion object {
        private const val TAG = "RemoteMonitorViewer"
        private const val VIEWER_PREFS = "remote_monitor_viewer_prefs"
        private const val KEY_AUTO_SYNC_FORENSIC = "auto_sync_forensic_enabled"
        private const val KEY_WATCHDOG_ENABLED = "watchdog_enabled"
        private const val KEY_ALERT_LIVE_PERSON = "alert_on_live_person"
        private const val KEY_ALERT_AMBIENT_DRIFT = "alert_on_ambient_drift"
        private const val KEY_ALERT_LOW_BATTERY = "alert_on_low_host_battery"
        private const val KEY_ALERT_KEYWORDS = "alert_keywords"
        private const val KEY_ALERT_COOLDOWN = "alert_cooldown_sec"
        private const val MAX_ALERT_KEYWORDS = 50
        private const val MAX_ALERT_KEYWORD_CHARS = 48
        private const val MIN_ALERT_COOLDOWN_SEC = 5
        private const val MAX_ALERT_COOLDOWN_SEC = 300
        private const val MAX_FORENSIC_AUTO_RETRIES = 2
        private const val FORENSIC_AUTO_SYNC_MAX_PING_MS = 1_800L
        private const val RTT_PROBE_NORMAL_INTERVAL_MS = 30_000L
        private const val RTT_PROBE_DEFERRED_INTERVAL_MS = 15_000L
        private const val CONNECT_TIMEOUT_MS = 10_000
        private const val READ_TIMEOUT_MS = 20_000
        private val HEARTBEAT_INTERVAL = 5.seconds
        private val EMPTY_BYTES = ByteArray(0)

        @Volatile
        private var instance: ViewerClient? = null

        fun getInstance(context: Context): ViewerClient =
            instance ?: synchronized(this) {
                instance ?: ViewerClient(context.applicationContext).also { instance = it }
            }
    }
}
