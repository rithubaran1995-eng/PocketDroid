package com.example.pocketdroid.runtime

import java.util.Locale

data class DownloadProgressSnapshot(
    val downloadedBytes: Long,
    val totalBytes: Long,
    val progressPercent: Int,
    val bytesPerSecond: Double,
    val etaSeconds: Long?,
)

/**
 * Pure Kotlin tracker computing EMA-smoothed download speed and warmup-gated ETA
 * with throttled snapshots to prevent UI jitter and unnecessary recompositions.
 */
class DownloadProgressTracker(
    private val emaAlpha: Double = DEFAULT_EMA_ALPHA,
    private val emitIntervalMs: Long = DEFAULT_EMIT_INTERVAL_MS,
    private val warmupMs: Long = DEFAULT_WARMUP_MS,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private var startedAtMs: Long? = null
    private var lastSampleAtMs: Long? = null
    private var lastSampleBytes: Long = 0L
    private var lastEmitAtMs: Long = Long.MIN_VALUE / 2
    private var emaBytesPerSecond: Double = 0.0

    fun reset() {
        startedAtMs = null
        lastSampleAtMs = null
        lastSampleBytes = 0L
        lastEmitAtMs = Long.MIN_VALUE / 2
        emaBytesPerSecond = 0.0
    }

    /**
     * Records a progress update and returns a snapshot if the throttle window elapsed
     * or the transfer finished (`downloadedBytes >= totalBytes` with known total).
     */
    fun update(
        downloadedBytes: Long,
        totalBytes: Long,
        forceEmit: Boolean = false,
    ): DownloadProgressSnapshot? {
        val nowMs = clockMs()
        val safeDownloaded = downloadedBytes.coerceAtLeast(0L)
        val start = startedAtMs ?: nowMs.also {
            startedAtMs = it
            lastSampleAtMs = it
            lastSampleBytes = safeDownloaded
        }

        val prevAtMs = lastSampleAtMs ?: nowMs
        val deltaMs = nowMs - prevAtMs
        if (deltaMs > 0L) {
            val deltaBytes = (safeDownloaded - lastSampleBytes).coerceAtLeast(0L)
            val instantRate = deltaBytes.toDouble() / (deltaMs.toDouble() / 1000.0)
            emaBytesPerSecond = if (emaBytesPerSecond <= 0.0) {
                instantRate
            } else {
                emaAlpha * instantRate + (1.0 - emaAlpha) * emaBytesPerSecond
            }
            lastSampleAtMs = nowMs
            lastSampleBytes = safeDownloaded
        }

        val isComplete = totalBytes > 0L && safeDownloaded >= totalBytes
        val elapsedSinceEmit = nowMs - lastEmitAtMs
        if (!forceEmit && !isComplete && elapsedSinceEmit < emitIntervalMs) {
            return null
        }
        lastEmitAtMs = nowMs

        val percent = if (totalBytes > 0L) {
            ((safeDownloaded * 100L) / totalBytes).toInt().coerceIn(0, 100)
        } else {
            -1
        }
        val elapsedMs = nowMs - start
        val etaSeconds = when {
            isComplete -> 0L
            elapsedMs < warmupMs -> null
            totalBytes <= 0L -> null
            emaBytesPerSecond <= 1.0 -> null
            else -> ((totalBytes - safeDownloaded).coerceAtLeast(0L) / emaBytesPerSecond).toLong()
        }

        return DownloadProgressSnapshot(
            downloadedBytes = safeDownloaded,
            totalBytes = totalBytes,
            progressPercent = percent,
            bytesPerSecond = emaBytesPerSecond.coerceAtLeast(0.0),
            etaSeconds = etaSeconds,
        )
    }

    companion object {
        const val DEFAULT_EMA_ALPHA = 0.25
        const val DEFAULT_EMIT_INTERVAL_MS = 500L
        const val DEFAULT_WARMUP_MS = 1_500L

        fun formatBytes(bytes: Long): String {
            val safe = bytes.coerceAtLeast(0L)
            return when {
                safe >= 1024L * 1024L ->
                    String.format(Locale.US, "%.1f MB", safe / (1024.0 * 1024.0))
                safe >= 1024L ->
                    String.format(Locale.US, "%.0f KB", safe / 1024.0)
                else -> "$safe B"
            }
        }

        fun formatSpeed(bytesPerSecond: Double): String {
            if (bytesPerSecond <= 0.0 || bytesPerSecond.isNaN()) return "0 KB/s"
            return when {
                bytesPerSecond >= 1024.0 * 1024.0 ->
                    String.format(Locale.US, "%.1f MB/s", bytesPerSecond / (1024.0 * 1024.0))
                else ->
                    String.format(Locale.US, "%.0f KB/s", (bytesPerSecond / 1024.0).coerceAtLeast(1.0))
            }
        }

        fun formatEta(etaSeconds: Long?): String {
            if (etaSeconds == null) return "Calculating…"
            return when {
                etaSeconds <= 0L -> "< 1s left"
                etaSeconds >= 3600L -> {
                    val h = etaSeconds / 3600L
                    val m = (etaSeconds % 3600L) / 60L
                    if (m > 0L) "~${h}h ${m}m left" else "~${h}h left"
                }
                etaSeconds >= 60L -> {
                    val m = etaSeconds / 60L
                    val s = etaSeconds % 60L
                    if (s > 0L) "~${m}m ${s}s left" else "~${m}m left"
                }
                else -> "~${etaSeconds}s left"
            }
        }

        fun formatElapsed(elapsedSeconds: Long): String {
            val safe = elapsedSeconds.coerceAtLeast(0L)
            return when {
                safe >= 3600L -> String.format(Locale.US, "%dh %02dm", safe / 3600L, (safe % 3600L) / 60L)
                safe >= 60L -> String.format(Locale.US, "%dm %02ds", safe / 60L, safe % 60L)
                else -> "${safe}s"
            }
        }

        fun formatSummary(snapshot: DownloadProgressSnapshot): String {
            val speedText = formatSpeed(snapshot.bytesPerSecond)
            return if (snapshot.totalBytes > 0L) {
                val dlText = formatBytes(snapshot.downloadedBytes)
                val totalText = formatBytes(snapshot.totalBytes)
                val etaText = formatEta(snapshot.etaSeconds)
                "$dlText / $totalText • $speedText • $etaText"
            } else {
                "${formatBytes(snapshot.downloadedBytes)} • $speedText"
            }
        }
    }
}
