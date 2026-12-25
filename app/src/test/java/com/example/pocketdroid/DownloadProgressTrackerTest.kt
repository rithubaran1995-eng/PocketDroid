package com.example.pocketdroid

import com.example.pocketdroid.runtime.DownloadProgressSnapshot
import com.example.pocketdroid.runtime.DownloadProgressTracker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadProgressTrackerTest {

    @Test
    fun tracksEmaSpeedThrottlesAndRespectsWarmupBeforeEta() {
        var nowMs = 0L
        val tracker = DownloadProgressTracker(
            emaAlpha = 0.25,
            emitIntervalMs = 500L,
            warmupMs = 1_500L,
            clockMs = { nowMs },
        )

        val total = 10L * 1024L * 1024L // 10 MB

        // t=0ms: initial emit, no ETA during warmup
        val s0 = tracker.update(0L, total)
        assertNotNull(s0)
        assertNull(s0!!.etaSeconds)
        assertEquals(0, s0.progressPercent)

        // t=200ms: throttled (below 500ms emit window)
        nowMs = 200L
        assertNull(tracker.update(200L * 1024L, total))

        // t=1000ms: emits, still inside 1.5s warmup -> etaSeconds must remain null
        nowMs = 1_000L
        val s1 = tracker.update(1024L * 1024L, total)
        assertNotNull(s1)
        assertNull(s1!!.etaSeconds)
        assertTrue(s1.bytesPerSecond > 0.0)

        // t=2000ms: past 1.5s warmup -> EMA speed smoothed, ETA reported
        nowMs = 2_000L
        val s2 = tracker.update(2L * 1024L * 1024L, total)
        assertNotNull(s2)
        assertEquals(20, s2!!.progressPercent)
        assertNotNull(s2.etaSeconds)
        assertTrue(s2.etaSeconds!! in 5L..15L)

        // t=2100ms: spike should be smoothed by EMA (not jump to raw instant speed)
        nowMs = 2_500L
        val s3 = tracker.update(4L * 1024L * 1024L, total)
        assertNotNull(s3)
        val rawSpike = (2L * 1024L * 1024L) / 0.5 // 4 MB/s
        assertTrue("Expected EMA to smooth spike below $rawSpike, got ${s3!!.bytesPerSecond}", s3.bytesPerSecond < rawSpike)

        // Completion emits immediately even inside throttle window
        nowMs = 2_600L
        val done = tracker.update(total, total)
        assertNotNull(done)
        assertEquals(100, done!!.progressPercent)
        assertEquals(0L, done.etaSeconds)
    }

    @Test
    fun unknownTotalBytesReturnsNullEtaAndCleanSummary() {
        var nowMs = 0L
        val tracker = DownloadProgressTracker(clockMs = { nowMs })
        tracker.update(0L, -1L)
        nowMs = 2_000L
        val snap = tracker.update(2L * 1024L * 1024L, -1L)
        assertNotNull(snap)
        assertNull(snap!!.etaSeconds)
        assertEquals(-1, snap.progressPercent)
        val summary = DownloadProgressTracker.formatSummary(snap)
        assertEquals("2.0 MB • 1.0 MB/s", summary)
    }

    @Test
    fun formattingHelpersCoverAllRanges() {
        assertEquals("0 B", DownloadProgressTracker.formatBytes(0L))
        assertEquals("512 KB", DownloadProgressTracker.formatBytes(512L * 1024L))
        assertEquals("12.4 MB", DownloadProgressTracker.formatBytes((12.4 * 1024 * 1024).toLong()))
        assertEquals("195.0 MB", DownloadProgressTracker.formatBytes(195L * 1024L * 1024L))

        assertEquals("0 KB/s", DownloadProgressTracker.formatSpeed(0.0))
        assertEquals("420 KB/s", DownloadProgressTracker.formatSpeed(420.0 * 1024.0))
        assertEquals("3.2 MB/s", DownloadProgressTracker.formatSpeed(3.2 * 1024.0 * 1024.0))

        assertEquals("Calculating…", DownloadProgressTracker.formatEta(null))
        assertEquals("< 1s left", DownloadProgressTracker.formatEta(0L))
        assertEquals("~45s left", DownloadProgressTracker.formatEta(45L))
        assertEquals("~2m 15s left", DownloadProgressTracker.formatEta(135L))
        assertEquals("~2m left", DownloadProgressTracker.formatEta(120L))
        assertEquals("~1h 5m left", DownloadProgressTracker.formatEta(3_900L))
        assertEquals("~2h left", DownloadProgressTracker.formatEta(7_200L))

        assertEquals("45s", DownloadProgressTracker.formatElapsed(45L))
        assertEquals("1m 20s", DownloadProgressTracker.formatElapsed(80L))
        assertEquals("1h 05m", DownloadProgressTracker.formatElapsed(3_900L))

        val knownSummary = DownloadProgressTracker.formatSummary(
            DownloadProgressSnapshot(
                downloadedBytes = (48.2 * 1024 * 1024).toLong(),
                totalBytes = 195L * 1024L * 1024L,
                progressPercent = 24,
                bytesPerSecond = 3.2 * 1024.0 * 1024.0,
                etaSeconds = 45L,
            )
        )
        assertEquals("48.2 MB / 195.0 MB • 3.2 MB/s • ~45s left", knownSummary)
    }
}
