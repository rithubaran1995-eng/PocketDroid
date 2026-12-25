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
