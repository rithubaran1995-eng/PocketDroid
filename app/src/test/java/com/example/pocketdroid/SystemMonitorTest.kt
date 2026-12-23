package com.example.pocketdroid

import android.os.BatteryManager
import com.example.pocketdroid.data.SystemMonitor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemMonitorTest {

    @Test
    fun computeRamStatsCalculatesUsedAndPercent() {
        val ram = SystemMonitor.computeRamStats(totalBytes = 8_000L, availableBytes = 2_000L)
        assertNotNull(ram)
        assertEquals(6_000L, ram!!.usedBytes)
        assertEquals(2_000L, ram.availableBytes)
        assertEquals(8_000L, ram.totalBytes)
        assertEquals(75.0, ram.usedPercent, 0.01)

        assertNull(SystemMonitor.computeRamStats(totalBytes = 0L, availableBytes = 0L))
    }

    @Test
    fun computeStorageStatsCalculatesUsedAndClamps() {
        val stats = SystemMonitor.computeStorageStats(totalBytes = 1000L, availableBytes = 1200L)
        assertNotNull(stats)
        assertEquals(0L, stats!!.usedBytes)
        assertEquals(1000L, stats.availableBytes)
        assertEquals(0.0, stats.usedPercent, 0.01)

        val half = SystemMonitor.computeStorageStats(totalBytes = 1000L, availableBytes = 250L)
        assertEquals(75.0, half!!.usedPercent, 0.01)
    }

    @Test
    fun parseProcSelfStatTicksHandlesSpacesAndParensInComm() {
        // After ") ": field3=S(0),4(1),5(2),6(3),7(4),8(5),9(6),10(7),11(8),12(9),13(10),14=utime(11),15=stime(12)
        val statLine = "1234 (my (app) proc) S 1 1 1 0 -1 0 100 0 200 0 42 58 0 0 20 0"
        val ticks = SystemMonitor.parseProcSelfStatTicks(statLine)
        assertEquals(100L, ticks)

        assertNull(SystemMonitor.parseProcSelfStatTicks("malformed line"))
        assertNull(SystemMonitor.parseProcSelfStatTicks("1 (proc) S 0 0"))
    }

    @Test
    fun computeProcessCpuPercentNormalizesAcrossCores() {
        // 100 ticks at 100Hz = 1.0s CPU time over 2.0s wall time on 4 cores = 1 / 8 = 12.5%
        val pct = SystemMonitor.computeProcessCpuPercent(
            prevTicks = 500L,
            currTicks = 600L,
            elapsedWallMs = 2_000L,
            clockTicksPerSec = 100L,
            cpuCores = 4,
        )
        assertNotNull(pct)
        assertEquals(12.5, pct!!, 0.01)

        assertNull(SystemMonitor.computeProcessCpuPercent(100L, 90L, 1_000L, 100L, 4))
        assertNull(SystemMonitor.computeProcessCpuPercent(100L, 110L, 0L, 100L, 4))
    }

    @Test
    fun computeTransferRateHandlesValidAndInvalidDeltas() {
        val rate = SystemMonitor.computeTransferRateBytesPerSec(
            prevBytes = 1_000L,
            currBytes = 6_000L,
            elapsedMs = 2_000L,
        )
        assertNotNull(rate)
        assertEquals(2_500.0, rate!!, 0.01)

        assertNull(SystemMonitor.computeTransferRateBytesPerSec(5_000L, 1_000L, 1_000L))
        assertNull(SystemMonitor.computeTransferRateBytesPerSec(-1L, 1_000L, 1_000L))
        assertNull(SystemMonitor.computeTransferRateBytesPerSec(100L, 200L, 0L))
    }

    @Test
    fun computeBatteryStatsDetectsChargingAndOverheating() {
        val hot = SystemMonitor.computeBatteryStats(
            level = 85,
            scale = 100,
            status = BatteryManager.BATTERY_STATUS_CHARGING,
            plugged = BatteryManager.BATTERY_PLUGGED_AC,
            tempTenthsC = 415,
        )
        assertEquals(85, hot.levelPercent)
        assertEquals(true, hot.isCharging)
        assertEquals(41.5, hot.temperatureCelsius!!, 0.01)
        assertTrue(hot.isOverheating)

        val cool = SystemMonitor.computeBatteryStats(
            level = 50,
            scale = 100,
            status = BatteryManager.BATTERY_STATUS_DISCHARGING,
            plugged = 0,
            tempTenthsC = 400,
        )
        assertEquals(false, cool.isCharging)
        assertEquals(40.0, cool.temperatureCelsius!!, 0.01)
        assertFalse(cool.isOverheating)

        val unknown = SystemMonitor.computeBatteryStats(-1, -1, -1, -1, Int.MIN_VALUE)
        assertNull(unknown.levelPercent)
        assertNull(unknown.isCharging)
        assertNull(unknown.temperatureCelsius)
        assertFalse(unknown.isOverheating)
    }

    @Test
    fun formatHelpersReturnUnavailableForInvalidValues() {
        assertEquals("Unavailable", SystemMonitor.formatBytes(-1L))
        assertEquals("Unavailable", SystemMonitor.formatRate(null))
        assertEquals("Unavailable", SystemMonitor.formatRate(-5.0))
        assertEquals("1.0 KB", SystemMonitor.formatBytes(1024L))
        assertEquals("2.0 KB/s", SystemMonitor.formatRate(2048.0))
    }
}
