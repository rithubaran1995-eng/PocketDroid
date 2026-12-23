package com.example.pocketdroid

import com.example.pocketdroid.runtime.TarGzArchiver
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException

class TarGzArchiverTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun archiveDirectoryWritesValidTarGz() {
        val source = tempFolder.newFolder("n8n-data")
        File(source, "config").writeText("{\"encryptionKey\":\"abc\"}")
        val sub = File(source, "nodes").apply { mkdirs() }
        File(sub, "custom.json").writeText("{}")

        val output = File(tempFolder.newFolder("backups"), "n8n-backup.tar.gz")
        val count = TarGzArchiver.archiveDirectory(source, output)

        assertTrue(output.isFile && output.length() > 0L)
        assertEquals(3, count)

        val names = mutableListOf<String>()
        BufferedInputStream(FileInputStream(output)).use { bis ->
            GzipCompressorInputStream(bis).use { gzip ->
                TarArchiveInputStream(gzip).use { tar ->
                    while (true) {
                        val entry = tar.nextEntry ?: break
                        names.add(entry.name)
                    }
                }
            }
        }
        assertTrue(names.contains("config"))
        assertTrue(names.contains("nodes/"))
        assertTrue(names.contains("nodes/custom.json"))
    }

    @Test(expected = IOException::class)
    fun archiveDirectoryThrowsWhenSourceMissing() {
        val missing = File(tempFolder.root, "does-not-exist")
        val output = File(tempFolder.root, "out.tar.gz")
        TarGzArchiver.archiveDirectory(missing, output)
    }
}
