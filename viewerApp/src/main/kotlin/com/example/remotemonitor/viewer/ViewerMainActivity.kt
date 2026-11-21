package com.example.remotemonitor.viewer

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.remotemonitor.protocol.MonitorProtocol

private data class LaunchTarget(
    val host: String = "",
    val port: Int = MonitorProtocol.DEFAULT_PORT,
    val triggerId: Int = 0,
)

class ViewerMainActivity : ComponentActivity() {
    private var launchTarget by mutableStateOf(LaunchTarget())
    private var fullscreenCameraTrigger by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        applyIntent(intent)
        setContent {
            ViewerScreen(
                initialHost = launchTarget.host,
                initialPort = launchTarget.port,
                connectTrigger = launchTarget.triggerId,
                openFullscreenCameraTrigger = fullscreenCameraTrigger,
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyIntent(intent)
    }

    private fun applyIntent(intent: Intent?) {
        if (intent != null && intent.getBooleanExtra(EXTRA_OPEN_FULLSCREEN_CAMERA, false)) {
            intent.removeExtra(EXTRA_OPEN_FULLSCREEN_CAMERA)
            fullscreenCameraTrigger += 1
        }
        val host = intent?.getStringExtra(EXTRA_HOST).orEmpty().trim()
        if (host.isNotEmpty()) {
            val port = intent?.getIntExtra(EXTRA_PORT, MonitorProtocol.DEFAULT_PORT)
                ?: MonitorProtocol.DEFAULT_PORT
            val pin = intent?.getStringExtra(EXTRA_PIN).orEmpty().trim()
            if (pin.isNotEmpty()) {
                ViewerClient.getInstance(this).connect(host, port, pairingPin = pin)
            } else {
                launchTarget = LaunchTarget(
                    host = host,
                    port = port,
                    triggerId = launchTarget.triggerId + 1,
                )
            }
        }
    }

    companion object {
        const val EXTRA_HOST = "host"
        const val EXTRA_PORT = "port"
        const val EXTRA_PIN = "pin"

        /** Tapping a watchdog alert jumps straight into fullscreen Camera + Live CC. */
        const val EXTRA_OPEN_FULLSCREEN_CAMERA = "open_fullscreen_camera"
    }
}
