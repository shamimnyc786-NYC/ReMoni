package com.shamim.remotemonitor.host

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.StatFs
import android.os.SystemClock
import android.provider.Settings
import com.shamim.remotemonitor.network.FrameSocket
import com.shamim.remotemonitor.protocol.CameraBrightnessMode
import com.shamim.remotemonitor.protocol.CameraLens
import com.shamim.remotemonitor.protocol.CameraSourceInfo
import com.shamim.remotemonitor.protocol.StreamQuality
import com.shamim.remotemonitor.protocol.VideoCodecMode
import com.shamim.remotemonitor.protocol.WireMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class TelemetryCollector(private val context: Context) {
    private val appContext = context.applicationContext

    suspend fun collectAsync(
        cameraStreaming: Boolean,
        cameraLens: CameraLens,
        screenStreaming: Boolean,
        flashlightOn: Boolean,
        streamQuality: StreamQuality,
        audioStreaming: Boolean = false,
        audioLevelDb: Float = -96f,
        audioActive: Boolean = false,
        motionTrackingEnabled: Boolean = false,
        motionDetected: Boolean = false,
        motionScore: Float = 0f,
        activeCameraKey: String = "",
        activeCameraLabel: String = "",
        cameraZoomRatio: Float = 1f,
        availableCameras: List<CameraSourceInfo> = emptyList(),
        cameraBrightnessMode: CameraBrightnessMode = CameraBrightnessMode.AUTO,
        sceneBrightnessPercent: Int = 0,
        motionSensitivity: Int = 60,
        motionSummaryEncoded: String = "",
        videoCodecMode: VideoCodecMode = VideoCodecMode.H264,
    ): WireMessage.TelemetrySnapshot = withContext(Dispatchers.IO) {
        collect(
            cameraStreaming = cameraStreaming,
            cameraLens = cameraLens,
            screenStreaming = screenStreaming,
            flashlightOn = flashlightOn,
            streamQuality = streamQuality,
            audioStreaming = audioStreaming,
            audioLevelDb = audioLevelDb,
            audioActive = audioActive,
            motionTrackingEnabled = motionTrackingEnabled,
            motionDetected = motionDetected,
            motionScore = motionScore,
            activeCameraKey = activeCameraKey,
            activeCameraLabel = activeCameraLabel,
            cameraZoomRatio = cameraZoomRatio,
            availableCameras = availableCameras,
            cameraBrightnessMode = cameraBrightnessMode,
            sceneBrightnessPercent = sceneBrightnessPercent,
            motionSensitivity = motionSensitivity,
            motionSummaryEncoded = motionSummaryEncoded,
            videoCodecMode = videoCodecMode,
        )
    }

    fun collect(
        cameraStreaming: Boolean,
        cameraLens: CameraLens,
        screenStreaming: Boolean,
        flashlightOn: Boolean,
        streamQuality: StreamQuality,
        audioStreaming: Boolean = false,
        audioLevelDb: Float = -96f,
        audioActive: Boolean = false,
        motionTrackingEnabled: Boolean = false,
        motionDetected: Boolean = false,
        motionScore: Float = 0f,
        activeCameraKey: String = "",
        activeCameraLabel: String = "",
        cameraZoomRatio: Float = 1f,
        availableCameras: List<CameraSourceInfo> = emptyList(),
        cameraBrightnessMode: CameraBrightnessMode = CameraBrightnessMode.AUTO,
        sceneBrightnessPercent: Int = 0,
        motionSensitivity: Int = 60,
        motionSummaryEncoded: String = "",
        videoCodecMode: VideoCodecMode = VideoCodecMode.H264,
    ): WireMessage.TelemetrySnapshot {
        val deviceName = runCatching {
            Settings.Global.getString(appContext.contentResolver, Settings.Global.DEVICE_NAME)
        }.getOrNull().orEmpty().ifBlank { Build.MODEL }

        val batteryIntent = appContext.registerReceiver(
            null,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED),
        )
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val batteryPercent = if (level >= 0 && scale > 0) (level * 100) / scale else 0
        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        val tempTenths = batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
        val batteryTempC = tempTenths / 10f

        val activityManager = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        activityManager?.getMemoryInfo(memInfo)
        val ramTotalMb = memInfo.totalMem / (1024L * 1024L)
        val ramUsedMb = ((memInfo.totalMem - memInfo.availMem).coerceAtLeast(0L)) / (1024L * 1024L)

        val statFs = StatFs(Environment.getDataDirectory().path)
        val bytesPerGb = 1024f * 1024f * 1024f
        val storageTotalGb = statFs.totalBytes / bytesPerGb
        val storageUsedGb = (statFs.totalBytes - statFs.availableBytes).coerceAtLeast(0L) / bytesPerGb

        val powerManager = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val screenOn = powerManager?.isInteractive ?: true
        val uptimeMinutes = (SystemClock.elapsedRealtime() / 60_000L).coerceAtLeast(0L)

        val ifaceIps = FrameSocket.getLocalInterfaceIps()
        val ips = ifaceIps.map { it.ipAddress }
        val ipAddress = ips.firstOrNull().orEmpty()
        val allAddresses = ips.joinToString(", ")
        val hasVpnInterface = ifaceIps.any { info ->
            info.interfaceName.startsWith("tun", ignoreCase = true) ||
                isTailscaleIp(info.ipAddress)
        }
        val networkType = detectNetworkType(hasVpnInterface)

        return WireMessage.TelemetrySnapshot(
            deviceName = deviceName,
            manufacturer = Build.MANUFACTURER.replaceFirstChar { it.uppercase() },
            model = Build.MODEL,
            androidVersion = Build.VERSION.RELEASE ?: "Unknown",
            sdkInt = Build.VERSION.SDK_INT,
            batteryPercent = batteryPercent,
            isCharging = isCharging,
            batteryTempC = batteryTempC,
            ramUsedMb = ramUsedMb,
            ramTotalMb = ramTotalMb,
            storageUsedGb = storageUsedGb,
            storageTotalGb = storageTotalGb,
            networkType = networkType,
            ipAddress = ipAddress,
            cameraStreaming = cameraStreaming,
            cameraLens = cameraLens,
            screenStreaming = screenStreaming,
            flashlightOn = flashlightOn,
            timestampMs = System.currentTimeMillis(),
            streamQuality = streamQuality,
            uptimeMinutes = uptimeMinutes,
            screenOn = screenOn,
            allAddresses = allAddresses,
            audioStreaming = audioStreaming,
            audioLevelDb = audioLevelDb,
            audioActive = audioActive,
            motionTrackingEnabled = motionTrackingEnabled,
            motionDetected = motionDetected,
            motionScore = motionScore,
            activeCameraKey = activeCameraKey,
            activeCameraLabel = activeCameraLabel,
            cameraZoomRatio = cameraZoomRatio,
            availableCamerasEncoded = CameraSourceInfo.encodeList(availableCameras),
            cameraBrightnessMode = cameraBrightnessMode,
            sceneBrightnessPercent = sceneBrightnessPercent,
            motionSensitivity = motionSensitivity,
            motionSummaryEncoded = motionSummaryEncoded,
            videoCodecMode = videoCodecMode,
        )
    }

    private fun detectNetworkType(hasVpnInterface: Boolean): String {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return "Unknown"
        val activeNetwork = cm.activeNetwork
        val activeCaps = activeNetwork?.let { cm.getNetworkCapabilities(it) }

        @Suppress("DEPRECATION")
        val anyVpnTransport = activeCaps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true ||
            cm.allNetworks.any { net ->
                cm.getNetworkCapabilities(net)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
            }
        val isVpn = anyVpnTransport || hasVpnInterface

        if (activeCaps == null) {
            return if (isVpn) "VPN" else "Offline"
        }
        val base = when {
            activeCaps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            activeCaps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
            activeCaps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Cellular"
            isVpn -> "VPN"
            else -> "Connected"
        }
        return if (isVpn && base != "VPN") "$base (VPN)" else base
    }

    internal companion object {
        internal fun isTailscaleIp(ip: String): Boolean {
            val parts = ip.split('.')
            if (parts.size != 4) return false
            val first = parts[0].toIntOrNull() ?: return false
            val second = parts[1].toIntOrNull() ?: return false
            return first == 100 && second in 64..127
        }
    }
}
