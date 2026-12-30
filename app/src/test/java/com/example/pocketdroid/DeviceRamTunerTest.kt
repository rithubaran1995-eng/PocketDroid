package com.example.pocketdroid

import com.example.pocketdroid.data.DeviceRamTuner
import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceRamTunerTest {

    @Test
    fun recommendsExpectedHeapAndConcurrencyAcrossRamTiers() {
        // 3 GB
        assertEquals(768, DeviceRamTuner.recommendedNodeHeapMb(3072L))
        assertEquals(2, DeviceRamTuner.recommendedConcurrency(3072L))

        // 4 GB
        assertEquals(768, DeviceRamTuner.recommendedNodeHeapMb(4096L))
        assertEquals(2, DeviceRamTuner.recommendedConcurrency(4096L))

        // 6 GB
        assertEquals(1536, DeviceRamTuner.recommendedNodeHeapMb(6144L))
        assertEquals(4, DeviceRamTuner.recommendedConcurrency(6144L))

        // 8 GB
        assertEquals(2048, DeviceRamTuner.recommendedNodeHeapMb(8192L))
        assertEquals(4, DeviceRamTuner.recommendedConcurrency(8192L))

        // 12 GB
        assertEquals(3072, DeviceRamTuner.recommendedNodeHeapMb(12288L))
        assertEquals(6, DeviceRamTuner.recommendedConcurrency(12288L))
    }

    @Test
    fun resolvesAutoAndClampsManualOverrides() {
        assertEquals(2048, DeviceRamTuner.resolveNodeHeapMb(DeviceRamTuner.AUTO_VALUE, 8192L))
        assertEquals(1024, DeviceRamTuner.resolveNodeHeapMb(1024, 8192L))
        assertEquals(256, DeviceRamTuner.resolveNodeHeapMb(64, 8192L))
        assertEquals(4096, DeviceRamTuner.resolveNodeHeapMb(8192, 8192L))

        assertEquals(4, DeviceRamTuner.resolveConcurrency(DeviceRamTuner.AUTO_VALUE, 8192L))
        assertEquals(6, DeviceRamTuner.resolveConcurrency(6, 4096L))
        assertEquals(1, DeviceRamTuner.resolveConcurrency(-1, 8192L))
        assertEquals(10, DeviceRamTuner.resolveConcurrency(99, 8192L))
    }

    @Test
    fun formatRamGbRoundsToNearestWholeGigabyte() {
        assertEquals(4L, DeviceRamTuner.formatRamGb(3800L))
        assertEquals(5L, DeviceRamTuner.formatRamGb(5620L))
        assertEquals(6L, DeviceRamTuner.formatRamGb(5632L))
        assertEquals(7L, DeviceRamTuner.formatRamGb(7650L))
        assertEquals(8L, DeviceRamTuner.formatRamGb(7680L))
        assertEquals(11L, DeviceRamTuner.formatRamGb(11450L))
        assertEquals(1L, DeviceRamTuner.formatRamGb(0L))
    }
}
