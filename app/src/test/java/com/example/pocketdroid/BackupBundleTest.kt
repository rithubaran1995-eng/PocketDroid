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
            scope = BackupBundle.APP_DATA_SCOPE,
            modules = listOf("n8n"),
            createdAtIso = "2026-12-23T07:30:00Z",
            appVersionName = "1.0.10",
            alpineVersion = "3.23.8",
            n8nVersion = "2.50.16",
            includesN8nData = true,
            includesWorkflowFiles = true,
            operations = null,
        )
        val encoded = BackupBundle.encodeManifest(manifest)
        assertFalse(encoded.contains("\"operations\""))
        val decoded = BackupBundle.decodeManifest(encoded)
        assertEquals(manifest, decoded)

        val withFutureField = encoded.replaceFirst("{", "{\n  \"futureField\": \"hello\",")
        val decodedFuture = BackupBundle.decodeManifest(withFutureField)
        assertEquals(manifest, decodedFuture)
    }

    @Test
    fun detectBackupLayoutRecognizesFullBundleWithWorkflowFilesAndLegacyFormats() {
        val full = BackupBundle.detectBackupLayout(
            listOf(
                "pocketdroid-backup.json",
                "n8n-data/",
                "n8n-data/.n8n/config",
                "n8n-data/.n8n/database.sqlite",
                "n8n-files/",
                "n8n-files/report.csv",
            )
        )
        assertEquals(BackupFormat.FULL_BUNDLE, full.format)
        assertTrue(full.hasManifest)
        assertTrue(full.hasN8nData)
        assertEquals("n8n-data", full.n8nDataRootRelPath)
        assertTrue(full.hasWorkflowFiles)
        assertEquals("n8n-files", full.workflowFilesRootRelPath)

        val opsOnly = BackupBundle.detectBackupLayout(listOf("pocketdroid-backup.json"))
        assertEquals(BackupFormat.FULL_BUNDLE, opsOnly.format)
        assertTrue(opsOnly.hasManifest)
        assertFalse(opsOnly.hasN8nData)
        assertNull(opsOnly.n8nDataRootRelPath)
        assertFalse(opsOnly.hasWorkflowFiles)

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
    fun appDataBackupArchivesN8nAndWorkflowFilesWithoutCacheOperationsOrBackups() {
        val rootfs = tempFolder.newFolder("rootfs")
        val source = File(rootfs, "root/.n8n").apply { mkdirs() }
        File(source, ".pocketdroid_installed").writeText("2.50.16")
        val nested = File(source, ".n8n").apply { mkdirs() }
        File(nested, "config").writeText("{\"encryptionKey\":\"abc\"}")
        File(nested, "database.sqlite").writeBytes(ByteArray(64) { 3 })
        File(source, ".cache/assets").apply { mkdirs() }
        File(source, ".cache/assets/bundle.js").writeText("ignored")

        val workflowFiles = File(rootfs, "root/.n8n-files").apply { mkdirs() }
        File(workflowFiles, "news.csv").writeText("col1,col2\na,b\n")

        val backupsDir = File(rootfs, "root/backups/n8n").apply { mkdirs() }
        File(backupsDir, "n8n-backup-20261201-000000.tar.gz").writeText("old-backup")

        val manifest = BackupManifest(
            createdAtIso = BackupBundle.buildIsoTimestamp(Date(1_700_000_000_000L)),
            appVersionName = "1.0.10",
            alpineVersion = "3.23.8",
            n8nVersion = "2.50.16",
            includesN8nData = true,
            includesWorkflowFiles = true,
            operations = null,
        )
        val archive = File(tempFolder.newFolder("out"), BackupBundle.buildBackupFileName(Date(1_700_000_000_000L)))
        assertTrue(archive.name.startsWith("n8n-backup-"))
        assertTrue(archive.name.endsWith(".tar.gz"))

        TarGzArchiver.archiveDirectories(
            roots = listOf(
                TarGzArchiver.ArchiveRoot(source, BackupBundle.DATA_ROOT_PREFIX, setOf(".cache", "backups")),
                TarGzArchiver.ArchiveRoot(workflowFiles, BackupBundle.WORKFLOW_FILES_ROOT_PREFIX, setOf("backups")),
            ),
            outputFile = archive,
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
        val decoded = BackupBundle.decodeManifest(extractedManifest.readText())
        assertEquals("app_data", decoded.scope)
        assertEquals(listOf("n8n"), decoded.modules)
        assertTrue(decoded.includesWorkflowFiles)
        assertNull(decoded.operations)
        assertFalse(File(extractDir, "operations.json").exists())
        assertTrue(File(extractDir, "n8n-data/.n8n/config").isFile)
        assertTrue(File(extractDir, "n8n-data/.n8n/database.sqlite").isFile)
        assertTrue(File(extractDir, "n8n-files/news.csv").isFile)
        assertFalse(File(extractDir, "n8n-data/.cache").exists())
        assertFalse(File(extractDir, "root/backups").exists())
    }

    @Test
    fun restoreEntryFilterBlocksOperationsAndPathsOutsideWorkspace() {
        val inspection = BackupBundle.detectBackupLayout(
            listOf(
                "pocketdroid-backup.json",
                "operations.json",
                "n8n-data/.n8n/config",
                "n8n-data/.n8n/database.sqlite",
                "n8n-files/output.csv",
            )
        )
        assertTrue(BackupBundle.isAllowedWorkspaceRestoreEntry("n8n-data/.n8n/config", inspection))
        assertTrue(BackupBundle.isAllowedWorkspaceRestoreEntry("n8n-files/output.csv", inspection))
        assertFalse(BackupBundle.isAllowedWorkspaceRestoreEntry("pocketdroid-backup.json", inspection))
        assertFalse(BackupBundle.isAllowedWorkspaceRestoreEntry("operations.json", inspection))
        assertFalse(BackupBundle.isAllowedWorkspaceRestoreEntry("root/backups/n8n/old.tar.gz", inspection))
        assertFalse(BackupBundle.isAllowedWorkspaceRestoreEntry("etc/passwd", inspection))
    }

    @Test
    fun backupNamingAndPruningSupportBothNewAndLegacyPrefixesChronologically() {
        assertTrue(BackupBundle.isBackupFileName("n8n-backup-20261225-120000.tar.gz"))
        assertTrue(BackupBundle.isBackupFileName("pocketdroid-backup-20261220-090000.tar.gz"))
        assertFalse(BackupBundle.isBackupFileName("notes.tar.gz"))

        val names = listOf(
            "n8n-backup-20261225-120000.tar.gz",
            "pocketdroid-backup-20261220-090000.tar.gz",
            "n8n-backup-20261224-120000.tar.gz",
            "pocketdroid-backup-20261222-120000.tar.gz",
            "n8n-backup-20261223-120000.tar.gz",
            "unrelated.tar.gz",
        )
        val toPrune = BackupBundle.selectBackupsToPrune(names, maxKeep = 3)
        assertEquals(
            listOf(
                "pocketdroid-backup-20261220-090000.tar.gz",
                "pocketdroid-backup-20261222-120000.tar.gz",
            ),
            toPrune,
        )
    }

    @Test
    fun n8nModuleDeclaresSelfContainedWorkspaceBackupSpec() {
        val spec = N8nModule().backupSpec
        assertEquals("n8n", spec.moduleId)
        assertEquals(listOf("/pocketdroid/data/n8n", "/Workflows"), spec.includePaths)
        assertEquals(listOf("/pocketdroid/data/n8n/.cache"), spec.excludeSubpaths)
        assertEquals("n8n-backup-", spec.backupFilePrefix)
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
    fun legacyManifestWithOperationsDecodesWithoutMutatingAppPreferences() {
        val legacyJson = """
            {
              "formatVersion": 1,
              "createdAtIso": "2026-12-20T00:00:00Z",
              "appVersionName": "1.0.3",
              "includesN8nData": true,
              "operations": {
                "startOnBoot": true,
                "onlyWhileCharging": true,
                "nodeMaxOldSpaceMb": 2048,
                "allowLanAccess": false,
                "webhookBaseUrl": "https://old.example.com",
                "developerMode": true,
                "logsInMemoryOnly": true
              }
            }
        """.trimIndent()
        val decoded = BackupBundle.decodeManifest(legacyJson)
        val ops = requireNotNull(decoded.operations)
        assertTrue(ops.logsInMemoryOnly)

        val prefs = AppPreferences(InMemorySharedPreferences())
        assertFalse(prefs.startOnBoot)
        assertFalse(prefs.developerMode)
        assertFalse(prefs.logsInMemoryOnly)

        // Verify legacy format still decodes cleanly and ops helper stays intact.
        assertTrue(BackupBundle.formatOperationsSummary(ops).contains("RAM-only logs ON"))
        assertFalse(prefs.startOnBoot)
        assertFalse(prefs.developerMode)
        assertFalse(prefs.logsInMemoryOnly)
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
}
