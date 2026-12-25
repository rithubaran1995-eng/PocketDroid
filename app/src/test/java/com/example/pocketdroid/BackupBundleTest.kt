package com.example.pocketdroid

import com.example.pocketdroid.data.BackupBundle
import com.example.pocketdroid.data.BackupFormat
import com.example.pocketdroid.data.BackupManifest
import com.example.pocketdroid.data.BackupOperations
import com.example.pocketdroid.runtime.TarGzArchiver
import com.example.pocketdroid.runtime.TarGzExtractor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.Date

class BackupBundleTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun manifestRoundTripAndUnknownKeysIgnored() {
        val manifest = BackupManifest(
            formatVersion = 1,
            createdAtIso = "2026-12-23T07:30:00Z",
            appVersionName = "1.0.0",
            alpineVersion = "3.23.8",
            n8nVersion = "2.50.16",
            includesN8nData = true,
            operations = BackupOperations(
                startOnBoot = true,
                onlyWhileCharging = true,
                nodeMaxOldSpaceMb = 1536,
                allowLanAccess = false,
                webhookBaseUrl = "http://192.168.43.1:5678/",
                enabledModules = mapOf("n8n" to true, "db" to false),
            ),
        )
        val encoded = BackupBundle.encodeManifest(manifest)
        val decoded = BackupBundle.decodeManifest(encoded)
        assertEquals(manifest, decoded)

        val withFutureField = encoded.replaceFirst("{", "{\n  \"futureField\": \"hello\",")
        val decodedFuture = BackupBundle.decodeManifest(withFutureField)
        assertEquals(manifest, decodedFuture)
    }

    @Test
    fun detectBackupLayoutRecognizesFullBundleAndLegacyFormats() {
        val full = BackupBundle.detectBackupLayout(
            listOf(
                "pocketdroid-backup.json",
                "n8n-data/",
                "n8n-data/.n8n/config",
                "n8n-data/.n8n/database.sqlite",
            )
        )
        assertEquals(BackupFormat.FULL_BUNDLE, full.format)
        assertTrue(full.hasManifest)
        assertTrue(full.hasN8nData)
        assertEquals("n8n-data", full.n8nDataRootRelPath)

        val opsOnly = BackupBundle.detectBackupLayout(listOf("pocketdroid-backup.json"))
        assertEquals(BackupFormat.FULL_BUNDLE, opsOnly.format)
        assertTrue(opsOnly.hasManifest)
        assertFalse(opsOnly.hasN8nData)
        assertNull(opsOnly.n8nDataRootRelPath)

        val legacyNested = BackupBundle.detectBackupLayout(
            listOf(
                ".n8n/",
                ".n8n/.n8n/config",
                ".n8n/.n8n/database.sqlite",
            )
        )
        assertEquals(BackupFormat.LEGACY_N8N_ONLY, legacyNested.format)
        assertFalse(legacyNested.hasManifest)
        assertTrue(legacyNested.hasN8nData)
        assertEquals(".n8n", legacyNested.n8nDataRootRelPath)

        val legacyRoot = BackupBundle.detectBackupLayout(
            listOf(
                "./.n8n/config",
                "./.n8n/database.sqlite",
            )
        )
        assertEquals(BackupFormat.LEGACY_ROOT_CONTENTS, legacyRoot.format)
        assertFalse(legacyRoot.hasManifest)
        assertTrue(legacyRoot.hasN8nData)
        assertEquals("", legacyRoot.n8nDataRootRelPath)
    }

    @Test(expected = IOException::class)
    fun detectBackupLayoutRejectsPathTraversal() {
        BackupBundle.detectBackupLayout(listOf("pocketdroid-backup.json", "../evil/config"))
    }

    @Test(expected = IOException::class)
    fun detectBackupLayoutRejectsIncompleteArchive() {
        BackupBundle.detectBackupLayout(listOf(".n8n/config"))
    }

    @Test
    fun fullBundleArchiveExtractsCleanlyWithManifestAndData() {
        val source = tempFolder.newFolder("live-n8n")
        File(source, ".pocketdroid_installed").writeText("2.50.16")
        val nested = File(source, ".n8n").apply { mkdirs() }
        File(nested, "config").writeText("{\"encryptionKey\":\"abc\"}")
        File(nested, "database.sqlite").writeBytes(ByteArray(64) { 3 })
        File(source, ".cache/assets").apply { mkdirs() }
        File(source, ".cache/assets/bundle.js").writeText("ignored")

        val manifest = BackupManifest(
            createdAtIso = BackupBundle.buildIsoTimestamp(Date(1_700_000_000_000L)),
            appVersionName = "1.0.0",
            alpineVersion = "3.23.8",
            n8nVersion = "2.50.16",
            includesN8nData = true,
            operations = BackupOperations(startOnBoot = true, allowLanAccess = true),
        )
        val archive = File(tempFolder.newFolder("out"), BackupBundle.buildBackupFileName(Date(1_700_000_000_000L)))
        assertTrue(archive.name.startsWith("pocketdroid-backup-"))
        assertTrue(archive.name.endsWith(".tar.gz"))

        TarGzArchiver.archiveDirectory(
            sourceDir = source,
            outputFile = archive,
            excludeDirNames = setOf(".cache"),
            rootPrefix = BackupBundle.DATA_ROOT_PREFIX,
            extraEntries = mapOf(
                BackupBundle.MANIFEST_ENTRY_NAME to BackupBundle.encodeManifest(manifest).toByteArray(Charsets.UTF_8)
            ),
        )

        val extractDir = tempFolder.newFolder("extract")
        val noopPosix = object : TarGzExtractor.PosixOps {
            override fun symlink(target: String, path: String) {}
            override fun hardlink(target: String, path: String) {}
            override fun chmod(path: String, mode: Int) {}
        }
        TarGzExtractor.extract(archive, extractDir, posixOps = noopPosix)

        val extractedManifest = File(extractDir, BackupBundle.MANIFEST_ENTRY_NAME)
        assertTrue(extractedManifest.isFile)
        assertEquals(manifest, BackupBundle.decodeManifest(extractedManifest.readText()))
        assertTrue(File(extractDir, "n8n-data/.n8n/config").isFile)
        assertTrue(File(extractDir, "n8n-data/.n8n/database.sqlite").isFile)
        assertFalse(File(extractDir, "n8n-data/.cache").exists())
    }

    @Test
    fun swapDirectoryWithRollbackReplacesLiveAndKeepsBackup() {
        val parent = tempFolder.newFolder("root-dir")
        val live = File(parent, ".n8n").apply { mkdirs() }
        File(live, "version.txt").writeText("old")
        val staged = File(parent, ".n8n-staged").apply { mkdirs() }
        File(staged, "version.txt").writeText("new")
        val backup = File(parent, ".n8n.pre-restore-bak")

        val keptBackup = BackupBundle.swapDirectoryWithRollback(live, staged, backup)
        assertNotNull(keptBackup)
        assertEquals("new", File(live, "version.txt").readText())
        assertEquals("old", File(backup, "version.txt").readText())
        assertFalse(staged.exists())
    }

    @Test
    fun formatOperationsSummaryIncludesActiveFlags() {
        val summary = BackupBundle.formatOperationsSummary(
            BackupOperations(
                startOnBoot = true,
                onlyWhileCharging = false,
                nodeMaxOldSpaceMb = 1024,
                allowLanAccess = false,
                webhookBaseUrl = "http://192.168.1.5:5678/",
                enabledModules = mapOf("n8n" to true),
            )
        )
        assertTrue(summary.contains("Boot start ON"))
        assertTrue(summary.contains("LAN OFF"))
        assertTrue(summary.contains("Heap 1024 MB"))
        assertTrue(summary.contains("Webhook URL set"))
        assertTrue(summary.contains("Modules: n8n"))
    }

    @Test
    fun backupOperationsBackwardCompatibleWithLogsInMemoryOnly() {
        val legacyJson = """
            {
              "formatVersion": 1,
              "createdAtIso": "2026-12-20T00:00:00Z",
              "appVersionName": "1.0.3",
              "includesN8nData": true,
              "operations": {
                "startOnBoot": true,
                "onlyWhileCharging": false,
                "nodeMaxOldSpaceMb": 1024,
                "allowLanAccess": true,
                "webhookBaseUrl": ""
              }
            }
        """.trimIndent()
        val decoded = BackupBundle.decodeManifest(legacyJson)
        val ops = requireNotNull(decoded.operations)
        assertFalse(ops.logsInMemoryOnly)

        val roundTrip = BackupBundle.decodeManifest(
            BackupBundle.encodeManifest(
                decoded.copy(
                    operations = ops.copy(logsInMemoryOnly = true),
                )
            )
        )
        val rtOps = requireNotNull(roundTrip.operations)
        assertTrue(rtOps.logsInMemoryOnly)
        assertTrue(BackupBundle.formatOperationsSummary(rtOps).contains("RAM-only logs ON"))
    }
}
