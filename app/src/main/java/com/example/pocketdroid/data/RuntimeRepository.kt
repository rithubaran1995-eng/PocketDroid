package com.example.pocketdroid.data

import android.content.Context
import android.util.Log
import com.example.pocketdroid.LogStore
import com.example.pocketdroid.runtime.AlpineDiagnostics
import com.example.pocketdroid.runtime.AlpineInstaller
import com.example.pocketdroid.runtime.RuntimePaths
import com.example.pocketdroid.runtime.TarGzArchiver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class RuntimeRepository(
    context: Context,
    private val paths: RuntimePaths,
    private val installer: AlpineInstaller,
    private val diagnostics: AlpineDiagnostics,
) {
    private val appContext = context.applicationContext

    val alpineState: StateFlow<AlpineInstaller.InstallState> = installer.state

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

    suspend fun runSmokeTest(): Result<Int> = withContext(Dispatchers.IO) {
        diagnostics.runSmokeTest()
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
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            val outputFile = File(backupDir, "n8n-backup-$stamp.tar.gz")

            val entryCount = TarGzArchiver.archiveDirectory(
                sourceDir = n8nDir,
                outputFile = outputFile,
                excludeDirNames = BACKUP_EXCLUDE_DIRS,
            )
            val savedPath = outputFile.absolutePath
            val sizeKb = (outputFile.length() / 1024L).coerceAtLeast(1L)
            LogStore.append(
                TAG,
                "Backed up n8n data ($entryCount entries, ${sizeKb} KB, excluding .cache) to $savedPath",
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

    companion object {
        private const val TAG = "Backup"
        private const val N8N_DATA_REL_PATH = "root/.n8n"
        private const val BACKUPS_DIR_NAME = "backups"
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
