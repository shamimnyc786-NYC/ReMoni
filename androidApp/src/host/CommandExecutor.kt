package com.shamim.remotemonitor.host

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.tts.TextToSpeech
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.shamim.remotemonitor.R
import com.shamim.remotemonitor.protocol.CameraBrightnessMode
import com.shamim.remotemonitor.protocol.CommandAction
import com.shamim.remotemonitor.protocol.ForensicSyncProtocol
import com.shamim.remotemonitor.protocol.StreamQuality
import com.shamim.remotemonitor.protocol.VideoCodecMode
import com.shamim.remotemonitor.protocol.WireMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

class CommandExecutor(
    context: Context,
    private val appInventoryManager: AppInventoryManager,
    private val onSendWireMessage: (WireMessage) -> Unit,
    private val onToggleFlashlight: () -> Pair<Boolean, String>,
    private val onStartCamera: suspend () -> Pair<Boolean, String>,
    private val onStopCamera: suspend () -> Pair<Boolean, String>,
    private val onSwitchCamera: suspend () -> Pair<Boolean, String>,
    private val onSelectCameraSource: suspend (String) -> Pair<Boolean, String>,
    private val onSetCameraZoom: (Float) -> Pair<Boolean, String>,
    private val onSetCameraBrightness: (CameraBrightnessMode) -> Pair<Boolean, String>,
    private val onSetMotionSensitivity: (Int) -> Pair<Boolean, String>,
    private val onStopScreen: () -> Pair<Boolean, String>,
    private val onSetStreamQuality: (StreamQuality) -> Pair<Boolean, String>,
    private val onRequestScreenShare: () -> Pair<Boolean, String>,
    private val onStartAudio: () -> Pair<Boolean, String>,
    private val onStopAudio: () -> Pair<Boolean, String>,
    private val onToggleMotion: (Boolean?) -> Pair<Boolean, String>,
    private val onListForensicSegments: () -> Pair<Boolean, String> = { false to "Forensic archive unavailable" },
    private val onFetchForensicSegment: (String, Long) -> Pair<Boolean, String> = { _, _ -> false to "Forensic archive unavailable" },
    private val onAckForensicSegment: suspend (String, String, Boolean) -> Pair<Boolean, String> = { _, _, _ -> false to "Forensic archive unavailable" },
    private val onSetVideoCodec: (VideoCodecMode) -> Pair<Boolean, String> = { mode -> true to "Video codec set to ${mode.label}" },
    private val onEnrollFaceFromHost: suspend (String, Int?) -> Pair<Boolean, String> = { _, _ -> false to "Face enrollment unavailable" },
    private val onSetRetentionTtlDays: suspend (Int) -> Pair<Boolean, String> = { _ -> false to "Retention unavailable" },
    private val onUpdateLinkMetrics: (String) -> Pair<Boolean, String> = { _ -> true to "Link metrics ignored" },
    private val onRequestDiagnostics: () -> Pair<Boolean, String> = { false to "Diagnostics unavailable" },
    private val onRequestKeyFrame: () -> Pair<Boolean, String> = { false to "Keyframe request unavailable" },
    private val onSetFaceRecognitionConfig: (WireMessage.FaceRecognitionConfig) -> Pair<Boolean, String> = { config ->
        true to "Face recognition threshold set to ${config.similarityThreshold}"
    },
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val notifCounter = AtomicInteger(2000)
    private val ttsMutex = Mutex()

    @Volatile
    private var tts: TextToSpeech? = null

    @Volatile
    private var ttsReady: Boolean = false

    private val activeRingtone = AtomicReference<Ringtone?>(null)

    suspend fun execute(command: WireMessage.RemoteCommand): WireMessage.CommandAck {
        val (success, detail) = when (command.action) {
            CommandAction.PING -> true to "Pong from ${Build.MODEL}"
            CommandAction.VIBRATE -> triggerVibration()
            CommandAction.RING -> triggerRingAlert()
            CommandAction.TOGGLE_FLASHLIGHT -> onToggleFlashlight()
            CommandAction.SHOW_NOTIFICATION -> postRemoteNotification(command.message)
            CommandAction.START_CAMERA -> onStartCamera()
            CommandAction.STOP_CAMERA -> onStopCamera()
            CommandAction.SWITCH_CAMERA -> onSwitchCamera()
            CommandAction.SET_CAMERA_LENS -> onSelectCameraSource(command.message)
            CommandAction.SET_CAMERA_ZOOM -> {
                val zoom = command.message.trim().toFloatOrNull()
                if ((zoom == null) || !zoom.isFinite()) {
                    false to "Invalid camera zoom value: '${command.message.trim()}'"
                } else {
                    onSetCameraZoom(zoom)
                }
            }
            CommandAction.SET_CAMERA_BRIGHTNESS -> {
                val mode = CameraBrightnessMode.fromNameOrDefault(command.message)
                onSetCameraBrightness(mode)
            }
            CommandAction.SET_MOTION_SENSITIVITY -> {
                val sensitivity = command.message.trim().toIntOrNull()
                if (sensitivity == null) {
                    false to "Invalid motion sensitivity value: '${command.message.trim()}'"
                } else {
                    onSetMotionSensitivity(sensitivity)
                }
            }
            CommandAction.STOP_SCREEN -> onStopScreen()
            CommandAction.SET_STREAM_QUALITY -> {
                val quality = StreamQuality.fromNameOrDefault(command.message)
                onSetStreamQuality(quality)
            }
            CommandAction.SPEAK_TEXT -> speakTextAloud(command.message)
            CommandAction.WAKE_SCREEN -> wakeHostScreen()
            CommandAction.REQUEST_SCREEN_SHARE -> onRequestScreenShare()
            CommandAction.START_AUDIO -> onStartAudio()
            CommandAction.STOP_AUDIO -> onStopAudio()
            CommandAction.VOLUME_UP -> adjustHostVolume(AudioManager.ADJUST_RAISE)
            CommandAction.VOLUME_DOWN -> adjustHostVolume(AudioManager.ADJUST_LOWER)
            CommandAction.TOGGLE_MOTION -> {
                val desired = when (command.message.trim().lowercase(Locale.US)) {
                    "on", "true", "1" -> true
                    "off", "false", "0" -> false
                    else -> null
                }
                onToggleMotion(desired)
            }
            CommandAction.REQUEST_APP_LIST -> {
                scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    val apps = appInventoryManager.getInstalledApps()
                    onSendWireMessage(WireMessage.AppListSnapshot(apps))
                }
                true to "Requesting App List..."
            }
            CommandAction.UNINSTALL_APP -> {
                val success = appInventoryManager.uninstallApp(command.message.trim())
                success to if (success) "Uninstallation started for ${command.message}" else "Failed to start uninstallation for ${command.message}"
            }
            CommandAction.LAUNCH_APP -> {
                val success = appInventoryManager.launchApp(command.message.trim())
                success to if (success) "Launched ${command.message}" else "Failed to launch ${command.message}"
            }
            CommandAction.LIST_FORENSIC_SEGMENTS -> onListForensicSegments()
            CommandAction.FETCH_FORENSIC_SEGMENT -> {
                val parsed = ForensicSyncProtocol.decodeFetchPayload(command.message)
                if (parsed == null) {
                    false to "Invalid forensic fetch payload"
                } else {
                    onFetchForensicSegment(parsed.first, parsed.second)
                }
            }
            CommandAction.ACK_FORENSIC_SEGMENT -> {
                val parsed = ForensicSyncProtocol.decodeAckPayload(command.message)
                if (parsed == null) {
                    false to "Invalid forensic ACK payload"
                } else {
                    onAckForensicSegment(parsed.first, parsed.second, parsed.third)
                }
            }
            CommandAction.SET_VIDEO_CODEC -> {
                val mode = VideoCodecMode.fromNameOrDefault(command.message)
                onSetVideoCodec(mode)
            }
            CommandAction.ENROLL_FACE_FROM_HOST -> {
                val parts = command.message.trim().split("|")
                val memberId = parts.getOrNull(0)?.trim().orEmpty()
                val trackId = parts.getOrNull(1)?.trim()?.toIntOrNull()
                if (memberId.isEmpty()) {
                    false to "Missing member id for face enrollment"
                } else {
                    onEnrollFaceFromHost(memberId, trackId)
                }
            }
            CommandAction.SET_RETENTION_TTL_DAYS -> {
                val days = command.message.trim().toIntOrNull()
                if (days == null) {
                    false to "Invalid retention TTL value: '${command.message.trim()}'"
                } else {
                    onSetRetentionTtlDays(days)
                }
            }
            CommandAction.UPDATE_LINK_METRICS -> onUpdateLinkMetrics(command.message)
            CommandAction.REQUEST_DIAGNOSTICS -> onRequestDiagnostics()
            CommandAction.REQUEST_KEYFRAME -> onRequestKeyFrame()
            CommandAction.SET_FACE_RECOGNITION_CONFIG -> {
                try {
                    val config = WireMessage.FaceRecognitionConfig.fromJson(command.message)
                    onSetFaceRecognitionConfig(config)
                } catch (e: Exception) {
                    false to "Invalid face recognition config: ${e.message}"
                }
            }
        }

        return WireMessage.CommandAck(
            commandId = command.id,
            action = command.action,
            success = success,
            detail = detail,
            timestampMs = System.currentTimeMillis(),
        )
    }

    private fun adjustHostVolume(direction: Int): Pair<Boolean, String> {
        return try {
            val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                ?: return false to "AudioManager unavailable"
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI)
            val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val pct = (cur * 100) / max
            true to "Host media volume: $pct% ($cur/$max)"
        } catch (e: Exception) {
            false to "Volume adjust failed: ${e.message ?: "error"}"
        }
    }

    private fun triggerVibration(): Pair<Boolean, String> {
        return try {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = appContext.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vm?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                appContext.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            if (vibrator == null || !vibrator.hasVibrator()) {
                return false to "Device has no vibrator"
            }
            val pattern = longArrayOf(0, 220, 120, 220)
            vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1))
            true to "Vibrated host device"
        } catch (e: Exception) {
            false to "Vibrate failed: ${e.message ?: "error"}"
        }
    }

    private fun triggerRingAlert(): Pair<Boolean, String> {
        return try {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                ?: return false to "No system alert tone available"
            val ringtone = RingtoneManager.getRingtone(appContext, uri)
                ?: return false to "Could not load ringtone"
            runCatching { activeRingtone.getAndSet(null)?.let { if (it.isPlaying) it.stop() } }.getOrNull()
            ringtone.play()
            activeRingtone.set(ringtone)
            scope.launch {
                delay(3000L)
                runCatching {
                    if (ringtone.isPlaying) ringtone.stop()
                }.getOrNull()
                activeRingtone.compareAndSet(ringtone, null)
            }
            true to "Playing 3s alert tone on host"
        } catch (e: Exception) {
            false to "Ring alert failed: ${e.message ?: "error"}"
        }
    }

    private suspend fun speakTextAloud(rawText: String): Pair<Boolean, String> {
        val text = rawText.trim()
        if (text.isBlank()) {
            return false to "No text provided to speak"
        }
        val engine = ensureTtsReady() ?: return false to "Text-to-Speech unavailable on host"
        val result = runCatching {
            engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "rm-${System.currentTimeMillis()}")
        }.getOrElse { TextToSpeech.ERROR }
        return if (result == TextToSpeech.SUCCESS) {
            true to "Spoke: \"$text\""
        } else {
            false to "Text-to-Speech failed to speak"
        }
    }

    private suspend fun ensureTtsReady(): TextToSpeech? = ttsMutex.withLock {
        if (ttsReady && tts != null) return@withLock tts
        withTimeoutOrNull(4000L) {
            suspendCancellableCoroutine { cont ->
                val instanceRef = AtomicReference<TextToSpeech?>(null)
                val cancelled = AtomicBoolean(false)
                val callbackStatus = AtomicInteger(Int.MIN_VALUE)

                fun finalizeInit(engine: TextToSpeech, status: Int) {
                    if (cancelled.get()) {
                        runCatching { engine.shutdown() }
                        return
                    }
                    if (status == TextToSpeech.SUCCESS) {
                        runCatching { engine.language = Locale.getDefault() }
                        tts = engine
                        ttsReady = true
                        if (cont.isActive) cont.resume(engine)
                    } else {
                        runCatching { engine.shutdown() }
                        if (cont.isActive) cont.resume(null)
                    }
                }

                cont.invokeOnCancellation {
                    cancelled.set(true)
                    val existing = instanceRef.getAndSet(null)
                    if (existing != null) {
                        runCatching { existing.shutdown() }
                    }
                }

                val created = TextToSpeech(appContext) { status ->
                    callbackStatus.set(status)
                    instanceRef.get()?.let { engine ->
                        finalizeInit(engine, status)
                    }
                }
                if (cancelled.get()) {
                    runCatching { created.shutdown() }
                    return@suspendCancellableCoroutine
                }
                instanceRef.set(created)
                // Handle synchronous OnInitListener invocation that fired before constructor returned.
                val syncStatus = callbackStatus.get()
                if (syncStatus != Int.MIN_VALUE) {
                    finalizeInit(created, syncStatus)
                }
            }
        }
    }

    fun release() {
        scope.coroutineContext.cancelChildren()
        // The 3s auto-stop above is a scope child: cancelling it would orphan a
        // playing ringtone, so always stop the tracked tone directly here.
        runCatching { activeRingtone.getAndSet(null)?.let { if (it.isPlaying) it.stop() } }
        ttsReady = false
        val engine = tts
        tts = null
        if (engine != null) {
            runCatching { engine.stop() }
            runCatching { engine.shutdown() }
        }
    }

    @Suppress("DEPRECATION")
    private fun wakeHostScreen(): Pair<Boolean, String> {
        return try {
            val pm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
                ?: return false to "PowerManager unavailable"
            val lock = pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "RemoteMonitor:WakeScreen",
            )
            lock.setReferenceCounted(false)
            lock.acquire(6000L)
            scope.launch {
                delay(6000L)
                runCatching { if (lock.isHeld) lock.release() }
            }
            true to "Woke host display for 6s"
        } catch (e: Exception) {
            false to "Wake screen failed: ${e.message ?: "error"}"
        }
    }

    private fun postRemoteNotification(rawMessage: String): Pair<Boolean, String> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                return false to "POST_NOTIFICATIONS permission not granted on host"
            }
        }
        val manager = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return false to "NotificationManager unavailable"

        val channel = NotificationChannel(
            ALERT_CHANNEL_ID,
            "RemoteMonitor Alerts",
            NotificationManager.IMPORTANCE_HIGH,
        )
        manager.createNotificationChannel(channel)

        val text = rawMessage.trim().ifBlank { "Remote ping alert from Viewer" }
        val notification = NotificationCompat.Builder(appContext, ALERT_CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("RemoteMonitor Alert")
            .setContentText(text)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .build()

        manager.notify(notifCounter.incrementAndGet(), notification)
        return true to "Notification posted: \"$text\""
    }

    companion object {
        const val ALERT_CHANNEL_ID = "remotemonitor_alerts"
    }
}
