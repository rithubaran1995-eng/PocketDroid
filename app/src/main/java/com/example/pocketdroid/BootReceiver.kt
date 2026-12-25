package com.example.pocketdroid

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.util.Log
import androidx.core.content.ContextCompat

class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (!isBootCompletedAction(intent.action)) return

        val prefs = AppPreferences(context)
        if (!prefs.startOnBoot) {
            Log.d(TAG, "BOOT_COMPLETED received, but startOnBoot is disabled")
            LogStore.append(TAG, "Boot completed; auto-start disabled", LogStore.Level.DEBUG)
            return
        }

        if (prefs.onlyWhileCharging && !isDeviceCharging(context)) {
            Log.d(TAG, "BOOT_COMPLETED received, but device is not charging")
            LogStore.append(TAG, "Boot completed; waiting for charger", LogStore.Level.INFO)
            return
        }

        Log.d(TAG, "Starting SupervisorService on boot")
        LogStore.append(TAG, "Starting SupervisorService on boot", LogStore.Level.INFO)
        val serviceIntent = Intent(context, SupervisorService::class.java)
        ContextCompat.startForegroundService(context, serviceIntent)
    }

    companion object {
        private const val TAG = "BootReceiver"

        internal fun isBootCompletedAction(action: String?): Boolean {
            return action == Intent.ACTION_BOOT_COMPLETED
        }

        fun isDeviceCharging(context: Context): Boolean {
            val batteryStatus = context.registerReceiver(
                null,
                IntentFilter(Intent.ACTION_BATTERY_CHANGED)
            ) ?: return false
            val status = batteryStatus.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            if (status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL
            ) {
                return true
            }
            val plugged = batteryStatus.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
            return plugged != 0
        }
    }
}
