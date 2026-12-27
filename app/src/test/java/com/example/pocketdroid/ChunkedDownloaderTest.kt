package com.example.pocketdroid

import com.example.pocketdroid.runtime.ChunkedDownloader
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class ChunkedDownloaderTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun buildByteChunksCoversExactAndRemainderRanges() {
        val exact = ChunkedDownloader.buildByteChunks(totalBytes = 100L, chunkBytes = 25L)
        assertEquals(4, exact.size)
        assertEquals(0L..24L, exact[0].start..exact[0].endInclusive)
        assertEquals(75L..99L, exact[3].start..exact[3].endInclusive)

        val remainder = ChunkedDownloader.buildByteChunks(totalBytes = 105L, chunkBytes = 25L)
        assertEquals(5, remainder.size)
        assertEquals(100L..104L, remainder.last().start..remainder.last().endInclusive)
        assertEquals(5L, remainder.last().length)

        val tiny = ChunkedDownloader.buildByteChunks(totalBytes = 1L, chunkBytes = 4096L)
        assertEquals(1, tiny.size)
        assertEquals(0L, tiny[0].start)
        assertEquals(0L, tiny[0].endInclusive)
        assertEquals(1L, tiny[0].length)
    }

    @Test
    fun isChunkCompleteAndFormatHelpersWorkCleanly() {
        val f = tempFolder.newFile("part.bin")
        f.writeBytes(ByteArray(12))
        assertTrue(ChunkedDownloader.isChunkComplete(f, 12L))
        assertFalse(ChunkedDownloader.isChunkComplete(f, 13L))
        assertFalse(ChunkedDownloader.isChunkComplete(File(f.parentFile, "missing.bin"), 12L))

        assertEquals("", ChunkedDownloader.formatSpeed(0.0))
        assertEquals("400 KB/s", ChunkedDownloader.formatSpeed(400.0 * 1024.0))
        assertEquals("2.5 MB/s", ChunkedDownloader.formatSpeed(2.5 * 1024.0 * 1024.0))

        assertEquals("", ChunkedDownloader.formatEta(null))
        assertEquals("", ChunkedDownloader.formatEta(0L))
        assertEquals("~45s left", ChunkedDownloader.formatEta(45L))
        assertEquals("~5m left", ChunkedDownloader.formatEta(300L))
        assertEquals("~1h 10m left", ChunkedDownloader.formatEta(4200L))
    }

    @Test
    fun downloadsInParallelChunksAndResumesCompletedParts() {
        val totalSize = 9 * 1024 * 1024 // > MIN_PARALLEL_BYTES (8 MB)
        val payload = ByteArray(totalSize) { i -> ((i * 31) and 0xFF).toByte() }
        val rangeRequests = AtomicInteger(0)
        val chunk0Requests = AtomicInteger(0)

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = Executors.newFixedThreadPool(8)
        server.createContext("/bundle.tar.gz") { exchange ->
            exchange.responseHeaders.add("Accept-Ranges", "bytes")
            if (exchange.requestMethod == "HEAD") {
                exchange.responseHeaders.add("Content-Length", totalSize.toString())
                exchange.sendResponseHeaders(200, -1)
                exchange.close()
                return@createContext
            }

            val rangeHeader = exchange.requestHeaders.getFirst("Range")
            if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
                rangeRequests.incrementAndGet()
                val parts = rangeHeader.removePrefix("bytes=").split("-")
                val start = parts[0].toInt()
                val end = parts[1].toInt()
                if (start == 0) chunk0Requests.incrementAndGet()
                val len = (end - start) + 1
                exchange.responseHeaders.add("Content-Range", "bytes $start-$end/$totalSize")
                exchange.sendResponseHeaders(206, len.toLong())
                exchange.responseBody.use { out ->
                    out.write(payload, start, len)
                }
            } else {
                exchange.sendResponseHeaders(200, totalSize.toLong())
                exchange.responseBody.use { out -> out.write(payload) }
            }
            exchange.close()
        }
        server.start()

        try {
            val port = server.address.port
            val outFile = File(tempFolder.root, "merged.tar.gz")
            val chunkDir = File(tempFolder.root, ".chunks")

            // Pre-populate chunk 0 as already downloaded to prove resume skips re-fetching it.
            val chunkSize = 2L * 1024L * 1024L
            chunkDir.mkdirs()
            File(chunkDir, ".total_bytes").writeText(totalSize.toString())
            ChunkedDownloader.chunkPartFile(chunkDir, 0).writeBytes(payload.copyOfRange(0, chunkSize.toInt()))

            val downloader = ChunkedDownloader(
                parallelism = 4,
                chunkSizeBytes = chunkSize,
                requireHttps = false,
            )

            runBlocking {
                downloader.download(
                    urlString = "http://127.0.0.1:$port/bundle.tar.gz",
                    outputFile = outFile,
                    chunkDir = chunkDir,
                    fallbackTotalBytes = totalSize.toLong(),
                )
            }

            assertEquals(0, chunk0Requests.get())
            assertEquals(4, rangeRequests.get()) // 9 MB / 2 MB = 5 chunks, minus resumed chunk 0
            assertArrayEquals(payload, outFile.readBytes())
            assertFalse(chunkDir.exists())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun fallsBackToSingleStreamWhenAcceptRangesMissing() {
        val payload = ByteArray(1024 * 64) { i -> (i and 0x7F).toByte() }
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/plain.tar.gz") { exchange ->
            if (exchange.requestMethod == "HEAD") {
                exchange.responseHeaders.add("Content-Length", payload.size.toString())
                exchange.sendResponseHeaders(200, -1)
            } else {
                exchange.sendResponseHeaders(200, payload.size.toLong())
                exchange.responseBody.use { out -> out.write(payload) }
            }
            exchange.close()
        }
        server.start()

        try {
            val port = server.address.port
            val outFile = File(tempFolder.root, "plain.tar.gz")
            val chunkDir = File(tempFolder.root, ".chunks-plain")
            val downloader = ChunkedDownloader(parallelism = 4, requireHttps = false)
            runBlocking {
                downloader.download(
                    urlString = "http://127.0.0.1:$port/plain.tar.gz",
                    outputFile = outFile,
                    chunkDir = chunkDir,
                )
            }
            assertArrayEquals(payload, outFile.readBytes())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun rejectsDownloadsExceedingMaxBytes() {
        val payload = ByteArray(1024) { 7 }
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/big.tar.gz") { exchange ->
            if (exchange.requestMethod == "HEAD") {
                exchange.responseHeaders.add("Content-Length", payload.size.toString())
                exchange.sendResponseHeaders(200, -1)
            } else {
                exchange.sendResponseHeaders(200, payload.size.toLong())
                exchange.responseBody.use { out -> out.write(payload) }
            }
            exchange.close()
        }
        server.start()
        try {
            val port = server.address.port
            val outFile = File(tempFolder.root, "big.tar.gz")
            val chunkDir = File(tempFolder.root, ".chunks-big")
            val downloader = ChunkedDownloader(parallelism = 2, requireHttps = false)
            val err = runCatching {
                runBlocking {
                    downloader.download(
                        urlString = "http://127.0.0.1:$port/big.tar.gz",
                        outputFile = outFile,
                        chunkDir = chunkDir,
                        maxBytes = 512L,
                    )
                }
            }.exceptionOrNull()
            assertTrue(err?.message?.contains("exceeds maximum allowed limit") == true)
        } finally {
            server.stop(0)
        }
    }
}
