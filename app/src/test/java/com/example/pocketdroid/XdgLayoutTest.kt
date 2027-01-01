package com.example.pocketdroid

import com.example.pocketdroid.provider.WorkflowsDocumentsProvider
import com.example.pocketdroid.runtime.CsvPreviewParser
import com.example.pocketdroid.runtime.ProotExecutor
import com.example.pocketdroid.runtime.RootfsFileManager
import com.example.pocketdroid.runtime.XdgLayout
import com.example.pocketdroid.ui.model.EverydayPresentation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class XdgLayoutTest {

    @Test
    fun buildProotXdgEnvSetsAllXdgAndPackageCachePaths() {
        val env = XdgLayout.buildProotXdgEnv()
        assertEquals(XdgLayout.XDG_DATA_HOME, env["XDG_DATA_HOME"])
        assertEquals(XdgLayout.XDG_CONFIG_HOME, env["XDG_CONFIG_HOME"])
        assertEquals(XdgLayout.XDG_STATE_HOME, env["XDG_STATE_HOME"])
        assertEquals(XdgLayout.XDG_CACHE_HOME, env["XDG_CACHE_HOME"])
        assertEquals(XdgLayout.NPM_CACHE_GUEST_DIR, env["npm_config_cache"])
        assertEquals(XdgLayout.PIP_CACHE_GUEST_DIR, env["PIP_CACHE_DIR"])

        val cmd = ProotExecutor.buildCommand("/lib/libproot.so", "/data/rootfs", "echo ok")
        assertTrue(cmd.contains("XDG_DATA_HOME=${XdgLayout.XDG_DATA_HOME}"))
        assertTrue(cmd.contains("XDG_CONFIG_HOME=${XdgLayout.XDG_CONFIG_HOME}"))
        assertTrue(cmd.contains("XDG_STATE_HOME=${XdgLayout.XDG_STATE_HOME}"))
        assertTrue(cmd.contains("XDG_CACHE_HOME=${XdgLayout.XDG_CACHE_HOME}"))
        assertTrue(cmd.contains("npm_config_cache=${XdgLayout.NPM_CACHE_GUEST_DIR}"))
    }

    @Test
    fun ensureAndMigrateMovesLegacyDirectoriesAndIsIdempotent() {
        val rootfs = Files.createTempDirectory("pd-xdg-migrate").toFile()
        try {
            val legacyN8n = File(rootfs, "root/.n8n/.n8n").apply { mkdirs() }
            File(legacyN8n, "database.sqlite").writeText("sqlite-content")
            val legacyFiles = File(rootfs, "root/.n8n-files").apply { mkdirs() }
            File(legacyFiles, "flow.json").writeText("{}")

            // Pre-create empty placeholder subdirs (simulating RuntimePaths.ensureBaseDirs())
            // to prove migration still succeeds safely when only empty dirs exist at target.
            XdgLayout.ensureDirs(rootfs)

            val linkTargets = mutableMapOf<String, String>()
            val first = XdgLayout.ensureAndMigrate(rootfs) { linkFile, relativeTarget ->
                linkTargets[linkFile.relativeTo(rootfs).path.replace('\\', '/')] = relativeTarget
                // On Windows without symlink privileges, fall back to true so migration semantics
                // are verified deterministically while still creating real symlinks when allowed.
                runCatching {
                    Files.createSymbolicLink(linkFile.toPath(), File(relativeTarget).toPath())
                }
                true
            }

            assertTrue(first.migrated.contains("/root/.n8n"))
            assertTrue(first.migrated.contains("/root/.n8n-files"))
            assertEquals("sqlite-content", File(rootfs, "pocketdroid/data/n8n/.n8n/database.sqlite").readText())
            assertEquals("{}", File(rootfs, "Workflows/flow.json").readText())
            assertEquals("../pocketdroid/data/n8n", linkTargets["root/.n8n"])
            assertEquals("../Workflows", linkTargets["root/.n8n-files"])
            assertTrue(File(rootfs, "pocketdroid/data/n8n/binaryData").isDirectory)

            // Second run must be safe and idempotent (never overwrite data).
            val second = XdgLayout.ensureAndMigrate(rootfs) { _, _ -> true }
            assertTrue(second.migrated.isEmpty())
            assertEquals("sqlite-content", File(rootfs, "pocketdroid/data/n8n/.n8n/database.sqlite").readText())
            assertEquals("{}", File(rootfs, "Workflows/flow.json").readText())
        } finally {
            rootfs.deleteRecursively()
        }
    }

    @Test
    fun ensureAndMigrateRollsBackWhenSymlinkCreationFails() {
        val rootfs = Files.createTempDirectory("pd-xdg-rollback").toFile()
        try {
            val legacyN8n = File(rootfs, "root/.n8n/.n8n").apply { mkdirs() }
            File(legacyN8n, "database.sqlite").writeText("keep-me")

            val report = XdgLayout.ensureAndMigrate(rootfs) { _, _ -> false }
            assertFalse(report.migrated.contains("/root/.n8n"))
            assertTrue(report.warnings.any { it.contains("rolled back") })
            assertEquals("keep-me", File(rootfs, "root/.n8n/.n8n/database.sqlite").readText())
        } finally {
            rootfs.deleteRecursively()
        }
    }

    @Test
    fun ensureAndMigrateNeverOverwritesConflictingNonEmptyTargets() {
        val rootfs = Files.createTempDirectory("pd-xdg-conflict").toFile()
        try {
            File(rootfs, "root/.n8n").apply { mkdirs() }.let { File(it, "old.txt").writeText("old") }
            File(rootfs, "pocketdroid/data/n8n").apply { mkdirs() }.let { File(it, "new.txt").writeText("new") }

            val report = XdgLayout.ensureAndMigrate(rootfs)
            assertTrue(report.warnings.any { it.contains("/root/.n8n") })
            assertEquals("old", File(rootfs, "root/.n8n/old.txt").readText())
            assertEquals("new", File(rootfs, "pocketdroid/data/n8n/new.txt").readText())
        } finally {
            rootfs.deleteRecursively()
        }
    }

    @Test
    fun criticalDeletePathsProtectBothXdgAndLegacyLocations() {
        assertTrue(RootfsFileManager.isCriticalDeletePath("/Workflows"))
        assertTrue(RootfsFileManager.isCriticalDeletePath("/Configs"))
        assertTrue(RootfsFileManager.isCriticalDeletePath("/pocketdroid"))
        assertTrue(RootfsFileManager.isCriticalDeletePath("/pocketdroid/data"))
        assertTrue(RootfsFileManager.isCriticalDeletePath("/pocketdroid/data/n8n"))
        assertTrue(RootfsFileManager.isCriticalDeletePath("/pocketdroid/data/n8n/.n8n/database.sqlite"))
        assertTrue(RootfsFileManager.isCriticalDeletePath("/root/.n8n"))
        assertTrue(RootfsFileManager.isCriticalDeletePath("/root/.n8n-files"))
        assertFalse(RootfsFileManager.isCriticalDeletePath("/pocketdroid/cache/npm"))
    }

    @Test
    fun filesQuickAccessHidesSystemAndDotfilesByDefaultEvenInDeveloperMode() {
        val defaultItems = EverydayPresentation.quickAccessItems(developerMode = true, showSystemAndHidden = false)
        assertEquals(listOf("Workflows", "Logs", "Configs", "Backups"), defaultItems.map { it.label })

        val expandedItems = EverydayPresentation.quickAccessItems(developerMode = true, showSystemAndHidden = true)
        assertTrue(expandedItems.any { it.label == "System Internals" })
        assertTrue(expandedItems.any { it.label == "My Folder" })
        assertTrue(expandedItems.any { it.label == "All Files" })
    }

    @Test
    fun csvPreviewParserHandlesQuotesDelimitersAndTruncation() {
        assertTrue(CsvPreviewParser.isTabularFileName("tech_news_log.csv"))
        assertTrue(CsvPreviewParser.isTabularFileName("EVENTS.TSV"))
        assertFalse(CsvPreviewParser.isTabularFileName("config.json"))

        val csv = "time,title,note\r\n10:00,\"Hello, World\",\"He said \"\"hi\"\"\"\n10:05,Alert,OK\n"
        val parsed = CsvPreviewParser.parse(csv, "events.csv")
        assertEquals(listOf("time", "title", "note"), parsed.headers)
        assertEquals(2, parsed.rows.size)
        assertEquals("Hello, World", parsed.rows[0][1])
        assertEquals("He said \"hi\"", parsed.rows[0][2])
        assertFalse(parsed.truncated)

        val capped = CsvPreviewParser.parse("h1\nr1\nr2\nr3\n", "big.csv", maxRows = 2)
        assertEquals(2, capped.rows.size)
        assertTrue(capped.truncated)
    }

    @Test
    fun workflowsDocumentsProviderBlocksTraversalHiddenFilesAndSymlinks() {
        val tempRoot = Files.createTempDirectory("pd-workflows-provider").toFile()
        try {
            val workflows = File(tempRoot, "Workflows").apply { mkdirs() }
            val secret = File(tempRoot, "secret.txt").apply { writeText("nope") }
            val valid = File(workflows, "demo.json").apply { writeText("{}") }

            assertEquals(workflows.canonicalPath, WorkflowsDocumentsProvider.resolveWorkflowDocumentFile(workflows, "workflows").canonicalPath)
            assertEquals(valid.canonicalPath, WorkflowsDocumentsProvider.resolveWorkflowDocumentFile(workflows, "workflows/demo.json").canonicalPath)

            val blocked = listOf(
                "workflows/../secret.txt",
                "workflows/.hidden",
                "workflows/sub/.env",
                "other/demo.json",
                "../Workflows/demo.json",
            )
            for (badId in blocked) {
                val failed = runCatching {
                    WorkflowsDocumentsProvider.resolveWorkflowDocumentFile(workflows, badId)
                }.isFailure
                assertTrue("Expected block for $badId", failed)
            }

            val symlink = File(workflows, "escape.json")
            val linkCreated = runCatching {
                Files.createSymbolicLink(symlink.toPath(), secret.toPath())
                true
            }.getOrDefault(false)
            if (linkCreated) {
                val failed = runCatching {
                    WorkflowsDocumentsProvider.resolveWorkflowDocumentFile(workflows, "workflows/escape.json")
                }.isFailure
                assertTrue("Expected symlink escape blocked", failed)
            }
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun resolveExistingDirPrefersXdgOnlyWhenItContainsRealFiles() {
        val rootfs = Files.createTempDirectory("pd-xdg-resolve").toFile()
        try {
            XdgLayout.ensureDirs(rootfs)
            val legacy = File(rootfs, "root/.n8n").apply { mkdirs() }
            File(legacy, "database.sqlite").writeText("legacy-db")

            // XDG only has empty placeholder binaryData/ -> must still resolve legacy.
            val beforeMigration = XdgLayout.resolveExistingDir(
                rootfs,
                XdgLayout.N8N_DATA_GUEST_DIR,
                "/root/.n8n",
            )
            assertEquals(legacy.canonicalPath, beforeMigration.canonicalPath)

            // Once XDG holds a real file, resolve XDG.
            val xdg = File(rootfs, "pocketdroid/data/n8n/.n8n").apply { mkdirs() }
            File(xdg, "database.sqlite").writeText("xdg-db")
            val afterMigration = XdgLayout.resolveExistingDir(
                rootfs,
                XdgLayout.N8N_DATA_GUEST_DIR,
                "/root/.n8n",
            )
            assertEquals(File(rootfs, "pocketdroid/data/n8n").canonicalPath, afterMigration.canonicalPath)
        } finally {
            rootfs.deleteRecursively()
        }
    }
}
