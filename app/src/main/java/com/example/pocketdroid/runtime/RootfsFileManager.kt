package com.example.pocketdroid.runtime

import android.os.StatFs
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class RootfsEntry(
    val name: String,
    val alpinePath: String,
    val isDirectory: Boolean,
    val isSymlink: Boolean,
    val symlinkTarget: String?,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
)

class LargeOrBinaryFileException(
    val alpinePath: String,
    val sizeBytes: Long,
    val isBinary: Boolean,
    message: String,
) : IOException(message)

interface LinkProbe {
    fun readLinkTarget(file: File): String?
}

object NioLinkProbe : LinkProbe {
    override fun readLinkTarget(file: File): String? {
        return try {
            val path = file.toPath()
            if (Files.isSymbolicLink(path)) {
                Files.readSymbolicLink(path).toString()
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }
}

class RootfsFileManager(
    val rootfsDir: File,
    private val linkProbe: LinkProbe = NioLinkProbe,
    private val isN8nRunning: () -> Boolean = { false },
) {
    private val rootCanonical: File by lazy { rootfsDir.canonicalFile }
    private val rootCanonicalPrefix: String by lazy {
        val path = rootCanonical.path
        if (path.endsWith(File.separator)) path else "$path${File.separator}"
    }

    fun normalizeAlpinePath(rawPath: String): String {
        val trimmed = rawPath.trim().replace('\\', '/')
        if (trimmed.isEmpty() || trimmed == "/") return "/"
        val withLeadingSlash = if (trimmed.startsWith('/')) trimmed else "/$trimmed"
        val collapsed = withLeadingSlash.replace(MULTI_SLASH_REGEX, "/")
        return if (collapsed.length > 1) collapsed.trimEnd('/') else "/"
    }

    fun parentAlpinePath(alpinePath: String): String {
        val normalized = normalizeAlpinePath(alpinePath)
        if (normalized == "/") return "/"
        val idx = normalized.lastIndexOf('/')
        return if (idx <= 0) "/" else normalized.substring(0, idx)
    }

    fun joinAlpinePath(parentAlpinePath: String, name: String): String {
        val parent = normalizeAlpinePath(parentAlpinePath)
        return if (parent == "/") "/$name" else "$parent/$name"
    }

    fun toAlpinePath(hostFile: File): String {
        val canonical = hostFile.canonicalFile
        val path = canonical.path
        if (path == rootCanonical.path) return "/"
        if (!path.startsWith(rootCanonicalPrefix)) {
            throw SecurityException("Path escapes Alpine rootfs jail: $path")
        }
        val rel = path.removePrefix(rootCanonicalPrefix).replace(File.separatorChar, '/')
        return "/$rel"
    }

    /**
     * Resolves an Alpine path to a host [File], strictly rejecting `..` segments
     * and any canonical path (including symlink targets) outside [rootfsDir].
     */
    fun resolveSafe(alpinePath: String): File {
        val normalized = normalizeAlpinePath(alpinePath)
        assertNoParentTraversal(normalized)
        val candidate = if (normalized == "/") {
            rootCanonical
        } else {
            File(rootCanonical, normalized.removePrefix("/"))
        }
        val canonical = candidate.canonicalFile
        assertWithinJail(canonical)
        return canonical
    }

    /**
     * Resolves a direct child path inside [parentAlpinePath] without following a leaf symlink.
     * The parent directory itself is still strictly jailed inside [rootfsDir].
     */
    private fun resolveSafeNoFollowLeaf(alpinePath: String): File {
        val normalized = normalizeAlpinePath(alpinePath)
        assertNoParentTraversal(normalized)
        if (normalized == "/") return rootCanonical
        val parentPath = parentAlpinePath(normalized)
        val leafName = normalized.substringAfterLast('/')
        validateSingleName(leafName)
        val parentHost = resolveSafe(parentPath)
        return File(parentHost, leafName)
    }

    fun listDirectory(
        alpinePath: String,
        showHidden: Boolean = true,
    ): Result<List<RootfsEntry>> = runCatching {
        val normalized = normalizeAlpinePath(alpinePath)
        val dir = resolveSafe(normalized)
        if (!dir.exists()) {
            throw IOException("Directory does not exist: $normalized")
        }
        if (!dir.isDirectory) {
            throw IOException("Not a directory: $normalized")
        }
        val children = dir.listFiles() ?: throw IOException("Unable to read directory: $normalized")
        children
            .asSequence()
            .filter { showHidden || !it.name.startsWith('.') }
            .map { child ->
                val symlinkTarget = linkProbe.readLinkTarget(child)
                val isSymlink = symlinkTarget != null
                val isDir = if (isSymlink) false else child.isDirectory
                val childAlpinePath = joinAlpinePath(normalized, child.name)
                RootfsEntry(
                    name = child.name,
                    alpinePath = childAlpinePath,
                    isDirectory = isDir,
                    isSymlink = isSymlink,
                    symlinkTarget = symlinkTarget,
                    sizeBytes = if (isDir || isSymlink) 0L else child.length(),
                    lastModifiedMs = child.lastModified(),
                )
            }
            .sortedWith(ENTRY_COMPARATOR)
            .toList()
    }

    fun createDirectory(
        parentAlpinePath: String,
        name: String,
    ): Result<String> = runCatching {
        val trimmed = name.trim()
        validateSingleName(trimmed)
        val parentHost = resolveSafe(parentAlpinePath)
        if (!parentHost.isDirectory) {
            throw IOException("Parent is not a directory: $parentAlpinePath")
        }
        val target = File(parentHost, trimmed)
        assertWithinJail(target.canonicalFile)
        if (target.exists() || linkProbe.readLinkTarget(target) != null) {
            throw IOException("An item named '$trimmed' already exists.")
        }
        if (!target.mkdir()) {
            throw IOException("Failed to create folder '$trimmed'.")
        }
        joinAlpinePath(parentAlpinePath, trimmed)
    }

    fun createFile(
        parentAlpinePath: String,
        name: String,
    ): Result<String> = runCatching {
        val trimmed = name.trim()
        validateSingleName(trimmed)
        val parentHost = resolveSafe(parentAlpinePath)
        if (!parentHost.isDirectory) {
            throw IOException("Parent is not a directory: $parentAlpinePath")
        }
        val target = File(parentHost, trimmed)
        assertWithinJail(target.canonicalFile)
        if (target.exists() || linkProbe.readLinkTarget(target) != null) {
            throw IOException("An item named '$trimmed' already exists.")
        }
        if (!target.createNewFile()) {
            throw IOException("Failed to create file '$trimmed'.")
        }
        joinAlpinePath(parentAlpinePath, trimmed)
    }

    fun rename(
        alpinePath: String,
        newName: String,
    ): Result<String> = runCatching {
        val normalized = normalizeAlpinePath(alpinePath)
        if (normalized == "/") {
            throw IOException("Cannot rename the root directory '/'.")
        }
        val trimmed = newName.trim()
        validateSingleName(trimmed)
        assertNotActiveN8nFile(normalized)
        val destinationAlpinePath = joinAlpinePath(parentAlpinePath(normalized), trimmed)
        assertNotActiveN8nFile(destinationAlpinePath)
        val source = resolveSafeNoFollowLeaf(normalized)
        if (!source.exists() && linkProbe.readLinkTarget(source) == null) {
            throw IOException("Item does not exist: $normalized")
        }
        val parentDir = source.parentFile ?: throw IOException("No parent directory for $normalized")
        val canonicalParent = parentDir.canonicalFile
        assertWithinJail(canonicalParent)
        val canonicalSourceAlpine = joinAlpinePath(toAlpinePath(canonicalParent), source.name)
        assertNotActiveN8nFile(canonicalSourceAlpine)
        val canonicalDestAlpine = joinAlpinePath(toAlpinePath(canonicalParent), trimmed)
        assertNotActiveN8nFile(canonicalDestAlpine)
        // If source is a symlink, also guard against renaming a symlink that points to a live n8n path.
        if (linkProbe.readLinkTarget(source) == null) {
            assertNotActiveN8nFile(toAlpinePath(source.canonicalFile))
        }
        val target = File(parentDir, trimmed)
        if (target.exists() || linkProbe.readLinkTarget(target) != null) {
            throw IOException("An item named '$trimmed' already exists.")
        }
        if (!source.renameTo(target)) {
            throw IOException("Failed to rename '${source.name}' to '$trimmed'.")
        }
        destinationAlpinePath
    }

    fun delete(alpinePath: String): Result<Unit> = runCatching {
        val normalized = normalizeAlpinePath(alpinePath)
        if (normalized == "/") {
            throw SecurityException("Refusing to delete the Alpine root directory '/'.")
        }
        assertNotActiveN8nDeleteTarget(normalized)
        val target = resolveSafeNoFollowLeaf(normalized)
        val parentDir = target.parentFile
        if (parentDir != null) {
            val canonicalTargetAlpine = joinAlpinePath(toAlpinePath(parentDir.canonicalFile), target.name)
            assertNotActiveN8nDeleteTarget(canonicalTargetAlpine)
        }
        if (!target.exists() && linkProbe.readLinkTarget(target) == null) {
            throw IOException("Item does not exist: $normalized")
        }
        deleteRecursivelyNoFollow(target)
    }

    private fun deleteRecursivelyNoFollow(file: File) {
        // Never follow symlinks during recursive delete — unlink the symlink itself.
        if (linkProbe.readLinkTarget(file) != null) {
            if (!file.delete()) {
                throw IOException("Failed to unlink symlink '${file.name}'.")
            }
            return
        }
        if (file.isDirectory) {
            val children = file.listFiles() ?: throw IOException("Unable to list '${file.name}'.")
            for (child in children) {
                deleteRecursivelyNoFollow(child)
            }
        }
        if (!file.delete()) {
            throw IOException("Failed to delete '${file.name}'.")
        }
    }

    fun readTextFile(alpinePath: String): Result<String> = runCatching {
        val normalized = normalizeAlpinePath(alpinePath)
        val file = resolveSafe(normalized)
        if (!file.exists()) {
            throw IOException("File does not exist: $normalized")
        }
        if (file.isDirectory) {
            throw IOException("Cannot open directory as text: $normalized")
        }
        val size = file.length()
        if (size > MAX_TEXT_FILE_BYTES) {
            throw LargeOrBinaryFileException(
                alpinePath = normalized,
                sizeBytes = size,
                isBinary = false,
                message = "File is too large to edit (${formatFileSize(size)} > 512 KB). Export it to view on your phone.",
            )
        }
        val bytes = file.readBytes()
        if (bytes.any { it == 0.toByte() }) {
            throw LargeOrBinaryFileException(
                alpinePath = normalized,
                sizeBytes = bytes.size.toLong(),
                isBinary = true,
                message = "Binary file detected (contains NUL bytes). Export it to open on your phone.",
            )
        }
        String(bytes, Charsets.UTF_8)
    }

    fun writeTextFile(alpinePath: String, content: String): Result<Unit> = runCatching {
        val normalized = normalizeAlpinePath(alpinePath)
        assertNotActiveN8nFile(normalized)
        val target = resolveSafe(normalized)
        assertNotActiveN8nFile(toAlpinePath(target))
        if (target.isDirectory) {
            throw IOException("Cannot overwrite directory: $normalized")
        }
        val parent = target.parentFile ?: throw IOException("No parent directory for $normalized")
        parent.mkdirs()

        val existing = target.exists()
        val existingPosixPerms = if (existing) {
            runCatching { Files.getPosixFilePermissions(target.toPath()) }.getOrNull()
        } else {
            null
        }
        val wasExecutable = existing && target.canExecute()

        val tempFile = File(parent, ".pd_tmp_${System.nanoTime()}_${target.name}")
        try {
            tempFile.writeText(content, Charsets.UTF_8)
            applyPreservedPermissions(
                file = tempFile,
                posixPermissions = existingPosixPerms,
                wasExecutable = wasExecutable,
            )
            if (!tempFile.renameTo(target)) {
                // Fallback if rename fails on same filesystem.
                target.writeText(content, Charsets.UTF_8)
                applyPreservedPermissions(
                    file = target,
                    posixPermissions = existingPosixPerms,
                    wasExecutable = wasExecutable,
                )
            }
        } finally {
            if (tempFile.exists()) {
                tempFile.delete()
            }
        }
    }

    internal fun applyPreservedPermissions(
        file: File,
        posixPermissions: Set<java.nio.file.attribute.PosixFilePermission>?,
        wasExecutable: Boolean,
    ) {
        if (posixPermissions != null) {
            runCatching { Files.setPosixFilePermissions(file.toPath(), posixPermissions) }
                .onSuccess { return }
        }
        if (wasExecutable) {
            file.setExecutable(true, false)
        }
    }

    fun importFromStream(
        parentAlpinePath: String,
        fileName: String,
        input: InputStream,
        maxBytes: Long = MAX_IMPORT_FILE_BYTES,
        availableBytesProvider: ((File) -> Long?)? = ::defaultAvailableBytes,
    ): Result<String> = runCatching {
        val trimmed = fileName.trim()
        validateSingleName(trimmed)
        val destinationAlpinePath = joinAlpinePath(parentAlpinePath, trimmed)
        assertNotActiveN8nFile(destinationAlpinePath)
        val parentHost = resolveSafe(parentAlpinePath)
        if (!parentHost.isDirectory) {
            throw IOException("Destination is not a directory: $parentAlpinePath")
        }
        val target = File(parentHost, trimmed)
        val canonicalTarget = target.canonicalFile
        assertWithinJail(canonicalTarget)
        assertNotActiveN8nFile(toAlpinePath(canonicalTarget))

        val availableBytes = runCatching { availableBytesProvider?.invoke(parentHost) }.getOrNull()
        val effectiveLimit = when {
            availableBytes == null -> maxBytes
            availableBytes <= FREE_SPACE_RESERVE_BYTES ->
                throw IOException("Not enough free storage to import file (at least 128 MB free required)")
            else -> minOf(maxBytes, availableBytes - FREE_SPACE_RESERVE_BYTES)
        }

        val tempFile = File(parentHost, ".pd_import_${System.nanoTime()}")
        try {
            FileOutputStream(tempFile).use { out ->
                val buffer = ByteArray(IO_BUFFER_SIZE)
                var total = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    total += read
                    if (total > effectiveLimit) {
                        throw IOException("Imported file exceeds maximum allowed size ($effectiveLimit bytes)")
                    }
                    out.write(buffer, 0, read)
                }
            }
            if (!tempFile.renameTo(target)) {
                FileInputStream(tempFile).use { src ->
                    FileOutputStream(target).use { dst ->
                        src.copyTo(dst, bufferSize = IO_BUFFER_SIZE)
                    }
                }
            }
        } finally {
            if (tempFile.exists()) {
                tempFile.delete()
            }
        }
        joinAlpinePath(parentAlpinePath, trimmed)
    }

    private fun defaultAvailableBytes(dir: File): Long? {
        return runCatching {
            val target = if (dir.exists()) dir else (dir.parentFile ?: dir)
            StatFs(target.absolutePath).availableBytes
        }.getOrNull()
    }

    fun exportToStream(
        alpinePath: String,
        output: OutputStream,
    ): Result<Unit> = runCatching {
        val normalized = normalizeAlpinePath(alpinePath)
        val file = resolveSafe(normalized)
        if (!file.exists()) {
            throw IOException("File does not exist: $normalized")
        }
        if (file.isDirectory) {
            throw IOException("Cannot export a directory directly: $normalized")
        }
        FileInputStream(file).use { input ->
            input.copyTo(output, bufferSize = IO_BUFFER_SIZE)
        }
    }

    /**
     * Exports a jailed Alpine folder as a ZIP stream, preserving relative paths
     * under the folder name and safely skipping symbolic links.
     */
    fun exportDirectoryAsZip(
        alpinePath: String,
        output: OutputStream,
    ): Result<Int> = runCatching {
        val normalized = normalizeAlpinePath(alpinePath)
        val dir = resolveSafe(normalized)
        if (!dir.exists()) {
            throw IOException("Folder does not exist: $normalized")
        }
        if (!dir.isDirectory) {
            throw IOException("Not a folder: $normalized")
        }
        val rootEntryName = if (normalized == "/") "alpine-root" else dir.name
        var fileCount = 0
        ZipOutputStream(BufferedOutputStream(output)).use { zip ->
            fileCount = addDirectoryToZip(
                zip = zip,
                dir = dir,
                relativePrefix = rootEntryName,
            )
        }
        fileCount
    }

    private fun addDirectoryToZip(
        zip: ZipOutputStream,
        dir: File,
        relativePrefix: String,
    ): Int {
        val children = dir.listFiles()?.sortedBy { it.name.lowercase() } ?: return 0
        var count = 0
        var wroteAnyChild = false
        for (child in children) {
            // Never follow symlinks when exporting to ZIP.
            if (linkProbe.readLinkTarget(child) != null) continue
            val entryPath = "$relativePrefix/${child.name}"
            if (child.isDirectory) {
                wroteAnyChild = true
                count += addDirectoryToZip(zip, child, entryPath)
            } else if (child.isFile) {
                wroteAnyChild = true
                val entry = ZipEntry(entryPath).apply {
                    time = child.lastModified()
                }
                zip.putNextEntry(entry)
                FileInputStream(child).use { input ->
                    input.copyTo(zip, bufferSize = IO_BUFFER_SIZE)
                }
                zip.closeEntry()
                count += 1
            }
        }
        if (!wroteAnyChild) {
            zip.putNextEntry(ZipEntry("$relativePrefix/"))
            zip.closeEntry()
        }
        return count
    }

    private fun assertNotActiveN8nFile(normalizedAlpinePath: String) {
        if (isProtectedLiveN8nPath(normalizedAlpinePath) && isN8nRunning()) {
            throw IOException(ACTIVE_N8N_WRITE_ERROR)
        }
    }

    private fun assertNotActiveN8nDeleteTarget(normalizedAlpinePath: String) {
        if (isN8nRunning() &&
            (isProtectedLiveN8nPath(normalizedAlpinePath) ||
                normalizedAlpinePath == "/root" ||
                normalizedAlpinePath == XdgLayout.POCKETDROID_GUEST_DIR ||
                normalizedAlpinePath == XdgLayout.XDG_DATA_HOME ||
                "/root/.n8n".startsWith("$normalizedAlpinePath/") ||
                XdgLayout.N8N_DATA_GUEST_DIR.startsWith("$normalizedAlpinePath/"))
        ) {
            throw IOException(ACTIVE_N8N_WRITE_ERROR)
        }
    }

    private fun assertNoParentTraversal(normalizedPath: String) {
        if (normalizedPath.split('/').any { it == ".." }) {
            throw SecurityException("Blocked path traversal attempt: $normalizedPath")
        }
    }

    private fun assertWithinJail(canonical: File) {
        val path = canonical.path
        if (path != rootCanonical.path && !path.startsWith(rootCanonicalPrefix)) {
            throw SecurityException("Blocked path outside Alpine rootfs: $path")
        }
    }

    private fun validateSingleName(name: String) {
        if (name.isEmpty()) throw IllegalArgumentException("Name cannot be empty.")
        if (name == "." || name == "..") {
            throw SecurityException("Invalid name: '$name'.")
        }
        if (name.contains('/') || name.contains('\\') || name.contains('\u0000')) {
            throw IllegalArgumentException("Name cannot contain slashes or NUL characters.")
        }
    }

    companion object {
        const val MAX_TEXT_FILE_BYTES = 512L * 1024L
        const val MAX_IMPORT_FILE_BYTES = 512L * 1024L * 1024L
        const val FREE_SPACE_RESERVE_BYTES = 128L * 1024L * 1024L
        const val ACTIVE_N8N_WRITE_ERROR = "Stop n8n before modifying its database or config"
        private const val IO_BUFFER_SIZE = 16 * 1024
        private val MULTI_SLASH_REGEX = Regex("/+")

        internal fun isProtectedLiveN8nPath(rawPath: String): Boolean {
            val normalized = rawPath.trim().replace('\\', '/').replace(MULTI_SLASH_REGEX, "/").let {
                val withSlash = if (it.startsWith('/')) it else "/$it"
                if (withSlash.length > 1) withSlash.trimEnd('/') else "/"
            }
            return normalized == "/root/.n8n" ||
                normalized == "/root/.n8n/.n8n" ||
                normalized == "/root/.n8n/.n8n/config" ||
                normalized == "/root/.n8n/.n8n/database.sqlite" ||
                normalized.startsWith("/root/.n8n/.n8n/database.sqlite-") ||
                normalized.startsWith("/root/.n8n/.n8n/database.sqlite.") ||
                normalized == "/root/.n8n/config" ||
                normalized == "/root/.n8n/database.sqlite" ||
                normalized.startsWith("/root/.n8n/database.sqlite-") ||
                normalized.startsWith("/root/.n8n/database.sqlite.") ||
                normalized == XdgLayout.N8N_DATA_GUEST_DIR ||
                normalized == "${XdgLayout.N8N_DATA_GUEST_DIR}/.n8n" ||
                normalized == "${XdgLayout.N8N_DATA_GUEST_DIR}/.n8n/config" ||
                normalized == "${XdgLayout.N8N_DATA_GUEST_DIR}/.n8n/database.sqlite" ||
                normalized.startsWith("${XdgLayout.N8N_DATA_GUEST_DIR}/.n8n/database.sqlite-") ||
                normalized.startsWith("${XdgLayout.N8N_DATA_GUEST_DIR}/.n8n/database.sqlite.") ||
                normalized == "${XdgLayout.N8N_DATA_GUEST_DIR}/config" ||
                normalized == "${XdgLayout.N8N_DATA_GUEST_DIR}/database.sqlite" ||
                normalized.startsWith("${XdgLayout.N8N_DATA_GUEST_DIR}/database.sqlite-") ||
                normalized.startsWith("${XdgLayout.N8N_DATA_GUEST_DIR}/database.sqlite.")
        }

        /**
         * Paths that require typing `delete` in the File Explorer confirmation dialog even
         * when n8n is stopped.
         */
        fun isCriticalDeletePath(rawPath: String): Boolean {
            val normalized = rawPath.trim().replace('\\', '/').replace(MULTI_SLASH_REGEX, "/").let {
                val withSlash = if (it.startsWith('/')) it else "/$it"
                if (withSlash.length > 1) withSlash.trimEnd('/') else "/"
            }
            return normalized == "/root" ||
                normalized == "/root/.n8n-files" ||
                normalized == XdgLayout.WORKFLOWS_GUEST_DIR ||
                normalized == XdgLayout.CONFIGS_GUEST_DIR ||
                normalized == XdgLayout.POCKETDROID_GUEST_DIR ||
                normalized == XdgLayout.XDG_DATA_HOME ||
                isProtectedLiveN8nPath(normalized)
        }

        val QUICK_JUMP_PATHS: List<String> = listOf(
            XdgLayout.WORKFLOWS_GUEST_DIR,
            XdgLayout.LOGS_GUEST_DIR,
            XdgLayout.CONFIGS_GUEST_DIR,
            "/root",
            "/root/.n8n",
            "/root/.n8n-files",
            "/etc",
            "/tmp",
            "/",
        )

        val ENTRY_COMPARATOR: Comparator<RootfsEntry> =
            compareByDescending<RootfsEntry> { it.isDirectory }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }

        fun formatFileSize(bytes: Long): String = when {
            bytes < 1024L -> "$bytes B"
            bytes < 1024L * 1024L -> "${"%.1f".format(bytes / 1024.0)} KB"
            bytes < 1024L * 1024L * 1024L -> "${"%.1f".format(bytes / (1024.0 * 1024.0))} MB"
            else -> "${"%.2f".format(bytes / (1024.0 * 1024.0 * 1024.0))} GB"
        }
    }
}
