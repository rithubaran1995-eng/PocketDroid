package com.example.pocketdroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RotatingFileLoggerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun rotatesFilesAndKeepsAtMostMaxFiles() {
        val logDir = tempFolder.newFolder("logs")
        val logger = RotatingFileLogger(
            logDir = logDir,
            baseFileName = "pocketdroid.log",
            maxBytesPerFile = 120L,
            maxFiles = 3,
        )

        repeat(20) { index ->
            logger.append(
                timestampMs = 1_000L + index,
                tag = "n8n",
                level = LogStore.Level.INFO,
                message = "log-message-number-$index-payload",
            )
        }

        val files = logger.listLogFiles()
        assertEquals(3, files.size)
        assertEquals("pocketdroid.log", files[0].name)
        assertEquals("pocketdroid.log.1", files[1].name)
        assertEquals("pocketdroid.log.2", files[2].name)
        assertTrue(files.all { it.exists() && it.length() > 0L })
        assertTrue(files[0].readText().contains("log-message-number-19"))
    }

    @Test
    fun enqueueBatchesLinesUntilFlush() {
        val logDir = tempFolder.newFolder("logs-batched")
        val logger = RotatingFileLogger(
            logDir = logDir,
            flushIntervalMs = 60_000L, // keep deferred so we verify batching deterministically
        )

        logger.enqueue(1_000L, "n8n", LogStore.Level.INFO, "batched-line-1")
        logger.enqueue(1_001L, "n8n", LogStore.Level.INFO, "batched-line-2")

        assertEquals(2, logger.pendingLineCount)
        assertFalse(logger.activeFile.exists())

        logger.flush()
        assertEquals(0, logger.pendingLineCount)
        val content = logger.activeFile.readText()
        assertTrue(content.contains("batched-line-1"))
        assertTrue(content.contains("batched-line-2"))
    }

    @Test
    fun errorLevelFlushesImmediatelyWithoutWaitingForTimer() {
        val logDir = tempFolder.newFolder("logs-error")
        val logger = RotatingFileLogger(
            logDir = logDir,
            flushIntervalMs = 60_000L,
        )

        logger.enqueue(1_000L, "n8n", LogStore.Level.INFO, "preceding-info")
        logger.enqueue(1_001L, "n8n", LogStore.Level.ERROR, "fatal-boom")

        val deadlineMs = System.currentTimeMillis() + 2_000L
        while (!logger.activeFile.exists() && System.currentTimeMillis() < deadlineMs) {
            Thread.sleep(20L)
        }
        assertTrue(logger.activeFile.exists())
        val content = logger.activeFile.readText()
        assertTrue(content.contains("preceding-info"))
        assertTrue(content.contains("fatal-boom"))
    }

    @Test
    fun memoryOnlyModeSuppressesDiskWritesAndClearsPendingBuffer() {
        val logDir = tempFolder.newFolder("logs-ram")
        val logger = RotatingFileLogger(
            logDir = logDir,
            flushIntervalMs = 60_000L,
        )

        logger.enqueue(1_000L, "n8n", LogStore.Level.INFO, "queued-before-toggle")
        assertEquals(1, logger.pendingLineCount)

        logger.setMemoryOnlyMode(true)
        assertEquals(0, logger.pendingLineCount)

        logger.enqueue(1_001L, "n8n", LogStore.Level.ERROR, "should-stay-in-ram")
        logger.append(1_002L, "n8n", LogStore.Level.INFO, "append-suppressed")
        logger.flush()

        assertFalse(logger.activeFile.exists())
    }
}
