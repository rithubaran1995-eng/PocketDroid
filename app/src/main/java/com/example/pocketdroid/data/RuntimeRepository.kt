package com.example.pocketdroid.data

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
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
import com.example.pocketdroid.runtime.XdgLayout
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
            prootShmDir = paths.prootShmDir.absolutePath,
        )
    }

    suspend fun installAlpine(forceReinstall: Boolean = false): Result<String> {
        val result = installer.install(forceReinstall = forceReinstall)
        if (result.isSuccess) {
            modulesRepository.invalidateInstalledCache()
        }
        return result
    }

    suspend fun installRuntimeBundle(forceReinstall: Boolean = false): Result<RuntimeBundleManifest> {
        val result = bundleInstaller.install(forceReinstall = forceReinstall)
        if (result.isSuccess) {
            modulesRepository.invalidateInstalledCache()
            modulesRepository.refreshModules()
        }
        return result
    }

    suspend fun runSmokeTest(): Result<Int> = withContext(Dispatchers.IO) {
        diagnostics.runSmokeTest()
    }

    suspend fun clearN8nBinaryCache(): Result<Long> = withContext(Dispatchers.IO) {
        runCatching {
            val binaryDir = resolveN8nBinaryDataDir()
            clearRegularFilesNoFollow(binaryDir)
        }
    }

    suspend fun getStorageBreakdown(): StorageBreakdown = withContext(Dispatchers.IO) {
        val dbDir = File(resolveN8nDataDir(), ".n8n")
        val dbBytes = N8N_DATABASE_FILES.sumOf { name ->
            measureRegularFileBytesNoFollow(File(dbDir, name))
        }
        StorageBreakdown(
            n8nDatabaseBytes = dbBytes,
            binaryCacheBytes = measureDirectoryBytesNoFollow(resolveN8nBinaryDataDir()),
            v8CompileCacheBytes = measureDirectoryBytesNoFollow(resolveN8nV8CacheDir()),
            appLogsBytes = measureDirectoryBytesNoFollow(File(appContext.filesDir, APP_LOGS_DIR_NAME)),
        )
    }

    suspend fun clearV8CompileCache(): Result<Long> = withContext(Dispatchers.IO) {
        runCatching {
            clearRegularFilesNoFollow(resolveN8nV8CacheDir())
        }
    }

    suspend fun clearDiskLogs(): Result<Long> = withContext(Dispatchers.IO) {
        runCatching {
            LogStore.flushFileLogger()
            clearRegularFilesNoFollow(File(appContext.filesDir, APP_LOGS_DIR_NAME))
        }
    }

    private fun resolveN8nDataDir(): File = XdgLayout.resolveExistingDir(
        paths.rootfsDir,
        XdgLayout.N8N_DATA_GUEST_DIR,
        "/$N8N_DATA_REL_PATH",
    )

    private fun resolveWorkflowsDir(): File = XdgLayout.resolveExistingDir(
        paths.rootfsDir,
        XdgLayout.WORKFLOWS_GUEST_DIR,
        "/$N8N_FILES_REL_PATH",
    )

    private fun resolveN8nBinaryDataDir(): File = XdgLayout.resolveExistingDir(
        paths.rootfsDir,
        XdgLayout.N8N_BINARY_DATA_GUEST_DIR,
        "/$N8N_BINARY_DATA_REL_PATH",
    )

    private fun resolveN8nV8CacheDir(): File = XdgLayout.resolveExistingDir(
        paths.rootfsDir,
        XdgLayout.N8N_V8_CACHE_GUEST_DIR,
        "/$N8N_V8_CACHE_REL_PATH",
    )

    private fun resolveN8nBackupSpec(): AppBackupSpec {
        return ModuleRegistry.findById(N8nModule.MODULE_ID)?.backupSpec ?: AppBackupSpec(
            moduleId = N8nModule.MODULE_ID,
            displayName = "n8n",
            includePaths = listOf(XdgLayout.N8N_DATA_GUEST_DIR, XdgLayout.WORKFLOWS_GUEST_DIR),
            excludeSubpaths = listOf("${XdgLayout.N8N_DATA_GUEST_DIR}/.cache"),
            backupFilePrefix = BackupBundle.BACKUP_PREFIX,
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
            // Never archive any backups folder recursively.
            if (normalized == "/root/backups" || normalized.startsWith("/root/backups/")) {
                continue
            }
            val relPath = normalized.removePrefix("/")
            val hostDir = when (normalized) {
                XdgLayout.N8N_DATA_GUEST_DIR, "/root/.n8n" -> resolveN8nDataDir()
                XdgLayout.WORKFLOWS_GUEST_DIR, "/root/.n8n-files" -> resolveWorkflowsDir()
                else -> File(paths.rootfsDir, relPath)
            }
            if (!hostDir.exists() || !hostDir.isDirectory) continue

            val excludes = spec.excludeSubpaths
                .filter { it.startsWith("$normalized/") }
                .map { it.removePrefix("$normalized/").substringBefore('/') }
                .filter { it.isNotBlank() }
                .toMutableSet()
            excludes.add("backups")

            val prefix = when (normalized) {
                XdgLayout.N8N_DATA_GUEST_DIR, "/root/.n8n" -> {
                    hasN8nData = true
                    BackupBundle.DATA_ROOT_PREFIX
                }
                XdgLayout.WORKFLOWS_GUEST_DIR, "/root/.n8n-files" -> {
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
            throw IOException("n8n data folder not found at ${XdgLayout.N8N_DATA_GUEST_DIR} (or legacy /root/.n8n)")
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

    suspend fun exportAppDataBackupToUri(destinationUri: Uri): Result<BackupSummary> = withContext(Dispatchers.IO) {
        val tempArchive = File(appContext.cacheDir, EXPORT_TEMP_FILE_NAME)
        try {
            val spec = resolveN8nBackupSpec()
            val (entryCount, hasWorkflowFiles) = buildAppDataBackupArchive(tempArchive, spec)

            val outputStream = appContext.contentResolver.openOutputStream(destinationUri, "wt")
                ?: throw IOException("Unable to open selected file for writing")
            outputStream.use { out ->
                FileInputStream(tempArchive).use { input ->
                    input.copyTo(out)
                }
                out.flush()
            }

            val fileName = resolveDisplayName(destinationUri)
                ?: BackupBundle.buildBackupFileName(prefix = spec.backupFilePrefix)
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

    /**
     * Exports an app-data-only backup directly to the user's linked phone folder (SAF tree URI).
     * Manual backups pass [pruneMaxKeep] = null so older manual backups are never silently deleted.
     * Scheduled backups pass [pruneMaxKeep] = ScheduledBackupScheduler.MAX_BACKUPS_TO_KEEP (3),
     * pruning ONLY after the new archive writes cleanly.
     */
    suspend fun exportAppDataBackupToTree(
        treeUri: Uri,
        pruneMaxKeep: Int? = null,
    ): Result<BackupSummary> = withContext(Dispatchers.IO) {
        val tempArchive = File(appContext.cacheDir, AUTO_EXPORT_TEMP_FILE_NAME)
        try {
            if (!BackupFolderPermissions.hasReadWritePermission(appContext, treeUri.toString())) {
                throw IOException("Backup folder permission was revoked. Please choose your backup folder again.")
            }
            val spec = resolveN8nBackupSpec()
            val (entryCount, hasWorkflowFiles) = buildAppDataBackupArchive(tempArchive, spec)

            val parentDocId = DocumentsContract.getTreeDocumentId(treeUri)
            val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
            val fileName = BackupBundle.buildBackupFileName(prefix = spec.backupFilePrefix)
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
            if (pruneMaxKeep != null) {
                pruneOldBackupsInTree(treeUri, pruneMaxKeep.coerceAtLeast(1))
            }

            val sizeBytes = tempArchive.length()
            val sizeKb = (sizeBytes / 1024L).coerceAtLeast(1L)
            val wfLabel = if (hasWorkflowFiles) " + workflow files" else ""
            val kindLabel = if (pruneMaxKeep != null) "scheduled" else "manual"
            LogStore.append(
                TAG,
                "Saved $kindLabel backup (n8n app data$wfLabel, $entryCount entries, $sizeKb KB) to $fileName",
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
            Log.e(TAG, "Backup to phone folder failed: $detail", e)
            LogStore.append(TAG, "Backup failed: $detail", LogStore.Level.ERROR)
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
            if (!sourceUri.scheme.equals("content", ignoreCase = true)) {
                throw IOException("Only content:// backup URIs are supported")
            }
            val availableBytes = TarGzExtractor.defaultAvailableBytes(appContext.cacheDir)
            val effectiveLimit = when {
                availableBytes == null -> MAX_BACKUP_IMPORT_BYTES
                availableBytes <= TarGzExtractor.FREE_SPACE_RESERVE_BYTES ->
                    throw IOException("Not enough free storage to inspect backup archive (at least 128 MB free required)")
                else -> minOf(MAX_BACKUP_IMPORT_BYTES, availableBytes - TarGzExtractor.FREE_SPACE_RESERVE_BYTES)
            }
            val inputStream = appContext.contentResolver.openInputStream(sourceUri)
                ?: throw IOException("Unable to open selected backup file")
            inputStream.use { input ->
                FileOutputStream(tempArchive, false).use { output ->
                    TarGzExtractor.copyWithLimit(
                        input = input,
                        output = output,
                        currentTotal = 0L,
                        maxTotalBytes = effectiveLimit,
                    )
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

    private fun inspectArchiveFile(
        tempArchive: File,
        fileName: String,
    ): Result<BackupPreview> {
        if (!tempArchive.isFile || tempArchive.length() == 0L) {
            throw IOException("Selected backup file is empty")
        }
        val entryNames = mutableListOf<String>()
        var headerCount = 0
        var manifestJson: String? = null
        var hasLegacyOpsFile = false
        BufferedInputStream(FileInputStream(tempArchive)).use { buffered ->
            GzipCompressorInputStream(buffered).use { gzip ->
                TarArchiveInputStream(gzip).use { tar ->
                    while (true) {
                        val entry: TarArchiveEntry = tar.nextEntry ?: break
                        if (entry.name.length > TarGzExtractor.DEFAULT_MAX_ENTRY_PATH_LENGTH) {
                            throw IOException("Backup archive entry path exceeds maximum length")
                        }
                        if (headerCount >= TarGzExtractor.BACKUP_MAX_ENTRIES) {
                            throw IOException("Backup archive exceeds maximum allowed entry count (${TarGzExtractor.BACKUP_MAX_ENTRIES})")
                        }
                        headerCount += 1
                        val normalizedName = entry.name.trim().replace('\\', '/').removePrefix("./")
                        if (BackupBundle.isUnsafeEntryPath(normalizedName)) {
                            throw IOException("Blocked unsafe path in backup archive: ${entry.name}")
                        }
                        if (normalizedName == "operations.json") {
                            hasLegacyOpsFile = true
                        }
                        if (entry.isSymbolicLink) {
                            throw IOException("Blocked symbolic link in backup archive: ${entry.name}")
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
        for (name in entryNames) {
            if (name.isEmpty() || name == "." ||
                name == BackupBundle.MANIFEST_ENTRY_NAME ||
                name == "operations.json"
            ) {
                continue
            }
            if (!BackupBundle.isAllowedWorkspaceRestoreEntry(name, inspection)) {
                throw IOException("Blocked unexpected path in backup archive: $name")
            }
        }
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
        val stagingParent = resolveN8nDataDir().parentFile ?: File(paths.rootfsDir, "root")
        val stagingRoot = File(stagingParent, RESTORE_STAGING_DIR_NAME)
        try {
            if (!paths.isRootfsInstalled()) {
                throw IOException("Set up your server on Home before restoring app data.")
            }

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

            val liveDir = resolveN8nDataDir()
            if (java.nio.file.Files.isSymbolicLink(liveDir.toPath())) {
                throw IOException("Refusing to swap backup over symlink: ${liveDir.absolutePath}")
            }
            val parentRoot = liveDir.parentFile
                ?: throw IOException("n8n data parent directory unavailable: ${paths.rootfsDir.absolutePath}")
            if (!parentRoot.exists() && !parentRoot.mkdirs()) {
                throw IOException("Failed to create n8n data parent directory inside Alpine rootfs.")
            }
            val backupDir = File(parentRoot, "${liveDir.name}.pre-restore-bak")

            if (stagingRoot.exists()) stagingRoot.deleteRecursively()
            TarGzExtractor.extract(
                archiveFile = session.tempArchive,
                targetDir = stagingRoot,
                maxEntries = TarGzExtractor.BACKUP_MAX_ENTRIES,
                maxTotalBytes = TarGzExtractor.BACKUP_MAX_TOTAL_BYTES,
                allowSymlinks = false,
            )

            // Reject any restored top-level artifacts outside declared app workspace roots.
            val dataRelPath = session.inspection.n8nDataRootRelPath
            val isLegacyRootContents = dataRelPath.isEmpty()
            val extractedDataDir = if (isLegacyRootContents) {
                stagingRoot
            } else {
                File(stagingRoot, dataRelPath)
            }

            val stagedConfig = File(extractedDataDir, ".n8n/config")
            val stagedDb = File(extractedDataDir, ".n8n/database.sqlite")
            if (!isRegularFileNoFollow(stagedConfig) || stagedConfig.length() == 0L ||
                !isRegularFileNoFollow(stagedDb) || stagedDb.length() == 0L
            ) {
                throw IOException("Restored archive is missing valid .n8n/config or .n8n/database.sqlite.")
            }

            // Preserve existing .pocketdroid_installed marker if archive lacked it.
            val liveMarker = File(liveDir, N8N_MARKER_FILE)
            val stagedMarker = File(extractedDataDir, N8N_MARKER_FILE)
            if (!isRegularFileNoFollow(stagedMarker) && isRegularFileNoFollow(liveMarker)) {
                liveMarker.copyTo(stagedMarker, overwrite = true)
            }

            // Move n8n-data atomically into /root/.n8n.
            // For LEGACY_ROOT_CONTENTS, copy/move only the validated .n8n subdirectory (plus marker).
            val dirToSwap = File(parentRoot, ".n8n-restore-ready")
            if (dirToSwap.exists()) dirToSwap.deleteRecursively()
            if (isLegacyRootContents) {
                if (!dirToSwap.mkdirs()) {
                    throw IOException("Failed to prepare legacy restore staging directory.")
                }
                val legacyNestedSrc = File(stagingRoot, ".n8n")
                val legacyNestedDst = File(dirToSwap, ".n8n")
                if (!legacyNestedSrc.renameTo(legacyNestedDst)) {
                    copyDirectoryNoFollow(legacyNestedSrc, legacyNestedDst)
                }
                if (isRegularFileNoFollow(stagedMarker)) {
                    stagedMarker.copyTo(File(dirToSwap, N8N_MARKER_FILE), overwrite = true)
                }
            } else {
                if (!extractedDataDir.renameTo(dirToSwap)) {
                    copyDirectoryNoFollow(extractedDataDir, dirToSwap)
                }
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
                if (dirToSwap.exists()) {
                    dirToSwap.deleteRecursively()
                }
            }

            // Enforce chmod 600 on /root/.n8n/.n8n/config (encryption key file), never following symlinks.
            val liveConfig = File(liveDir, ".n8n/config")
            if (isRegularFileNoFollow(liveConfig)) {
                liveConfig.setReadable(false, false)
                liveConfig.setReadable(true, true)
                liveConfig.setWritable(false, false)
                liveConfig.setWritable(true, true)
                runCatching { Os.chmod(liveConfig.absolutePath, 384) } // 0600
            }

            // Restore /Workflows (or legacy /root/.n8n-files) if present in the archive.
            var restoredWorkflowFiles = false
            val wfRelPath = session.inspection.workflowFilesRootRelPath
            if (wfRelPath != null) {
                val extractedWfDir = File(stagingRoot, wfRelPath)
                if (extractedWfDir.isDirectory) {
                    val liveWfDir = resolveWorkflowsDir()
                    if (java.nio.file.Files.isSymbolicLink(liveWfDir.toPath())) {
                        throw IOException("Refusing to swap workflows backup over symlink: ${liveWfDir.absolutePath}")
                    }
                    val wfParent = liveWfDir.parentFile ?: paths.rootfsDir
                    val wfBackupDir = File(wfParent, ".${liveWfDir.name}.pre-restore-bak")
                    val siblingWf = File(wfParent, ".${liveWfDir.name}-restore-ready")
                    if (siblingWf.exists()) siblingWf.deleteRecursively()
                    if (!extractedWfDir.renameTo(siblingWf)) {
                        copyDirectoryNoFollow(extractedWfDir, siblingWf)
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

            modulesRepository.invalidateInstalledCache()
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
        private const val N8N_BINARY_DATA_REL_PATH = "root/.n8n/binaryData"
        private const val N8N_V8_CACHE_REL_PATH = "root/.n8n/.cache/v8-compile-cache"
        private const val APP_LOGS_DIR_NAME = "logs"
        private val N8N_DATABASE_FILES = listOf(
            "database.sqlite",
            "database.sqlite-wal",
            "database.sqlite-shm",
        )
        private const val N8N_FILES_REL_PATH = "root/.n8n-files"
        private const val RESTORE_STAGING_DIR_NAME = ".n8n-restore-staging"
        private const val N8N_MARKER_FILE = ".pocketdroid_installed"
        private const val EXPORT_TEMP_FILE_NAME = "n8n-backup-export.tmp.tar.gz"
        private const val AUTO_EXPORT_TEMP_FILE_NAME = "n8n-backup-auto-export.tmp.tar.gz"
        private const val IMPORT_TEMP_FILE_NAME = "n8n-backup-import.tmp.tar.gz"
        const val MAX_BACKUP_IMPORT_BYTES = 512L * 1024L * 1024L

        internal fun isRegularFileNoFollow(file: File): Boolean {
            return try {
                OsConstants.S_ISREG(Os.lstat(file.absolutePath).st_mode)
            } catch (_: ErrnoException) {
                false
            } catch (_: Throwable) {
                !java.nio.file.Files.isSymbolicLink(file.toPath()) && file.isFile
            }
        }

        private fun isDirectoryNoFollow(file: File): Boolean {
            return try {
                OsConstants.S_ISDIR(Os.lstat(file.absolutePath).st_mode)
            } catch (_: ErrnoException) {
                false
            } catch (_: Throwable) {
                !java.nio.file.Files.isSymbolicLink(file.toPath()) && file.isDirectory
            }
        }

        internal fun measureRegularFileBytesNoFollow(file: File): Long {
            if (!isRegularFileNoFollow(file)) return 0L
            return file.length().coerceAtLeast(0L)
        }

        internal fun measureDirectoryBytesNoFollow(dir: File): Long {
            if (!isDirectoryNoFollow(dir)) return 0L
            var total = 0L
            val children = dir.listFiles() ?: return 0L
            for (child in children) {
                when {
                    isDirectoryNoFollow(child) -> total += measureDirectoryBytesNoFollow(child)
                    isRegularFileNoFollow(child) -> total += child.length().coerceAtLeast(0L)
                    // Symlinks and special files are deliberately skipped without following.
                }
            }
            return total
        }

        internal fun clearRegularFilesNoFollow(dir: File): Long {
            if (!isDirectoryNoFollow(dir)) return 0L
            return clearRegularFilesRecursive(dir)
        }

        private fun clearRegularFilesRecursive(dir: File): Long {
            var freedBytes = 0L
            val children = dir.listFiles() ?: return 0L
            for (child in children) {
                when {
                    isDirectoryNoFollow(child) -> {
                        freedBytes += clearRegularFilesRecursive(child)
                        if (child.listFiles()?.isEmpty() == true) {
                            child.delete()
                        }
                    }
                    isRegularFileNoFollow(child) -> {
                        val size = child.length().coerceAtLeast(0L)
                        if (child.delete()) {
                            freedBytes += size
                        }
                    }
                    // Symlinks and special files are deliberately skipped without following.
                }
            }
            return freedBytes
        }

        internal fun copyDirectoryNoFollow(src: File, dst: File) {
            if (!isDirectoryNoFollow(src)) {
                throw IOException("Refusing to copy non-directory or symlink: ${src.name}")
            }
            if (!dst.exists() && !dst.mkdirs()) {
                throw IOException("Failed to create restore directory: ${dst.absolutePath}")
            }
            val children = src.listFiles() ?: throw IOException("Unable to list restore directory: ${src.name}")
            for (child in children) {
                val target = File(dst, child.name)
                when {
                    isDirectoryNoFollow(child) -> copyDirectoryNoFollow(child, target)
                    isRegularFileNoFollow(child) -> {
                        FileInputStream(child).use { input ->
                            FileOutputStream(target, false).use { output ->
                                input.copyTo(output)
                            }
                        }
                    }
                    else -> throw IOException("Blocked symlink or special file during restore: ${child.name}")
                }
            }
        }
    }
}

data class StorageBreakdown(
    val n8nDatabaseBytes: Long = 0L,
    val binaryCacheBytes: Long = 0L,
    val v8CompileCacheBytes: Long = 0L,
    val appLogsBytes: Long = 0L,
)

data class RuntimePathsInfo(
    val nativeLibDir: String,
    val rootfsDir: String,
    val prootTmpDir: String,
    val prootShmDir: String = "",
)
