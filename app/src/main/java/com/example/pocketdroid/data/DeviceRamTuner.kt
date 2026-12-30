package com.example.pocketdroid.data

import android.app.ActivityManager
import android.content.Context

object DeviceRamTuner {
    const val AUTO_VALUE = 0
    const val DEFAULT_FALLBACK_RAM_MB = 4096L

    fun readTotalRamMb(context: Context): Long {
        return try {
            val am = context.getSystemService(ActivityManager::class.java) ?: return DEFAULT_FALLBACK_RAM_MB
            val info = ActivityManager.MemoryInfo()
            am.getMemoryInfo(info)
            val mb = info.totalMem / (1024L * 1024L)
            if (mb > 0L) mb else DEFAULT_FALLBACK_RAM_MB
        } catch (_: Exception) {
            DEFAULT_FALLBACK_RAM_MB
        }
    }

    fun formatRamGb(totalRamMb: Long): Long =
        ((totalRamMb + 512L) / 1024L).coerceAtLeast(1L)

    fun recommendedNodeHeapMb(totalRamMb: Long): Int = when {
        totalRamMb < 4608L -> 768
        totalRamMb < 6656L -> 1536
        totalRamMb < 10240L -> 2048
        else -> 3072
    }

    fun recommendedConcurrency(totalRamMb: Long): Int = when {
        totalRamMb < 4608L -> 2
        totalRamMb < 10240L -> 4
        else -> 6
    }

    fun resolveNodeHeapMb(configuredValue: Int, totalRamMb: Long): Int =
        if (configuredValue == AUTO_VALUE) {
            recommendedNodeHeapMb(totalRamMb)
        } else {
            configuredValue.coerceIn(256, 4096)
        }

    fun resolveConcurrency(configuredValue: Int, totalRamMb: Long): Int =
        if (configuredValue == AUTO_VALUE) {
            recommendedConcurrency(totalRamMb)
        } else {
            configuredValue.coerceIn(1, 10)
        }
}
