package com.example.pocketdroid.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.pocketdroid.ModuleStatus
import com.example.pocketdroid.N8nModule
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
    val restartN8nNeeded: Boolean = false,
    val batteryOptExempt: Boolean = false,
    val pathsInfo: RuntimePathsInfo? = null,
    val isBackingUp: Boolean = false,
    val lastBackupPath: String? = null,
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
                    )
                }
            }
        }
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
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

    fun onBackupN8nData() {
        if (_uiState.value.isBackingUp) return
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
