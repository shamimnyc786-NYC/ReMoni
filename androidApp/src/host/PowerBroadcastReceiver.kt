/*
 * Safeguard 1: Debounce ACTION_POWER_CONNECTED / ACTION_POWER_DISCONNECTED
 * 4-second window so unstable power-bank/cable toggles never trigger camera or
 * foreground-service restart loops.
 */
package com.shamim.remotemonitor.host

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.ConcurrentHashMap

/** Debounced power broadcast receiver.
 * Tracks last-trigger timestamps per-action to suppress rapid toggles
 * that can occur with weak power banks, failing cables, or loose USB-C contacts.
 */
class PowerBroadcastReceiver : BroadcastReceiver() {

    // 4-second debounce window — adjust as needed for your hardware
    private val debounceWindowMs = 4_000L

    // Track last-trigger time per-action string (action -> last trigger epoch)
    private val lastTriggerMs = ConcurrentHashMap<String, Long>()

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action
        if (action != null) {
            val now = SystemClock.elapsedRealtime()
            val last = lastTriggerMs[action]

            // If we've fired recently for this exact action, suppress
            if ((last != null) && ((now - last) < debounceWindowMs)) {
                Log.d(
                    "PowerBroadcastReceiver",
                    "Suppressed duplicate power action `$action` within debounce window " +
                        "(${now - last}ms ago)",
                )
                return
            }

            // Record this trigger and proceed
            lastTriggerMs[action] = now

            when (action) {
                Intent.ACTION_POWER_CONNECTED -> {
                    Log.i("PowerBroadcastReceiver", "Debounced ACTION_POWER_CONNECTED")
                    // Use a delayed post to avoid handling during camera-critical sections
                    Handler(Looper.getMainLooper()).post {
                        if (HostMonitorService.isStoppedByUser(context)) return@post
                        val startIntent = Intent(context.applicationContext, HostMonitorService::class.java)
                        context.applicationContext.startService(startIntent)
                    }
                }
                Intent.ACTION_POWER_DISCONNECTED -> {
                    Log.i("PowerBroadcastReceiver", "Debounced ACTION_POWER_DISCONNECTED")
                    // Do NOT immediately restart heavy services on disconnect;
                    // let the watchdog decide after the stall threshold.
                }
                else -> Log.d("PowerBroadcastReceiver", "Ignored non-power action: `$action`")
            }
        }
    }
}
