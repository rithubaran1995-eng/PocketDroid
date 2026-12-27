package com.example.pocketdroid.runtime

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

data class ByteRange(
    val index: Int,
    val start: Long,
    val endInclusive: Long,
) {
    val length: Long
        get() = (endInclusive - start) + 1L
}

data class DownloadProgress(
    val downloadedBytes: Long,
    val totalBytes: Long,
    val bytesPerSecond: Double,
    val etaSeconds: Long?,
)

private data class ResolvedEndpoint(
    val finalUrl: String,
    val contentLengthBytes: Long,
    val acceptsRanges: Boolean,
)

class ChunkedDownloader(
    private val parallelism: Int = DEFAULT_PARALLELISM,
    private val chunkSizeBytes: Long = DEFAULT_CHUNK_BYTES,
    private val minParallelBytes: Long = MIN_PARALLEL_BYTES,
    private val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
    private val readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
    private val maxRedirects: Int = DEFAULT_MAX_REDIRECTS,
    private val maxChunkRetries: Int = DEFAULT_MAX_CHUNK_RETRIES,
    private val requireHttps: Boolean = true,
) {
    private class RangeUnsupportedException(message: String) : IOException(message)
    suspend fun download(
        urlString: String,
        outputFile: File,
        chunkDir: File,
        fallbackTotalBytes: Long = -1L,
        maxBytes: Long = DEFAULT_MAX_DOWNLOAD_BYTES,
        onProgress: (DownloadProgress) -> Unit = {},
    ): Unit = withContext(Dispatchers.IO) {
        require(maxBytes > 0L) { "maxBytes must be positive" }
        outputFile.parentFile?.mkdirs()

        val endpoint = probeEndpoint(urlString)
        val totalBytes = if (endpoint.contentLengthBytes > 0L) {
            endpoint.contentLengthBytes
        } else {
            fallbackTotalBytes
        }
        if (totalBytes > maxBytes) {
            throw BundleFallbackException(
                "Download size ($totalBytes bytes) exceeds maximum allowed limit ($maxBytes bytes)"
            )
        }

        if (!endpoint.acceptsRanges || totalBytes < minParallelBytes || parallelism <= 1) {
            downloadSingleStream(
                initialUrl = urlString,
                outputFile = outputFile,
                expectedTotalBytes = totalBytes,
                maxBytes = maxBytes,
                onProgress = onProgress,
            )
            return@withContext
        }

        // Validate/prepare resumable chunk directory.
        prepareChunkDir(chunkDir, totalBytes)
        val chunks = buildByteChunks(totalBytes, chunkSizeBytes)
        val pendingQueue = ConcurrentLinkedQueue<ByteRange>()
        var alreadyDownloaded = 0L

        for (chunk in chunks) {
            val partFile = chunkPartFile(chunkDir, chunk.index)
            if (isChunkComplete(partFile, chunk.length)) {
                alreadyDownloaded += chunk.length
            } else {
                pendingQueue.add(chunk)
            }
        }

        val totalDownloadedRef = AtomicLong(alreadyDownloaded)
        val sessionDownloadedRef = AtomicLong(0L)
        val startedAtMs = System.currentTimeMillis()
        val lastReportedMs = AtomicLong(0L)

        val emitProgress: (force: Boolean) -> Unit = { force ->
            val now = System.currentTimeMillis()
            val prev = lastReportedMs.get()
            if (force || now - prev >= PROGRESS_INTERVAL_MS) {
                if (force || lastReportedMs.compareAndSet(prev, now)) {
                    val dl = totalDownloadedRef.get().coerceAtMost(totalBytes)
                    val sessionDl = sessionDownloadedRef.get()
                    val elapsedSec = ((now - startedAtMs) / 1000.0).coerceAtLeast(0.05)
                    val speed = if (sessionDl > 0L) sessionDl / elapsedSec else 0.0
                    val remaining = (totalBytes - dl).coerceAtLeast(0L)
                    val eta = if (speed > 1.0 && remaining > 0L) (remaining / speed).toLong() else null
                    onProgress(DownloadProgress(dl, totalBytes, speed, eta))
                }
            }
        }

        emitProgress(true)

        if (pendingQueue.isNotEmpty()) {
            val activeUrlRef = AtomicReference(endpoint.finalUrl)
            val refreshMutex = Mutex()
            val lastRefreshMs = AtomicLong(startedAtMs)
            val firstError = AtomicReference<Throwable?>(null)

            val refreshSignedUrl: suspend (String) -> String = { failedUrl ->
                refreshMutex.withLock {
                    val current = activeUrlRef.get()
                    if (current != failedUrl && System.currentTimeMillis() - lastRefreshMs.get() < 15_000L) {
                        current
                    } else {
                        val refreshed = probeEndpoint(urlString).finalUrl
                        activeUrlRef.set(refreshed)
                        lastRefreshMs.set(System.currentTimeMillis())
                        refreshed
                    }
                }
            }

            val workerCount = minOf(parallelism, pendingQueue.size)
            coroutineScope {
                repeat(workerCount) {
                    launch(Dispatchers.IO) {
                        val buffer = ByteArray(STREAM_BUFFER_SIZE)
                        while (firstError.get() == null) {
                            val chunk = pendingQueue.poll() ?: break
                            try {
                                downloadChunkWithRetry(
                                    chunk = chunk,
                                    chunkDir = chunkDir,
                                    buffer = buffer,
                                    activeUrlRef = activeUrlRef,
                                    refreshSignedUrl = refreshSignedUrl,
                                    onBytesAdded = { delta ->
                                        totalDownloadedRef.addAndGet(delta)
                                        sessionDownloadedRef.addAndGet(delta)
                                        emitProgress(false)
                                    },
                                    onBytesReverted = { delta ->
                                        totalDownloadedRef.addAndGet(-delta)
                                        sessionDownloadedRef.addAndGet(-delta)
                                    },
                                )
                            } catch (t: Throwable) {
                                firstError.compareAndSet(null, t)
                                break
                            }
                        }
                    }
                }
            }

            val err = firstError.get()
            if (err is RangeUnsupportedException) {
                chunkDir.deleteRecursively()
                downloadSingleStream(
                    initialUrl = urlString,
                    outputFile = outputFile,
                    expectedTotalBytes = totalBytes,
                    maxBytes = maxBytes,
                    onProgress = onProgress,
                )
                return@withContext
            }
            if (err != null) {
                throw if (err is BundleFallbackException) err
                else BundleFallbackException("Parallel download interrupted: ${err.message}", err)
            }
        }

        mergeChunks(chunks, chunkDir, outputFile, totalBytes)
        chunkDir.deleteRecursively()
        emitProgress(true)
    }

    private suspend fun downloadChunkWithRetry(
        chunk: ByteRange,
        chunkDir: File,
        buffer: ByteArray,
        activeUrlRef: AtomicReference<String>,
        refreshSignedUrl: suspend (String) -> String,
        onBytesAdded: (Long) -> Unit,
        onBytesReverted: (Long) -> Unit,
    ) {
        val partFile = chunkPartFile(chunkDir, chunk.index)
        val tempFile = File(chunkDir, "${partFile.name}.tmp")
        var attempt = 0
        var lastError: Exception? = null

        while (attempt <= maxChunkRetries) {
            if (attempt > 0) {
                delay((attempt * 1_000L).coerceAtMost(4_000L))
            }
            val urlToUse = activeUrlRef.get()
            var writtenThisAttempt = 0L
            try {
                if (tempFile.exists()) tempFile.delete()
                val conn = openConnection(urlToUse, "GET").apply {
                    setRequestProperty("Range", "bytes=${chunk.start}-${chunk.endInclusive}")
                }
                try {
                    val code = conn.responseCode
                    if (code == HttpURLConnection.HTTP_UNAUTHORIZED || code == HttpURLConnection.HTTP_FORBIDDEN) {
                        conn.disconnect()
                        refreshSignedUrl(urlToUse)
                        attempt += 1
                        continue
                    }
                    if (code != HttpURLConnection.HTTP_PARTIAL) {
                        throw RangeUnsupportedException(
                            "Server returned HTTP $code instead of 206 Partial Content for range request"
                        )
                    }
                    conn.inputStream.use { input ->
                        FileOutputStream(tempFile).use { output ->
                            while (true) {
                                val read = input.read(buffer)
                                if (read == -1) break
                                if (writtenThisAttempt + read > chunk.length) {
                                    throw IOException(
                                        "Chunk ${chunk.index} exceeded expected length (${chunk.length} bytes)"
                                    )
                                }
                                output.write(buffer, 0, read)
                                writtenThisAttempt += read
                                onBytesAdded(read.toLong())
                            }
                        }
                    }
                } finally {
                    conn.disconnect()
                }

                if (writtenThisAttempt != chunk.length) {
                    throw IOException(
                        "Chunk ${chunk.index} incomplete: expected ${chunk.length} bytes, got $writtenThisAttempt"
                    )
                }
                if (partFile.exists()) partFile.delete()
                if (!tempFile.renameTo(partFile)) {
                    tempFile.copyTo(partFile, overwrite = true)
                    tempFile.delete()
                }
                return
            } catch (e: RangeUnsupportedException) {
                if (writtenThisAttempt > 0L) {
                    onBytesReverted(writtenThisAttempt)
                }
                if (tempFile.exists()) tempFile.delete()
                throw e
            } catch (e: Exception) {
                if (writtenThisAttempt > 0L) {
                    onBytesReverted(writtenThisAttempt)
                }
                if (tempFile.exists()) tempFile.delete()
                lastError = e
                attempt += 1
            }
        }
        throw BundleFallbackException(
            "Chunk ${chunk.index} failed after ${maxChunkRetries + 1} attempts: ${lastError?.message}",
            lastError,
        )
    }

    private fun downloadSingleStream(
        initialUrl: String,
        outputFile: File,
        expectedTotalBytes: Long,
        maxBytes: Long,
        onProgress: (DownloadProgress) -> Unit,
    ) {
        val conn = openFollowRedirects(initialUrl, "GET")
        try {
            val code = conn.responseCode
            if (code == HttpURLConnection.HTTP_NOT_FOUND || code == HttpURLConnection.HTTP_GONE) {
                throw BundleFallbackException("Runtime bundle not available yet (HTTP $code)")
            }
            if (code !in 200..299) {
                throw BundleFallbackException("Runtime bundle download failed (HTTP $code)")
            }
            val headerLen = conn.contentLengthLong
            val totalBytes = if (headerLen > 0L) headerLen else expectedTotalBytes
            val effectiveMaxBytes = if (expectedTotalBytes > 0L) minOf(maxBytes, expectedTotalBytes) else maxBytes
            if (headerLen > effectiveMaxBytes) {
                throw BundleFallbackException(
                    "Download Content-Length ($headerLen bytes) exceeds maximum allowed limit ($effectiveMaxBytes bytes)"
                )
            }
            val buffer = ByteArray(STREAM_BUFFER_SIZE)
            var downloaded = 0L
            val startedAtMs = System.currentTimeMillis()
            var lastReportMs = 0L

            conn.inputStream.use { input ->
                FileOutputStream(outputFile).use { output ->
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        if (downloaded + read > effectiveMaxBytes) {
                            throw BundleFallbackException(
                                "Download stream exceeded maximum allowed limit ($effectiveMaxBytes bytes)"
                            )
                        }
                        output.write(buffer, 0, read)
                        downloaded += read
                        val now = System.currentTimeMillis()
                        if (now - lastReportMs >= PROGRESS_INTERVAL_MS) {
                            lastReportMs = now
                            val elapsedSec = ((now - startedAtMs) / 1000.0).coerceAtLeast(0.05)
                            val speed = downloaded / elapsedSec
                            val eta = if (totalBytes > 0L && speed > 1.0) {
                                ((totalBytes - downloaded).coerceAtLeast(0L) / speed).toLong()
                            } else {
                                null
                            }
                            onProgress(DownloadProgress(downloaded, totalBytes, speed, eta))
                        }
                    }
                }
            }
            val elapsedSec = ((System.currentTimeMillis() - startedAtMs) / 1000.0).coerceAtLeast(0.05)
            onProgress(DownloadProgress(downloaded, totalBytes, downloaded / elapsedSec, 0L))
        } catch (e: BundleFallbackException) {
            throw e
        } catch (e: Exception) {
            throw BundleFallbackException("Download interrupted: ${e.message}", e)
        } finally {
            conn.disconnect()
        }
    }

    private fun probeEndpoint(initialUrl: String): ResolvedEndpoint {
        val conn = openFollowRedirects(initialUrl, "HEAD")
        try {
            val code = conn.responseCode
            if (code == HttpURLConnection.HTTP_NOT_FOUND || code == HttpURLConnection.HTTP_GONE) {
                throw BundleFallbackException("Runtime bundle not available yet (HTTP $code)")
            }
            if (code == HttpURLConnection.HTTP_BAD_METHOD) {
                // Server doesn't support HEAD; fall back to single-stream GET.
                return ResolvedEndpoint(
                    finalUrl = conn.url.toString(),
                    contentLengthBytes = -1L,
                    acceptsRanges = false,
                )
            }
            if (code !in 200..299) {
                throw BundleFallbackException("Runtime bundle HEAD check failed (HTTP $code)")
            }
            val acceptRanges = conn.getHeaderField("Accept-Ranges")
                ?.contains("bytes", ignoreCase = true) == true
            val contentLength = conn.contentLengthLong
            return ResolvedEndpoint(
                finalUrl = conn.url.toString(),
                contentLengthBytes = contentLength,
                acceptsRanges = acceptRanges,
            )
        } finally {
            conn.disconnect()
        }
    }

    private fun openFollowRedirects(initialUrl: String, method: String): HttpURLConnection {
        var currentUrl = initialUrl
        var redirects = 0
        while (true) {
            val conn = openConnection(currentUrl, method)
            val code = try {
                conn.responseCode
            } catch (e: Exception) {
                conn.disconnect()
                throw BundleFallbackException("Network error contacting $currentUrl: ${e.message}", e)
            }

            if (RuntimeBundleInstaller.isRedirectStatus(code)) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) {
                    throw BundleFallbackException("Redirect (HTTP $code) missing Location header")
                }
                if (redirects >= maxRedirects) {
                    throw BundleFallbackException("Too many redirects (>$maxRedirects) downloading runtime bundle")
                }
                currentUrl = try {
                    RuntimeBundleInstaller.resolveRedirectUrl(
                        currentUrl = currentUrl,
                        location = location,
                        requireHttps = requireHttps,
                    )
                } catch (e: Exception) {
                    throw BundleFallbackException("Unsafe redirect URL: ${e.message}", e)
                }
                redirects += 1
                continue
            }
            return conn
        }
    }

    private fun openConnection(urlString: String, method: String): HttpURLConnection {
        return try {
            (URL(urlString).openConnection() as HttpURLConnection).apply {
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                instanceFollowRedirects = false
                requestMethod = method
                setRequestProperty("Accept-Encoding", "identity")
            }
        } catch (e: Exception) {
            throw BundleFallbackException("Unable to open URL $urlString: ${e.message}", e)
        }
    }

    private fun prepareChunkDir(chunkDir: File, totalBytes: Long) {
        val metaFile = File(chunkDir, META_FILE_NAME)
        val expectedMeta = totalBytes.toString()
        if (chunkDir.exists()) {
            val existingMeta = runCatching { metaFile.readText().trim() }.getOrNull()
            if (existingMeta != expectedMeta) {
                chunkDir.deleteRecursively()
            }
        }
        if (!chunkDir.exists() && !chunkDir.mkdirs()) {
            throw IOException("Failed to create chunk cache directory: ${chunkDir.absolutePath}")
        }
        metaFile.writeText(expectedMeta)
    }

    private fun mergeChunks(
        chunks: List<ByteRange>,
        chunkDir: File,
        outputFile: File,
        expectedTotalBytes: Long,
    ) {
        val tempMerged = File(outputFile.parentFile, "${outputFile.name}.merging")
        if (tempMerged.exists()) tempMerged.delete()
        val buffer = ByteArray(STREAM_BUFFER_SIZE)
        var written = 0L

        try {
            FileOutputStream(tempMerged).use { out ->
                for (chunk in chunks) {
                    val partFile = chunkPartFile(chunkDir, chunk.index)
                    if (!isChunkComplete(partFile, chunk.length)) {
                        throw IOException("Missing or incomplete chunk ${chunk.index} during merge")
                    }
                    FileInputStream(partFile).use { input ->
                        while (true) {
                            val read = input.read(buffer)
                            if (read == -1) break
                            out.write(buffer, 0, read)
                            written += read
                        }
                    }
                }
            }
            if (written != expectedTotalBytes) {
                throw IOException("Merged file size mismatch: expected $expectedTotalBytes, got $written")
            }
            if (outputFile.exists()) outputFile.delete()
            if (!tempMerged.renameTo(outputFile)) {
                tempMerged.copyTo(outputFile, overwrite = true)
                tempMerged.delete()
            }
        } finally {
            if (tempMerged.exists()) tempMerged.delete()
        }
    }

    companion object {
        const val DEFAULT_PARALLELISM = 8
        const val DEFAULT_CHUNK_BYTES = 4L * 1024L * 1024L
        const val MIN_PARALLEL_BYTES = 8L * 1024L * 1024L
        const val DEFAULT_CONNECT_TIMEOUT_MS = 30_000
        const val DEFAULT_READ_TIMEOUT_MS = 60_000
        const val DEFAULT_MAX_REDIRECTS = 5
        const val DEFAULT_MAX_CHUNK_RETRIES = 3
        const val DEFAULT_MAX_DOWNLOAD_BYTES = 2L * 1024L * 1024L * 1024L
        private const val STREAM_BUFFER_SIZE = 128 * 1024
        private const val PROGRESS_INTERVAL_MS = 500L
        private const val META_FILE_NAME = ".total_bytes"

        internal fun chunkPartFile(chunkDir: File, index: Int): File {
            return File(chunkDir, String.format(Locale.US, "chunk-%04d.part", index))
        }

        internal fun buildByteChunks(totalBytes: Long, chunkBytes: Long = DEFAULT_CHUNK_BYTES): List<ByteRange> {
            require(totalBytes > 0L) { "totalBytes must be positive" }
            require(chunkBytes > 0L) { "chunkBytes must be positive" }
            val result = mutableListOf<ByteRange>()
            var start = 0L
            var index = 0
            while (start < totalBytes) {
                val end = minOf(start + chunkBytes - 1L, totalBytes - 1L)
                result.add(ByteRange(index = index, start = start, endInclusive = end))
                start = end + 1L
                index += 1
            }
            return result
        }

        internal fun isChunkComplete(file: File, expectedBytes: Long): Boolean {
            return file.isFile && file.length() == expectedBytes
        }

        fun formatSpeed(bytesPerSecond: Double): String {
            if (bytesPerSecond <= 0.0) return ""
            return when {
                bytesPerSecond >= 1024.0 * 1024.0 ->
                    String.format(Locale.US, "%.1f MB/s", bytesPerSecond / (1024.0 * 1024.0))
                else ->
                    String.format(Locale.US, "%.0f KB/s", (bytesPerSecond / 1024.0).coerceAtLeast(1.0))
            }
        }

        fun formatEta(etaSeconds: Long?): String {
            if (etaSeconds == null || etaSeconds <= 0L) return ""
            return when {
                etaSeconds >= 3600L -> {
                    val h = etaSeconds / 3600L
                    val m = (etaSeconds % 3600L) / 60L
                    if (m > 0L) "~${h}h ${m}m left" else "~${h}h left"
                }
                etaSeconds >= 60L -> "~${(etaSeconds + 30L) / 60L}m left"
                else -> "~${etaSeconds}s left"
            }
        }
    }
}
