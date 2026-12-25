package com.example.pocketdroid.ui.viewmodel

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.pocketdroid.ModuleStatus
import com.example.pocketdroid.N8nModule
import com.example.pocketdroid.data.BackupPreview
import com.example.pocketdroid.data.BackupSchedule
import com.example.pocketdroid.data.LocalNetworkAddressMonitor
import com.example.pocketdroid.data.ModulesRepository
import com.example.pocketdroid.data.RuntimePathsInfo
import com.example.pocketdroid.data.RuntimeRepository
import com.example.pocketdroid.data.SettingsRepository
import com.example.pocketdroid.data.SupervisorRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SettingsUiState(
    val isLoading: Boolean = true,
    val startOnBoot: Boolean = false,
    val onlyWhileCharging: Boolean = false,
    val nodeMaxOldSpaceMb: Int = 1024,
    val allowLanAccess: Boolean = true,
    val webhookBaseUrl: String = "",
    val webhookBaseUrlDraft: String = "",
    val webhookBaseUrlError: String? = null,
    val developerMode: Boolean = false,
    val logsInMemoryOnly: Boolean = false,
    val backupSchedule: BackupSchedule = BackupSchedule.OFF,
    val backupFolderUri: String? = null,
    val backupFolderLabel: String? = null,
    val lastAutoBackupAtMs: Long = 0L,
    val restartN8nNeeded: Boolean = false,
    val batteryOptExempt: Boolean = false,
    val pathsInfo: RuntimePathsInfo? = null,
    val isBackingUp: Boolean = false,
    val isImporting: Boolean = false,
    val lastBackupPath: String? = null,
    val lastRestoreSummary: String? = null,
    val pendingImport: BackupPreview? = null,
    val restoreDataChecked: Boolean = true,
    val restoreOperationsChecked: Boolean = true,
    val backupError: String? = null,
    val userMessage: String? = null,
    val requestBatterySettingsEvent: Boolean = false,
    val copyTextEvent: String? = null,
)

class SettingsViewModel(
    private val settingsRepository: SettingsRepository,
    private val supervisorRepository: SupervisorRepository,
    private val runtimeRepository: RuntimeRepository,
    private val modulesRepository: ModulesRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow(SettingsUiState())
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            settingsRepository.settings.collect { settings ->
                _uiState.update { current ->
                    val shouldSyncDraft = current.isLoading || current.webhookBaseUrlDraft == current.webhookBaseUrl
                    current.copy(
                        startOnBoot = settings.startOnBoot,
                        onlyWhileCharging = settings.onlyWhileCharging,
                        nodeMaxOldSpaceMb = settings.nodeMaxOldSpaceMb,
                        allowLanAccess = settings.allowLanAccess,
                        webhookBaseUrl = settings.webhookBaseUrl,
                        webhookBaseUrlDraft = if (shouldSyncDraft) settings.webhookBaseUrl else current.webhookBaseUrlDraft,
                        developerMode = settings.developerMode,
                        logsInMemoryOnly = settings.logsInMemoryOnly,
                        backupSchedule = settings.backupSchedule,
                        backupFolderUri = settings.backupFolderUri,
                        backupFolderLabel = settings.backupFolderLabel,
                        lastAutoBackupAtMs = settings.lastAutoBackupAtMs,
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
            _uiState.update {
                it.copy(
                    isLoading = false,
                    batteryOptExempt = supervisorRepository.isIgnoringBatteryOptimizations(),
                    pathsInfo = paths,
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
        viewModelScope.launch {
            settingsRepository.setBackupSchedule(schedule)
            val msg = when {
                schedule == BackupSchedule.OFF -> "Automatic backups turned off"
                _uiState.value.backupFolderUri.isNullOrBlank() -> "Choose a backup folder to activate ${schedule.label.lowercase()} backups"
                else -> "Automatic backups set to ${schedule.label} (keeps last 3)"
            }
            _uiState.update { it.copy(userMessage = msg) }
        }
    }

    fun onBackupFolderSelected(uri: Uri, displayLabel: String) {
        viewModelScope.launch {
            settingsRepository.setBackupFolder(uri.toString(), displayLabel)
            _uiState.update {
                it.copy(userMessage = "Auto-backup folder set to $displayLabel")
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
                    restartN8nNeeded = it.restartN8nNeeded || n8nActive,
                    userMessage = "Webhook address cleared",
                )
            }
        }
    }

    fun onRestartN8n() {
        supervisorRepository.restartModule(N8nModule.MODULE_ID)
        _uiState.update {
            it.copy(
                restartN8nNeeded = false,
                userMessage = "Restarting n8n to apply network settings",
            )
        }
    }

    fun onNodeHeapChanged(heapMb: Int) {
        viewModelScope.launch {
            settingsRepository.setNodeMaxOldSpaceMb(heapMb)
        }
    }

    fun onExportBackupToUri(uri: Uri) {
        if (_uiState.value.isBackingUp || _uiState.value.isImporting) return
        viewModelScope.launch {
            _uiState.update { it.copy(isBackingUp = true, backupError = null) }
            val result = runtimeRepository.exportFullBackupToUri(uri)
            _uiState.update { state ->
                result.fold(
                    onSuccess = { summary ->
                        val sizeKb = (summary.archiveSizeBytes / 1024L).coerceAtLeast(1L)
                        state.copy(
                            isBackingUp = false,
                            lastBackupPath = "${summary.destinationLabel} ($sizeKb KB)",
                            userMessage = "Backup saved (data + operations)",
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
                            restoreDataChecked = preview.hasN8nData,
                            restoreOperationsChecked = preview.hasOperations,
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

    fun onRestoreDataToggle(enabled: Boolean) {
        _uiState.update { it.copy(restoreDataChecked = enabled) }
    }

    fun onRestoreOperationsToggle(enabled: Boolean) {
        _uiState.update { it.copy(restoreOperationsChecked = enabled) }
    }

    fun onCancelImport() {
        runtimeRepository.clearPendingImport()
        _uiState.update { it.copy(pendingImport = null) }
    }

    fun onConfirmImport() {
        val state = _uiState.value
        val preview = state.pendingImport ?: return
        val wantData = state.restoreDataChecked && preview.hasN8nData
        val wantOps = state.restoreOperationsChecked && preview.hasOperations
        if (!wantData && !wantOps) {
            _uiState.update { it.copy(backupError = "Select data or operations to restore.") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isImporting = true, pendingImport = null, backupError = null) }
            val result = runtimeRepository.applyPendingImport(
                restoreData = wantData,
                restoreOperations = wantOps,
            )
            _uiState.update { current ->
                result.fold(
                    onSuccess = { summary ->
                        val restoredParts = buildList {
                            if (summary.restoredData) add("n8n data")
                            if (summary.restoredOperations) add("operations & settings")
                        }.joinToString(" + ")
                        val detail = if (summary.preRestoreBackupPath != null) {
                            "Restored $restoredParts. Previous data kept at ${summary.preRestoreBackupPath}"
                        } else {
                            "Restored $restoredParts."
                        }
                        current.copy(
                            isImporting = false,
                            lastRestoreSummary = detail,
                            restartN8nNeeded = false,
                            userMessage = "Restore complete: $restoredParts",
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

    fun onBackupN8nData() {
        if (_uiState.value.isBackingUp || _uiState.value.isImporting) return
        viewModelScope.launch {
            _uiState.update { it.copy(isBackingUp = true, backupError = null) }
            val result = runtimeRepository.backupN8nData()
            _uiState.update { state ->
                result.fold(
                    onSuccess = { savedPath ->
                        state.copy(
                            isBackingUp = false,
                            lastBackupPath = savedPath,
                            userMessage = "Backup saved",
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
        val NODE_HEAP_OPTIONS_MB = listOf(512, 768, 1024, 1536, 2048)
    }
}
