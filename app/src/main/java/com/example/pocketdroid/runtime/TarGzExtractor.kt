package com.example.pocketdroid.runtime

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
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
        fun statMode(path: String): Int = 0
        fun readlink(path: String): String? = null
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

        override fun statMode(path: String): Int {
            return try {
                Os.lstat(path).st_mode and MODE_MASK
            } catch (_: Exception) {
                0
            }
        }

        override fun readlink(path: String): String? {
            return try {
                Os.readlink(path)
            } catch (_: Exception) {
                null
            }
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
        var hardlinksAllowed = true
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
                                if (linkTarget.exists() || posixOps.readlink(linkTarget.absolutePath) != null) {
                                    if (destFile.exists() || isSymlink(destFile)) destFile.delete()
                                    hardlinksAllowed = createHardlinkOrCopy(
                                        target = linkTarget,
                                        dest = destFile,
                                        posixOps = posixOps,
                                        tryHardlink = hardlinksAllowed,
                                    )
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
            if (target.exists() || posixOps.readlink(target.absolutePath) != null) {
                if (link.exists() || isSymlink(link)) link.delete()
                hardlinksAllowed = createHardlinkOrCopy(
                    target = target,
                    dest = link,
                    posixOps = posixOps,
                    tryHardlink = hardlinksAllowed,
                )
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

    internal fun createHardlinkOrCopy(
        target: File,
        dest: File,
        posixOps: PosixOps,
        tryHardlink: Boolean,
    ): Boolean {
        if (tryHardlink) {
            try {
                posixOps.hardlink(target.absolutePath, dest.absolutePath)
                return true
            } catch (e: Exception) {
                if (!isHardlinkFallbackError(e)) {
                    throw e
                }
                // Android SELinux (untrusted_app) blocks link() with EACCES; fall back to copy for remaining entries.
            }
        }
        val symTarget = posixOps.readlink(target.absolutePath)
        if (symTarget != null) {
            posixOps.symlink(symTarget, dest.absolutePath)
            return false
        }
        copyFilePreservingMode(target, dest, posixOps)
        return false
    }

    internal fun isHardlinkFallbackError(error: Throwable): Boolean {
        if (error is ErrnoException) {
            return error.errno == OsConstants.EACCES ||
                error.errno == OsConstants.EPERM ||
                error.errno == OsConstants.EXDEV ||
                error.errno == OsConstants.EMLINK
        }
        val msg = error.message.orEmpty()
        return msg.contains("EACCES", ignoreCase = true) ||
            msg.contains("EPERM", ignoreCase = true) ||
            msg.contains("EXDEV", ignoreCase = true) ||
            msg.contains("Permission denied", ignoreCase = true) ||
            msg.contains("Operation not permitted", ignoreCase = true)
    }

    private fun copyFilePreservingMode(source: File, dest: File, posixOps: PosixOps) {
        dest.parentFile?.mkdirs()
        FileInputStream(source).use { input ->
            FileOutputStream(dest).use { output ->
                input.copyTo(output, bufferSize = COPY_BUFFER_SIZE)
            }
        }
        val sourceMode = posixOps.statMode(source.absolutePath)
        val mode = when {
            sourceMode > 0 -> (sourceMode and MODE_MASK) or OWNER_RW
            source.canExecute() -> DEFAULT_EXEC_MODE
            else -> DEFAULT_FILE_MODE
        }
        posixOps.chmod(dest.absolutePath, mode)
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
    private const val DEFAULT_FILE_MODE = 0x1A4 // 0644
    private const val DEFAULT_EXEC_MODE = 0x1ED // 0755
    private const val COPY_BUFFER_SIZE = 64 * 1024
    const val DEFAULT_PROGRESS_INTERVAL = 250
}
