package com.example.pocketdroid.data

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.util.Log
import com.example.pocketdroid.LogStore
import com.example.pocketdroid.ModuleRegistry
import com.example.pocketdroid.ModuleStatus
import com.example.pocketdroid.N8nModule
import com.example.pocketdroid.SupervisorService
import com.example.pocketdroid.runtime.AlpineDiagnostics
import com.example.pocketdroid.runtime.AlpineInstaller
import com.example.pocketdroid.runtime.BundleInstallState
import com.example.pocketdroid.runtime.RuntimeBundleInstaller
import com.example.pocketdroid.runtime.RuntimeBundleManifest
import com.example.pocketdroid.runtime.RuntimePaths
import com.example.pocketdroid.runtime.TarGzArchiver
import com.example.pocketdroid.runtime.TarGzExtractor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class RuntimeRepository(
    context: Context,
    private val paths: RuntimePaths,
    private val installer: AlpineInstaller,
    private val bundleInstaller: RuntimeBundleInstaller,
    private val diagnostics: AlpineDiagnostics,
    private val settingsRepository: SettingsRepository,
    private val modulesRepository: ModulesRepository,
) {
    private val appContext = context.applicationContext

    val alpineState: StateFlow<AlpineInstaller.InstallState> = installer.state
    val bundleState: StateFlow<BundleInstallState> = bundleInstaller.state

    private data class PendingImportSession(
        val tempArchive: File,
        val inspection: BackupInspection,
        val manifest: BackupManifest?,
        val preview: BackupPreview,
    )

    @Volatile
    private var pendingImport: PendingImportSession? = null

    suspend fun checkNativeBinaries(): RuntimePaths.NativeCheckResult = withContext(Dispatchers.IO) {
        paths.checkNativeBinaries()
    }

    suspend fun isRootfsInstalled(): Boolean = withContext(Dispatchers.IO) {
        paths.isRootfsInstalled()
    }

    suspend fun installedAlpineVersion(): String? = withContext(Dispatchers.IO) {
        paths.installedAlpineVersion()
    }

    suspend fun getPathsSummary(): RuntimePathsInfo = withContext(Dispatchers.IO) {
        RuntimePathsInfo(
            nativeLibDir = paths.nativeLibDir.absolutePath,
            rootfsDir = paths.rootfsDir.absolutePath,
            prootTmpDir = paths.prootTmpDir.absolutePath,
        )
    }

    suspend fun installAlpine(forceReinstall: Boolean = false): Result<String> {
        return installer.install(forceReinstall = forceReinstall)
    }

    suspend fun installRuntimeBundle(forceReinstall: Boolean = false): Result<RuntimeBundleManifest> {
        val result = bundleInstaller.install(forceReinstall = forceReinstall)
        if (result.isSuccess) {
            modulesRepository.refreshModules()
        }
        return result
    }

    suspend fun runSmokeTest(): Result<Int> = withContext(Dispatchers.IO) {
        diagnostics.runSmokeTest()
    }

    suspend fun exportFullBackupToUri(destinationUri: Uri): Result<BackupSummary> = withContext(Dispatchers.IO) {
        val tempArchive = File(appContext.cacheDir, EXPORT_TEMP_FILE_NAME)
        try {
            val n8nDir = File(paths.rootfsDir, N8N_DATA_REL_PATH)
            val hasN8nData = n8nDir.exists() && n8nDir.isDirectory
            val enabledModules = ModuleRegistry.modules.associate { module ->
                module.id to ModuleRegistry.isEnabled(module.id)
            }
            val operations = settingsRepository.readOperations(enabledModules)
            val manifest = BackupManifest(
                formatVersion = BackupBundle.CURRENT_FORMAT_VERSION,
                createdAtIso = BackupBundle.buildIsoTimestamp(),
                appVersionName = readAppVersionName(),
                alpineVersion = paths.installedAlpineVersion(),
                n8nVersion = if (hasN8nData) N8nModule.N8N_VERSION else null,
                includesN8nData = hasN8nData,
                operations = operations,
            )
            val manifestBytes = BackupBundle.encodeManifest(manifest).toByteArray(Charsets.UTF_8)

            val entryCount = if (hasN8nData) {
                TarGzArchiver.archiveDirectory(
                    sourceDir = n8nDir,
                    outputFile = tempArchive,
                    excludeDirNames = BACKUP_EXCLUDE_DIRS,
                    rootPrefix = BackupBundle.DATA_ROOT_PREFIX,
                    extraEntries = mapOf(BackupBundle.MANIFEST_ENTRY_NAME to manifestBytes),
                )
            } else {
                val emptyDir = File(appContext.cacheDir, "empty-backup-dir").apply {
                    deleteRecursively()
                    mkdirs()
                }
                try {
                    TarGzArchiver.archiveDirectory(
                        sourceDir = emptyDir,
                        outputFile = tempArchive,
                        extraEntries = mapOf(BackupBundle.MANIFEST_ENTRY_NAME to manifestBytes),
                    )
                } finally {
                    emptyDir.deleteRecursively()
                }
            }

            val outputStream = appContext.contentResolver.openOutputStream(destinationUri, "wt")
                ?: throw IOException("Unable to open selected file for writing")
            outputStream.use { out ->
                FileInputStream(tempArchive).use { input ->
                    input.copyTo(out)
                }
                out.flush()
            }

            val fileName = resolveDisplayName(destinationUri) ?: BackupBundle.buildBackupFileName()
            val sizeBytes = tempArchive.length()
            val sizeKb = (sizeBytes / 1024L).coerceAtLeast(1L)
            val scopeLabel = if (hasN8nData) "n8n data + operations" else "operations only (no n8n data found)"
            LogStore.append(
                TAG,
                "Exported backup ($scopeLabel, $entryCount entries, $sizeKb KB) to $fileName",
                LogStore.Level.INFO,
            )
            Result.success(
                BackupSummary(
                    fileName = fileName,
                    entryCount = entryCount,
                    archiveSizeBytes = sizeBytes,
                    destinationLabel = fileName,
                )
            )
        } catch (e: Exception) {
            val detail = "${e::class.java.simpleName}: ${e.message ?: "unknown error"}"
            Log.e(TAG, "Backup export failed: $detail", e)
            LogStore.append(TAG, "Backup export failed: $detail", LogStore.Level.ERROR)
            Result.failure(IOException(detail, e))
        } finally {
            if (tempArchive.exists()) tempArchive.delete()
        }
    }

    suspend fun exportFullBackupToTree(
        treeUri: Uri,
        maxKeep: Int = ScheduledBackupScheduler.MAX_BACKUPS_TO_KEEP,
    ): Result<BackupSummary> = withContext(Dispatchers.IO) {
        val tempArchive = File(appContext.cacheDir, AUTO_EXPORT_TEMP_FILE_NAME)
        try {
            val n8nDir = File(paths.rootfsDir, N8N_DATA_REL_PATH)
            val hasN8nData = n8nDir.exists() && n8nDir.isDirectory
            val enabledModules = ModuleRegistry.modules.associate { module ->
                module.id to ModuleRegistry.isEnabled(module.id)
            }
            val operations = settingsRepository.readOperations(enabledModules)
            val manifest = BackupManifest(
                formatVersion = BackupBundle.CURRENT_FORMAT_VERSION,
                createdAtIso = BackupBundle.buildIsoTimestamp(),
                appVersionName = readAppVersionName(),
                alpineVersion = paths.installedAlpineVersion(),
                n8nVersion = if (hasN8nData) N8nModule.N8N_VERSION else null,
                includesN8nData = hasN8nData,
                operations = operations,
            )
            val manifestBytes = BackupBundle.encodeManifest(manifest).toByteArray(Charsets.UTF_8)

            val entryCount = if (hasN8nData) {
                TarGzArchiver.archiveDirectory(
                    sourceDir = n8nDir,
                    outputFile = tempArchive,
                    excludeDirNames = BACKUP_EXCLUDE_DIRS,
                    rootPrefix = BackupBundle.DATA_ROOT_PREFIX,
                    extraEntries = mapOf(BackupBundle.MANIFEST_ENTRY_NAME to manifestBytes),
                )
            } else {
                val emptyDir = File(appContext.cacheDir, "empty-auto-backup-dir").apply {
                    deleteRecursively()
                    mkdirs()
                }
                try {
                    TarGzArchiver.archiveDirectory(
                        sourceDir = emptyDir,
                        outputFile = tempArchive,
                        extraEntries = mapOf(BackupBundle.MANIFEST_ENTRY_NAME to manifestBytes),
                    )
                } finally {
                    emptyDir.deleteRecursively()
                }
            }

            val parentDocId = DocumentsContract.getTreeDocumentId(treeUri)
            val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
            val fileName = BackupBundle.buildBackupFileName()
            val targetDocUri = DocumentsContract.createDocument(
                appContext.contentResolver,
                parentDocUri,
                "application/gzip",
                fileName,
            ) ?: throw IOException("Unable to create backup file in selected folder")

            val outputStream = appContext.contentResolver.openOutputStream(targetDocUri, "wt")
                ?: throw IOException("Unable to open destination backup file")
            outputStream.use { out ->
                FileInputStream(tempArchive).use { input ->
                    input.copyTo(out)
                }
                out.flush()
            }

            pruneOldBackupsInTree(treeUri, maxKeep.coerceAtLeast(1))

            val sizeBytes = tempArchive.length()
            val sizeKb = (sizeBytes / 1024L).coerceAtLeast(1L)
            LogStore.append(
                TAG,
                "Exported backup (scheduled, $entryCount entries, $sizeKb KB) to $fileName",
                LogStore.Level.INFO,
            )
            Result.success(
                BackupSummary(
                    fileName = fileName,
                    entryCount = entryCount,
                    archiveSizeBytes = sizeBytes,
                    destinationLabel = fileName,
                )
            )
        } catch (e: Exception) {
            val detail = "${e::class.java.simpleName}: ${e.message ?: "unknown error"}"
            Log.e(TAG, "Scheduled backup failed: $detail", e)
            LogStore.append(TAG, "Scheduled backup failed: $detail", LogStore.Level.ERROR)
            Result.failure(IOException(detail, e))
        } finally {
            if (tempArchive.exists()) tempArchive.delete()
        }
    }

    private fun pruneOldBackupsInTree(treeUri: Uri, maxKeep: Int) {
        try {
            val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, treeDocId)
            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            )
            val backups = mutableListOf<Pair<String, String>>()
            appContext.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                while (cursor.moveToNext()) {
                    val docId = cursor.getString(0) ?: continue
                    val name = cursor.getString(1) ?: continue
                    if (name.startsWith("pocketdroid-backup-") && name.endsWith(".tar.gz")) {
                        backups.add(docId to name)
                    }
                }
            }
            // Filenames contain ISO-sortable yyyyMMdd-HHmmss timestamps.
            val sortedOldestFirst = backups.sortedBy { it.second }
            val excessCount = sortedOldestFirst.size - maxKeep
            if (excessCount > 0) {
                for ((docId, _) in sortedOldestFirst.take(excessCount)) {
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                    runCatching { DocumentsContract.deleteDocument(appContext.contentResolver, docUri) }
                }
            }
        } catch (_: Exception) {
            // Best-effort pruning; never fail a completed backup because cleanup failed.
        }
    }

    suspend fun inspectBackupFromUri(sourceUri: Uri): Result<BackupPreview> = withContext(Dispatchers.IO) {
        clearPendingImport()
        val tempArchive = File(appContext.cacheDir, IMPORT_TEMP_FILE_NAME)
        try {
            val inputStream = appContext.contentResolver.openInputStream(sourceUri)
                ?: throw IOException("Unable to open selected backup file")
            inputStream.use { input ->
                FileOutputStream(tempArchive, false).use { output ->
                    input.copyTo(output)
                }
            }
            if (!tempArchive.isFile || tempArchive.length() == 0L) {
                throw IOException("Selected backup file is empty")
            }

            val entryNames = mutableListOf<String>()
            var manifestJson: String? = null
            BufferedInputStream(FileInputStream(tempArchive)).use { buffered ->
                GzipCompressorInputStream(buffered).use { gzip ->
                    TarArchiveInputStream(gzip).use { tar ->
                        while (true) {
                            val entry: TarArchiveEntry = tar.nextEntry ?: break
                            val normalizedName = entry.name.trim().replace('\\', '/').removePrefix("./")
                            if (BackupBundle.isUnsafeEntryPath(normalizedName)) {
                                throw IOException("Blocked unsafe path in backup archive: ${entry.name}")
                            }
                            entryNames.add(normalizedName)
                            if (normalizedName == BackupBundle.MANIFEST_ENTRY_NAME && entry.isFile) {
                                if (entry.size > BackupBundle.MAX_MANIFEST_BYTES) {
                                    throw IOException("Backup manifest is unexpectedly large")
                                }
                                manifestJson = readLimitedUtf8(tar, BackupBundle.MAX_MANIFEST_BYTES)
                            }
                        }
                    }
                }
            }

            val inspection = BackupBundle.detectBackupLayout(entryNames)
            val manifest = manifestJson?.let { BackupBundle.decodeManifest(it) }
            val operations = manifest?.operations
            val fileName = resolveDisplayName(sourceUri) ?: "backup.tar.gz"
            val preview = BackupPreview(
                fileName = fileName,
                format = inspection.format,
                createdAtIso = manifest?.createdAtIso,
                appVersionName = manifest?.appVersionName,
                alpineVersion = manifest?.alpineVersion,
                n8nVersion = manifest?.n8nVersion,
                hasN8nData = inspection.hasN8nData,
                hasOperations = operations != null,
                operationSummary = operations?.let { BackupBundle.formatOperationsSummary(it) },
                archiveSizeBytes = tempArchive.length(),
            )
            pendingImport = PendingImportSession(
                tempArchive = tempArchive,
                inspection = inspection,
                manifest = manifest,
                preview = preview,
            )
            Result.success(preview)
        } catch (e: Exception) {
            if (tempArchive.exists()) tempArchive.delete()
            val detail = "${e::class.java.simpleName}: ${e.message ?: "unknown error"}"
            Log.e(TAG, "Backup inspection failed: $detail", e)
            LogStore.append(TAG, "Backup inspection failed: $detail", LogStore.Level.ERROR)
            Result.failure(IOException(detail, e))
        }
    }

    suspend fun applyPendingImport(
        restoreData: Boolean,
        restoreOperations: Boolean,
    ): Result<RestoreSummary> = withContext(Dispatchers.IO) {
        val session = pendingImport
            ?: return@withContext Result.failure(IOException("No backup selected for import"))
        val stagingRoot = File(paths.rootfsDir, RESTORE_STAGING_REL_PATH)
        try {
            if (!restoreData && !restoreOperations) {
                throw IOException("Select at least one item to restore (data or operations).")
            }

            // Never overwrite live SQLite files while n8n / SupervisorService is active.
            if (restoreData) {
                val n8nStatus = ModuleRegistry.findById(N8nModule.MODULE_ID)?.status()
                if (SupervisorService.isRunning.value ||
                    n8nStatus == ModuleStatus.RUNNING ||
                    n8nStatus == ModuleStatus.STARTING ||
                    n8nStatus == ModuleStatus.INSTALLING
                ) {
                    throw IOException("Stop the server before importing n8n data.")
                }
            }

            var preRestorePath: String? = null
            var didRestoreData = false
            var didRestoreOps = false

            if (restoreData) {
                if (!session.inspection.hasN8nData || session.inspection.n8nDataRootRelPath == null) {
                    throw IOException("This backup does not contain valid n8n data.")
                }
                val liveDir = File(paths.rootfsDir, N8N_DATA_REL_PATH)
                val backupDir = File(paths.rootfsDir, N8N_PRE_RESTORE_BAK_REL_PATH)
                val parentRoot = liveDir.parentFile
                    ?: throw IOException("Alpine root directory unavailable: ${paths.rootfsDir.absolutePath}")
                if (!parentRoot.exists() && !parentRoot.mkdirs()) {
                    throw IOException("Failed to create /root inside Alpine rootfs.")
                }

                if (stagingRoot.exists()) stagingRoot.deleteRecursively()
                TarGzExtractor.extract(
                    archiveFile = session.tempArchive,
                    targetDir = stagingRoot,
                )

                val extractedDataDir = if (session.inspection.n8nDataRootRelPath.isEmpty()) {
                    stagingRoot
                } else {
                    File(stagingRoot, session.inspection.n8nDataRootRelPath)
                }

                val stagedConfig = File(extractedDataDir, ".n8n/config")
                val stagedDb = File(extractedDataDir, ".n8n/database.sqlite")
                if (!stagedConfig.isFile || stagedConfig.length() == 0L ||
                    !stagedDb.isFile || stagedDb.length() == 0L
                ) {
                    throw IOException("Restored archive is missing valid .n8n/config or .n8n/database.sqlite.")
                }

                // Preserve existing .pocketdroid_installed marker if archive lacked it.
                val liveMarker = File(liveDir, N8N_MARKER_FILE)
                val stagedMarker = File(extractedDataDir, N8N_MARKER_FILE)
                if (!stagedMarker.isFile && liveMarker.isFile) {
                    liveMarker.copyTo(stagedMarker, overwrite = true)
                }

                // If extractedDataDir == stagingRoot (LEGACY_ROOT_CONTENTS), swap stagingRoot directly.
                val dirToSwap = if (extractedDataDir == stagingRoot) {
                    stagingRoot
                } else {
                    val siblingStaged = File(parentRoot, ".n8n-restore-ready")
                    if (siblingStaged.exists()) siblingStaged.deleteRecursively()
                    if (!extractedDataDir.renameTo(siblingStaged)) {
                        extractedDataDir.copyRecursively(siblingStaged, overwrite = true)
                    }
                    siblingStaged
                }

                try {
                    val preBak = BackupBundle.swapDirectoryWithRollback(
                        liveDir = liveDir,
                        stagedDir = dirToSwap,
                        backupDir = backupDir,
                    )
                    preRestorePath = preBak?.absolutePath
                } finally {
                    if (dirToSwap != stagingRoot && dirToSwap.exists()) {
                        dirToSwap.deleteRecursively()
                    }
                }
                didRestoreData = true
            }

            if (restoreOperations) {
                val operations = session.manifest?.operations
                    ?: throw IOException("This backup does not contain Pocket Droid operations/settings.")
                settingsRepository.applyOperations(operations)
                for ((moduleId, enabled) in operations.enabledModules) {
                    ModuleRegistry.setEnabled(moduleId, enabled)
                }
                didRestoreOps = true
            }

            modulesRepository.refreshModules()
            LogStore.append(
                TAG,
                "Import completed (data=$didRestoreData, operations=$didRestoreOps)" +
                    if (preRestorePath != null) " • previous data kept at $preRestorePath" else "",
                LogStore.Level.INFO,
            )
            Result.success(
                RestoreSummary(
                    restoredData = didRestoreData,
                    restoredOperations = didRestoreOps,
                    preRestoreBackupPath = preRestorePath,
                )
            )
        } catch (e: Exception) {
            val detail = "${e::class.java.simpleName}: ${e.message ?: "unknown error"}"
            Log.e(TAG, "Backup import failed: $detail", e)
            LogStore.append(TAG, "Backup import failed: $detail", LogStore.Level.ERROR)
            Result.failure(IOException(detail, e))
        } finally {
            if (stagingRoot.exists()) stagingRoot.deleteRecursively()
            clearPendingImport()
        }
    }

    fun clearPendingImport() {
        val current = pendingImport
        pendingImport = null
        if (current != null && current.tempArchive.exists()) {
            current.tempArchive.delete()
        }
    }

    suspend fun backupN8nData(): Result<String> = withContext(Dispatchers.IO) {
        try {
            val n8nDir = File(paths.rootfsDir, N8N_DATA_REL_PATH)
            if (!n8nDir.exists() || !n8nDir.isDirectory) {
                throw IOException("n8n data folder not found at ${n8nDir.absolutePath}")
            }
            val (backupDir, usedFallback) = resolveWritableBackupDir(
                externalFilesRoot = appContext.getExternalFilesDir(null),
                internalFilesRoot = appContext.filesDir,
                subDirName = BACKUPS_DIR_NAME,
            )
            if (usedFallback) {
                LogStore.append(
                    TAG,
                    "External backups folder unavailable; saving backup to internal app storage: ${backupDir.absolutePath}",
                    LogStore.Level.WARN,
                )
            }
            val enabledModules = ModuleRegistry.modules.associate { module ->
                module.id to ModuleRegistry.isEnabled(module.id)
            }
            val manifest = BackupManifest(
                formatVersion = BackupBundle.CURRENT_FORMAT_VERSION,
                createdAtIso = BackupBundle.buildIsoTimestamp(),
                appVersionName = readAppVersionName(),
                alpineVersion = paths.installedAlpineVersion(),
                n8nVersion = N8nModule.N8N_VERSION,
                includesN8nData = true,
                operations = settingsRepository.readOperations(enabledModules),
            )
            val outputFile = File(backupDir, BackupBundle.buildBackupFileName())

            val entryCount = TarGzArchiver.archiveDirectory(
                sourceDir = n8nDir,
                outputFile = outputFile,
                excludeDirNames = BACKUP_EXCLUDE_DIRS,
                rootPrefix = BackupBundle.DATA_ROOT_PREFIX,
                extraEntries = mapOf(
                    BackupBundle.MANIFEST_ENTRY_NAME to
                        BackupBundle.encodeManifest(manifest).toByteArray(Charsets.UTF_8)
                ),
            )
            val savedPath = outputFile.absolutePath
            val sizeKb = (outputFile.length() / 1024L).coerceAtLeast(1L)
            LogStore.append(
                TAG,
                "Backed up n8n data + operations ($entryCount entries, $sizeKb KB, excluding .cache) to $savedPath",
                LogStore.Level.INFO,
            )
            Result.success(savedPath)
        } catch (e: Exception) {
            val detail = "${e::class.java.simpleName}: ${e.message ?: "unknown error"}"
            Log.e(TAG, "n8n backup failed: $detail", e)
            LogStore.append(TAG, "n8n backup failed: $detail", LogStore.Level.ERROR)
            Result.failure(IOException(detail, e))
        }
    }

    private fun readAppVersionName(): String {
        return try {
            appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionName ?: "1.0.0"
        } catch (_: Exception) {
            "1.0.0"
        }
    }

    private fun resolveDisplayName(uri: Uri): String? {
        return try {
            appContext.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            } ?: uri.lastPathSegment
        } catch (_: Exception) {
            uri.lastPathSegment
        }
    }

    private fun readLimitedUtf8(input: TarArchiveInputStream, maxBytes: Int): String {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            total += read
            if (total > maxBytes) {
                throw IOException("Backup manifest exceeded max allowed size ($maxBytes bytes)")
            }
            out.write(buffer, 0, read)
        }
        return out.toString(Charsets.UTF_8.name())
    }

    companion object {
        private const val TAG = "Backup"
        private const val N8N_DATA_REL_PATH = "root/.n8n"
        private const val N8N_PRE_RESTORE_BAK_REL_PATH = "root/.n8n.pre-restore-bak"
        private const val RESTORE_STAGING_REL_PATH = "root/.n8n-restore-staging"
        private const val N8N_MARKER_FILE = ".pocketdroid_installed"
        private const val BACKUPS_DIR_NAME = "backups"
        private const val EXPORT_TEMP_FILE_NAME = "pocketdroid-backup-export.tmp.tar.gz"
        private const val AUTO_EXPORT_TEMP_FILE_NAME = "pocketdroid-backup-auto-export.tmp.tar.gz"
        private const val IMPORT_TEMP_FILE_NAME = "pocketdroid-backup-import.tmp.tar.gz"
        internal val BACKUP_EXCLUDE_DIRS = setOf(".cache")

        internal fun resolveWritableBackupDir(
            externalFilesRoot: File?,
            internalFilesRoot: File,
            subDirName: String = BACKUPS_DIR_NAME,
        ): Pair<File, Boolean> {
            if (externalFilesRoot != null) {
                val candidate = File(externalFilesRoot, subDirName)
                if (tryEnsureWritableDir(candidate)) {
                    return candidate to false
                }
            }
            val fallback = File(internalFilesRoot, subDirName)
            if (!tryEnsureWritableDir(fallback)) {
                throw IOException("Failed to create writable backup directory: ${fallback.absolutePath}")
            }
            return fallback to true
        }

        private fun tryEnsureWritableDir(dir: File): Boolean {
            return try {
                if (!dir.exists() && !dir.mkdirs()) {
                    return false
                }
                dir.isDirectory && dir.canWrite()
            } catch (_: SecurityException) {
                false
            }
        }
    }
}

data class RuntimePathsInfo(
    val nativeLibDir: String,
    val rootfsDir: String,
    val prootTmpDir: String,
)
