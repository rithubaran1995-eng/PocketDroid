package com.example.pocketdroid.runtime

import android.system.Os
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission

object TarGzArchiver {

    data class ArchiveRoot(
        val sourceDir: File,
        val rootPrefix: String,
        val excludeDirNames: Set<String> = emptySet(),
    )

    fun archiveDirectory(
        sourceDir: File,
        outputFile: File,
        excludeDirNames: Set<String> = emptySet(),
        rootPrefix: String = "",
        extraEntries: Map<String, ByteArray> = emptyMap(),
    ): Int {
        if (!sourceDir.exists() || !sourceDir.isDirectory) {
            throw IOException("Source directory does not exist: ${sourceDir.absolutePath}")
        }
        return archiveDirectories(
            roots = listOf(ArchiveRoot(sourceDir, rootPrefix, excludeDirNames)),
            outputFile = outputFile,
            extraEntries = extraEntries,
        )
    }

    fun archiveDirectories(
        roots: List<ArchiveRoot>,
        outputFile: File,
        extraEntries: Map<String, ByteArray> = emptyMap(),
    ): Int {
        val validRoots = roots.filter { it.sourceDir.exists() && it.sourceDir.isDirectory }
        if (validRoots.isEmpty() && extraEntries.isEmpty()) {
            throw IOException("No valid directories or entries to archive.")
        }
        val parentDir = outputFile.parentFile
        if (parentDir != null && !parentDir.exists() && !parentDir.mkdirs()) {
            throw IOException("Failed to create backup directory: ${parentDir.absolutePath}")
        }

        val workDir = parentDir
            ?: validRoots.firstOrNull()?.sourceDir?.parentFile
            ?: throw IOException("No writable parent directory for backup")
        val tempFile = File(workDir, "${outputFile.name}.tmp")
        val entrySnapshot = File(workDir, "${outputFile.name}.entry.tmp")
        var entryCount = 0
        try {
            FileOutputStream(tempFile).use { fos ->
                BufferedOutputStream(fos).use { bos ->
                    GzipCompressorOutputStream(bos).use { gzip ->
                        TarArchiveOutputStream(gzip).use { tar ->
                            tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
                            tar.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX)

                            for ((name, bytes) in extraEntries.entries.sortedBy { it.key }) {
                                val normalizedName = name.trim().removePrefix("./").replace('\\', '/')
                                val extraEntry = TarArchiveEntry(normalizedName).apply {
                                    size = bytes.size.toLong()
                                    mode = REGULAR_FILE_MODE
                                    modTime = java.util.Date()
                                }
                                tar.putArchiveEntry(extraEntry)
                                tar.write(bytes)
                                tar.closeArchiveEntry()
                                entryCount += 1
                            }

                            for (root in validRoots) {
                                val cleanPrefix = root.rootPrefix.trim().trim('/').replace('\\', '/')
                                if (cleanPrefix.isNotEmpty()) {
                                    val prefixDirEntry = TarArchiveEntry("$cleanPrefix/").apply {
                                        mode = DIR_MODE
                                        modTime = java.util.Date(root.sourceDir.lastModified().coerceAtLeast(0L))
                                    }
                                    tar.putArchiveEntry(prefixDirEntry)
                                    tar.closeArchiveEntry()
                                    entryCount += 1
                                }

                                entryCount += writeTree(
                                    rootDir = root.sourceDir,
                                    current = root.sourceDir,
                                    tar = tar,
                                    entrySnapshot = entrySnapshot,
                                    excludeDirNames = root.excludeDirNames,
                                    rootPrefix = cleanPrefix,
                                )
                            }
                        }
                    }
                }
            }
            if (outputFile.exists() && !outputFile.delete()) {
                throw IOException("Failed to replace existing backup: ${outputFile.absolutePath}")
            }
            if (!tempFile.renameTo(outputFile)) {
                tempFile.copyTo(outputFile, overwrite = true)
                tempFile.delete()
            }
            return entryCount
        } catch (e: Exception) {
            if (tempFile.exists()) tempFile.delete()
            throw e
        } finally {
            if (entrySnapshot.exists()) entrySnapshot.delete()
        }
    }

    private fun writeTree(
        rootDir: File,
        current: File,
        tar: TarArchiveOutputStream,
        entrySnapshot: File,
        excludeDirNames: Set<String>,
        rootPrefix: String,
    ): Int {
        val children = current.listFiles()?.sortedBy { it.name } ?: return 0
        var count = 0
        for (child in children) {
            val rawRelative = rootDir.toPath().relativize(child.toPath())
                .toString()
                .replace(File.separatorChar, '/')
            val relativePath = if (rootPrefix.isEmpty()) rawRelative else "$rootPrefix/$rawRelative"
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
                    if (child.name in excludeDirNames) {
                        continue
                    }
                    val dirEntry = TarArchiveEntry("$relativePath/").apply {
                        mode = readPosixMode(child, isDirectory = true)
                        modTime = java.util.Date(child.lastModified().coerceAtLeast(0L))
                    }
                    tar.putArchiveEntry(dirEntry)
                    tar.closeArchiveEntry()
                    count += 1
                    count += writeTree(
                        rootDir = rootDir,
                        current = child,
                        tar = tar,
                        entrySnapshot = entrySnapshot,
                        excludeDirNames = excludeDirNames,
                        rootPrefix = rootPrefix,
                    )
                }
                child.isFile -> {
                    val snapshotSize = snapshotFile(child, entrySnapshot)
                    val fileEntry = TarArchiveEntry(relativePath).apply {
                        size = snapshotSize
                        mode = readPosixMode(child, isDirectory = false)
                        modTime = java.util.Date(child.lastModified().coerceAtLeast(0L))
                    }
                    tar.putArchiveEntry(fileEntry)
                    FileInputStream(entrySnapshot).use { input ->
                        input.copyTo(tar)
                    }
                    tar.closeArchiveEntry()
                    count += 1
                }
            }
        }
        return count
    }

    private fun snapshotFile(source: File, destination: File): Long {
        var bytesCopied = 0L
        FileInputStream(source).use { input ->
            FileOutputStream(destination, false).use { output ->
                bytesCopied = input.copyTo(output)
            }
        }
        return bytesCopied
    }

    private fun readPosixMode(file: File, isDirectory: Boolean): Int {
        val typeBit = if (isDirectory) DIR_TYPE_BIT else FILE_TYPE_BIT
        val lstatPerm = runCatching {
            Os.lstat(file.absolutePath).st_mode and PERM_MASK
        }.getOrNull()
        if (lstatPerm != null && lstatPerm > 0) {
            return typeBit or lstatPerm
        }
        val nioPerm = runCatching {
            var bits = 0
            val perms = Files.getPosixFilePermissions(file.toPath())
            if (PosixFilePermission.OWNER_READ in perms) bits = bits or 0b100_000_000
            if (PosixFilePermission.OWNER_WRITE in perms) bits = bits or 0b010_000_000
            if (PosixFilePermission.OWNER_EXECUTE in perms) bits = bits or 0b001_000_000
            if (PosixFilePermission.GROUP_READ in perms) bits = bits or 0b000_100_000
            if (PosixFilePermission.GROUP_WRITE in perms) bits = bits or 0b000_010_000
            if (PosixFilePermission.GROUP_EXECUTE in perms) bits = bits or 0b000_001_000
            if (PosixFilePermission.OTHERS_READ in perms) bits = bits or 0b000_000_100
            if (PosixFilePermission.OTHERS_WRITE in perms) bits = bits or 0b000_000_010
            if (PosixFilePermission.OTHERS_EXECUTE in perms) bits = bits or 0b000_000_001
            bits
        }.getOrNull()
        if (nioPerm != null && nioPerm > 0) {
            return typeBit or nioPerm
        }
        return when {
            isDirectory -> DIR_MODE
            file.canExecute() -> EXEC_FILE_MODE
            else -> REGULAR_FILE_MODE
        }
    }

    private const val PERM_MASK = 0x1FF // 0777
    private const val DIR_TYPE_BIT = 0x4000
    private const val FILE_TYPE_BIT = 0x8000
    private const val DIR_MODE = 0x41ED // 040755
    private const val REGULAR_FILE_MODE = 0x81A4 // 0100644
    private const val EXEC_FILE_MODE = 0x81ED // 0100755
}
