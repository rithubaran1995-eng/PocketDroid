package com.example.pocketdroid.data

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.core.net.toUri
import com.example.pocketdroid.ModuleRegistry
import com.example.pocketdroid.N8nModule
import com.example.pocketdroid.runtime.RootfsEntry
import com.example.pocketdroid.runtime.RootfsFileManager
import com.example.pocketdroid.runtime.RuntimePaths
import com.example.pocketdroid.runtime.SqliteInspector
import com.example.pocketdroid.runtime.SqliteSnapshot
import com.example.pocketdroid.runtime.SqliteTableData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

class FilesRepository(
    context: Context,
    private val paths: RuntimePaths = RuntimePaths(context),
    private val fileManager: RootfsFileManager = RootfsFileManager(
        rootfsDir = paths.rootfsDir,
        isN8nRunning = { ModuleRegistry.findById(N8nModule.MODULE_ID)?.isRunning() == true },
    ),
) {
    private val appContext = context.applicationContext
    private val contentResolver = appContext.contentResolver

    fun isRootfsReady(): Boolean = paths.isRootfsInstalled()

    fun parentPath(alpinePath: String): String = fileManager.parentAlpinePath(alpinePath)

    fun resolveHostFile(alpinePath: String): File = fileManager.resolveSafe(alpinePath)

    suspend fun listDirectory(
        alpinePath: String,
        showHidden: Boolean,
    ): Result<List<RootfsEntry>> = withContext(Dispatchers.IO) {
        fileManager.listDirectory(alpinePath, showHidden)
    }

    /**
     * Lists all n8n app backups from internal /root/backups/n8n, legacy /root/backups,
     * and (if configured) the persisted external SAF phone backup folder, sorted newest first.
     */
    suspend fun listBackups(phoneFolderUri: String?): List<BackupEntry> = withContext(Dispatchers.IO) {
        val entries = mutableListOf<BackupEntry>()

        // Ensure per-app and root backup dirs exist lazily.
        val n8nBackupDir = File(paths.rootfsDir, BackupBundle.N8N_BACKUPS_REL_PATH).apply { mkdirs() }
        val legacyBackupDir = File(paths.rootfsDir, BackupBundle.LEGACY_BACKUPS_REL_PATH).apply { mkdirs() }

        collectLocalBackups(n8nBackupDir, BackupBundle.N8N_BACKUPS_ALPINE_PATH, entries)
        collectLocalBackups(legacyBackupDir, BackupBundle.BACKUPS_ALPINE_PATH, entries)

        if (!phoneFolderUri.isNullOrBlank()) {
            collectPhoneFolderBackups(phoneFolderUri.toUri(), entries)
        }

        entries.sortedWith(
            compareByDescending<BackupEntry> { BackupBundle.extractBackupSortKey(it.fileName) }
                .thenByDescending { it.lastModifiedMs }
        )
    }

    private fun collectLocalBackups(
        dir: File,
        alpineBasePath: String,
        out: MutableList<BackupEntry>,
    ) {
        val children = dir.listFiles() ?: return
        for (file in children) {
            if (!file.isFile) continue
            val name = file.name
            if (!BackupBundle.isBackupFileName(name) &&
                !name.lowercase().endsWith(".tar.gz") &&
                !name.lowercase().endsWith(".tgz")
            ) {
                continue
            }
            val alpinePath = "$alpineBasePath/$name"
            out.add(
                BackupEntry(
                    id = "internal:$alpinePath",
                    fileName = name,
                    sizeBytes = file.length(),
                    lastModifiedMs = file.lastModified(),
                    location = BackupLocation.INTERNAL,
                    alpinePath = alpinePath,
                )
            )
        }
    }

    private fun collectPhoneFolderBackups(
        treeUri: Uri,
        out: MutableList<BackupEntry>,
    ) {
        try {
            val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, treeDocId)
            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            )
            contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                while (cursor.moveToNext()) {
                    val docId = cursor.getString(0) ?: continue
                    val name = cursor.getString(1) ?: continue
                    val lower = name.lowercase()
                    if (!BackupBundle.isBackupFileName(name) &&
                        !lower.endsWith(".tar.gz") &&
                        !lower.endsWith(".tgz")
                    ) {
                        continue
                    }
                    val size = if (cursor.isNull(2)) 0L else cursor.getLong(2)
                    val modified = if (cursor.isNull(3)) 0L else cursor.getLong(3)
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                    out.add(
                        BackupEntry(
                            id = "saf:$docUri",
                            fileName = name,
                            sizeBytes = size,
                            lastModifiedMs = modified,
                            location = BackupLocation.PHONE_FOLDER,
                            documentUri = docUri.toString(),
                        )
                    )
                }
            }
        } catch (_: Exception) {
            // Permission may have been revoked or folder moved; still show internal backups cleanly.
        }
    }

    suspend fun deleteBackupEntry(entry: BackupEntry): Result<Unit> = withContext(Dispatchers.IO) {
        when (entry.location) {
            BackupLocation.INTERNAL -> {
                val path = entry.alpinePath
                    ?: return@withContext Result.failure(IOException("Missing internal backup path"))
                fileManager.delete(path)
            }
            BackupLocation.PHONE_FOLDER -> {
                val uriRaw = entry.documentUri
                    ?: return@withContext Result.failure(IOException("Missing phone backup document URI"))
                runCatching {
                    val deleted = DocumentsContract.deleteDocument(contentResolver, uriRaw.toUri())
                    if (!deleted) throw IOException("Unable to delete ${entry.fileName}")
                }
            }
        }
    }

    suspend fun createDirectory(
        parentAlpinePath: String,
        name: String,
    ): Result<String> = withContext(Dispatchers.IO) {
        fileManager.createDirectory(parentAlpinePath, name)
    }

    suspend fun createFile(
        parentAlpinePath: String,
        name: String,
    ): Result<String> = withContext(Dispatchers.IO) {
        fileManager.createFile(parentAlpinePath, name)
    }

    suspend fun rename(
        alpinePath: String,
        newName: String,
    ): Result<String> = withContext(Dispatchers.IO) {
        fileManager.rename(alpinePath, newName)
    }

    suspend fun delete(alpinePath: String): Result<Unit> = withContext(Dispatchers.IO) {
        fileManager.delete(alpinePath)
    }

    suspend fun readTextFile(alpinePath: String): Result<String> = withContext(Dispatchers.IO) {
        fileManager.readTextFile(alpinePath)
    }

    suspend fun writeTextFile(
        alpinePath: String,
        content: String,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        fileManager.writeTextFile(alpinePath, content)
    }

    suspend fun importFromUri(
        parentAlpinePath: String,
        uri: Uri,
    ): Result<String> = withContext(Dispatchers.IO) {
        val displayName = resolveDisplayName(uri) ?: "imported_file"
        val stream = contentResolver.openInputStream(uri)
            ?: return@withContext Result.failure(IOException("Unable to open selected file"))
        stream.use { input ->
            fileManager.importFromStream(parentAlpinePath, displayName, input)
        }
    }

    suspend fun exportToUri(
        alpinePath: String,
        uri: Uri,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val stream = contentResolver.openOutputStream(uri)
            ?: return@withContext Result.failure(IOException("Unable to open destination file"))
        stream.use { output ->
            fileManager.exportToStream(alpinePath, output)
        }
    }

    suspend fun exportFolderAsZipToUri(
        alpinePath: String,
        uri: Uri,
    ): Result<Int> = withContext(Dispatchers.IO) {
        val stream = contentResolver.openOutputStream(uri, "wt")
            ?: return@withContext Result.failure(IOException("Unable to open destination ZIP file"))
        stream.use { output ->
            fileManager.exportDirectoryAsZip(alpinePath, output)
        }
    }

    suspend fun openSqliteSnapshot(alpinePath: String): Result<SqliteSnapshot> = withContext(Dispatchers.IO) {
        runCatching {
            val hostFile = fileManager.resolveSafe(alpinePath)
            SqliteInspector.openSnapshot(
                sourceFile = hostFile,
                cacheBaseDir = appContext.cacheDir,
                displayName = hostFile.name,
            )
        }
    }

    suspend fun readSqliteTableRows(
        snapshot: SqliteSnapshot,
        tableName: String,
        limit: Int = SqliteInspector.DEFAULT_ROW_LIMIT,
    ): Result<SqliteTableData> = withContext(Dispatchers.IO) {
        runCatching {
            SqliteInspector.readTableRows(snapshot, tableName, limit)
        }
    }

    fun closeSqliteSnapshot(snapshot: SqliteSnapshot?) {
        SqliteInspector.closeSnapshot(snapshot)
    }

    private fun resolveDisplayName(uri: Uri): String? {
        return try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx) else null
                } else {
                    null
                }
            }
        } catch (_: Exception) {
            null
        } ?: uri.lastPathSegment?.substringAfterLast('/')
    }
}
