package com.example.pocketdroid.data

import android.content.Context
import androidx.core.net.toUri
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.pocketdroid.AppPreferences
import com.example.pocketdroid.LogStore
import com.example.pocketdroid.PocketDroidApp
import java.util.concurrent.TimeUnit

class ScheduledBackupWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val prefs = AppPreferences(applicationContext)
        val schedule = prefs.backupSchedule
        if (schedule == BackupSchedule.OFF) {
            return Result.success()
        }

        val folderUriRaw = prefs.backupFolderUri
        if (folderUriRaw.isNullOrBlank()) {
            LogStore.append(
                TAG,
                "Scheduled backup skipped: no phone backup folder linked.",
                LogStore.Level.WARN,
            )
            return Result.success()
        }
        if (!BackupFolderPermissions.hasReadWritePermission(applicationContext, folderUriRaw)) {
            LogStore.append(
                TAG,
                "Scheduled backup skipped: permission for the linked phone folder was revoked.",
                LogStore.Level.WARN,
            )
            return Result.success()
        }

        val app = applicationContext as? PocketDroidApp ?: return Result.failure()
        val result = app.container.runtimeRepository.exportAppDataBackupToTree(
            treeUri = folderUriRaw.toUri(),
            pruneMaxKeep = ScheduledBackupScheduler.MAX_BACKUPS_TO_KEEP,
        )
        return result.fold(
            onSuccess = {
                prefs.lastAutoBackupAtMs = System.currentTimeMillis()
                Result.success()
            },
            onFailure = { err ->
                if (runAttemptCount < MAX_RETRY_ATTEMPTS) {
                    Result.retry()
                } else {
                    LogStore.append(
                        TAG,
                        "Scheduled backup gave up after ${runAttemptCount + 1} attempts: ${err.message}",
                        LogStore.Level.ERROR,
                    )
                    Result.failure()
                }
            },
        )
    }

    companion object {
        private const val TAG = "Backup"
        private const val MAX_RETRY_ATTEMPTS = 2
    }
}

object ScheduledBackupScheduler {
    const val UNIQUE_WORK_NAME = "pocketdroid_auto_backup"
    const val MAX_BACKUPS_TO_KEEP = 3
    private const val TAG = "Backup"

    fun sync(context: Context, schedule: BackupSchedule, folderUri: String? = null) {
        val workManager = WorkManager.getInstance(context.applicationContext)
        if (schedule == BackupSchedule.OFF) {
            workManager.cancelUniqueWork(UNIQUE_WORK_NAME)
            return
        }
        if (folderUri.isNullOrBlank() || !BackupFolderPermissions.hasReadWritePermission(context, folderUri)) {
            LogStore.append(
                TAG,
                "Automatic backups paused until a writable phone backup folder is selected.",
                LogStore.Level.WARN,
            )
            workManager.cancelUniqueWork(UNIQUE_WORK_NAME)
            return
        }
        val intervalDays = when (schedule) {
            BackupSchedule.DAILY -> 1L
            BackupSchedule.WEEKLY -> 7L
            BackupSchedule.OFF -> return
        }
        val constraints = Constraints.Builder()
            .setRequiresBatteryNotLow(true)
            .build()
        val request = PeriodicWorkRequestBuilder<ScheduledBackupWorker>(intervalDays, TimeUnit.DAYS)
            .setConstraints(constraints)
            .build()
        workManager.enqueueUniquePeriodicWork(
            UNIQUE_WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request,
        )
    }
}
