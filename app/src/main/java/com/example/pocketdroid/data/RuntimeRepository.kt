package com.example.pocketdroid.data

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.system.Os
import android.util.Log
import com.example.pocketdroid.AppBackupSpec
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

class RuntimeRepository(
    context: Context,
    private val paths: RuntimePaths,
    private val installer: AlpineInstaller,
    private val bundleInstaller: RuntimeBundleInstaller,
    private val diagnostics: AlpineDiagnostics,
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

    private fun resolveN8nBackupSpec(): AppBackupSpec {
        return ModuleRegistry.findById(N8nModule.MODULE_ID)?.backupSpec ?: AppBackupSpec(
            moduleId = N8nModule.MODULE_ID,
            displayName = "n8n",
            includePaths = listOf("/root/.n8n", "/root/.n8n-files"),
            excludeSubpaths = listOf("/root/.n8n/.cache"),
            internalBackupDir = BackupBundle.N8N_BACKUPS_ALPINE_PATH,
        )
    }

    private fun buildAppDataBackupArchive(
        outputFile: File,
        spec: AppBackupSpec = resolveN8nBackupSpec(),
    ): Pair<Int, Boolean> {
        val archiveRoots = mutableListOf<TarGzArchiver.ArchiveRoot>()
        var hasN8nData = false
        var hasWorkflowFiles = false

        for (alpinePath in spec.includePaths) {
            val normalized = alpinePath.trim().trimEnd('/')
            // Never archive backups folders recursively.
            if (normalized == BackupBundle.BACKUPS_ALPINE_PATH ||
                normalized.startsWith("${BackupBundle.BACKUPS_ALPINE_PATH}/")
            ) {
                continue
            }
            val relPath = normalized.removePrefix("/")
            val hostDir = File(paths.rootfsDir, relPath)
            if (!hostDir.exists() || !hostDir.isDirectory) continue

            val excludes = spec.excludeSubpaths
                .filter { it.startsWith("$normalized/") }
                .map { it.removePrefix("$normalized/").substringBefore('/') }
                .filter { it.isNotBlank() }
                .toMutableSet()
            excludes.add("backups")

            val prefix = when (normalized) {
                "/root/.n8n" -> {
                    hasN8nData = true
                    BackupBundle.DATA_ROOT_PREFIX
                }
                "/root/.n8n-files" -> {
                    hasWorkflowFiles = true
                    BackupBundle.WORKFLOW_FILES_ROOT_PREFIX
                }
                else -> relPath.replace('/', '-')
            }
            archiveRoots.add(
                TarGzArchiver.ArchiveRoot(
                    sourceDir = hostDir,
                    rootPrefix = prefix,
                    excludeDirNames = excludes,
                )
            )
        }

        if (!hasN8nData) {
            throw IOException("n8n data folder not found at /root/.n8n")
        }

        val manifest = BackupManifest(
            formatVersion = BackupBundle.CURRENT_FORMAT_VERSION,
            scope = BackupBundle.APP_DATA_SCOPE,
            modules = listOf(spec.moduleId),
            createdAtIso = BackupBundle.buildIsoTimestamp(),
            appVersionName = readAppVersionName(),
            alpineVersion = paths.installedAlpineVersion(),
            n8nVersion = N8nModule.N8N_VERSION,
            includesN8nData = true,
            includesWorkflowFiles = hasWorkflowFiles,
            operations = null,
        )
        val manifestBytes = BackupBundle.encodeManifest(manifest).toByteArray(Charsets.UTF_8)
        val entryCount = TarGzArchiver.archiveDirectories(
            roots = archiveRoots,
            outputFile = outputFile,
            extraEntries = mapOf(BackupBundle.MANIFEST_ENTRY_NAME to manifestBytes),
        )
        return entryCount to hasWorkflowFiles
    }

    /**
     * Creates a local app-data-only backup inside the module's isolated backup folder
     * (/root/backups/n8n/n8n-backup-YYYYMMDD-HHMMSS.tar.gz), pruning ONLY after write succeeds.
     */
    suspend fun createLocalAppDataBackup(
        pruneMaxKeep: Int? = null,
    ): Result<BackupSummary> = withContext(Dispatchers.IO) {
        try {
            val spec = resolveN8nBackupSpec()
            val backupRelPath = spec.internalBackupDir.removePrefix("/")
            val backupDir = File(paths.rootfsDir, backupRelPath).apply {
                if (!exists() && !mkdirs()) {
                    throw IOException("Failed to create backup directory: ${spec.internalBackupDir}")
                }
            }
            val fileName = BackupBundle.buildBackupFileName()
            val outputFile = File(backupDir, fileName)
            val (entryCount, hasWorkflowFiles) = buildAppDataBackupArchive(outputFile, spec)

            // Prune older archives ONLY after the new backup wrote successfully.
            if (pruneMaxKeep != null) {
                pruneLocalBackups(pruneMaxKeep)
            }

            val sizeBytes = outputFile.length()
            val sizeKb = (sizeBytes / 1024L).coerceAtLeast(1L)
            val displayPath = "${spec.internalBackupDir}/$fileName"
            val wfLabel = if (hasWorkflowFiles) " + workflow files" else ""
            LogStore.append(
                TAG,
                "Backed up n8n app data$wfLabel ($entryCount entries, $sizeKb KB, excluding .cache) to $displayPath",
                LogStore.Level.INFO,
            )
            Result.success(
                BackupSummary(
                    fileName = fileName,
                    entryCount = entryCount,
                    archiveSizeBytes = sizeBytes,
                    destinationLabel = displayPath,
                    includesWorkflowFiles = hasWorkflowFiles,
                )
            )
        } catch (e: Exception) {
            val detail = "${e::class.java.simpleName}: ${e.message ?: "unknown error"}"
            Log.e(TAG, "Local n8n backup failed: $detail", e)
            LogStore.append(TAG, "Backup failed: $detail", LogStore.Level.ERROR)
            Result.failure(IOException(detail, e))
        }
    }

    private fun pruneLocalBackups(maxKeep: Int) {
        try {
            val n8nDir = File(paths.rootfsDir, BackupBundle.N8N_BACKUPS_REL_PATH)
            val legacyDir = File(paths.rootfsDir, BackupBundle.LEGACY_BACKUPS_REL_PATH)
            val allFiles = buildList {
                n8nDir.listFiles()?.filter { it.isFile && BackupBundle.isBackupFileName(it.name) }?.let(::addAll)
                legacyDir.listFiles()?.filter { it.isFile && BackupBundle.isBackupFileName(it.name) }?.let(::addAll)
            }
            val namesToDelete = BackupBundle.selectBackupsToPrune(allFiles.map { it.name }, maxKeep).toSet()
            for (file in allFiles) {
                if (file.name in namesToDelete) {
                    runCatching { file.delete() }
                }
            }
        } catch (_: Exception) {
            // Best-effort pruning; never fail a completed backup.
        }
    }

    suspend fun exportAppDataBackupToUri(destinationUri: Uri): Result<BackupSummary> = withContext(Dispatchers.IO) {
        val tempArchive = File(appContext.cacheDir, EXPORT_TEMP_FILE_NAME)
        try {
            val (entryCount, hasWorkflowFiles) = buildAppDataBackupArchive(tempArchive)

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
            val wfLabel = if (hasWorkflowFiles) " + workflow files" else ""
            LogStore.append(
                TAG,
                "Exported backup (n8n app data$wfLabel, $entryCount entries, $sizeKb KB) to $fileName",
                LogStore.Level.INFO,
            )
            Result.success(
                BackupSummary(
                    fileName = fileName,
                    entryCount = entryCount,
                    archiveSizeBytes = sizeBytes,
                    destinationLabel = fileName,
                    includesWorkflowFiles = hasWorkflowFiles,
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

    suspend fun exportAppDataBackupToTree(
        treeUri: Uri,
        maxKeep: Int = ScheduledBackupScheduler.MAX_BACKUPS_TO_KEEP,
    ): Result<BackupSummary> = withContext(Dispatchers.IO) {
        val tempArchive = File(appContext.cacheDir, AUTO_EXPORT_TEMP_FILE_NAME)
        try {
            val (entryCount, hasWorkflowFiles) = buildAppDataBackupArchive(tempArchive)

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

            // Prune older archives ONLY after the new archive finished writing.
            pruneOldBackupsInTree(treeUri, maxKeep.coerceAtLeast(1))

            val sizeBytes = tempArchive.length()
            val sizeKb = (sizeBytes / 1024L).coerceAtLeast(1L)
            LogStore.append(
                TAG,
                "Exported backup (scheduled n8n app data, $entryCount entries, $sizeKb KB) to $fileName",
                LogStore.Level.INFO,
            )
            Result.success(
                BackupSummary(
                    fileName = fileName,
                    entryCount = entryCount,
                    archiveSizeBytes = sizeBytes,
                    destinationLabel = fileName,
                    includesWorkflowFiles = hasWorkflowFiles,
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
                    if (BackupBundle.isBackupFileName(name)) {
                        backups.add(docId to name)
                    }
                }
            }
            val namesToDelete = BackupBundle.selectBackupsToPrune(backups.map { it.second }, maxKeep).toSet()
            for ((docId, name) in backups) {
                if (name in namesToDelete) {
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                    runCatching { DocumentsContract.deleteDocument(appContext.contentResolver, docUri) }
                }
            }
        } catch (_: Exception) {
            // Best-effort pruning; never fail a completed backup.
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
            inspectArchiveFile(tempArchive, resolveDisplayName(sourceUri) ?: "backup.tar.gz")
        } catch (e: Exception) {
            if (tempArchive.exists()) tempArchive.delete()
            val detail = "${e::class.java.simpleName}: ${e.message ?: "unknown error"}"
            Log.e(TAG, "Backup inspection failed: $detail", e)
            LogStore.append(TAG, "Backup inspection failed: $detail", LogStore.Level.ERROR)
            Result.failure(IOException(detail, e))
        }
    }

    suspend fun inspectBackupFromFile(
        sourceFile: File,
        displayName: String = sourceFile.name,
    ): Result<BackupPreview> = withContext(Dispatchers.IO) {
        clearPendingImport()
        val tempArchive = File(appContext.cacheDir, IMPORT_TEMP_FILE_NAME)
        try {
            if (!sourceFile.isFile || sourceFile.length() == 0L) {
                throw IOException("Selected backup file is empty or missing")
            }
            FileInputStream(sourceFile).use { input ->
                FileOutputStream(tempArchive, false).use { output ->
                    input.copyTo(output)
                }
            }
            inspectArchiveFile(tempArchive, displayName)
        } catch (e: Exception) {
            if (tempArchive.exists()) tempArchive.delete()
            val detail = "${e::class.java.simpleName}: ${e.message ?: "unknown error"}"
            Log.e(TAG, "Backup inspection failed: $detail", e)
            LogStore.append(TAG, "Backup inspection failed: $detail", LogStore.Level.ERROR)
            Result.failure(IOException(detail, e))
        }
    }

    private fun inspectArchiveFile(
        tempArchive: File,
        fileName: String,
    ): Result<BackupPreview> {
        if (!tempArchive.isFile || tempArchive.length() == 0L) {
            throw IOException("Selected backup file is empty")
        }
        val entryNames = mutableListOf<String>()
        var manifestJson: String? = null
        var hasLegacyOpsFile = false
        BufferedInputStream(FileInputStream(tempArchive)).use { buffered ->
            GzipCompressorInputStream(buffered).use { gzip ->
                TarArchiveInputStream(gzip).use { tar ->
                    while (true) {
                        val entry: TarArchiveEntry = tar.nextEntry ?: break
                        val normalizedName = entry.name.trim().replace('\\', '/').removePrefix("./")
                        if (BackupBundle.isUnsafeEntryPath(normalizedName)) {
                            throw IOException("Blocked unsafe path in backup archive: ${entry.name}")
                        }
                        if (normalizedName == "operations.json") {
                            hasLegacyOpsFile = true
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
        val preview = BackupPreview(
            fileName = fileName,
            format = inspection.format,
            createdAtIso = manifest?.createdAtIso,
            appVersionName = manifest?.appVersionName,
            alpineVersion = manifest?.alpineVersion,
            n8nVersion = manifest?.n8nVersion,
            hasN8nData = inspection.hasN8nData,
            hasWorkflowFiles = inspection.hasWorkflowFiles,
            hasLegacySettingsIgnored = hasLegacyOpsFile || manifest?.operations != null,
            archiveSizeBytes = tempArchive.length(),
        )
        pendingImport = PendingImportSession(
            tempArchive = tempArchive,
            inspection = inspection,
            manifest = manifest,
            preview = preview,
        )
        return Result.success(preview)
    }

    /**
     * Restores strictly n8n app data (/root/.n8n and optional /root/.n8n-files).
     * Never modifies PocketDroid settings and silently ignores legacy operations metadata.
     */
    suspend fun applyPendingImport(): Result<RestoreSummary> = withContext(Dispatchers.IO) {
        val session = pendingImport
            ?: return@withContext Result.failure(IOException("No backup selected for restore"))
        val stagingRoot = File(paths.rootfsDir, RESTORE_STAGING_REL_PATH)
        try {
            // Never overwrite live SQLite files while n8n / SupervisorService is active.
            val n8nStatus = ModuleRegistry.findById(N8nModule.MODULE_ID)?.status()
            if (SupervisorService.isRunning.value ||
                n8nStatus == ModuleStatus.RUNNING ||
                n8nStatus == ModuleStatus.STARTING ||
                n8nStatus == ModuleStatus.INSTALLING
            ) {
                throw IOException("Stop n8n before restoring app data")
            }

            if (!session.inspection.hasN8nData || session.inspection.n8nDataRootRelPath == null) {
                throw IOException("This backup does not contain valid n8n app data.")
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

            // Reject any restored top-level artifacts outside declared app workspace roots.
            val dataRelPath = session.inspection.n8nDataRootRelPath
            val extractedDataDir = if (dataRelPath.isEmpty()) {
                stagingRoot
            } else {
                File(stagingRoot, dataRelPath)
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

            // Move n8n-data atomically into /root/.n8n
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

            val preRestorePath: String?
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

            // Enforce chmod 600 on /root/.n8n/.n8n/config (encryption key file).
            val liveConfig = File(liveDir, ".n8n/config")
            if (liveConfig.isFile) {
                liveConfig.setReadable(false, false)
                liveConfig.setReadable(true, true)
                liveConfig.setWritable(false, false)
                liveConfig.setWritable(true, true)
                runCatching { Os.chmod(liveConfig.absolutePath, 384) } // 0600
            }

            // Restore /root/.n8n-files if present in the archive (only inside declared workspace).
            var restoredWorkflowFiles = false
            val wfRelPath = session.inspection.workflowFilesRootRelPath
            if (wfRelPath != null) {
                val extractedWfDir = File(stagingRoot, wfRelPath)
                if (extractedWfDir.isDirectory) {
                    val liveWfDir = File(paths.rootfsDir, N8N_FILES_REL_PATH)
                    val wfBackupDir = File(paths.rootfsDir, N8N_FILES_PRE_RESTORE_BAK_REL_PATH)
                    val siblingWf = File(parentRoot, ".n8n-files-restore-ready")
                    if (siblingWf.exists()) siblingWf.deleteRecursively()
                    if (!extractedWfDir.renameTo(siblingWf)) {
                        extractedWfDir.copyRecursively(siblingWf, overwrite = true)
                    }
                    try {
                        BackupBundle.swapDirectoryWithRollback(
                            liveDir = liveWfDir,
                            stagedDir = siblingWf,
                            backupDir = wfBackupDir,
                        )
                        restoredWorkflowFiles = true
                    } finally {
                        if (siblingWf.exists()) siblingWf.deleteRecursively()
                    }
                }
            }

            modulesRepository.refreshModules()
            LogStore.append(
                TAG,
                "Restore complete (n8n data" +
                    (if (restoredWorkflowFiles) " + workflow files" else "") +
                    "; PocketDroid settings unchanged)" +
                    if (preRestorePath != null) " • previous data kept at $preRestorePath" else "",
                LogStore.Level.INFO,
            )
            Result.success(
                RestoreSummary(
                    restoredData = true,
                    restoredWorkflowFiles = restoredWorkflowFiles,
                    preRestoreBackupPath = preRestorePath,
                )
            )
        } catch (e: Exception) {
            val detail = "${e::class.java.simpleName}: ${e.message ?: "unknown error"}"
            Log.e(TAG, "Backup restore failed: $detail", e)
            LogStore.append(TAG, "Backup restore failed: $detail", LogStore.Level.ERROR)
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
        private const val N8N_FILES_REL_PATH = "root/.n8n-files"
        private const val N8N_PRE_RESTORE_BAK_REL_PATH = "root/.n8n.pre-restore-bak"
        private const val N8N_FILES_PRE_RESTORE_BAK_REL_PATH = "root/.n8n-files.pre-restore-bak"
        private const val RESTORE_STAGING_REL_PATH = "root/.n8n-restore-staging"
        private const val N8N_MARKER_FILE = ".pocketdroid_installed"
        private const val EXPORT_TEMP_FILE_NAME = "n8n-backup-export.tmp.tar.gz"
        private const val AUTO_EXPORT_TEMP_FILE_NAME = "n8n-backup-auto-export.tmp.tar.gz"
        private const val IMPORT_TEMP_FILE_NAME = "n8n-backup-import.tmp.tar.gz"
    }
}

data class RuntimePathsInfo(
    val nativeLibDir: String,
    val rootfsDir: String,
    val prootTmpDir: String,
)
