package com.example.pocketdroid.data

import com.example.pocketdroid.AppPreferences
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
)

class SettingsRepository(
    private val preferences: AppPreferences,
    private val supervisorRepository: SupervisorRepository,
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

    suspend fun readOperations(enabledModules: Map<String, Boolean>): BackupOperations = withContext(Dispatchers.IO) {
        BackupOperations(
            startOnBoot = preferences.startOnBoot,
            onlyWhileCharging = preferences.onlyWhileCharging,
            nodeMaxOldSpaceMb = preferences.nodeMaxOldSpaceMb,
            allowLanAccess = preferences.allowLanAccess,
            webhookBaseUrl = preferences.webhookBaseUrl,
            developerMode = preferences.developerMode,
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
    )
}
