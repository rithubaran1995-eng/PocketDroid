package com.example.pocketdroid.runtime

import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files

object TarGzArchiver {

    fun archiveDirectory(sourceDir: File, outputFile: File): Int {
        if (!sourceDir.exists() || !sourceDir.isDirectory) {
            throw IOException("Source directory does not exist: ${sourceDir.absolutePath}")
        }
        val parentDir = outputFile.parentFile
        if (parentDir != null && !parentDir.exists() && !parentDir.mkdirs()) {
            throw IOException("Failed to create backup directory: ${parentDir.absolutePath}")
        }

        val tempFile = File(parentDir ?: sourceDir.parentFile, "${outputFile.name}.tmp")
        var entryCount = 0
        try {
            FileOutputStream(tempFile).use { fos ->
                BufferedOutputStream(fos).use { bos ->
                    GzipCompressorOutputStream(bos).use { gzip ->
                        TarArchiveOutputStream(gzip).use { tar ->
                            tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
                            tar.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX)
                            entryCount = writeTree(sourceDir, sourceDir, tar)
                        }
                    }
                }
            }
            if (outputFile.exists()) outputFile.delete()
            if (!tempFile.renameTo(outputFile)) {
                tempFile.copyTo(outputFile, overwrite = true)
                tempFile.delete()
            }
            return entryCount
        } catch (e: Exception) {
            if (tempFile.exists()) tempFile.delete()
            throw e
        }
    }

    private fun writeTree(rootDir: File, current: File, tar: TarArchiveOutputStream): Int {
        val children = current.listFiles()?.sortedBy { it.name } ?: return 0
        var count = 0
        for (child in children) {
            val relativePath = rootDir.toPath().relativize(child.toPath())
                .toString()
                .replace(File.separatorChar, '/')
            val path = child.toPath()
            when {
                Files.isSymbolicLink(path) -> {
                    val linkTarget = Files.readSymbolicLink(path).toString()
                    val entry = TarArchiveEntry(relativePath, TarArchiveEntry.LF_SYMLINK).apply {
                        linkName = linkTarget
                    }
                    tar.putArchiveEntry(entry)
                    tar.closeArchiveEntry()
                    count += 1
                }
                child.isDirectory -> {
                    val dirEntry = TarArchiveEntry("$relativePath/")
                    tar.putArchiveEntry(dirEntry)
                    tar.closeArchiveEntry()
                    count += 1
                    count += writeTree(rootDir, child, tar)
                }
                child.isFile -> {
                    val fileEntry = TarArchiveEntry(child, relativePath)
                    tar.putArchiveEntry(fileEntry)
                    FileInputStream(child).use { input ->
                        input.copyTo(tar)
                    }
                    tar.closeArchiveEntry()
                    count += 1
                }
            }
        }
        return count
    }
}
