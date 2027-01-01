package com.example.pocketdroid.data

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.core.net.toUri
import com.example.pocketdroid.ModuleRegistry
import com.example.pocketdroid.N8nModule
import com.example.pocketdroid.runtime.ProotExecutor
import com.example.pocketdroid.runtime.RootfsEntry
import com.example.pocketdroid.runtime.RootfsFileManager
import com.example.pocketdroid.runtime.RuntimePaths
import com.example.pocketdroid.runtime.SqliteInspector
import com.example.pocketdroid.runtime.SqliteSnapshot
import com.example.pocketdroid.runtime.SqliteTableData
import com.example.pocketdroid.runtime.XdgLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class FilesRepository(
    context: Context,
    private val paths: RuntimePaths = RuntimePaths(context),
    private val fileManager: RootfsFileManager = RootfsFileManager(
        rootfsDir = paths.rootfsDir,
        isN8nRunning = { ModuleRegistry.findById(N8nModule.MODULE_ID)?.isRunning() == true },
    ),
    private val prootExecutor: ProotExecutor? = null,
    private val isRootfsReadyCheck: () -> Boolean = { paths.isRootfsInstalled() },
    private val isN8nInstalledCheck: () -> Boolean = {
        ModuleRegistry.findById(N8nModule.MODULE_ID)?.isInstalled() == true
    },
    private val workflowCliRunner: (suspend (tag: String, command: String, extraEnv: Map<String, String>) -> Int)? = null,
) {
    private val appContext = context.applicationContext
    private val contentResolver = appContext.contentResolver

    fun isRootfsReady(): Boolean = isRootfsReadyCheck()

    fun isN8nInstalled(): Boolean = isN8nInstalledCheck()

    suspend fun exportAllWorkflows(
        fileName: String = buildExportAllWorkflowsFileName(),
    ): Result<String> = withContext(Dispatchers.IO) {
        runExportAllWorkflows(
            fileName = fileName,
            isRootfsReady = isRootfsReady(),
            isN8nInstalled = isN8nInstalled(),
            runner = ::executeWorkflowCli,
        )
    }

    suspend fun importWorkflowFromFile(
        fileName: String,
    ): Result<String> = withContext(Dispatchers.IO) {
        runImportWorkflowFromFile(
            fileName = fileName,
            isRootfsReady = isRootfsReady(),
            isN8nInstalled = isN8nInstalled(),
            runner = ::executeWorkflowCli,
        )
    }

    private suspend fun executeWorkflowCli(
        command: String,
        extraEnv: Map<String, String>,
    ): Int {
        val customRunner = workflowCliRunner
        if (customRunner != null) {
            return customRunner(WORKFLOW_CLI_TAG, command, extraEnv)
        }
        val executor = prootExecutor
            ?: throw IllegalStateException("PRoot executor is unavailable for workflow CLI.")
        return executor.execBlocking(
            tag = WORKFLOW_CLI_TAG,
            shellCommand = command,
            extraEnv = extraEnv,
            heartbeatIntervalMs = 10_000L,
            heartbeatMessage = { sec -> "Workflow command still running (${sec}s elapsed)…" },
        )
    }

    fun parentPath(alpinePath: String): String = fileManager.parentAlpinePath(alpinePath)

    fun resolveHostFile(alpinePath: String): File = fileManager.resolveSafe(alpinePath)

    suspend fun listDirectory(
        alpinePath: String,
        showHidden: Boolean,
    ): Result<List<RootfsEntry>> = withContext(Dispatchers.IO) {
        fileManager.listDirectory(alpinePath, showHidden)
    }

    fun hasPersistedBackupFolderPermission(phoneFolderUri: String?): Boolean {
        return BackupFolderPermissions.hasReadWritePermission(appContext, phoneFolderUri)
    }

    /**
     * Lists .tar.gz / .tgz archives from the user's linked phone backup folder (newest first).
     * Never creates or scans any folder inside the Alpine rootfs.
     */
    suspend fun listBackups(phoneFolderUri: String?): Result<List<BackupEntry>> = withContext(Dispatchers.IO) {
        if (phoneFolderUri.isNullOrBlank()) {
            return@withContext Result.success(emptyList())
        }
        if (!hasPersistedBackupFolderPermission(phoneFolderUri)) {
            return@withContext Result.failure(
                SecurityException("Backup folder permission was revoked. Please choose your folder again.")
            )
        }
        runCatching {
            val entries = mutableListOf<BackupEntry>()
            val treeUri = phoneFolderUri.toUri()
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
                    entries.add(
                        BackupEntry(
                            id = "saf:$docUri",
                            documentUri = docUri.toString(),
                            fileName = name,
                            sizeBytes = size,
                            lastModifiedMs = modified,
                        )
                    )
                }
            }
            entries.sortedWith(
                compareByDescending<BackupEntry> { BackupBundle.extractBackupSortKey(it.fileName) }
                    .thenByDescending { it.lastModifiedMs }
            )
        }
    }

    suspend fun deleteBackupEntry(entry: BackupEntry): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val deleted = DocumentsContract.deleteDocument(contentResolver, entry.documentUri.toUri())
            if (!deleted) throw IOException("Unable to delete ${entry.fileName}")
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

    companion object {
        private const val WORKFLOW_CLI_TAG = "WorkflowSync"
        private const val LEGACY_WORKFLOW_FILES_PATH = "/root/.n8n-files"

        fun isWorkflowsDirectory(alpinePath: String): Boolean {
            val normalized = alpinePath.trim().trimEnd('/').ifEmpty { "/" }
            return normalized == XdgLayout.WORKFLOWS_GUEST_DIR ||
                normalized == LEGACY_WORKFLOW_FILES_PATH
        }

        fun isWorkflowJsonEntry(currentPath: String, entry: RootfsEntry): Boolean {
            if (entry.isDirectory || entry.isSymlink) return false
            if (!isWorkflowsDirectory(currentPath)) return false
            return N8nModule.sanitizeWorkflowExportFileName(entry.name) != null
        }

        fun buildExportAllWorkflowsFileName(now: Date = Date()): String {
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(now)
            return "workflows-$stamp.json"
        }

        internal suspend fun runExportAllWorkflows(
            fileName: String,
            isRootfsReady: Boolean,
            isN8nInstalled: Boolean,
            runner: suspend (command: String, extraEnv: Map<String, String>) -> Int,
        ): Result<String> {
            if (!isRootfsReady) {
                return Result.failure(
                    IllegalStateException("Set up your server on Home before exporting workflows.")
                )
            }
            if (!isN8nInstalled) {
                return Result.failure(
                    IllegalStateException("Install n8n before exporting workflows.")
                )
            }
            val safeName = N8nModule.sanitizeWorkflowExportFileName(fileName)
                ?: return Result.failure(
                    IllegalArgumentException("Invalid workflow export filename: $fileName")
                )
            return runCatching {
                val cmd = N8nModule.buildExportWorkflowsCommand(safeName)
                val exitCode = runner(cmd, N8nModule.buildWorkflowCliEnv())
                if (exitCode != 0) {
                    throw IOException("Workflow export failed (exit $exitCode). Check Logs for details.")
                }
                safeName
            }
        }

        internal suspend fun runImportWorkflowFromFile(
            fileName: String,
            isRootfsReady: Boolean,
            isN8nInstalled: Boolean,
            runner: suspend (command: String, extraEnv: Map<String, String>) -> Int,
        ): Result<String> {
            if (!isRootfsReady) {
                return Result.failure(
                    IllegalStateException("Set up your server on Home before importing workflows.")
                )
            }
            if (!isN8nInstalled) {
                return Result.failure(
                    IllegalStateException("Install n8n before importing workflows.")
                )
            }
            val safeName = N8nModule.sanitizeWorkflowExportFileName(fileName)
                ?: return Result.failure(
                    IllegalArgumentException("Invalid workflow JSON filename: $fileName")
                )
            return runCatching {
                val cmd = N8nModule.buildImportWorkflowsCommand(safeName)
                val exitCode = runner(cmd, N8nModule.buildWorkflowCliEnv())
                if (exitCode != 0) {
                    throw IOException("Workflow import failed (exit $exitCode). Check Logs for details.")
                }
                safeName
            }
        }
    }
}
