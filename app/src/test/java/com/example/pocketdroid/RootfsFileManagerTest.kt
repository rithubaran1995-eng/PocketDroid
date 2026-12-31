package com.example.pocketdroid

import com.example.pocketdroid.runtime.LargeOrBinaryFileException
import com.example.pocketdroid.runtime.LinkProbe
import com.example.pocketdroid.runtime.RootfsFileManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

class RootfsFileManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun resolveSafeBlocksTraversalAndMapsAlpinePaths() {
        val rootfs = tempFolder.newFolder("alpine-rootfs")
        val n8nDir = File(rootfs, "root/.n8n").apply { mkdirs() }
        val manager = RootfsFileManager(rootfs)

        assertEquals("/", manager.toAlpinePath(rootfs))
        assertEquals("/root/.n8n", manager.toAlpinePath(n8nDir))
        assertEquals("/root", manager.parentAlpinePath("/root/.n8n"))
        assertEquals("/", manager.parentAlpinePath("/root"))
        assertEquals("/", manager.parentAlpinePath("/"))

        assertEquals(n8nDir.canonicalFile, manager.resolveSafe("/root/.n8n"))
        assertEquals(n8nDir.canonicalFile, manager.resolveSafe("root//.n8n/"))

        val traversalFailure = runCatching { manager.resolveSafe("/root/../../etc/passwd") }
        assertTrue(traversalFailure.isFailure)
        assertTrue(traversalFailure.exceptionOrNull() is SecurityException)

        val outsideFile = tempFolder.newFile("secret.txt")
        val outsideMapFailure = runCatching { manager.toAlpinePath(outsideFile) }
        assertTrue(outsideMapFailure.isFailure)
        assertTrue(outsideMapFailure.exceptionOrNull() is SecurityException)
    }

    @Test
    fun listDirectorySortsDirectoriesFirstAndFiltersHidden() {
        val rootfs = tempFolder.newFolder("rootfs-sort")
        val home = File(rootfs, "root").apply { mkdirs() }
        File(home, "zeta.txt").writeText("z")
        File(home, "Alpha.txt").writeText("a")
        File(home, ".hidden").writeText("h")
        File(home, "beta-dir").mkdir()
        File(home, ".n8n").mkdir()

        val manager = RootfsFileManager(rootfs)
        val withHidden = manager.listDirectory("/root", showHidden = true).getOrThrow()
        assertEquals(
            listOf(".n8n", "beta-dir", ".hidden", "Alpha.txt", "zeta.txt"),
            withHidden.map { it.name },
        )

        val withoutHidden = manager.listDirectory("/root", showHidden = false).getOrThrow()
        assertEquals(
            listOf("beta-dir", "Alpha.txt", "zeta.txt"),
            withoutHidden.map { it.name },
        )
    }

    @Test
    fun createRenameAndDeleteWorkSafelyInsideJail() {
        val rootfs = tempFolder.newFolder("rootfs-crud")
        val manager = RootfsFileManager(rootfs)

        val createdDir = manager.createDirectory("/", "work").getOrThrow()
        assertEquals("/work", createdDir)

        val createdFile = manager.createFile("/work", "notes.txt").getOrThrow()
        assertEquals("/work/notes.txt", createdFile)
        manager.writeTextFile(createdFile, "hello alpine").getOrThrow()
        assertEquals("hello alpine", manager.readTextFile(createdFile).getOrThrow())

        val renamed = manager.rename(createdFile, "notes-2.txt").getOrThrow()
        assertEquals("/work/notes-2.txt", renamed)
        assertEquals("hello alpine", manager.readTextFile(renamed).getOrThrow())

        assertTrue(manager.delete("/").isFailure)
        manager.delete("/work").getOrThrow()
        assertFalse(File(rootfs, "work").exists())
    }

    @Test
    fun deleteUnlinksSymlinkWithoutFollowingTarget() {
        val rootfs = tempFolder.newFolder("rootfs-symlink")
        val realDir = File(rootfs, "real").apply { mkdirs() }
        val sentinelFile = File(realDir, "keep-me.txt").apply { writeText("important") }
        val fakeLink = File(rootfs, "link-to-real").apply { writeText("link-placeholder") }

        val fakeProbe = object : LinkProbe {
            override fun readLinkTarget(file: File): String? {
                return if (file.canonicalPath == fakeLink.canonicalPath) "/real" else null
            }
        }
        val manager = RootfsFileManager(rootfs, linkProbe = fakeProbe)

        val entries = manager.listDirectory("/").getOrThrow()
        val linkEntry = entries.first { it.name == "link-to-real" }
        assertTrue(linkEntry.isSymlink)
        assertFalse(linkEntry.isDirectory)
        assertEquals("/real", linkEntry.symlinkTarget)

        manager.delete("/link-to-real").getOrThrow()
        assertFalse(fakeLink.exists())
        assertTrue(sentinelFile.exists())
    }

    @Test
    fun readTextFileRejectsBinaryAndOversizedFiles() {
        val rootfs = tempFolder.newFolder("rootfs-limits")
        val manager = RootfsFileManager(rootfs)

        val binaryFile = File(rootfs, "bin.dat")
        binaryFile.writeBytes(byteArrayOf(0x41, 0x00, 0x42))
        val binaryResult = manager.readTextFile("/bin.dat")
        assertTrue(binaryResult.isFailure)
        val binaryError = binaryResult.exceptionOrNull() as LargeOrBinaryFileException
        assertTrue(binaryError.isBinary)

        val hugeFile = File(rootfs, "huge.txt")
        hugeFile.writeBytes(ByteArray(RootfsFileManager.MAX_TEXT_FILE_BYTES.toInt() + 1) { 'x'.code.toByte() })
        val hugeResult = manager.readTextFile("/huge.txt")
        assertTrue(hugeResult.isFailure)
        val hugeError = hugeResult.exceptionOrNull() as LargeOrBinaryFileException
        assertFalse(hugeError.isBinary)
    }

    @Test
    fun importAndExportRoundTripBytes() {
        val rootfs = tempFolder.newFolder("rootfs-io")
        val manager = RootfsFileManager(rootfs)
        val payload = "line1\nline2\n".toByteArray(Charsets.UTF_8)

        val importedPath = manager.importFromStream("/", "config.env", ByteArrayInputStream(payload)).getOrThrow()
        assertEquals("/config.env", importedPath)

        val output = ByteArrayOutputStream()
        manager.exportToStream(importedPath, output).getOrThrow()
        assertEquals(String(payload, Charsets.UTF_8), String(output.toByteArray(), Charsets.UTF_8))
    }

    @Test
    fun writeTextFilePreservesExecutableBitAndQuickJumpIncludesN8nFiles() {
        assertTrue(RootfsFileManager.QUICK_JUMP_PATHS.contains("/root/.n8n-files"))
        assertFalse(RootfsFileManager.QUICK_JUMP_PATHS.contains("/root/backups"))

        val rootfs = tempFolder.newFolder("rootfs-exec")
        val manager = RootfsFileManager(rootfs)
        val scriptPath = manager.createFile("/", "n8n-ctl.sh").getOrThrow()
        val scriptFile = manager.resolveSafe(scriptPath)
        scriptFile.writeText("#!/bin/sh\necho v1\n")
        assertTrue(scriptFile.setExecutable(true, false))
        assertTrue(scriptFile.canExecute())

        // Re-write via writeTextFile and verify +x stays set.
        manager.writeTextFile(scriptPath, "#!/bin/sh\necho v2\n").getOrThrow()
        assertEquals("#!/bin/sh\necho v2\n", manager.readTextFile(scriptPath).getOrThrow())
        assertTrue(scriptFile.canExecute())

        // Verify POSIX owner-execute mode stays intact on POSIX filesystems.
        val posixPerms = runCatching {
            java.nio.file.Files.getPosixFilePermissions(scriptFile.toPath())
        }.getOrNull()
        if (posixPerms != null) {
            assertTrue(posixPerms.contains(java.nio.file.attribute.PosixFilePermission.OWNER_EXECUTE))
        }

        // Verify applyPreservedPermissions handles non-POSIX fallback path cleanly.
        val fallbackFile = tempFolder.newFile("script-fallback.sh")
        manager.applyPreservedPermissions(
            file = fallbackFile,
            posixPermissions = null,
            wasExecutable = true,
        )
        assertTrue(fallbackFile.canExecute())
    }

    @Test
    fun exportDirectoryAsZipPreservesTreeAndSkipsSymlinks() {
        val rootfs = tempFolder.newFolder("rootfs-zip")
        val workflowDir = File(rootfs, "root/.n8n-files").apply { mkdirs() }
        val reportsDir = File(workflowDir, "reports").apply { mkdirs() }
        File(workflowDir, "notes.txt").writeText("hello")
        File(reportsDir, "data.csv").writeText("a,b\n1,2\n")
        val linkFile = File(workflowDir, "escape-link")
        linkFile.writeText("placeholder")

        val fakeProbe = object : LinkProbe {
            override fun readLinkTarget(file: File): String? {
                return if (file.name == "escape-link") "/etc/passwd" else null
            }
        }
        val manager = RootfsFileManager(rootfs, linkProbe = fakeProbe)
        val out = ByteArrayOutputStream()
        val count = manager.exportDirectoryAsZip("/root/.n8n-files", out).getOrThrow()
        assertEquals(2, count)

        val entries = mutableMapOf<String, String>()
        java.util.zip.ZipInputStream(ByteArrayInputStream(out.toByteArray())).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                entries[entry.name] = String(zip.readBytes(), Charsets.UTF_8)
                zip.closeEntry()
            }
        }
        assertEquals("hello", entries[".n8n-files/notes.txt"])
        assertEquals("a,b\n1,2\n", entries[".n8n-files/reports/data.csv"])
        assertFalse(entries.keys.any { it.contains("escape-link") })
    }

    @Test
    fun activeN8nDatabaseWriteGuardBlocksWritesOnlyWhileRunning() {
        val rootfs = tempFolder.newFolder("rootfs-guard")
        val n8nDir = File(rootfs, "root/.n8n/.n8n").apply { mkdirs() }
        File(n8nDir, "database.sqlite").writeText("db")
        File(n8nDir, "database.sqlite-wal").writeText("wal")
        File(n8nDir, "config").writeText("{}")

        var n8nRunning = true
        val manager = RootfsFileManager(rootfs, isN8nRunning = { n8nRunning })

        val writeBlocked = manager.writeTextFile("/root/.n8n/.n8n/config", "{\"a\":1}")
        assertTrue(writeBlocked.isFailure)
        assertTrue(writeBlocked.exceptionOrNull()?.message?.contains("Stop n8n") == true)

        assertTrue(manager.delete("/root/.n8n/.n8n/database.sqlite").isFailure)
        assertTrue(manager.rename("/root/.n8n/.n8n/database.sqlite-wal", "bak").isFailure)
        assertTrue(
            manager.importFromStream(
                "/root/.n8n/.n8n",
                "database.sqlite",
                ByteArrayInputStream("new".toByteArray()),
            ).isFailure
        )

        // Once n8n stops, modifications are permitted again.
        n8nRunning = false
        assertTrue(manager.writeTextFile("/root/.n8n/.n8n/config", "{\"ok\":true}").isSuccess)
    }

    @Test
    fun isCriticalDeletePathProtectsRootAndN8nDataWhileAllowingNormalFiles() {
        assertTrue(RootfsFileManager.isCriticalDeletePath("/root"))
        assertTrue(RootfsFileManager.isCriticalDeletePath("/root/"))
        assertTrue(RootfsFileManager.isCriticalDeletePath("/root/.n8n"))
        assertTrue(RootfsFileManager.isCriticalDeletePath("/root/.n8n-files"))
        assertTrue(RootfsFileManager.isCriticalDeletePath("/root/.n8n/.n8n"))
        assertTrue(RootfsFileManager.isCriticalDeletePath("/root/.n8n/.n8n/config"))
        assertTrue(RootfsFileManager.isCriticalDeletePath("/root/.n8n/.n8n/database.sqlite"))
        assertTrue(RootfsFileManager.isCriticalDeletePath("/root/.n8n/.n8n/database.sqlite-wal"))
        assertTrue(RootfsFileManager.isCriticalDeletePath("/root/.n8n/.n8n/database.sqlite-shm"))

        assertFalse(RootfsFileManager.isCriticalDeletePath("/root/.n8n-files/report.csv"))
        assertFalse(RootfsFileManager.isCriticalDeletePath("/tmp/scratch.txt"))
        assertFalse(RootfsFileManager.isCriticalDeletePath("/root/notes.md"))
    }

    @Test
    fun activeN8nGuardBlocksDeletingRootAndEnforcesImportBounds() {
        val rootfs = tempFolder.newFolder("rootfs-root-guard")
        val n8nDir = File(rootfs, "root/.n8n/.n8n").apply { mkdirs() }
        File(n8nDir, "database.sqlite").writeText("db")
        File(n8nDir, "config").writeText("{}")

        var n8nRunning = true
        val manager = RootfsFileManager(rootfs, isN8nRunning = { n8nRunning })

        // Deleting /root while n8n is running must be blocked.
        val rootDelete = manager.delete("/root")
        assertTrue(rootDelete.isFailure)
        assertTrue(rootDelete.exceptionOrNull()?.message?.contains("Stop n8n") == true)
        assertTrue(File(rootfs, "root/.n8n/.n8n/database.sqlite").exists())

        // importFromStream enforces maxBytes and low free space reserve.
        val oversized = ByteArrayInputStream(ByteArray(32) { 1 })
        val capFailure = manager.importFromStream(
            parentAlpinePath = "/root",
            fileName = "too-big.bin",
            input = oversized,
            maxBytes = 10L,
            availableBytesProvider = { null },
        )
        assertTrue(capFailure.isFailure)
        assertTrue(capFailure.exceptionOrNull()?.message?.contains("maximum allowed size") == true)
        assertFalse(File(rootfs, "root/too-big.bin").exists())

        val lowSpaceFailure = manager.importFromStream(
            parentAlpinePath = "/root",
            fileName = "no-space.bin",
            input = ByteArrayInputStream(byteArrayOf(1, 2, 3)),
            availableBytesProvider = { 64L * 1024L * 1024L },
        )
        assertTrue(lowSpaceFailure.isFailure)
        assertTrue(lowSpaceFailure.exceptionOrNull()?.message?.contains("Not enough free storage") == true)

        // When symlink exists pointing at live n8n config, writeTextFile checks canonical target.
        val linkPath = File(rootfs, "tmp/config-link").apply { parentFile?.mkdirs() }
        val symlinkCreated = runCatching {
            java.nio.file.Files.createSymbolicLink(
                linkPath.toPath(),
                File(n8nDir, "config").toPath(),
            )
            true
        }.getOrDefault(false)
        if (symlinkCreated) {
            val viaSymlink = manager.writeTextFile("/tmp/config-link", "{\"hack\":true}")
            assertTrue(viaSymlink.isFailure)
            assertTrue(viaSymlink.exceptionOrNull()?.message?.contains("Stop n8n") == true)
        }

        // Once stopped, /root deletion is allowed (unit test temp folder only).
        n8nRunning = false
        assertTrue(manager.delete("/root").isSuccess)
    }

    @Test
    fun clearRegularFilesNoFollowDeletesNestedFilesAndSkipsSymlinks() {
        val tempRoot = java.nio.file.Files.createTempDirectory("pd-bincache-test").toFile()
        try {
            val missingDir = File(tempRoot, "does-not-exist")
            assertEquals(0L, com.example.pocketdroid.data.RuntimeRepository.clearRegularFilesNoFollow(missingDir))

            val binaryDir = File(tempRoot, "binaryData").apply { mkdirs() }
            val nestedDir = File(binaryDir, "workflows/1/executions/9").apply { mkdirs() }
            val f1 = File(binaryDir, "top.bin").apply { writeBytes(ByteArray(120) { 1 }) }
            val f2 = File(nestedDir, "nested.bin").apply { writeBytes(ByteArray(380) { 2 }) }
            val outsideTarget = File(tempRoot, "keep.txt").apply { writeText("do-not-delete") }

            val symlink = File(binaryDir, "outside-link.txt")
            val symlinkCreated = runCatching {
                java.nio.file.Files.createSymbolicLink(symlink.toPath(), outsideTarget.toPath())
                true
            }.getOrDefault(false)

            val freed = com.example.pocketdroid.data.RuntimeRepository.clearRegularFilesNoFollow(binaryDir)
            assertEquals(500L, freed)
            assertFalse(f1.exists())
            assertFalse(f2.exists())
            assertTrue(binaryDir.isDirectory)
            assertFalse(nestedDir.exists())
            assertTrue(outsideTarget.exists())
            if (symlinkCreated) {
                assertTrue(java.nio.file.Files.isSymbolicLink(symlink.toPath()))
            }
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun measureDirectoryAndFileBytesNoFollowCountsNestedFilesAndSkipsSymlinks() {
        val tempRoot = java.nio.file.Files.createTempDirectory("pd-storage-measure-test").toFile()
        try {
            val missingDir = File(tempRoot, "missing-dir")
            val missingFile = File(tempRoot, "missing.bin")
            assertEquals(0L, com.example.pocketdroid.data.RuntimeRepository.measureDirectoryBytesNoFollow(missingDir))
            assertEquals(0L, com.example.pocketdroid.data.RuntimeRepository.measureRegularFileBytesNoFollow(missingFile))

            val targetDir = File(tempRoot, "cache").apply { mkdirs() }
            val subDir = File(targetDir, "nested/deeper").apply { mkdirs() }
            val topFile = File(targetDir, "a.bin").apply { writeBytes(ByteArray(256) { 1 }) }
            File(subDir, "b.bin").writeBytes(ByteArray(744) { 2 })
            val outsideFile = File(tempRoot, "outside.bin").apply { writeBytes(ByteArray(2048) { 3 }) }
            val symlink = File(targetDir, "outside-link.bin")
            val symlinkCreated = runCatching {
                java.nio.file.Files.createSymbolicLink(symlink.toPath(), outsideFile.toPath())
                true
            }.getOrDefault(false)

            assertEquals(256L, com.example.pocketdroid.data.RuntimeRepository.measureRegularFileBytesNoFollow(topFile))
            if (symlinkCreated) {
                assertEquals(0L, com.example.pocketdroid.data.RuntimeRepository.measureRegularFileBytesNoFollow(symlink))
            }
            assertEquals(1000L, com.example.pocketdroid.data.RuntimeRepository.measureDirectoryBytesNoFollow(targetDir))
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}
