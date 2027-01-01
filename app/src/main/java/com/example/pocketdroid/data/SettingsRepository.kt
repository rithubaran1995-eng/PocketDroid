package com.example.pocketdroid.data

import android.content.Context
import com.example.pocketdroid.AppPreferences
import com.example.pocketdroid.LogStore
import com.example.pocketdroid.N8nModule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

data class AppSettings(
    val startOnBoot: Boolean,
    val onlyWhileCharging: Boolean,
    val nodeMaxOldSpaceMb: Int = DeviceRamTuner.AUTO_VALUE,
    val n8nConcurrencyLimit: Int = DeviceRamTuner.AUTO_VALUE,
    val n8nExecutionTimeoutSec: Int = N8nModule.DEFAULT_EXECUTION_TIMEOUT_SEC,
    val detectedTotalRamMb: Long = DeviceRamTuner.DEFAULT_FALLBACK_RAM_MB,
    val detectedTotalRamGb: Long = DeviceRamTuner.formatRamGb(detectedTotalRamMb),
    val effectiveNodeHeapMb: Int = DeviceRamTuner.resolveNodeHeapMb(nodeMaxOldSpaceMb, detectedTotalRamMb),
    val effectiveConcurrencyLimit: Int = DeviceRamTuner.resolveConcurrency(n8nConcurrencyLimit, detectedTotalRamMb),
    val allowLanAccess: Boolean = false,
    val webhookBaseUrl: String = "",
    val developerMode: Boolean = false,
    val logsInMemoryOnly: Boolean = false,
    val backupSchedule: BackupSchedule = BackupSchedule.OFF,
    val backupFolderUri: String? = null,
    val backupFolderLabel: String? = null,
    val lastAutoBackupAtMs: Long = 0L,
    val ddnsProvider: DdnsProvider = DdnsProvider.OFF,
    val ddnsDuckDnsDomain: String = "",
    val ddnsCloudflareZoneId: String = "",
    val ddnsCloudflareRecordName: String = "",
    val ddnsHasDuckDnsToken: Boolean = false,
    val ddnsHasCloudflareToken: Boolean = false,
    val ddnsLastPublicIp: String = "",
    val ddnsLastUpdateAtMs: Long = 0L,
    val ddnsLastUpdateStatus: String = "",
)

class SettingsRepository(
    private val preferences: AppPreferences,
    private val supervisorRepository: SupervisorRepository,
    private val appContext: Context? = null,
) {
    private val detectedTotalRamMb: Long by lazy {
        appContext?.let { DeviceRamTuner.readTotalRamMb(it) } ?: DeviceRamTuner.DEFAULT_FALLBACK_RAM_MB
    }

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
        preferences.nodeMaxOldSpaceMb = if (heapMb == DeviceRamTuner.AUTO_VALUE) {
            DeviceRamTuner.AUTO_VALUE
        } else {
            heapMb.coerceIn(256, 4096)
        }
        _settings.value = readCurrentSettings()
    }

    suspend fun setN8nConcurrencyLimit(limit: Int) = withContext(Dispatchers.IO) {
        preferences.n8nConcurrencyLimit = if (limit == DeviceRamTuner.AUTO_VALUE) {
            DeviceRamTuner.AUTO_VALUE
        } else {
            limit.coerceIn(
                N8nModule.MIN_CONCURRENCY_LIMIT,
                N8nModule.MAX_CONCURRENCY_LIMIT,
            )
        }
        _settings.value = readCurrentSettings()
    }

    suspend fun setN8nExecutionTimeoutSec(timeoutSec: Int) = withContext(Dispatchers.IO) {
        preferences.n8nExecutionTimeoutSec = timeoutSec.coerceAtLeast(0)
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

    suspend fun saveDdnsConfig(
        provider: DdnsProvider,
        duckDnsDomain: String,
        newDuckDnsToken: String?,
        cloudflareZoneId: String,
        cloudflareRecordName: String,
        newCloudflareToken: String?,
    ) = withContext(Dispatchers.IO) {
        preferences.ddnsProvider = provider
        preferences.ddnsDuckDnsDomain = duckDnsDomain.trim()
        if (!newDuckDnsToken.isNullOrBlank()) {
            preferences.ddnsDuckDnsToken = newDuckDnsToken.trim()
        }
        preferences.ddnsCloudflareZoneId = cloudflareZoneId.trim()
        preferences.ddnsCloudflareRecordName = cloudflareRecordName.trim()
        if (!newCloudflareToken.isNullOrBlank()) {
            preferences.ddnsCloudflareToken = newCloudflareToken.trim()
        }
        appContext?.let { DynamicDnsScheduler.sync(it, provider) }
        _settings.value = readCurrentSettings()
    }

    suspend fun setDdnsProvider(provider: DdnsProvider) = withContext(Dispatchers.IO) {
        preferences.ddnsProvider = provider
        appContext?.let { DynamicDnsScheduler.sync(it, provider) }
        _settings.value = readCurrentSettings()
    }

    suspend fun clearDdnsToken(provider: DdnsProvider) = withContext(Dispatchers.IO) {
        when (provider) {
            DdnsProvider.DUCKDNS -> preferences.ddnsDuckDnsToken = ""
            DdnsProvider.CLOUDFLARE -> preferences.ddnsCloudflareToken = ""
            DdnsProvider.OFF -> Unit
        }
        _settings.value = readCurrentSettings()
    }

    suspend fun runDdnsUpdateNow(): DdnsUpdateResult = withContext(Dispatchers.IO) {
        val ctx = appContext ?: return@withContext DdnsUpdateResult(
            updated = false,
            skippedUnchanged = false,
            ip = null,
            statusMessage = "App context unavailable",
            isError = true,
        )
        val result = DynamicDnsUpdater.runOnce(ctx, force = true)
        _settings.value = readCurrentSettings()
        result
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
        preferences.nodeMaxOldSpaceMb = if (operations.nodeMaxOldSpaceMb == DeviceRamTuner.AUTO_VALUE) {
            DeviceRamTuner.AUTO_VALUE
        } else {
            operations.nodeMaxOldSpaceMb.coerceIn(256, 4096)
        }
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
        n8nConcurrencyLimit = preferences.n8nConcurrencyLimit,
        n8nExecutionTimeoutSec = preferences.n8nExecutionTimeoutSec,
        detectedTotalRamMb = detectedTotalRamMb,
        detectedTotalRamGb = DeviceRamTuner.formatRamGb(detectedTotalRamMb),
        effectiveNodeHeapMb = DeviceRamTuner.resolveNodeHeapMb(preferences.nodeMaxOldSpaceMb, detectedTotalRamMb),
        effectiveConcurrencyLimit = DeviceRamTuner.resolveConcurrency(preferences.n8nConcurrencyLimit, detectedTotalRamMb),
        allowLanAccess = preferences.allowLanAccess,
        webhookBaseUrl = preferences.webhookBaseUrl,
        developerMode = preferences.developerMode,
        logsInMemoryOnly = preferences.logsInMemoryOnly,
        backupSchedule = preferences.backupSchedule,
        backupFolderUri = preferences.backupFolderUri,
        backupFolderLabel = preferences.backupFolderLabel,
        lastAutoBackupAtMs = preferences.lastAutoBackupAtMs,
        ddnsProvider = preferences.ddnsProvider,
        ddnsDuckDnsDomain = preferences.ddnsDuckDnsDomain,
        ddnsCloudflareZoneId = preferences.ddnsCloudflareZoneId,
        ddnsCloudflareRecordName = preferences.ddnsCloudflareRecordName,
        ddnsHasDuckDnsToken = preferences.ddnsDuckDnsToken.isNotBlank(),
        ddnsHasCloudflareToken = preferences.ddnsCloudflareToken.isNotBlank(),
        ddnsLastPublicIp = preferences.ddnsLastPublicIp,
        ddnsLastUpdateAtMs = preferences.ddnsLastUpdateAtMs,
        ddnsLastUpdateStatus = preferences.ddnsLastUpdateStatus,
    )
}
