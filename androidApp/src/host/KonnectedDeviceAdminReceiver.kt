package com.shamim.remotemonitor.host

import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log
import com.shamim.remotemonitor.R

/**
 * Device Admin receiver for KonnectedHost.
 *
 * Grants KonnectedHost active Device Admin status under Android Security -> Device admin apps,
 * protecting the host daemon from accidental uninstallation and ensuring background persistence.
 */
class KonnectedDeviceAdminReceiver : DeviceAdminReceiver() {

    override fun onEnabled(context: Context, intent: Intent) {
        super.onEnabled(context, intent)
        Log.i(TAG, "KonnectedHost Device Admin enabled; ensuring HostMonitorService is active")
        HostMonitorService.startServiceAutomatically(context.applicationContext)
    }

    override fun onDisableRequested(context: Context, intent: Intent): CharSequence {
        Log.w(TAG, "Device Admin disable requested for KonnectedHost")
        return context.getString(R.string.device_admin_disable_warning)
    }

    override fun onDisabled(context: Context, intent: Intent) {
        super.onDisabled(context, intent)
        Log.w(TAG, "KonnectedHost Device Admin disabled")
    }

    companion object {
        private const val TAG = "KonnectedDeviceAdmin"

        fun componentName(context: Context): ComponentName =
            ComponentName(context.applicationContext, KonnectedDeviceAdminReceiver::class.java)

        fun isAdminActive(context: Context): Boolean {
            val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
                ?: return false
            return runCatching { dpm.isAdminActive(componentName(context)) }.getOrDefault(false)
        }

        fun buildEnableAdminIntent(context: Context): Intent =
            Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
                putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, componentName(context))
                putExtra(
                    DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                    context.getString(R.string.device_admin_description),
                )
            }
    }
}
