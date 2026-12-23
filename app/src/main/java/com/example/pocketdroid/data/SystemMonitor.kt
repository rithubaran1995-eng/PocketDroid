package com.example.pocketdroid.data

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.TrafficStats
import android.os.BatteryManager
import android.os.Environment
import android.os.Process
import android.os.StatFs
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.Inet4Address
import java.util.Locale

data class RamStats(
    val usedPercent: Double,
    val usedBytes: Long,
    val totalBytes: Long,
    val availableBytes: Long,
)

data class StorageStats(
    val usedBytes: Long,
    val totalBytes: Long,
    val availableBytes: Long,
) {
    val usedPercent: Double
        get() = if (totalBytes > 0L) (usedBytes.toDouble() / totalBytes.toDouble() * 100.0).coerceIn(0.0, 100.0) else 0.0
}

data class NetworkStats(
    val wifiConnected: Boolean?,
    val wifiIpAddress: String?,
    val rxBytesPerSec: Double?,
    val txBytesPerSec: Double?,
)

data class BatteryStats(
    val levelPercent: Int?,
    val isCharging: Boolean?,
    val temperatureCelsius: Double?,
) {
    val isOverheating: Boolean
        get() = temperatureCelsius != null && temperatureCelsius > OVERHEAT_THRESHOLD_C

    companion object {
        const val OVERHEAT_THRESHOLD_C = 40.0
    }
}

data class FastMetricsSnapshot(
    val ram: RamStats?,
    val appCpuPercent: Double?,
    val network: NetworkStats,
)

data class SlowMetricsSnapshot(
    val storage: StorageStats?,
    val battery: BatteryStats,
)

class SystemMonitor(
    context: Context,
) {
    private val appContext = context.applicationContext
    private val lock = Any()
    private var prevCpuTicks: Long? = null
    private var prevCpuWallMs: Long? = null
    private var prevRxBytes: Long? = null
    private var prevTxBytes: Long? = null
    private var prevNetWallMs: Long? = null
    private val clockTicksPerSec: Long = runCatching {
        Os.sysconf(OsConstants._SC_CLK_TCK)
    }.getOrDefault(DEFAULT_CLK_TCK).takeIf { it > 0L } ?: DEFAULT_CLK_TCK
    private val cpuCores: Int = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)

    suspend fun sampleFastMetrics(): FastMetricsSnapshot = withContext(Dispatchers.IO) {
        val nowMs = SystemClock.elapsedRealtime()
        FastMetricsSnapshot(
            ram = readRamStats(),
            appCpuPercent = readAppCpuPercent(nowMs),
            network = readNetworkStats(nowMs),
        )
    }

    suspend fun sampleSlowMetrics(): SlowMetricsSnapshot = withContext(Dispatchers.IO) {
        SlowMetricsSnapshot(
            storage = readStorageStats(),
            battery = readBatteryStats(),
        )
    }

    private fun readRamStats(): RamStats? {
        return try {
            val activityManager = appContext.getSystemService(ActivityManager::class.java) ?: return null
            val info = ActivityManager.MemoryInfo()
            activityManager.getMemoryInfo(info)
            computeRamStats(totalBytes = info.totalMem, availableBytes = info.availMem)
        } catch (_: Exception) {
            null
        }
    }

    private fun readAppCpuPercent(nowMs: Long): Double? {
        return try {
            val statLine = File("/proc/self/stat").readText()
            val currTicks = parseProcSelfStatTicks(statLine) ?: return null
            synchronized(lock) {
                val pTicks = prevCpuTicks
                val pWall = prevCpuWallMs
                prevCpuTicks = currTicks
                prevCpuWallMs = nowMs
                if (pTicks == null || pWall == null) return null
                computeProcessCpuPercent(
                    prevTicks = pTicks,
                    currTicks = currTicks,
                    elapsedWallMs = nowMs - pWall,
                    clockTicksPerSec = clockTicksPerSec,
                    cpuCores = cpuCores,
                )
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun readStorageStats(): StorageStats? {
        return try {
            val statFs = StatFs(Environment.getDataDirectory().absolutePath)
            computeStorageStats(
                totalBytes = statFs.totalBytes,
                availableBytes = statFs.availableBytes,
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun readNetworkStats(nowMs: Long): NetworkStats {
        val (wifiConnected, wifiIp) = readWifiInfo()
        val uid = Process.myUid()
        val rxNow = runCatching { TrafficStats.getUidRxBytes(uid) }.getOrDefault(TrafficStats.UNSUPPORTED.toLong())
        val txNow = runCatching { TrafficStats.getUidTxBytes(uid) }.getOrDefault(TrafficStats.UNSUPPORTED.toLong())

        val (rxRate, txRate) = synchronized(lock) {
            val pRx = prevRxBytes
            val pTx = prevTxBytes
            val pWall = prevNetWallMs
            prevRxBytes = if (rxNow >= 0L) rxNow else null
            prevTxBytes = if (txNow >= 0L) txNow else null
            prevNetWallMs = nowMs
            if (pWall == null) {
                null to null
            } else {
                val elapsed = nowMs - pWall
                val r = if (pRx != null && rxNow >= 0L) computeTransferRateBytesPerSec(pRx, rxNow, elapsed) else null
                val t = if (pTx != null && txNow >= 0L) computeTransferRateBytesPerSec(pTx, txNow, elapsed) else null
                r to t
            }
        }

        return NetworkStats(
            wifiConnected = wifiConnected,
            wifiIpAddress = wifiIp,
            rxBytesPerSec = rxRate,
            txBytesPerSec = txRate,
        )
    }

    private fun readWifiInfo(): Pair<Boolean?, String?> {
        return try {
            val cm = appContext.getSystemService(ConnectivityManager::class.java) ?: return null to null
            val activeNetwork = cm.activeNetwork ?: return false to null
            val caps = cm.getNetworkCapabilities(activeNetwork) ?: return false to null
            val isWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
            if (!isWifi) return false to null
            val linkProps = cm.getLinkProperties(activeNetwork)
            val ip = linkProps?.linkAddresses
                ?.mapNotNull { it.address }
                ?.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
                ?.hostAddress
            true to ip
        } catch (_: Exception) {
            null to null
        }
    }

    private fun readBatteryStats(): BatteryStats {
        return try {
            val intent = appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                ?: return BatteryStats(null, null, null)
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1)
            val tempTenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
            computeBatteryStats(level, scale, status, plugged, tempTenths)
        } catch (_: Exception) {
            BatteryStats(null, null, null)
        }
    }

    companion object {
    private val WHITESPACE_REGEX = Regex("\\s+")
        private const val DEFAULT_CLK_TCK = 100L

        internal fun computeRamStats(totalBytes: Long, availableBytes: Long): RamStats? {
            if (totalBytes <= 0L) return null
            val safeAvail = availableBytes.coerceIn(0L, totalBytes)
            val used = (totalBytes - safeAvail).coerceAtLeast(0L)
            val pct = (used.toDouble() / totalBytes.toDouble() * 100.0).coerceIn(0.0, 100.0)
            return RamStats(
                usedPercent = pct,
                usedBytes = used,
                totalBytes = totalBytes,
                availableBytes = safeAvail,
            )
        }

        internal fun computeStorageStats(totalBytes: Long, availableBytes: Long): StorageStats? {
            if (totalBytes <= 0L) return null
            val safeAvail = availableBytes.coerceIn(0L, totalBytes)
            val used = (totalBytes - safeAvail).coerceAtLeast(0L)
            return StorageStats(
                usedBytes = used,
                totalBytes = totalBytes,
                availableBytes = safeAvail,
            )
        }

        /**
         * Parses utime (field 14) + stime (field 15) in clock ticks from /proc/self/stat.
         * Slices after the last ')' so process names containing spaces/parentheses are safe.
         */
        internal fun parseProcSelfStatTicks(statLine: String): Long? {
            val closeParenIndex = statLine.lastIndexOf(')')
            if (closeParenIndex == -1 || closeParenIndex + 2 >= statLine.length) return null
            val rest = statLine.substring(closeParenIndex + 2).trim().split(WHITESPACE_REGEX)
            // After comm (field 2), index 0 is field 3 (state), so utime (14) = 11, stime (15) = 12.
            if (rest.size <= 12) return null
            val utime = rest[11].toLongOrNull() ?: return null
            val stime = rest[12].toLongOrNull() ?: return null
            return utime + stime
        }

        internal fun computeProcessCpuPercent(
            prevTicks: Long,
            currTicks: Long,
            elapsedWallMs: Long,
            clockTicksPerSec: Long,
            cpuCores: Int,
        ): Double? {
            if (elapsedWallMs <= 0L || clockTicksPerSec <= 0L || cpuCores <= 0) return null
            val deltaTicks = currTicks - prevTicks
            if (deltaTicks < 0L) return null
            val cpuSeconds = deltaTicks.toDouble() / clockTicksPerSec.toDouble()
            val wallSeconds = elapsedWallMs.toDouble() / 1000.0
            val totalCapacitySeconds = wallSeconds * cpuCores.toDouble()
            return (cpuSeconds / totalCapacitySeconds * 100.0).coerceIn(0.0, 100.0)
        }

        internal fun computeTransferRateBytesPerSec(
            prevBytes: Long,
            currBytes: Long,
            elapsedMs: Long,
        ): Double? {
            if (elapsedMs <= 0L || prevBytes < 0L || currBytes < 0L) return null
            val delta = currBytes - prevBytes
            if (delta < 0L) return null
            return delta.toDouble() / (elapsedMs.toDouble() / 1000.0)
        }

        internal fun computeBatteryStats(
            level: Int,
            scale: Int,
            status: Int,
            plugged: Int,
            tempTenthsC: Int,
        ): BatteryStats {
            val levelPercent = if (level >= 0 && scale > 0) {
                ((level * 100f) / scale.toFloat()).toInt().coerceIn(0, 100)
            } else {
                null
            }
            val isCharging = when {
                status == BatteryManager.BATTERY_STATUS_CHARGING ||
                    status == BatteryManager.BATTERY_STATUS_FULL -> true
                plugged > 0 -> true
                status == BatteryManager.BATTERY_STATUS_DISCHARGING ||
                    status == BatteryManager.BATTERY_STATUS_NOT_CHARGING -> false
                else -> null
            }
            val tempC = if (tempTenthsC != Int.MIN_VALUE && tempTenthsC > -500 && tempTenthsC < 1500) {
                tempTenthsC / 10.0
            } else {
                null
            }
            return BatteryStats(
                levelPercent = levelPercent,
                isCharging = isCharging,
                temperatureCelsius = tempC,
            )
        }

        fun formatBytes(bytes: Long): String {
            if (bytes < 0L) return "Unavailable"
            val kib = 1024.0
            val mib = kib * 1024.0
            val gib = mib * 1024.0
            return when {
                bytes >= gib -> String.format(Locale.US, "%.2f GB", bytes / gib)
                bytes >= mib -> String.format(Locale.US, "%.1f MB", bytes / mib)
                bytes >= kib -> String.format(Locale.US, "%.1f KB", bytes / kib)
                else -> "$bytes B"
            }
        }

        fun formatRate(bytesPerSec: Double?): String {
            if (bytesPerSec == null || bytesPerSec < 0.0) return "Unavailable"
            val kib = 1024.0
            val mib = kib * 1024.0
            return when {
                bytesPerSec >= mib -> String.format(Locale.US, "%.2f MB/s", bytesPerSec / mib)
                bytesPerSec >= kib -> String.format(Locale.US, "%.1f KB/s", bytesPerSec / kib)
                else -> String.format(Locale.US, "%.0f B/s", bytesPerSec)
            }
        }
    }
}
