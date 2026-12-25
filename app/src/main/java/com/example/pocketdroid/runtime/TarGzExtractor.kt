package com.example.pocketdroid.runtime

import android.system.Os
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException

object TarGzExtractor {

    interface PosixOps {
        fun symlink(target: String, path: String)
        fun hardlink(target: String, path: String)
        fun chmod(path: String, mode: Int)
    }

    val androidPosixOps: PosixOps = object : PosixOps {
        override fun symlink(target: String, path: String) {
            Os.symlink(target, path)
        }

        override fun hardlink(target: String, path: String) {
            Os.link(target, path)
        }

        override fun chmod(path: String, mode: Int) {
            Os.chmod(path, mode)
        }
    }

    fun extract(
        archiveFile: File,
        targetDir: File,
        posixOps: PosixOps = androidPosixOps,
        progressInterval: Int = DEFAULT_PROGRESS_INTERVAL,
        onProgress: (entriesExtracted: Int) -> Unit = {},
    ): Int {
        if (!targetDir.exists() && !targetDir.mkdirs()) {
            throw IOException("Unable to create target directory: ${targetDir.absolutePath}")
        }

        val rootCanonical = targetDir.canonicalPath
        val rootPrefix = if (rootCanonical.endsWith(File.separator)) {
            rootCanonical
        } else {
            rootCanonical + File.separator
        }

        var count = 0
        val deferredHardLinks = mutableListOf<Pair<File, File>>()
        val deferredDirModes = mutableListOf<Pair<File, Int>>()

        BufferedInputStream(FileInputStream(archiveFile)).use { buffered ->
            GzipCompressorInputStream(buffered).use { gzip ->
                TarArchiveInputStream(gzip).use { tar ->
                    while (true) {
                        val entry: TarArchiveEntry = tar.nextEntry ?: break
                        // Safely ignore device nodes, FIFOs, sockets, and unknown special entries.
                        if (entry.isCharacterDevice || entry.isBlockDevice || entry.isFIFO ||
                            (!entry.isDirectory && !entry.isSymbolicLink && !entry.isLink && !entry.isFile)
                        ) {
                            continue
                        }
                        val destFile = resolveSafeDestination(
                            targetDir = targetDir,
                            rootCanonical = rootCanonical,
                            rootPrefix = rootPrefix,
                            entryName = entry.name,
                        )

                        when {
                            entry.isDirectory -> {
                                if (!destFile.exists() && !destFile.mkdirs()) {
                                    throw IOException("Failed to create directory: ${destFile.absolutePath}")
                                }
                                if (entry.mode > 0) {
                                    val safeMode = (entry.mode and MODE_MASK) or OWNER_RWX
                                    deferredDirModes.add(destFile to safeMode)
                                }
                            }
                            entry.isSymbolicLink -> {
                                destFile.parentFile?.mkdirs()
                                if (destFile.exists() || isSymlink(destFile)) {
                                    destFile.delete()
                                }
                                posixOps.symlink(entry.linkName, destFile.absolutePath)
                            }
                            entry.isLink -> {
                                val linkTarget = resolveSafeDestination(
                                    targetDir = targetDir,
                                    rootCanonical = rootCanonical,
                                    rootPrefix = rootPrefix,
                                    entryName = entry.linkName,
                                )
                                destFile.parentFile?.mkdirs()
                                if (linkTarget.exists()) {
                                    if (destFile.exists()) destFile.delete()
                                    posixOps.hardlink(linkTarget.absolutePath, destFile.absolutePath)
                                } else {
                                    deferredHardLinks.add(linkTarget to destFile)
                                }
                            }
                            entry.isFile -> {
                                destFile.parentFile?.mkdirs()
                                if (destFile.exists()) destFile.delete()
                                FileOutputStream(destFile).use { output ->
                                    tar.copyTo(output)
                                }
                                if (entry.mode > 0) {
                                    val fileMode = (entry.mode and MODE_MASK) or OWNER_RW
                                    posixOps.chmod(destFile.absolutePath, fileMode)
                                }
                            }
                        }

                        count += 1
                        if (progressInterval > 0 && count % progressInterval == 0) {
                            onProgress(count)
                        }
                    }
                }
            }
        }

        for ((target, link) in deferredHardLinks) {
            if (target.exists()) {
                if (link.exists()) link.delete()
                posixOps.hardlink(target.absolutePath, link.absolutePath)
            }
        }

        // Apply directory modes deepest-first so parent directories stay writable during extraction.
        deferredDirModes
            .sortedByDescending { it.first.absolutePath.length }
            .forEach { (dir, mode) ->
                posixOps.chmod(dir.absolutePath, mode)
            }

        onProgress(count)
        return count
    }

    internal fun resolveSafeDestination(
        targetDir: File,
        rootCanonical: String,
        rootPrefix: String,
        entryName: String,
    ): File {
        val candidate = File(targetDir, entryName)
        val canonical = candidate.canonicalPath
        if (canonical != rootCanonical && !canonical.startsWith(rootPrefix)) {
            throw IOException("Blocked path traversal entry in archive: $entryName")
        }
        return candidate
    }

    private fun isSymlink(file: File): Boolean {
        return try {
            file.canonicalFile.path != file.absoluteFile.path
        } catch (_: IOException) {
            false
        }
    }

    private const val MODE_MASK = 0x1FF // 0777
    private const val OWNER_RW = 0x180  // 0600
    private const val OWNER_RWX = 0x1C0 // 0700
    const val DEFAULT_PROGRESS_INTERVAL = 250
}
