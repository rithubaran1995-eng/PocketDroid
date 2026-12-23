package com.example.pocketdroid

import org.junit.Assert.assertEquals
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
}
