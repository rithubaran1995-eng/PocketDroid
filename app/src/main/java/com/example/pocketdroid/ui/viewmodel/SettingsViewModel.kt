package com.example.pocketdroid.ui.viewmodel

import android.net.Uri
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.pocketdroid.ModuleStatus
import com.example.pocketdroid.N8nModule
import com.example.pocketdroid.data.BackupPreview
import com.example.pocketdroid.data.BackupSchedule
import com.example.pocketdroid.data.DdnsProvider
import com.example.pocketdroid.data.DeviceRamTuner
import com.example.pocketdroid.data.LocalNetworkAddressMonitor
import com.example.pocketdroid.data.ModulesRepository
import com.example.pocketdroid.data.RuntimePathsInfo
import com.example.pocketdroid.data.RuntimeRepository
import com.example.pocketdroid.data.SettingsRepository
import com.example.pocketdroid.data.StorageBreakdown
import com.example.pocketdroid.data.SupervisorRepository
import com.example.pocketdroid.network.RouteCheckResult
import com.example.pocketdroid.network.RouteVerifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class SettingsUiState(
    val isLoading: Boolean = true,
    val startOnBoot: Boolean = false,
    val onlyWhileCharging: Boolean = false,
    val nodeMaxOldSpaceMb: Int = DeviceRamTuner.AUTO_VALUE,
    val n8nConcurrencyLimit: Int = DeviceRamTuner.AUTO_VALUE,
    val n8nExecutionTimeoutSec: Int = N8nModule.DEFAULT_EXECUTION_TIMEOUT_SEC,
    val detectedTotalRamGb: Long = 4L,
    val effectiveNodeHeapMb: Int = 768,
    val effectiveConcurrencyLimit: Int = 2,
    val storageBreakdown: StorageBreakdown? = null,
    val isRefreshingStorage: Boolean = false,
    val isClearingBinaryCache: Boolean = false,
    val isClearingV8Cache: Boolean = false,
    val isClearingDiskLogs: Boolean = false,
    val allowLanAccess: Boolean = false,
    val webhookBaseUrl: String = "",
    val webhookBaseUrlDraft: String = "",
    val webhookBaseUrlError: String? = null,
    val developerMode: Boolean = false,
    val logsInMemoryOnly: Boolean = false,
    val backupSchedule: BackupSchedule = BackupSchedule.OFF,
    val backupFolderUri: String? = null,
    val backupFolderLabel: String? = null,
    val isBackupFolderLinked: Boolean = false,
    val backupFolderPermissionRevoked: Boolean = false,
    val lastAutoBackupAtMs: Long = 0L,
    val restartN8nNeeded: Boolean = false,
    val batteryOptExempt: Boolean = false,
    val pathsInfo: RuntimePathsInfo? = null,
    val isBackingUp: Boolean = false,
    val isImporting: Boolean = false,
    val lastBackupPath: String? = null,
    val lastRestoreSummary: String? = null,
    val pendingImport: BackupPreview? = null,
    val backupError: String? = null,
    val userMessage: String? = null,
    val requestBackupFolderEvent: Boolean = false,
    val requestBatterySettingsEvent: Boolean = false,
    val copyTextEvent: String? = null,
    val isVerifyingWebhook: Boolean = false,
    val webhookVerifyResult: RouteCheckResult? = null,
    val ddnsExpanded: Boolean = false,
    val ddnsProvider: DdnsProvider = DdnsProvider.OFF,
    val ddnsProviderDraft: DdnsProvider = DdnsProvider.OFF,
    val ddnsDuckDnsDomainDraft: String = "",
    val ddnsDuckDnsTokenDraft: String = "",
    val ddnsCloudflareZoneIdDraft: String = "",
    val ddnsCloudflareRecordNameDraft: String = "",
    val ddnsCloudflareTokenDraft: String = "",
    val ddnsHasDuckDnsToken: Boolean = false,
    val ddnsHasCloudflareToken: Boolean = false,
    val ddnsLastPublicIp: String = "",
    val ddnsLastUpdateAtMs: Long = 0L,
    val ddnsLastUpdateStatus: String = "",
    val isUpdatingDdns: Boolean = false,
)

private enum class PendingFolderAction {
    NONE,
    BACKUP_NOW,
    SET_SCHEDULE_DAILY,
    SET_SCHEDULE_WEEKLY,
}

class SettingsViewModel(
    private val settingsRepository: SettingsRepository,
    private val supervisorRepository: SupervisorRepository,
    private val runtimeRepository: RuntimeRepository,
    private val modulesRepository: ModulesRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow(SettingsUiState())
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    @Volatile
    private var pendingFolderAction: PendingFolderAction = PendingFolderAction.NONE

    init {
        viewModelScope.launch {
            settingsRepository.settings.collect { settings ->
                val hasPerm = withContext(Dispatchers.IO) {
                    settingsRepository.hasBackupFolderPermission(settings.backupFolderUri)
                }
                val revoked = !settings.backupFolderUri.isNullOrBlank() && !hasPerm
                _uiState.update { current ->
                    val shouldSyncDraft = current.isLoading || current.webhookBaseUrlDraft == current.webhookBaseUrl
                    current.copy(
                        startOnBoot = settings.startOnBoot,
                        onlyWhileCharging = settings.onlyWhileCharging,
                        nodeMaxOldSpaceMb = settings.nodeMaxOldSpaceMb,
                        n8nConcurrencyLimit = settings.n8nConcurrencyLimit,
                        n8nExecutionTimeoutSec = settings.n8nExecutionTimeoutSec,
                        detectedTotalRamGb = settings.detectedTotalRamGb,
                        effectiveNodeHeapMb = settings.effectiveNodeHeapMb,
                        effectiveConcurrencyLimit = settings.effectiveConcurrencyLimit,
                        allowLanAccess = settings.allowLanAccess,
                        webhookBaseUrl = settings.webhookBaseUrl,
                        webhookBaseUrlDraft = if (shouldSyncDraft) settings.webhookBaseUrl else current.webhookBaseUrlDraft,
                        developerMode = settings.developerMode,
                        logsInMemoryOnly = settings.logsInMemoryOnly,
                        backupSchedule = settings.backupSchedule,
                        backupFolderUri = settings.backupFolderUri,
                        backupFolderLabel = settings.backupFolderLabel,
                        isBackupFolderLinked = !settings.backupFolderUri.isNullOrBlank() && hasPerm,
                        backupFolderPermissionRevoked = revoked,
                        lastAutoBackupAtMs = settings.lastAutoBackupAtMs,
                        ddnsProvider = settings.ddnsProvider,
                        ddnsProviderDraft = if (current.isLoading) settings.ddnsProvider else current.ddnsProviderDraft,
                        ddnsDuckDnsDomainDraft = if (current.isLoading) settings.ddnsDuckDnsDomain else current.ddnsDuckDnsDomainDraft,
                        ddnsCloudflareZoneIdDraft = if (current.isLoading) settings.ddnsCloudflareZoneId else current.ddnsCloudflareZoneIdDraft,
                        ddnsCloudflareRecordNameDraft = if (current.isLoading) settings.ddnsCloudflareRecordName else current.ddnsCloudflareRecordNameDraft,
                        ddnsHasDuckDnsToken = settings.ddnsHasDuckDnsToken,
                        ddnsHasCloudflareToken = settings.ddnsHasCloudflareToken,
                        ddnsLastPublicIp = settings.ddnsLastPublicIp,
                        ddnsLastUpdateAtMs = settings.ddnsLastUpdateAtMs,
                        ddnsLastUpdateStatus = settings.ddnsLastUpdateStatus,
                    )
                }
            }
        }
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            settingsRepository.refreshFromPreferences()
            val paths = runtimeRepository.getPathsSummary()
            val exempt = withContext(Dispatchers.IO) {
                supervisorRepository.isIgnoringBatteryOptimizations()
            }
            val storage = runtimeRepository.getStorageBreakdown()
            _uiState.update {
                it.copy(
                    isLoading = false,
                    batteryOptExempt = exempt,
                    pathsInfo = paths,
                    storageBreakdown = storage,
                )
            }
        }
    }

    fun onStartOnBootChanged(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setStartOnBoot(enabled)
        }
    }

    fun onOnlyWhileChargingChanged(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setOnlyWhileCharging(enabled)
        }
    }

    fun onDeveloperModeChanged(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setDeveloperMode(enabled)
        }
    }

    fun onLogsInMemoryOnlyChanged(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setLogsInMemoryOnly(enabled)
            _uiState.update {
                it.copy(
                    userMessage = if (enabled) {
                        "Logs will stay in memory only (reduces storage wear)"
                    } else {
                        "Batched disk logging enabled (flushes every 5s)"
                    },
                )
            }
        }
    }

    fun onBackupScheduleChanged(schedule: BackupSchedule) {
        if (schedule != BackupSchedule.OFF && !_uiState.value.isBackupFolderLinked) {
            pendingFolderAction = if (schedule == BackupSchedule.DAILY) {
                PendingFolderAction.SET_SCHEDULE_DAILY
            } else {
                PendingFolderAction.SET_SCHEDULE_WEEKLY
            }
            _uiState.update {
                it.copy(
                    requestBackupFolderEvent = true,
                    userMessage = "Choose a phone backup folder first for ${schedule.label.lowercase()} backups",
                )
            }
            return
        }
        viewModelScope.launch {
            settingsRepository.setBackupSchedule(schedule)
            val msg = if (schedule == BackupSchedule.OFF) {
                "Automatic backups turned off"
            } else {
                "Automatic backups set to ${schedule.label} (keeps last 3)"
            }
            _uiState.update { it.copy(userMessage = msg) }
        }
    }

    fun onRequestChooseBackupFolder() {
        pendingFolderAction = PendingFolderAction.NONE
        _uiState.update { it.copy(requestBackupFolderEvent = true) }
    }

    fun onBackupFolderRequestConsumed() {
        _uiState.update { it.copy(requestBackupFolderEvent = false) }
    }

    fun onBackupFolderSelected(uri: Uri, displayLabel: String) {
        val action = pendingFolderAction
        pendingFolderAction = PendingFolderAction.NONE
        viewModelScope.launch {
            settingsRepository.setBackupFolder(uri.toString(), displayLabel)
            when (action) {
                PendingFolderAction.BACKUP_NOW -> {
                    saveBackupToPhoneFolder(uri, displayLabel)
                }
                PendingFolderAction.SET_SCHEDULE_DAILY -> {
                    settingsRepository.setBackupSchedule(BackupSchedule.DAILY)
                    _uiState.update {
                        it.copy(userMessage = "Automatic Daily backups saved to $displayLabel (keeps last 3)")
                    }
                }
                PendingFolderAction.SET_SCHEDULE_WEEKLY -> {
                    settingsRepository.setBackupSchedule(BackupSchedule.WEEKLY)
                    _uiState.update {
                        it.copy(userMessage = "Automatic Weekly backups saved to $displayLabel (keeps last 3)")
                    }
                }
                PendingFolderAction.NONE -> {
                    _uiState.update {
                        it.copy(userMessage = "Backup folder linked: $displayLabel")
                    }
                }
            }
        }
    }

    fun onAllowLanAccessChanged(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setAllowLanAccess(enabled)
            val n8nActive = isN8nActive()
            _uiState.update {
                it.copy(
                    restartN8nNeeded = it.restartN8nNeeded || n8nActive,
                )
            }
        }
    }

    fun onWebhookUrlDraftChanged(draft: String) {
        _uiState.update {
            it.copy(
                webhookBaseUrlDraft = draft,
                webhookBaseUrlError = LocalNetworkAddressMonitor.validateWebhookAddress(draft),
            )
        }
    }

    fun onSaveWebhookUrl() {
        val draft = _uiState.value.webhookBaseUrlDraft.trim()
        val error = LocalNetworkAddressMonitor.validateWebhookAddress(draft)
        if (error != null) {
            _uiState.update { it.copy(webhookBaseUrlError = error) }
            return
        }
        viewModelScope.launch {
            val changed = draft != _uiState.value.webhookBaseUrl
            settingsRepository.setWebhookBaseUrl(draft)
            val n8nActive = changed && isN8nActive()
            _uiState.update {
                it.copy(
                    webhookBaseUrlDraft = draft,
                    webhookBaseUrlError = null,
                    webhookVerifyResult = if (changed) null else it.webhookVerifyResult,
                    restartN8nNeeded = it.restartN8nNeeded || n8nActive,
                    userMessage = if (draft.isEmpty()) "Webhook address cleared" else "Webhook address saved",
                )
            }
        }
    }

    fun onClearWebhookUrl() {
        viewModelScope.launch {
            val changed = _uiState.value.webhookBaseUrl.isNotEmpty()
            settingsRepository.setWebhookBaseUrl("")
            val n8nActive = changed && isN8nActive()
            _uiState.update {
                it.copy(
                    webhookBaseUrlDraft = "",
                    webhookBaseUrlError = null,
                    webhookVerifyResult = null,
                    restartN8nNeeded = it.restartN8nNeeded || n8nActive,
                    userMessage = "Webhook address cleared",
                )
            }
        }
    }

    fun onVerifyWebhookUrl() {
        val url = _uiState.value.webhookBaseUrl.trim()
        if (url.isEmpty() || _uiState.value.isVerifyingWebhook) return
        viewModelScope.launch {
            _uiState.update { it.copy(isVerifyingWebhook = true) }
            val result = RouteVerifier.verify(url)
            _uiState.update {
                it.copy(
                    isVerifyingWebhook = false,
                    webhookVerifyResult = result,
                )
            }
        }
    }

    fun onToggleDdnsExpanded() {
        _uiState.update { it.copy(ddnsExpanded = !it.ddnsExpanded) }
    }

    fun onDdnsProviderSelected(provider: DdnsProvider) {
        _uiState.update { it.copy(ddnsProviderDraft = provider) }
        if (provider == DdnsProvider.OFF) {
            viewModelScope.launch {
                settingsRepository.setDdnsProvider(DdnsProvider.OFF)
                _uiState.update { it.copy(userMessage = "Dynamic DNS turned off") }
            }
        }
    }

    fun onDdnsDuckDnsDomainChanged(draft: String) {
        _uiState.update { it.copy(ddnsDuckDnsDomainDraft = draft) }
    }

    fun onDdnsDuckDnsTokenChanged(draft: String) {
        _uiState.update { it.copy(ddnsDuckDnsTokenDraft = draft) }
    }

    fun onDdnsCloudflareZoneIdChanged(draft: String) {
        _uiState.update { it.copy(ddnsCloudflareZoneIdDraft = draft) }
    }

    fun onDdnsCloudflareRecordNameChanged(draft: String) {
        _uiState.update { it.copy(ddnsCloudflareRecordNameDraft = draft) }
    }

    fun onDdnsCloudflareTokenChanged(draft: String) {
        _uiState.update { it.copy(ddnsCloudflareTokenDraft = draft) }
    }

    fun onSaveDdnsConfig() {
        val state = _uiState.value
        viewModelScope.launch {
            settingsRepository.saveDdnsConfig(
                provider = state.ddnsProviderDraft,
                duckDnsDomain = state.ddnsDuckDnsDomainDraft,
                newDuckDnsToken = state.ddnsDuckDnsTokenDraft.ifBlank { null },
                cloudflareZoneId = state.ddnsCloudflareZoneIdDraft,
                cloudflareRecordName = state.ddnsCloudflareRecordNameDraft,
                newCloudflareToken = state.ddnsCloudflareTokenDraft.ifBlank { null },
            )
            _uiState.update {
                it.copy(
                    ddnsDuckDnsTokenDraft = "",
                    ddnsCloudflareTokenDraft = "",
                    userMessage = "Dynamic DNS settings saved",
                )
            }
        }
    }

    fun onClearDdnsToken(provider: DdnsProvider) {
        viewModelScope.launch {
            settingsRepository.clearDdnsToken(provider)
            _uiState.update {
                it.copy(
                    ddnsDuckDnsTokenDraft = if (provider == DdnsProvider.DUCKDNS) "" else it.ddnsDuckDnsTokenDraft,
                    ddnsCloudflareTokenDraft = if (provider == DdnsProvider.CLOUDFLARE) "" else it.ddnsCloudflareTokenDraft,
                    userMessage = "Cleared saved ${provider.label} token",
                )
            }
        }
    }

    fun onUpdateDdnsNow() {
        if (_uiState.value.isUpdatingDdns) return
        val state = _uiState.value
        viewModelScope.launch {
            _uiState.update { it.copy(isUpdatingDdns = true) }
            if (state.ddnsProviderDraft != DdnsProvider.OFF) {
                settingsRepository.saveDdnsConfig(
                    provider = state.ddnsProviderDraft,
                    duckDnsDomain = state.ddnsDuckDnsDomainDraft,
                    newDuckDnsToken = state.ddnsDuckDnsTokenDraft.ifBlank { null },
                    cloudflareZoneId = state.ddnsCloudflareZoneIdDraft,
                    cloudflareRecordName = state.ddnsCloudflareRecordNameDraft,
                    newCloudflareToken = state.ddnsCloudflareTokenDraft.ifBlank { null },
                )
            }
            val result = settingsRepository.runDdnsUpdateNow()
            _uiState.update {
                it.copy(
                    isUpdatingDdns = false,
                    ddnsDuckDnsTokenDraft = "",
                    ddnsCloudflareTokenDraft = "",
                    userMessage = result.statusMessage,
                )
            }
        }
    }

    fun onRestartN8n() {
        supervisorRepository.restartModule(N8nModule.MODULE_ID)
        _uiState.update {
            it.copy(
                restartN8nNeeded = false,
                userMessage = "Restarting n8n to apply settings",
            )
        }
    }

    fun onNodeHeapChanged(heapMb: Int) {
        viewModelScope.launch {
            val normalized = if (heapMb == DeviceRamTuner.AUTO_VALUE) {
                DeviceRamTuner.AUTO_VALUE
            } else {
                heapMb.coerceIn(256, 4096)
            }
            val changed = normalized != _uiState.value.nodeMaxOldSpaceMb
            settingsRepository.setNodeMaxOldSpaceMb(normalized)
            val n8nActive = changed && isN8nActive()
            _uiState.update {
                it.copy(restartN8nNeeded = it.restartN8nNeeded || n8nActive)
            }
        }
    }

    fun onN8nConcurrencyChanged(limit: Int) {
        viewModelScope.launch {
            val normalized = if (limit == DeviceRamTuner.AUTO_VALUE) {
                DeviceRamTuner.AUTO_VALUE
            } else {
                limit.coerceIn(
                    N8nModule.MIN_CONCURRENCY_LIMIT,
                    N8nModule.MAX_CONCURRENCY_LIMIT,
                )
            }
            val changed = normalized != _uiState.value.n8nConcurrencyLimit
            settingsRepository.setN8nConcurrencyLimit(normalized)
            val n8nActive = changed && isN8nActive()
            _uiState.update {
                it.copy(restartN8nNeeded = it.restartN8nNeeded || n8nActive)
            }
        }
    }

    fun onN8nExecutionTimeoutChanged(timeoutSec: Int) {
        viewModelScope.launch {
            val normalized = timeoutSec.coerceAtLeast(0)
            val changed = normalized != _uiState.value.n8nExecutionTimeoutSec
            settingsRepository.setN8nExecutionTimeoutSec(normalized)
            val n8nActive = changed && isN8nActive()
            _uiState.update {
                it.copy(restartN8nNeeded = it.restartN8nNeeded || n8nActive)
            }
        }
    }

    fun onRefreshStorageBreakdown() {
        if (_uiState.value.isRefreshingStorage) return
        viewModelScope.launch {
            _uiState.update { it.copy(isRefreshingStorage = true) }
            val storage = runtimeRepository.getStorageBreakdown()
            _uiState.update {
                it.copy(
                    isRefreshingStorage = false,
                    storageBreakdown = storage,
                )
            }
        }
    }

    fun onClearBinaryCacheClicked() {
        if (_uiState.value.isClearingBinaryCache) return
        viewModelScope.launch {
            _uiState.update { it.copy(isClearingBinaryCache = true) }
            val result = runtimeRepository.clearN8nBinaryCache()
            val updatedStorage = runtimeRepository.getStorageBreakdown()
            _uiState.update { current ->
                result.fold(
                    onSuccess = { freedBytes ->
                        val message = if (freedBytes <= 0L) {
                            "Binary cache is already empty"
                        } else {
                            "Cleared binary cache (freed ${formatFreedBytes(freedBytes)})"
                        }
                        current.copy(
                            isClearingBinaryCache = false,
                            storageBreakdown = updatedStorage,
                            userMessage = message,
                        )
                    },
                    onFailure = { err ->
                        current.copy(
                            isClearingBinaryCache = false,
                            storageBreakdown = updatedStorage,
                            userMessage = err.message ?: "Failed to clear binary cache",
                        )
                    },
                )
            }
        }
    }

    fun onClearV8CacheClicked() {
        if (_uiState.value.isClearingV8Cache) return
        viewModelScope.launch {
            _uiState.update { it.copy(isClearingV8Cache = true) }
            val result = runtimeRepository.clearV8CompileCache()
            val updatedStorage = runtimeRepository.getStorageBreakdown()
            _uiState.update { current ->
                result.fold(
                    onSuccess = { freedBytes ->
                        val message = if (freedBytes <= 0L) {
                            "V8 compile cache is already empty"
                        } else {
                            "Cleared V8 compile cache (freed ${formatFreedBytes(freedBytes)})"
                        }
                        current.copy(
                            isClearingV8Cache = false,
                            storageBreakdown = updatedStorage,
                            userMessage = message,
                        )
                    },
                    onFailure = { err ->
                        current.copy(
                            isClearingV8Cache = false,
                            storageBreakdown = updatedStorage,
                            userMessage = err.message ?: "Failed to clear V8 compile cache",
                        )
                    },
                )
            }
        }
    }

    fun onClearDiskLogsClicked() {
        if (_uiState.value.isClearingDiskLogs) return
        viewModelScope.launch {
            _uiState.update { it.copy(isClearingDiskLogs = true) }
            val result = runtimeRepository.clearDiskLogs()
            val updatedStorage = runtimeRepository.getStorageBreakdown()
            _uiState.update { current ->
                result.fold(
                    onSuccess = { freedBytes ->
                        val message = if (freedBytes <= 0L) {
                            "Disk logs are already empty"
                        } else {
                            "Cleared disk logs (freed ${formatFreedBytes(freedBytes)})"
                        }
                        current.copy(
                            isClearingDiskLogs = false,
                            storageBreakdown = updatedStorage,
                            userMessage = message,
                        )
                    },
                    onFailure = { err ->
                        current.copy(
                            isClearingDiskLogs = false,
                            storageBreakdown = updatedStorage,
                            userMessage = err.message ?: "Failed to clear disk logs",
                        )
                    },
                )
            }
        }
    }

    fun onBackUpN8nDataClicked() {
        if (_uiState.value.isBackingUp || _uiState.value.isImporting) return
        val folderUri = _uiState.value.backupFolderUri
        if (folderUri.isNullOrBlank() || !_uiState.value.isBackupFolderLinked) {
            pendingFolderAction = PendingFolderAction.BACKUP_NOW
            _uiState.update { it.copy(requestBackupFolderEvent = true) }
            return
        }
        val label = _uiState.value.backupFolderLabel ?: "phone folder"
        viewModelScope.launch {
            saveBackupToPhoneFolder(folderUri.toUri(), label)
        }
    }

    private suspend fun saveBackupToPhoneFolder(folderUri: Uri, folderLabel: String) {
        _uiState.update { it.copy(isBackingUp = true, backupError = null) }
        val result = runtimeRepository.exportAppDataBackupToTree(
            treeUri = folderUri,
            pruneMaxKeep = null,
        )
        _uiState.update { state ->
            result.fold(
                onSuccess = { summary ->
                    val sizeKb = (summary.archiveSizeBytes / 1024L).coerceAtLeast(1L)
                    state.copy(
                        isBackingUp = false,
                        lastBackupPath = "$folderLabel/${summary.fileName} ($sizeKb KB)",
                        userMessage = "Saved backup to $folderLabel",
                    )
                },
                onFailure = { err ->
                    state.copy(
                        isBackingUp = false,
                        backupError = err.message ?: "Backup failed",
                    )
                },
            )
        }
    }

    fun onExportBackupToUri(uri: Uri) {
        if (_uiState.value.isBackingUp || _uiState.value.isImporting) return
        viewModelScope.launch {
            _uiState.update { it.copy(isBackingUp = true, backupError = null) }
            val result = runtimeRepository.exportAppDataBackupToUri(uri)
            _uiState.update { state ->
                result.fold(
                    onSuccess = { summary ->
                        val sizeKb = (summary.archiveSizeBytes / 1024L).coerceAtLeast(1L)
                        state.copy(
                            isBackingUp = false,
                            lastBackupPath = "${summary.destinationLabel} ($sizeKb KB)",
                            userMessage = "n8n app data backup exported to phone",
                        )
                    },
                    onFailure = { err ->
                        state.copy(
                            isBackingUp = false,
                            backupError = err.message ?: "Backup export failed",
                        )
                    },
                )
            }
        }
    }

    fun onImportBackupUriSelected(uri: Uri) {
        if (_uiState.value.isBackingUp || _uiState.value.isImporting) return
        viewModelScope.launch {
            _uiState.update { it.copy(isImporting = true, backupError = null, lastRestoreSummary = null) }
            val result = runtimeRepository.inspectBackupFromUri(uri)
            _uiState.update { state ->
                result.fold(
                    onSuccess = { preview ->
                        state.copy(
                            isImporting = false,
                            pendingImport = preview,
                        )
                    },
                    onFailure = { err ->
                        state.copy(
                            isImporting = false,
                            backupError = err.message ?: "Failed to read backup archive",
                        )
                    },
                )
            }
        }
    }

    fun onCancelImport() {
        runtimeRepository.clearPendingImport()
        _uiState.update { it.copy(pendingImport = null) }
    }

    fun onConfirmImport() {
        val state = _uiState.value
        val preview = state.pendingImport ?: return
        if (!preview.hasN8nData) {
            _uiState.update { it.copy(pendingImport = null, backupError = "This backup does not contain valid n8n app data.") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isImporting = true, pendingImport = null, backupError = null) }
            val result = runtimeRepository.applyPendingImport()
            _uiState.update { current ->
                result.fold(
                    onSuccess = { summary ->
                        val scopeLabel = if (summary.restoredWorkflowFiles) {
                            "n8n data + workflow files"
                        } else {
                            "n8n data"
                        }
                        val detail = if (summary.preRestoreBackupPath != null) {
                            "Restored $scopeLabel (Pocket Droid settings unchanged). Previous data kept at ${summary.preRestoreBackupPath}"
                        } else {
                            "Restored $scopeLabel (Pocket Droid settings unchanged)."
                        }
                        current.copy(
                            isImporting = false,
                            lastRestoreSummary = detail,
                            restartN8nNeeded = false,
                            userMessage = "Restore complete: $scopeLabel",
                        )
                    },
                    onFailure = { err ->
                        current.copy(
                            isImporting = false,
                            backupError = err.message ?: "Restore failed",
                        )
                    },
                )
            }
        }
    }

    fun onBackupErrorDismissed() {
        _uiState.update { it.copy(backupError = null) }
    }

    fun onMessageConsumed() {
        _uiState.update { it.copy(userMessage = null) }
    }

    fun onRequestBatterySettings() {
        _uiState.update { it.copy(requestBatterySettingsEvent = true) }
    }

    fun onBatterySettingsConsumed() {
        _uiState.update { it.copy(requestBatterySettingsEvent = false) }
    }

    fun onCopyAdbCommand() {
        _uiState.update { it.copy(copyTextEvent = PPK_ADB_COMMAND) }
    }

    fun onCopyEventConsumed() {
        _uiState.update { it.copy(copyTextEvent = null) }
    }

    private suspend fun isN8nActive(): Boolean {
        val modules = modulesRepository.refreshModules()
        val n8n = modules.firstOrNull { it.id == N8nModule.MODULE_ID } ?: return false
        return n8n.status == ModuleStatus.RUNNING || n8n.status == ModuleStatus.STARTING
    }

    companion object {
        const val PPK_ADB_COMMAND =
            "adb shell device_config put activity_manager max_phantom_processes 2147483647"
        val NODE_HEAP_OPTIONS_MB = listOf(DeviceRamTuner.AUTO_VALUE, 512, 768, 1024, 1536, 2048, 3072)
        val CONCURRENCY_OPTIONS = listOf(DeviceRamTuner.AUTO_VALUE, 2, 4, 6, 8)
        val EXECUTION_TIMEOUT_OPTIONS_SEC = listOf(600, 1800, 3600, 0)

        internal fun formatFreedBytes(bytes: Long): String {
            val safeBytes = bytes.coerceAtLeast(0L)
            return when {
                safeBytes < 1024L -> "$safeBytes B"
                safeBytes < 1024L * 1024L -> "${safeBytes / 1024L} KB"
                else -> String.format(java.util.Locale.US, "%.1f MB", safeBytes / (1024.0 * 1024.0))
            }
        }
    }
}
