package com.example.pocketdroid.data

import android.content.Context
import com.example.pocketdroid.AppPreferences
import com.example.pocketdroid.LogStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

data class AppSettings(
    val startOnBoot: Boolean,
    val onlyWhileCharging: Boolean,
    val nodeMaxOldSpaceMb: Int,
    val allowLanAccess: Boolean = true,
    val webhookBaseUrl: String = "",
    val developerMode: Boolean = false,
    val logsInMemoryOnly: Boolean = false,
    val backupSchedule: BackupSchedule = BackupSchedule.OFF,
    val backupFolderUri: String? = null,
    val backupFolderLabel: String? = null,
    val lastAutoBackupAtMs: Long = 0L,
)

class SettingsRepository(
    private val preferences: AppPreferences,
    private val supervisorRepository: SupervisorRepository,
    private val appContext: Context? = null,
) {
    private val _settings = MutableStateFlow(readCurrentSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    suspend fun setStartOnBoot(enabled: Boolean) = withContext(Dispatchers.IO) {
        preferences.startOnBoot = enabled
        _settings.value = readCurrentSettings()
    }

    suspend fun setOnlyWhileCharging(enabled: Boolean) = withContext(Dispatchers.IO) {
        preferences.onlyWhileCharging = enabled
        _settings.value = readCurrentSettings()
        supervisorRepository.reloadConfig()
    }

    suspend fun setNodeMaxOldSpaceMb(heapMb: Int) = withContext(Dispatchers.IO) {
        preferences.nodeMaxOldSpaceMb = heapMb.coerceIn(256, 4096)
        _settings.value = readCurrentSettings()
    }

    suspend fun setAllowLanAccess(enabled: Boolean) = withContext(Dispatchers.IO) {
        preferences.allowLanAccess = enabled
        _settings.value = readCurrentSettings()
    }

    suspend fun setWebhookBaseUrl(url: String) = withContext(Dispatchers.IO) {
        preferences.webhookBaseUrl = url.trim()
        _settings.value = readCurrentSettings()
    }

    suspend fun setDeveloperMode(enabled: Boolean) = withContext(Dispatchers.IO) {
        preferences.developerMode = enabled
        _settings.value = readCurrentSettings()
    }

    suspend fun setLogsInMemoryOnly(enabled: Boolean) = withContext(Dispatchers.IO) {
        preferences.logsInMemoryOnly = enabled
        LogStore.setFileLoggingMemoryOnly(enabled)
        _settings.value = readCurrentSettings()
    }

    suspend fun setBackupSchedule(schedule: BackupSchedule) = withContext(Dispatchers.IO) {
        preferences.backupSchedule = schedule
        appContext?.let {
            ScheduledBackupScheduler.sync(it, schedule, preferences.backupFolderUri)
        }
        _settings.value = readCurrentSettings()
    }

    suspend fun setBackupFolder(uriString: String?, displayLabel: String?) = withContext(Dispatchers.IO) {
        preferences.backupFolderUri = uriString
        preferences.backupFolderLabel = displayLabel
        appContext?.let {
            ScheduledBackupScheduler.sync(it, preferences.backupSchedule, uriString)
        }
        _settings.value = readCurrentSettings()
    }

    fun hasBackupFolderPermission(uriString: String? = preferences.backupFolderUri): Boolean {
        val ctx = appContext ?: return !uriString.isNullOrBlank()
        return BackupFolderPermissions.hasReadWritePermission(ctx, uriString)
    }

    suspend fun refreshFromPreferences() = withContext(Dispatchers.IO) {
        _settings.value = readCurrentSettings()
    }

    suspend fun readOperations(enabledModules: Map<String, Boolean>): BackupOperations = withContext(Dispatchers.IO) {
        BackupOperations(
            startOnBoot = preferences.startOnBoot,
            onlyWhileCharging = preferences.onlyWhileCharging,
            nodeMaxOldSpaceMb = preferences.nodeMaxOldSpaceMb,
            allowLanAccess = preferences.allowLanAccess,
            webhookBaseUrl = preferences.webhookBaseUrl,
            developerMode = preferences.developerMode,
            logsInMemoryOnly = preferences.logsInMemoryOnly,
            enabledModules = enabledModules,
        )
    }

    suspend fun applyOperations(operations: BackupOperations) = withContext(Dispatchers.IO) {
        preferences.startOnBoot = operations.startOnBoot
        preferences.onlyWhileCharging = operations.onlyWhileCharging
        preferences.nodeMaxOldSpaceMb = operations.nodeMaxOldSpaceMb.coerceIn(256, 4096)
        preferences.allowLanAccess = operations.allowLanAccess
        preferences.webhookBaseUrl = operations.webhookBaseUrl.trim()
        preferences.developerMode = operations.developerMode
        preferences.logsInMemoryOnly = operations.logsInMemoryOnly
        LogStore.setFileLoggingMemoryOnly(operations.logsInMemoryOnly)
        _settings.value = readCurrentSettings()
        supervisorRepository.reloadConfig()
    }

    private fun readCurrentSettings(): AppSettings = AppSettings(
        startOnBoot = preferences.startOnBoot,
        onlyWhileCharging = preferences.onlyWhileCharging,
        nodeMaxOldSpaceMb = preferences.nodeMaxOldSpaceMb,
        allowLanAccess = preferences.allowLanAccess,
        webhookBaseUrl = preferences.webhookBaseUrl,
        developerMode = preferences.developerMode,
        logsInMemoryOnly = preferences.logsInMemoryOnly,
        backupSchedule = preferences.backupSchedule,
        backupFolderUri = preferences.backupFolderUri,
        backupFolderLabel = preferences.backupFolderLabel,
        lastAutoBackupAtMs = preferences.lastAutoBackupAtMs,
    )
}
