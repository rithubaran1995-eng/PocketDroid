package com.example.pocketdroid.runtime

import android.content.Context
import android.net.wifi.WifiManager
import android.os.PowerManager
import com.example.pocketdroid.LogStore

/**
 * Holds a reference-counted partial WakeLock and low-latency WifiLock so Android does not
 * throttle Wi-Fi or CPU during Alpine, runtime bundle, apk, or npm downloads and installs.
 */
class InstallNetworkGuard(context: Context) {
    private val appContext = context.applicationContext

    suspend fun <T> withHighSpeedLocks(
        tag: String,
        block: suspend () -> T,
    ): T {
        acquire(appContext, tag)
        return try {
            block()
        } finally {
            release(tag)
        }
    }

    fun <T> withHighSpeedLocksBlocking(
        tag: String,
        block: () -> T,
    ): T {
        acquire(appContext, tag)
        return try {
            block()
        } finally {
            release(tag)
        }
    }

    companion object {
        private const val LOG_TAG = "InstallNetworkGuard"
        private const val WAKE_LOCK_TAG = "PocketDroid:InstallWakeLock"
        private const val WIFI_LOCK_TAG = "PocketDroid:InstallWifiLock"
        private const val MAX_LOCK_TIMEOUT_MS = 30L * 60L * 1000L // 30 minutes safety cap

        private val lock = Any()
        private var refCount = 0
        private var wakeLock: PowerManager.WakeLock? = null
        private var wifiLock: WifiManager.WifiLock? = null

        private fun acquire(context: Context, tag: String) {
            synchronized(lock) {
                refCount += 1
                if (refCount > 1) return

                try {
                    val pm = context.getSystemService(PowerManager::class.java)
                    wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG)?.apply {
                        setReferenceCounted(false)
                        acquire(MAX_LOCK_TIMEOUT_MS)
                    }
                } catch (e: Exception) {
                    LogStore.append(LOG_TAG, "WakeLock acquire skipped ($tag): ${e.message}", LogStore.Level.DEBUG)
                }

                try {
                    val wm = context.applicationContext.getSystemService(WifiManager::class.java)
                    wifiLock = wm?.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, WIFI_LOCK_TAG)?.apply {
                        setReferenceCounted(false)
                        acquire()
                    }
                } catch (e: Exception) {
                    LogStore.append(LOG_TAG, "WifiLock acquire skipped ($tag): ${e.message}", LogStore.Level.DEBUG)
                }
            }
        }

        private fun release(tag: String) {
            synchronized(lock) {
                if (refCount <= 0) {
                    refCount = 0
                    return
                }
                refCount -= 1
                if (refCount > 0) return

                runCatching {
                    wakeLock?.takeIf { it.isHeld }?.release()
                }.onFailure { e ->
                    LogStore.append(LOG_TAG, "WakeLock release warning ($tag): ${e.message}", LogStore.Level.DEBUG)
                }
                wakeLock = null

                runCatching {
                    wifiLock?.takeIf { it.isHeld }?.release()
                }.onFailure { e ->
                    LogStore.append(LOG_TAG, "WifiLock release warning ($tag): ${e.message}", LogStore.Level.DEBUG)
                }
                wifiLock = null
            }
        }
    }
}
