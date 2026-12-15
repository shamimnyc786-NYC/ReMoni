package com.shamim.remotemonitor.host

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

class BootCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action
        if ((action == Intent.ACTION_BOOT_COMPLETED) ||
            (action == Intent.ACTION_USER_UNLOCKED) ||
            (action == Intent.ACTION_MY_PACKAGE_REPLACED) ||
            (action == "android.intent.action.QUICKBOOT_POWERON") ||
            (action == "com.htc.intent.action.QUICKBOOT_POWERON")
        ) {
            Log.i(
                "BootCompletedReceiver",
                "System trigger ($action). Starting HostMonitorService automatically..."
            )
            HostMonitorService.startServiceAutomatically(context.applicationContext)
        }
    }
}
