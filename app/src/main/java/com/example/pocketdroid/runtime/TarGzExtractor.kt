package com.example.pocketdroid.runtime

import android.os.StatFs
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
import java.io.InputStream
import java.io.OutputStream

object TarGzExtractor {

    interface PosixOps {
        fun symlink(target: String, path: String)
        fun hardlink(target: String, path: String)
        fun chmod(path: String, mode: Int)
        fun statMode(path: String): Int = 0
        fun readlink(path: String): String? = null
        fun isSymlinkNoFollow(path: String): Boolean = readlink(path) != null
        fun isDirectoryNoFollow(path: String): Boolean = !isSymlinkNoFollow(path) && File(path).isDirectory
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

        override fun isSymlinkNoFollow(path: String): Boolean {
            return try {
                OsConstants.S_ISLNK(Os.lstat(path).st_mode)
            } catch (_: Exception) {
                false
            }
        }

        override fun isDirectoryNoFollow(path: String): Boolean {
            return try {
                OsConstants.S_ISDIR(Os.lstat(path).st_mode)
            } catch (_: Exception) {
                false
            }
        }
    }

    fun extract(
        archiveFile: File,
        targetDir: File,
        posixOps: PosixOps = androidPosixOps,
        progressInterval: Int = DEFAULT_PROGRESS_INTERVAL,
        maxEntries: Int = DEFAULT_MAX_ENTRIES,
        maxTotalBytes: Long = DEFAULT_MAX_TOTAL_BYTES,
        maxEntryPathLength: Int = DEFAULT_MAX_ENTRY_PATH_LENGTH,
        availableBytesProvider: ((File) -> Long?)? = ::defaultAvailableBytes,
        allowSymlinks: Boolean = true,
        rejectEscapingSymlinks: Boolean = true,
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

        // Bound total extracted bytes by both explicit cap and free disk headroom (JVM-safe).
        val availableBytes = runCatching { availableBytesProvider?.invoke(targetDir) }.getOrNull()
        val effectiveByteLimit = when {
            availableBytes == null -> maxTotalBytes
            availableBytes <= FREE_SPACE_RESERVE_BYTES ->
                throw IOException("Not enough free storage to extract archive (at least 128 MB free required)")
            else -> minOf(maxTotalBytes, availableBytes - FREE_SPACE_RESERVE_BYTES)
        }

        var count = 0
        var headersSeen = 0
        var totalBytesWritten = 0L
        var hardlinksAllowed = true
        val deferredHardLinks = mutableListOf<Pair<File, File>>()
        val deferredDirModes = mutableListOf<Pair<File, Int>>()

        BufferedInputStream(FileInputStream(archiveFile)).use { buffered ->
            GzipCompressorInputStream(buffered).use { gzip ->
                TarArchiveInputStream(gzip).use { tar ->
                    while (true) {
                        val entry: TarArchiveEntry = tar.nextEntry ?: break
                        if (entry.name.length > maxEntryPathLength) {
                            throw IOException("Archive entry path exceeds $maxEntryPathLength characters: ${entry.name.take(80)}…")
                        }
                        if (headersSeen >= maxEntries) {
                            throw IOException("Archive exceeds maximum allowed entry count ($maxEntries)")
                        }
                        headersSeen += 1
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
                                if (!allowSymlinks) {
                                    throw IOException("Blocked symbolic link in archive: ${entry.name}")
                                }
                                if (rejectEscapingSymlinks && !isSafeSymlinkTarget(
                                        linkName = entry.linkName,
                                        destFile = destFile,
                                        rootCanonical = rootCanonical,
                                        rootPrefix = rootPrefix,
                                        allowRootfsAbsolute = allowSymlinks,
                                    )
                                ) {
                                    throw IOException("Blocked escaping symbolic link target in archive: ${entry.name} -> ${entry.linkName}")
                                }
                                destFile.parentFile?.mkdirs()
                                if (posixOps.isDirectoryNoFollow(destFile.absolutePath)) {
                                    throw IOException("Refusing to replace directory with symbolic link: ${entry.name}")
                                }
                                if (destFile.exists() || posixOps.isSymlinkNoFollow(destFile.absolutePath) || isSymlink(destFile)) {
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
                                    val result = createHardlinkOrCopy(
                                        target = linkTarget,
                                        dest = destFile,
                                        posixOps = posixOps,
                                        tryHardlink = hardlinksAllowed,
                                        currentTotal = totalBytesWritten,
                                        maxTotalBytes = effectiveByteLimit,
                                        allowSymlinks = allowSymlinks,
                                    )
                                    hardlinksAllowed = result.hardlinksAllowed
                                    totalBytesWritten = result.totalBytesWritten
                                } else {
                                    deferredHardLinks.add(linkTarget to destFile)
                                }
                            }
                            entry.isFile -> {
                                destFile.parentFile?.mkdirs()
                                if (destFile.exists()) destFile.delete()
                                FileOutputStream(destFile).use { output ->
                                    totalBytesWritten = copyWithLimit(
                                        input = tar,
                                        output = output,
                                        currentTotal = totalBytesWritten,
                                        maxTotalBytes = effectiveByteLimit,
                                    )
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
                val result = createHardlinkOrCopy(
                    target = target,
                    dest = link,
                    posixOps = posixOps,
                    tryHardlink = hardlinksAllowed,
                    currentTotal = totalBytesWritten,
                    maxTotalBytes = effectiveByteLimit,
                    allowSymlinks = allowSymlinks,
                )
                hardlinksAllowed = result.hardlinksAllowed
                totalBytesWritten = result.totalBytesWritten
            }
        }

        // Apply directory modes deepest-first so parent directories stay writable during extraction.
        deferredDirModes
            .sortedByDescending { it.first.absolutePath.length }
            .forEach { (dir, mode) ->
                val absPath = dir.absolutePath
                if (posixOps.isSymlinkNoFollow(absPath) || !posixOps.isDirectoryNoFollow(absPath)) {
                    return@forEach
                }
                val canonical = runCatching { dir.canonicalPath }.getOrNull() ?: return@forEach
                if (canonical != rootCanonical && !canonical.startsWith(rootPrefix)) {
                    return@forEach
                }
                posixOps.chmod(absPath, mode)
            }

        onProgress(count)
        return count
    }

    internal data class HardlinkResult(
        val hardlinksAllowed: Boolean,
        val totalBytesWritten: Long,
    )

    internal fun createHardlinkOrCopy(
        target: File,
        dest: File,
        posixOps: PosixOps,
        tryHardlink: Boolean,
        currentTotal: Long,
        maxTotalBytes: Long,
        allowSymlinks: Boolean = true,
    ): HardlinkResult {
        if (!allowSymlinks && posixOps.isSymlinkNoFollow(target.absolutePath)) {
            throw IOException("Blocked link targeting symbolic link in archive: ${dest.name}")
        }
        if (tryHardlink) {
            try {
                posixOps.hardlink(target.absolutePath, dest.absolutePath)
                return HardlinkResult(hardlinksAllowed = true, totalBytesWritten = currentTotal)
            } catch (e: Exception) {
                if (!isHardlinkFallbackError(e)) {
                    throw e
                }
                // Android SELinux (untrusted_app) blocks link() with EACCES; fall back to copy for remaining entries.
            }
        }
        val symTarget = posixOps.readlink(target.absolutePath)
        if (symTarget != null) {
            if (!allowSymlinks) {
                throw IOException("Blocked symbolic link copy in archive: ${dest.name}")
            }
            posixOps.symlink(symTarget, dest.absolutePath)
            return HardlinkResult(hardlinksAllowed = false, totalBytesWritten = currentTotal)
        }
        val updatedTotal = copyFilePreservingMode(
            source = target,
            dest = dest,
            posixOps = posixOps,
            currentTotal = currentTotal,
            maxTotalBytes = maxTotalBytes,
        )
        return HardlinkResult(hardlinksAllowed = false, totalBytesWritten = updatedTotal)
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

    private fun copyFilePreservingMode(
        source: File,
        dest: File,
        posixOps: PosixOps,
        currentTotal: Long,
        maxTotalBytes: Long,
    ): Long {
        dest.parentFile?.mkdirs()
        val updatedTotal = FileInputStream(source).use { input ->
            FileOutputStream(dest).use { output ->
                copyWithLimit(
                    input = input,
                    output = output,
                    currentTotal = currentTotal,
                    maxTotalBytes = maxTotalBytes,
                )
            }
        }
        val sourceMode = posixOps.statMode(source.absolutePath)
        val mode = when {
            sourceMode > 0 -> (sourceMode and MODE_MASK) or OWNER_RW
            source.canExecute() -> DEFAULT_EXEC_MODE
            else -> DEFAULT_FILE_MODE
        }
        posixOps.chmod(dest.absolutePath, mode)
        return updatedTotal
    }

    internal fun isSafeSymlinkTarget(
        linkName: String,
        destFile: File,
        rootCanonical: String,
        rootPrefix: String,
        allowRootfsAbsolute: Boolean,
    ): Boolean {
        if (linkName.isEmpty() || linkName.contains('\u0000')) return false
        val normalizedLink = linkName.replace('\\', '/')
        if (normalizedLink.startsWith("/")) {
            if (!allowRootfsAbsolute) return false
            // Ensure guest-absolute symlinks cannot climb above guest '/' via '..'.
            var depth = 0
            for (seg in normalizedLink.split('/')) {
                when (seg) {
                    "", "." -> Unit
                    ".." -> {
                        depth -= 1
                        if (depth < 0) return false
                    }
                    else -> depth += 1
                }
            }
            return true
        }
        val parent = destFile.parentFile ?: return false
        val resolvedCanonical = runCatching { File(parent, normalizedLink).canonicalPath }.getOrNull()
            ?: return false
        return resolvedCanonical == rootCanonical || resolvedCanonical.startsWith(rootPrefix)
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

    internal fun copyWithLimit(
        input: InputStream,
        output: OutputStream,
        currentTotal: Long,
        maxTotalBytes: Long,
    ): Long {
        val buffer = ByteArray(COPY_BUFFER_SIZE)
        var total = currentTotal
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            total += read
            if (total > maxTotalBytes) {
                throw IOException("Archive exceeds maximum allowed extracted size ($maxTotalBytes bytes)")
            }
            output.write(buffer, 0, read)
        }
        return total
    }

    internal fun defaultAvailableBytes(targetDir: File): Long? {
        return runCatching {
            val stat = StatFs(targetDir.absolutePath)
            stat.availableBytes
        }.getOrNull()
    }

    private const val MODE_MASK = 0x1FF // 0777
    private const val OWNER_RW = 0x180  // 0600
    private const val OWNER_RWX = 0x1C0 // 0700
    private const val DEFAULT_FILE_MODE = 0x1A4 // 0644
    private const val DEFAULT_EXEC_MODE = 0x1ED // 0755
    private const val COPY_BUFFER_SIZE = 64 * 1024
    const val DEFAULT_PROGRESS_INTERVAL = 250
    const val DEFAULT_MAX_ENTRIES = 250_000
    const val DEFAULT_MAX_TOTAL_BYTES = 4L * 1024L * 1024L * 1024L
    const val BACKUP_MAX_ENTRIES = 50_000
    const val BACKUP_MAX_TOTAL_BYTES = 2L * 1024L * 1024L * 1024L
    const val DEFAULT_MAX_ENTRY_PATH_LENGTH = 1024
    const val FREE_SPACE_RESERVE_BYTES = 128L * 1024L * 1024L
}
