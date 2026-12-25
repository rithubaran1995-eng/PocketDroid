package com.example.pocketdroid

import com.example.pocketdroid.runtime.AlpineInstaller
import com.example.pocketdroid.runtime.TarGzExtractor
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

class AlpineRuntimeTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun parseSha256DigestAcceptsValidFormats() {
        val upperHash = "A".repeat(64)
        val parsed = AlpineInstaller.parseSha256Digest("$upperHash  alpine-minirootfs-3.23.8-aarch64.tar.gz\n")
        assertEquals("a".repeat(64), parsed)
        assertEquals("v3.23", AlpineInstaller.DEFAULT_ALPINE_BRANCH)
        assertEquals("3.23.8", AlpineInstaller.DEFAULT_ALPINE_VERSION)
        assertEquals(
            "https://dl-cdn.alpinelinux.org/alpine/v3.23/releases/aarch64/alpine-minirootfs-3.23.8-aarch64.tar.gz",
            AlpineInstaller.DEFAULT_ROOTFS_URL,
        )
        assertEquals(
            "3f1bd6811370264cc363bb991ff15ac67621b239ea6e25ff2eb22af3d0641473",
            AlpineInstaller.DEFAULT_ROOTFS_SHA256,
        )
        assertEquals(
            "options timeout:3 attempts:2\nnameserver 8.8.8.8\nnameserver 1.1.1.1\nnameserver 8.8.4.4\n",
            AlpineInstaller.RESOLV_CONF_CONTENT,
        )
    }

    @Test(expected = IOException::class)
    fun parseSha256DigestRejectsInvalidContent() {
        AlpineInstaller.parseSha256Digest("not-a-valid-hash")
    }

    @Test
    fun extractHandlesFilesDirsAndSymlinks() {
        val archive = tempFolder.newFile("sample.tar.gz")
        val targetDir = tempFolder.newFolder("rootfs")
        val symlinks = mutableListOf<Pair<String, String>>()
        val chmodCalls = mutableListOf<Pair<String, Int>>()

        createArchive(archive) { tar ->
            val dirEntry = TarArchiveEntry("bin/").apply { mode = 0b111_101_101 }
            tar.putArchiveEntry(dirEntry)
            tar.closeArchiveEntry()

            val fileBytes = "echo hi\n".toByteArray()
            val fileEntry = TarArchiveEntry("bin/busybox").apply {
                size = fileBytes.size.toLong()
                mode = 0b111_101_101
            }
            tar.putArchiveEntry(fileEntry)
            tar.write(fileBytes)
            tar.closeArchiveEntry()

            val symEntry = TarArchiveEntry("bin/sh", TarArchiveEntry.LF_SYMLINK).apply {
                linkName = "busybox"
            }
            tar.putArchiveEntry(symEntry)
            tar.closeArchiveEntry()
        }

        val fakeOps = object : TarGzExtractor.PosixOps {
            override fun symlink(target: String, path: String) {
                symlinks.add(target to path)
            }

            override fun hardlink(target: String, path: String) = Unit

            override fun chmod(path: String, mode: Int) {
                chmodCalls.add(path to mode)
            }
        }

        val count = TarGzExtractor.extract(archive, targetDir, posixOps = fakeOps)
        assertEquals(3, count)
        assertEquals("echo hi\n", File(targetDir, "bin/busybox").readText())
        assertEquals(1, symlinks.size)
        assertEquals("busybox", symlinks.first().first)
        assertTrue(symlinks.first().second.endsWith("bin${File.separator}sh"))
        assertTrue(chmodCalls.isNotEmpty())
    }

    @Test(expected = IOException::class)
    fun extractBlocksPathTraversal() {
        val archive = tempFolder.newFile("evil.tar.gz")
        val targetDir = tempFolder.newFolder("rootfs-safe")

        createArchive(archive) { tar ->
            val payload = "oops".toByteArray()
            val entry = TarArchiveEntry("../escape.txt").apply {
                size = payload.size.toLong()
            }
            tar.putArchiveEntry(entry)
            tar.write(payload)
            tar.closeArchiveEntry()
        }

        val noopOps = object : TarGzExtractor.PosixOps {
            override fun symlink(target: String, path: String) = Unit
            override fun hardlink(target: String, path: String) = Unit
            override fun chmod(path: String, mode: Int) = Unit
        }

        TarGzExtractor.extract(archive, targetDir, posixOps = noopOps)
    }

    @Test
    fun extractSkipsSpecialFifoAndDeviceEntries() {
        val archive = tempFolder.newFile("special.tar.gz")
        val targetDir = tempFolder.newFolder("rootfs-special")

        createArchive(archive) { tar ->
            val fifoEntry = TarArchiveEntry("dev/initctl", TarArchiveEntry.LF_FIFO)
            tar.putArchiveEntry(fifoEntry)
            tar.closeArchiveEntry()

            val charEntry = TarArchiveEntry("dev/null", TarArchiveEntry.LF_CHR)
            tar.putArchiveEntry(charEntry)
            tar.closeArchiveEntry()

            val fileBytes = "ok".toByteArray()
            val fileEntry = TarArchiveEntry("etc/release").apply {
                size = fileBytes.size.toLong()
            }
            tar.putArchiveEntry(fileEntry)
            tar.write(fileBytes)
            tar.closeArchiveEntry()
        }

        val noopOps = object : TarGzExtractor.PosixOps {
            override fun symlink(target: String, path: String) = Unit
            override fun hardlink(target: String, path: String) = Unit
            override fun chmod(path: String, mode: Int) = Unit
        }

        val count = TarGzExtractor.extract(archive, targetDir, posixOps = noopOps)
        assertEquals(1, count)
        assertEquals("ok", File(targetDir, "etc/release").readText())
        assertTrue(!File(targetDir, "dev/initctl").exists())
        assertTrue(!File(targetDir, "dev/null").exists())
    }

    @Test
    fun extractFallsBackToCopyWhenHardlinkThrowsEacces() {
        val archive = tempFolder.newFile("hardlink-eacces.tar.gz")
        val targetDir = tempFolder.newFolder("rootfs-hardlink")
        val hardlinkAttempts = mutableListOf<Pair<String, String>>()
        val chmodCalls = mutableListOf<Pair<String, Int>>()

        createArchive(archive) { tar ->
            // Deferred hardlink (appears before target file)
            val deferredLink = TarArchiveEntry("usr/bin/tool-deferred", TarArchiveEntry.LF_LINK).apply {
                linkName = "usr/bin/tool"
            }
            tar.putArchiveEntry(deferredLink)
            tar.closeArchiveEntry()

            val payload = "#!/bin/sh\necho ok\n".toByteArray()
            val fileEntry = TarArchiveEntry("usr/bin/tool").apply {
                size = payload.size.toLong()
                mode = 0b111_101_101
            }
            tar.putArchiveEntry(fileEntry)
            tar.write(payload)
            tar.closeArchiveEntry()

            // Inline hardlink (appears after target file)
            val inlineLink = TarArchiveEntry("usr/bin/tool-inline", TarArchiveEntry.LF_LINK).apply {
                linkName = "usr/bin/tool"
            }
            tar.putArchiveEntry(inlineLink)
            tar.closeArchiveEntry()
        }

        val eaccesOps = object : TarGzExtractor.PosixOps {
            override fun symlink(target: String, path: String) = Unit
            override fun hardlink(target: String, path: String) {
                hardlinkAttempts.add(target to path)
                throw IOException("link failed: EACCES (Permission denied)")
            }
            override fun chmod(path: String, mode: Int) {
                chmodCalls.add(path to mode)
            }
            override fun statMode(path: String): Int = 0b111_101_101
        }

        val count = TarGzExtractor.extract(archive, targetDir, posixOps = eaccesOps)
        assertEquals(3, count)
        // Hardlink syscall should stop retrying after the first EACCES failure.
        assertEquals(1, hardlinkAttempts.size)
        assertEquals("#!/bin/sh\necho ok\n", File(targetDir, "usr/bin/tool-inline").readText())
        assertEquals("#!/bin/sh\necho ok\n", File(targetDir, "usr/bin/tool-deferred").readText())
        assertTrue(chmodCalls.any { it.first.endsWith("tool-inline") && it.second == 0b111_101_101 })
        assertTrue(chmodCalls.any { it.first.endsWith("tool-deferred") && it.second == 0b111_101_101 })
    }

    @Test
    fun tarGzExtractorEnforcesEntryCountSizeAndPathLengthGuards() {
        val archive = tempFolder.newFile("bomb.tar.gz")
        val targetDir = tempFolder.newFolder("extract-limits")
        val noopOps = object : TarGzExtractor.PosixOps {
            override fun symlink(target: String, path: String) = Unit
            override fun hardlink(target: String, path: String) = Unit
            override fun chmod(path: String, mode: Int) = Unit
        }
        createArchive(archive) { tar ->
            repeat(3) { i ->
                val data = "0123456789".toByteArray(Charsets.UTF_8)
                val entry = TarArchiveEntry("dir/file-$i.txt").apply { size = data.size.toLong() }
                tar.putArchiveEntry(entry)
                tar.write(data)
                tar.closeArchiveEntry()
            }
        }

        // maxEntries exceeded
        val entryErr = runCatching {
            TarGzExtractor.extract(
                archiveFile = archive,
                targetDir = targetDir,
                posixOps = noopOps,
                maxEntries = 2,
                availableBytesProvider = { null },
            )
        }.exceptionOrNull()
        assertTrue(entryErr?.message?.contains("maximum allowed entry count") == true)

        // maxTotalBytes exceeded
        val sizeErr = runCatching {
            TarGzExtractor.extract(
                archiveFile = archive,
                targetDir = targetDir,
                posixOps = noopOps,
                maxTotalBytes = 15L,
                availableBytesProvider = { null },
            )
        }.exceptionOrNull()
        assertTrue(sizeErr?.message?.contains("maximum allowed extracted size") == true)

        // maxEntryPathLength exceeded
        val longNameArchive = tempFolder.newFile("longpath.tar.gz")
        createArchive(longNameArchive) { tar ->
            val longPath = "a/".repeat(600) + "file.txt"
            val entry = TarArchiveEntry(longPath).apply { size = 1L }
            tar.putArchiveEntry(entry)
            tar.write(byteArrayOf('x'.code.toByte()))
            tar.closeArchiveEntry()
        }
        val pathErr = runCatching {
            TarGzExtractor.extract(
                archiveFile = longNameArchive,
                targetDir = targetDir,
                posixOps = noopOps,
                maxEntryPathLength = 1024,
                availableBytesProvider = { null },
            )
        }.exceptionOrNull()
        assertTrue(pathErr?.message?.contains("exceeds 1024 characters") == true)
    }

    @Test
    fun tarGzExtractorRejectsLowFreeSpaceAndHardlinkCopyBombs() {
        val archive = tempFolder.newFile("low-space.tar.gz")
        val targetDir = tempFolder.newFolder("extract-low-space")
        val noopOps = object : TarGzExtractor.PosixOps {
            override fun symlink(target: String, path: String) = Unit
            override fun hardlink(target: String, path: String) = Unit
            override fun chmod(path: String, mode: Int) = Unit
        }
        createArchive(archive) { tar ->
            val data = "hello".toByteArray(Charsets.UTF_8)
            val entry = TarArchiveEntry("file.txt").apply { size = data.size.toLong() }
            tar.putArchiveEntry(entry)
            tar.write(data)
            tar.closeArchiveEntry()
        }

        // (a) Low free space fails fast before extracting any entry.
        val lowSpaceErr = runCatching {
            TarGzExtractor.extract(
                archiveFile = archive,
                targetDir = targetDir,
                posixOps = noopOps,
                availableBytesProvider = { 64L * 1024L * 1024L },
            )
        }.exceptionOrNull()
        assertTrue(lowSpaceErr?.message?.contains("Not enough free storage") == true)
        assertTrue(targetDir.listFiles().isNullOrEmpty())

        // (b) Hardlink EACCES fallback copy accumulates into totalBytesWritten and triggers maxTotalBytes.
        val hardlinkBomb = tempFolder.newFile("hardlink-bomb.tar.gz")
        val hardlinkTarget = tempFolder.newFolder("extract-hardlink-bomb")
        createArchive(hardlinkBomb) { tar ->
            val data = "0123456789".toByteArray(Charsets.UTF_8) // 10 bytes
            val fileEntry = TarArchiveEntry("base.txt").apply { size = data.size.toLong() }
            tar.putArchiveEntry(fileEntry)
            tar.write(data)
            tar.closeArchiveEntry()

            val linkEntry = TarArchiveEntry("copy-via-eacces.txt", TarArchiveEntry.LF_LINK).apply {
                linkName = "base.txt"
            }
            tar.putArchiveEntry(linkEntry)
            tar.closeArchiveEntry()
        }
        val eaccesOps = object : TarGzExtractor.PosixOps {
            override fun symlink(target: String, path: String) = Unit
            override fun hardlink(target: String, path: String) {
                throw IOException("link failed: EACCES (Permission denied)")
            }
            override fun chmod(path: String, mode: Int) = Unit
        }
        val bombErr = runCatching {
            TarGzExtractor.extract(
                archiveFile = hardlinkBomb,
                targetDir = hardlinkTarget,
                posixOps = eaccesOps,
                maxTotalBytes = 15L, // base.txt = 10B fits, copy = +10B (20B > 15B) must fail
                availableBytesProvider = { null },
            )
        }.exceptionOrNull()
        assertTrue(bombErr?.message?.contains("maximum allowed extracted size") == true)
    }

    private fun createArchive(file: File, populate: (TarArchiveOutputStream) -> Unit) {
        FileOutputStream(file).use { out ->
            GzipCompressorOutputStream(out).use { gzip ->
                TarArchiveOutputStream(gzip).use { tar ->
                    tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
                    populate(tar)
                }
            }
        }
    }
}
