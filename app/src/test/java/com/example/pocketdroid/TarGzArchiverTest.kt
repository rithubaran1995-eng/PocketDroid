package com.example.pocketdroid

import com.example.pocketdroid.data.BackupBundle
import com.example.pocketdroid.runtime.TarGzArchiver
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.file.Files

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

        val names = readEntryNames(output)
        assertTrue(names.contains("config"))
        assertTrue(names.contains("nodes/"))
        assertTrue(names.contains("nodes/custom.json"))
        assertFalse(File(output.parentFile, "${output.name}.tmp").exists())
        assertFalse(File(output.parentFile, "${output.name}.entry.tmp").exists())
    }

    @Test
    fun archiveDirectoryExcludesCacheWhileKeepingNestedHiddenN8nData() {
        val source = tempFolder.newFolder("root-n8n")
        File(source, ".pocketdroid_installed").writeText("2.50.16\n")
        val nestedN8n = File(source, ".n8n").apply { mkdirs() }
        File(nestedN8n, "config").writeText("{\"encryptionKey\":\"secret\"}")
        File(nestedN8n, "database.sqlite").writeBytes(ByteArray(128) { 7 })
        val cacheAssets = File(source, ".cache/n8n/public/assets").apply { mkdirs() }
        File(cacheAssets, "app.js").writeText("console.log('cache');")

        val output = File(tempFolder.newFolder("backups-excl"), "n8n-backup.tar.gz")
        TarGzArchiver.archiveDirectory(
            sourceDir = source,
            outputFile = output,
            excludeDirNames = setOf(".cache"),
        )

        val names = readEntryNames(output)
        assertTrue(names.contains(".pocketdroid_installed"))
        assertTrue(names.contains(".n8n/"))
        assertTrue(names.contains(".n8n/config"))
        assertTrue(names.contains(".n8n/database.sqlite"))
        assertFalse(names.any { it.startsWith(".cache") })
    }

    @Test
    fun archiveDirectoryHandlesLongPathsAndSymlinks() {
        val source = tempFolder.newFolder("long-and-links")
        val deepDir = File(source, "a".repeat(45) + "/" + "b".repeat(45)).apply { mkdirs() }
        val deepFile = File(deepDir, "c".repeat(40) + ".json")
        deepFile.writeText("{\"ok\":true}")
        val linkFile = File(source, "dangling-link")
        try {
            Files.createSymbolicLink(linkFile.toPath(), File("nonexistent-target").toPath())
        } catch (_: Exception) {
            // Skip symlink assertion on Windows environments without symlink privileges.
        }

        val output = File(tempFolder.newFolder("backups-long"), "long.tar.gz")
        TarGzArchiver.archiveDirectory(source, output)

        val names = readEntryNames(output)
        val expectedPath = "${"a".repeat(45)}/${"b".repeat(45)}/${"c".repeat(40)}.json"
        assertTrue("Expected long path entry: $expectedPath in $names", names.contains(expectedPath))
        if (Files.isSymbolicLink(linkFile.toPath())) {
            assertTrue(names.contains("dangling-link"))
        }
    }

    @Test
    fun archiveDirectoriesBundlesWorkspaceRootsAndExcludesCache() {
        val n8nDir = tempFolder.newFolder("ws-n8n")
        File(n8nDir, ".n8n").mkdirs()
        File(n8nDir, ".n8n/config").writeText("{\"encryptionKey\":\"k\"}")
        File(n8nDir, ".cache/v8-compile-cache").mkdirs()
        File(n8nDir, ".cache/v8-compile-cache/blob").writeText("cache")
        File(n8nDir, "backups").mkdirs()
        File(n8nDir, "backups/nested.tar.gz").writeText("skip")

        val filesDir = tempFolder.newFolder("ws-files")
        File(filesDir, "report.csv").writeText("a,b\n1,2\n")

        val output = File(tempFolder.newFolder("ws-out"), "n8n-backup-test.tar.gz")
        val count = TarGzArchiver.archiveDirectories(
            roots = listOf(
                TarGzArchiver.ArchiveRoot(
                    sourceDir = n8nDir,
                    rootPrefix = BackupBundle.DATA_ROOT_PREFIX,
                    excludeDirNames = setOf(".cache", "backups"),
                ),
                TarGzArchiver.ArchiveRoot(
                    sourceDir = filesDir,
                    rootPrefix = BackupBundle.WORKFLOW_FILES_ROOT_PREFIX,
                    excludeDirNames = setOf("backups"),
                ),
            ),
            outputFile = output,
            extraEntries = mapOf(BackupBundle.MANIFEST_ENTRY_NAME to "{\"scope\":\"app_data\"}".toByteArray()),
        )

        assertTrue(count >= 4)
        val names = readEntryNames(output)
        assertTrue(names.contains("pocketdroid-backup.json"))
        assertTrue(names.contains("n8n-data/.n8n/config"))
        assertTrue(names.contains("n8n-files/report.csv"))
        assertFalse(names.any { it.contains(".cache") })
        assertFalse(names.any { it.contains("backups") })
        assertFalse(names.contains("operations.json"))
    }

    @Test(expected = IOException::class)
    fun archiveDirectoryThrowsWhenSourceMissing() {
        val missing = File(tempFolder.root, "does-not-exist")
        val output = File(tempFolder.root, "out.tar.gz")
        TarGzArchiver.archiveDirectory(missing, output)
    }

    private fun readEntryNames(archive: File): List<String> {
        val names = mutableListOf<String>()
        BufferedInputStream(FileInputStream(archive)).use { bis ->
            GzipCompressorInputStream(bis).use { gzip ->
                TarArchiveInputStream(gzip).use { tar ->
                    while (true) {
                        val entry = tar.nextEntry ?: break
                        names.add(entry.name)
                    }
                }
            }
        }
        return names
    }
}
