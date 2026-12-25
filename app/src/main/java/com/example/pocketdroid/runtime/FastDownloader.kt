package com.example.pocketdroid.runtime

import java.io.File

/**
 * Reusable multi-connection downloader facade backed by [ChunkedDownloader].
 * Uses 4 parallel byte-range connections with a 128 KB buffer for files >= 4 MB
 * and falls back cleanly to a single 128 KB stream when ranges aren't supported.
 */
class FastDownloader(
    parallelism: Int = DEFAULT_PARALLELISM,
    minParallelBytes: Long = MIN_PARALLEL_BYTES,
    requireHttps: Boolean = true,
) {
    private val delegate = ChunkedDownloader(
        parallelism = parallelism,
        chunkSizeBytes = DEFAULT_CHUNK_BYTES,
        minParallelBytes = minParallelBytes,
        requireHttps = requireHttps,
    )

    suspend fun download(
        urlString: String,
        outputFile: File,
        chunkDir: File = File(outputFile.parentFile ?: outputFile, ".chunks-${outputFile.name}"),
        fallbackTotalBytes: Long = -1L,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ) {
        delegate.download(
            urlString = urlString,
            outputFile = outputFile,
            chunkDir = chunkDir,
            fallbackTotalBytes = fallbackTotalBytes,
            onProgress = { progress ->
                onProgress(progress.downloadedBytes, progress.totalBytes)
            },
        )
    }

    companion object {
        const val DEFAULT_PARALLELISM = 4
        const val MIN_PARALLEL_BYTES = 4L * 1024L * 1024L
        const val DEFAULT_CHUNK_BYTES = 2L * 1024L * 1024L

        internal fun shouldUseParallelDownload(
            acceptRanges: Boolean,
            contentLengthBytes: Long,
            thresholdBytes: Long = MIN_PARALLEL_BYTES,
        ): Boolean = acceptRanges && contentLengthBytes >= thresholdBytes

        /**
         * Splits `[0, totalBytes - 1]` into up to [parallelism] contiguous byte ranges
         * with exact coverage and zero gaps or overlaps.
         */
        internal fun calculateChunkRanges(
            totalBytes: Long,
            parallelism: Int = DEFAULT_PARALLELISM,
        ): List<ByteRange> {
            require(totalBytes > 0L) { "totalBytes must be positive" }
            require(parallelism > 0) { "parallelism must be positive" }
            val actualChunks = minOf(parallelism.toLong(), totalBytes).toInt()
            val baseSize = totalBytes / actualChunks
            val remainder = totalBytes % actualChunks
            val ranges = mutableListOf<ByteRange>()
            var start = 0L
            for (index in 0 until actualChunks) {
                val extra = if (index < remainder) 1L else 0L
                val length = baseSize + extra
                val end = start + length - 1L
                ranges.add(ByteRange(index = index, start = start, endInclusive = end))
                start = end + 1L
            }
            return ranges
        }
    }
}
