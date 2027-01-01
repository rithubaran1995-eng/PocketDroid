package com.example.pocketdroid.provider

import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import android.webkit.MimeTypeMap
import com.example.pocketdroid.R
import com.example.pocketdroid.runtime.RuntimePaths
import com.example.pocketdroid.runtime.XdgLayout
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.Files

/**
 * Exposes strictly PocketDroid's user-facing `Workflows/` directory through Android's
 * Storage Access Framework (`MANAGE_DOCUMENTS`). System binaries, rootfs internals,
 * SQLite database, encryption config, and hidden dotfiles are never reachable.
 */
class WorkflowsDocumentsProvider : DocumentsProvider() {

    private val workflowsDir: File by lazy {
        val ctx = checkNotNull(context) { "WorkflowsDocumentsProvider context unavailable" }
        val paths = RuntimePaths(ctx)
        val dir = XdgLayout.guestToHost(paths.rootfsDir, XdgLayout.WORKFLOWS_GUEST_DIR)
        if (paths.isRootfsInstalled()) {
            dir.mkdirs()
        }
        dir
    }

    override fun onCreate(): Boolean = true

    override fun queryRoots(projection: Array<out String>?): Cursor {
        val result = MatrixCursor(projection ?: DEFAULT_ROOT_PROJECTION)
        val ctx = context ?: return result
        val row = result.newRow()
        row.add(Root.COLUMN_ROOT_ID, ROOT_ID)
        row.add(
            Root.COLUMN_FLAGS,
            Root.FLAG_LOCAL_ONLY or Root.FLAG_SUPPORTS_CREATE or Root.FLAG_SUPPORTS_IS_CHILD,
        )
        row.add(Root.COLUMN_ICON, R.mipmap.ic_launcher)
        row.add(Root.COLUMN_TITLE, ctx.getString(R.string.app_name))
        row.add(Root.COLUMN_SUMMARY, "Workflows")
        row.add(Root.COLUMN_DOCUMENT_ID, ROOT_DOC_ID)
        return result
    }

    override fun isChildDocument(parentDocumentId: String?, documentId: String?): Boolean {
        if (parentDocumentId.isNullOrBlank() || documentId.isNullOrBlank()) return false
        return try {
            val parent = resolveWorkflowDocumentFile(workflowsDir, parentDocumentId)
            val child = resolveWorkflowDocumentFile(workflowsDir, documentId)
            val parentPrefix = withTrailingSeparator(parent.canonicalPath)
            child.canonicalPath.startsWith(parentPrefix)
        } catch (_: Exception) {
            false
        }
    }

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor {
        val result = MatrixCursor(projection ?: DEFAULT_DOCUMENT_PROJECTION)
        val file = resolveOrThrow(documentId)
        includeFile(result, documentId, file)
        return result
    }

    override fun queryChildDocuments(
        parentDocumentId: String,
        projection: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val result = MatrixCursor(projection ?: DEFAULT_DOCUMENT_PROJECTION)
        val parent = resolveOrThrow(parentDocumentId)
        if (!parent.isDirectory) return result
        parent.listFiles()
            ?.filter { !it.name.startsWith('.') && !Files.isSymbolicLink(it.toPath()) }
            ?.sortedBy { it.name.lowercase() }
            ?.forEach { child ->
                val childDocId = buildChildDocId(parentDocumentId, child.name)
                includeFile(result, childDocId, child)
            }
        return result
    }

    override fun openDocument(
        documentId: String,
        mode: String,
        signal: CancellationSignal?,
    ): ParcelFileDescriptor {
        val file = resolveOrThrow(documentId)
        if (file.isDirectory) {
            throw FileNotFoundException("Cannot open directory as stream: $documentId")
        }
        val accessMode = ParcelFileDescriptor.parseMode(mode)
        return ParcelFileDescriptor.open(file, accessMode)
    }

    override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String {
        val safeName = validateSingleFileName(displayName)
        val parent = resolveOrThrow(parentDocumentId)
        if (!parent.isDirectory) {
            throw FileNotFoundException("Parent is not a directory: $parentDocumentId")
        }
        val target = resolveSafeChild(workflowsDir, parent, safeName)
        if (target.exists() || Files.isSymbolicLink(target.toPath())) {
            throw FileNotFoundException("Item already exists: $safeName")
        }
        val ok = if (mimeType == Document.MIME_TYPE_DIR) {
            target.mkdir()
        } else {
            target.createNewFile()
        }
        if (!ok) {
            throw FileNotFoundException("Failed to create $safeName")
        }
        return buildChildDocId(parentDocumentId, safeName)
    }

    override fun renameDocument(documentId: String, displayName: String): String {
        if (documentId == ROOT_DOC_ID) {
            throw IOException("Cannot rename Workflows root")
        }
        val safeName = validateSingleFileName(displayName)
        val source = resolveOrThrow(documentId)
        val parent = source.parentFile ?: throw FileNotFoundException("Parent unavailable")
        val target = resolveSafeChild(workflowsDir, parent, safeName)
        if (target.exists() || Files.isSymbolicLink(target.toPath())) {
            throw IOException("Item already exists: $safeName")
        }
        if (!source.renameTo(target)) {
            throw IOException("Failed to rename $documentId to $safeName")
        }
        val parentDocId = parentDocIdOf(documentId)
        return buildChildDocId(parentDocId, safeName)
    }

    override fun deleteDocument(documentId: String) {
        if (documentId == ROOT_DOC_ID) {
            throw IOException("Cannot delete Workflows root")
        }
        val target = resolveOrThrow(documentId)
        val deleted = if (target.isDirectory) target.deleteRecursively() else target.delete()
        if (!deleted) {
            throw FileNotFoundException("Failed to delete $documentId")
        }
    }

    private fun resolveOrThrow(documentId: String): File {
        return try {
            resolveWorkflowDocumentFile(workflowsDir, documentId)
        } catch (e: SecurityException) {
            throw FileNotFoundException(e.message ?: "Blocked document path")
        }
    }

    private fun includeFile(result: MatrixCursor, docId: String, file: File) {
        val row = result.newRow()
        val isRoot = docId == ROOT_DOC_ID
        val isDir = file.isDirectory
        var flags = 0
        if (isDir) {
            flags = flags or Document.FLAG_DIR_SUPPORTS_CREATE
        } else if (file.canWrite()) {
            flags = flags or Document.FLAG_SUPPORTS_WRITE
        }
        if (!isRoot) {
            flags = flags or Document.FLAG_SUPPORTS_DELETE or Document.FLAG_SUPPORTS_RENAME
        }
        row.add(Document.COLUMN_DOCUMENT_ID, docId)
        row.add(Document.COLUMN_DISPLAY_NAME, if (isRoot) "Workflows" else file.name)
        row.add(Document.COLUMN_SIZE, if (isDir) 0L else file.length())
        row.add(Document.COLUMN_MIME_TYPE, if (isDir) Document.MIME_TYPE_DIR else guessMimeType(file.name))
        row.add(Document.COLUMN_LAST_MODIFIED, file.lastModified())
        row.add(Document.COLUMN_FLAGS, flags)
    }

    private fun guessMimeType(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        if (ext.isEmpty()) return "application/octet-stream"
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
            ?: when (ext) {
                "json" -> "application/json"
                "csv" -> "text/csv"
                "tsv" -> "text/tab-separated-values"
                "log", "md", "sh" -> "text/plain"
                else -> "application/octet-stream"
            }
    }

    companion object {
        const val ROOT_ID = "pocketdroid_workflows_root"
        const val ROOT_DOC_ID = "workflows"

        private val DEFAULT_ROOT_PROJECTION = arrayOf(
            Root.COLUMN_ROOT_ID,
            Root.COLUMN_FLAGS,
            Root.COLUMN_ICON,
            Root.COLUMN_TITLE,
            Root.COLUMN_SUMMARY,
            Root.COLUMN_DOCUMENT_ID,
        )

        private val DEFAULT_DOCUMENT_PROJECTION = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_LAST_MODIFIED,
            Document.COLUMN_FLAGS,
            Document.COLUMN_SIZE,
        )

        internal fun buildChildDocId(parentDocId: String, name: String): String {
            val safe = validateSingleFileName(name)
            return if (parentDocId == ROOT_DOC_ID) {
                "$ROOT_DOC_ID/$safe"
            } else {
                "$parentDocId/$safe"
            }
        }

        internal fun parentDocIdOf(documentId: String): String {
            val idx = documentId.lastIndexOf('/')
            return if (idx <= 0) ROOT_DOC_ID else documentId.substring(0, idx)
        }

        internal fun validateSingleFileName(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed == "." || trimmed == "..") {
                throw SecurityException("Invalid file name")
            }
            if (trimmed.startsWith('.')) {
                throw SecurityException("Hidden dotfiles are not exposed in Workflows")
            }
            if (trimmed.contains('/') || trimmed.contains('\\') || trimmed.contains('\u0000')) {
                throw SecurityException("Invalid characters in file name")
            }
            return trimmed
        }

        internal fun resolveWorkflowDocumentFile(workflowsRoot: File, documentId: String): File {
            val rootCanonical = workflowsRoot.canonicalFile
            val rootPrefix = withTrailingSeparator(rootCanonical.path)
            if (documentId == ROOT_DOC_ID) return rootCanonical
            if (!documentId.startsWith("$ROOT_DOC_ID/")) {
                throw SecurityException("Document ID outside Workflows root: $documentId")
            }
            val rel = documentId.removePrefix("$ROOT_DOC_ID/")
            val parts = rel.split('/')
            for (part in parts) {
                validateSingleFileName(part)
            }
            val candidate = File(rootCanonical, rel)
            if (Files.isSymbolicLink(candidate.toPath())) {
                throw SecurityException("Symlinks are blocked in Workflows provider")
            }
            val canonical = candidate.canonicalFile
            if (canonical.path != rootCanonical.path && !canonical.path.startsWith(rootPrefix)) {
                throw SecurityException("Path escapes Workflows directory")
            }
            return canonical
        }

        private fun resolveSafeChild(workflowsRoot: File, parent: File, name: String): File {
            val rootCanonical = workflowsRoot.canonicalFile
            val rootPrefix = withTrailingSeparator(rootCanonical.path)
            val target = File(parent, name)
            val canonical = target.canonicalFile
            if (!canonical.path.startsWith(rootPrefix)) {
                throw SecurityException("Path escapes Workflows directory")
            }
            return target
        }

        private fun withTrailingSeparator(path: String): String {
            return if (path.endsWith(File.separator)) path else "$path${File.separator}"
        }
    }
}
