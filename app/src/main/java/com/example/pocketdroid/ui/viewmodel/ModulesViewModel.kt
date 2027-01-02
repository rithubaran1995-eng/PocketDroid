package com.example.pocketdroid.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.pocketdroid.CloudflareTunnelModule
import com.example.pocketdroid.ModuleStatus
import com.example.pocketdroid.N8nModule
import com.example.pocketdroid.SshTunnelModule
import com.example.pocketdroid.TailscaleModule
import com.example.pocketdroid.data.LocalNetworkAddressMonitor
import com.example.pocketdroid.data.ModuleInfo
import com.example.pocketdroid.data.ModuleInstallProgress
import com.example.pocketdroid.data.ModulesRepository
import com.example.pocketdroid.data.SettingsRepository
import com.example.pocketdroid.data.SupervisorRepository
import com.example.pocketdroid.network.RouteCheckResult
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds

data class ModulesUiState(
    val isLoading: Boolean = true,
    val modules: List<ModuleInfo> = emptyList(),
    val installProgress: Map<String, ModuleInstallProgress> = emptyMap(),
    val activeInstallModuleId: String? = null,
    val queuedModuleIds: List<String> = emptyList(),
    val errorMessage: String? = null,
    val userMessage: String? = null,
    val openUrlEvent: String? = null,
    val copyTextEvent: String? = null,
    val shareUrlEvent: String? = null,
    val tunnelDialogOpen: Boolean = false,
    val tunnelPortDraft: String = "5678",
    val tunnelTokenDraft: String = "",
    val tunnelHasSavedToken: Boolean = false,
    val tunnelError: String? = null,
    val sshDialogOpen: Boolean = false,
    val sshProviderDraft: String = SshTunnelModule.PROVIDER_PINGGY,
    val sshPortDraft: String = "5678",
    val sshError: String? = null,
    val tailscaleDialogOpen: Boolean = false,
    val tailscaleLoginServerDraft: String = "",
    val tailscalePortDraft: String = "5678",
    val tailscaleAuthKeyDraft: String = "",
    val tailscaleHasSavedAuthKey: Boolean = false,
    val tailscaleError: String? = null,
    val routeChecks: Map<String, RouteCheckResult> = emptyMap(),
    val verifyingModuleIds: Set<String> = emptySet(),
    val webhookBaseUrl: String = "",
)

class ModulesViewModel(
    private val modulesRepository: ModulesRepository,
    private val supervisorRepository: SupervisorRepository,
    private val settingsRepository: SettingsRepository? = null,
) : ViewModel() {

    private val _uiState = MutableStateFlow(ModulesUiState())
    val uiState: StateFlow<ModulesUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            modulesRepository.modules.collect { list ->
                _uiState.update { state ->
                    state.copy(
                        isLoading = false,
                        modules = applyQueueState(list, state.activeInstallModuleId, state.queuedModuleIds),
                    )
                }
            }
        }
        viewModelScope.launch {
            modulesRepository.installProgress.collect { progressMap ->
                _uiState.update { it.copy(installProgress = progressMap) }
            }
        }
        viewModelScope.launch {
            modulesRepository.activeInstallModuleId.collect { activeId ->
                _uiState.update { state ->
                    state.copy(
                        activeInstallModuleId = activeId,
                        modules = applyQueueState(state.modules, activeId, state.queuedModuleIds),
                    )
                }
            }
        }
        viewModelScope.launch {
            modulesRepository.queuedModuleIds.collect { queuedIds ->
                _uiState.update { state ->
                    state.copy(
                        queuedModuleIds = queuedIds,
                        modules = applyQueueState(state.modules, state.activeInstallModuleId, queuedIds),
                    )
                }
            }
        }
        viewModelScope.launch {
            modulesRepository.installResults.collect { (moduleId, result) ->
                val appName = _uiState.value.modules.firstOrNull { it.id == moduleId }?.displayName ?: moduleId
                result.onSuccess {
                    _uiState.update { it.copy(userMessage = "$appName installation completed") }
                }.onFailure { err ->
                    _uiState.update { it.copy(errorMessage = err.message ?: "$appName installation failed") }
                }
            }
        }
        settingsRepository?.let { repo ->
            viewModelScope.launch {
                repo.settings.collect { appSettings ->
                    _uiState.update { it.copy(webhookBaseUrl = appSettings.webhookBaseUrl) }
                }
            }
        }
        viewModelScope.launch {
            refresh()
        }
    }

    suspend fun pollWhileVisible() {
        while (true) {
            modulesRepository.refreshModules()
            delay(POLL_INTERVAL)
        }
    }

    fun refresh() {
        viewModelScope.launch {
            try {
                modulesRepository.refreshModules()
                _uiState.update { it.copy(isLoading = false) }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = e.message ?: "Failed to load modules",
                    )
                }
            }
        }
    }

    fun onToggleEnabled(moduleId: String, enabled: Boolean) {
        viewModelScope.launch {
            modulesRepository.setModuleEnabled(moduleId, enabled)
        }
    }

    fun onInstallModule(moduleId: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(errorMessage = null) }
            val hadActiveOrQueued = _uiState.value.activeInstallModuleId != null ||
                _uiState.value.queuedModuleIds.isNotEmpty()
            val added = modulesRepository.enqueueInstall(moduleId)
            if (added && hadActiveOrQueued) {
                val appName = _uiState.value.modules.firstOrNull { it.id == moduleId }?.displayName ?: moduleId
                _uiState.update { it.copy(userMessage = "Queued $appName for installation") }
            }
        }
    }

    fun onCancelQueuedInstall(moduleId: String) {
        viewModelScope.launch {
            val removed = modulesRepository.cancelQueuedInstall(moduleId)
            if (removed) {
                val appName = _uiState.value.modules.firstOrNull { it.id == moduleId }?.displayName ?: moduleId
                _uiState.update { it.copy(userMessage = "Removed $appName from install queue") }
            }
        }
    }

    fun onStartModule(moduleId: String) {
        supervisorRepository.startModule(moduleId)
    }

    fun onRestartModule(moduleId: String) {
        supervisorRepository.restartModule(moduleId)
        _uiState.update { it.copy(userMessage = "Restarting $moduleId (failure counter reset)") }
    }

    fun onStopModule(moduleId: String) {
        supervisorRepository.stopModule(moduleId)
    }

    fun onOpenN8n() {
        _uiState.update { it.copy(openUrlEvent = DashboardViewModel.N8N_LOCAL_URL) }
    }

    fun onOpenUrl(url: String) {
        _uiState.update { it.copy(openUrlEvent = url) }
    }

    fun onOpenUrlConsumed() {
        _uiState.update { it.copy(openUrlEvent = null) }
    }

    fun onCopyUrl(url: String) {
        _uiState.update { it.copy(copyTextEvent = url) }
    }

    fun onCopyEventConsumed() {
        _uiState.update { it.copy(copyTextEvent = null) }
    }

    fun onShareUrl(url: String) {
        _uiState.update { it.copy(shareUrlEvent = url) }
    }

    fun onShareEventConsumed() {
        _uiState.update { it.copy(shareUrlEvent = null) }
    }

    fun onUseForWebhooks(url: String) {
        val trimmed = url.trim()
        if (!trimmed.startsWith("https://", ignoreCase = true) ||
            !LocalNetworkAddressMonitor.isValidWebhookAddress(trimmed)
        ) {
            _uiState.update { it.copy(errorMessage = "Only valid HTTPS URLs can be used for n8n webhooks.") }
            return
        }
        val repo = settingsRepository ?: return
        val n8nActive = _uiState.value.modules.any {
            it.id == N8nModule.MODULE_ID &&
                (it.status == ModuleStatus.RUNNING || it.status == ModuleStatus.STARTING)
        }
        viewModelScope.launch {
            repo.setWebhookBaseUrl(trimmed)
            if (n8nActive) {
                supervisorRepository.restartModule(N8nModule.MODULE_ID)
                _uiState.update {
                    it.copy(
                        webhookBaseUrl = trimmed,
                        userMessage = "Webhook URL saved. Restarting n8n…",
                    )
                }
            } else {
                _uiState.update {
                    it.copy(
                        webhookBaseUrl = trimmed,
                        userMessage = "Webhook URL saved. Applies next time n8n starts.",
                    )
                }
            }
        }
    }

    fun onOpenTunnelConfig() {
        viewModelScope.launch {
            val config = modulesRepository.getCloudflareConfig()
            _uiState.update {
                it.copy(
                    tunnelDialogOpen = true,
                    tunnelPortDraft = config.targetPort.toString(),
                    tunnelTokenDraft = "",
                    tunnelHasSavedToken = config.hasToken,
                    tunnelError = null,
                )
            }
        }
    }

    fun onTunnelPortDraftChanged(draft: String) {
        _uiState.update {
            it.copy(
                tunnelPortDraft = draft,
                tunnelError = CloudflareTunnelModule.validateTargetPort(draft)
                    ?: CloudflareTunnelModule.validateToken(it.tunnelTokenDraft),
            )
        }
    }

    fun onTunnelTokenDraftChanged(draft: String) {
        _uiState.update {
            it.copy(
                tunnelTokenDraft = draft,
                tunnelError = CloudflareTunnelModule.validateTargetPort(it.tunnelPortDraft)
                    ?: CloudflareTunnelModule.validateToken(draft),
            )
        }
    }

    fun onSaveTunnelConfig() {
        val state = _uiState.value
        val portError = CloudflareTunnelModule.validateTargetPort(state.tunnelPortDraft)
        val tokenError = CloudflareTunnelModule.validateToken(state.tunnelTokenDraft)
        val error = portError ?: tokenError
        if (error != null) {
            _uiState.update { it.copy(tunnelError = error) }
            return
        }
        val port = state.tunnelPortDraft.trim().toInt()
        val tokenInput = state.tunnelTokenDraft.trim()
        val newToken = tokenInput.ifEmpty { null }
        val tunnelActive = state.modules.any {
            it.id == CloudflareTunnelModule.MODULE_ID &&
                (it.status == ModuleStatus.RUNNING || it.status == ModuleStatus.STARTING)
        }
        viewModelScope.launch {
            modulesRepository.saveCloudflareConfig(targetPort = port, newToken = newToken)
            _uiState.update {
                it.copy(
                    tunnelDialogOpen = false,
                    tunnelTokenDraft = "",
                    tunnelError = null,
                    userMessage = if (tunnelActive) {
                        "Tunnel settings saved. Restart Cloudflare Tunnel to apply."
                    } else {
                        "Tunnel settings saved"
                    },
                )
            }
        }
    }

    fun onClearTunnelToken() {
        viewModelScope.launch {
            modulesRepository.clearCloudflareToken()
            _uiState.update {
                it.copy(
                    tunnelTokenDraft = "",
                    tunnelHasSavedToken = false,
                    tunnelError = null,
                    userMessage = "Cleared saved token (Quick Tunnel mode)",
                )
            }
        }
    }

    fun onDismissTunnelDialog() {
        _uiState.update {
            it.copy(
                tunnelDialogOpen = false,
                tunnelTokenDraft = "",
                tunnelError = null,
            )
        }
    }

    fun onOpenSshConfig() {
        viewModelScope.launch {
            val config = modulesRepository.getSshTunnelConfig()
            _uiState.update {
                it.copy(
                    sshDialogOpen = true,
                    sshProviderDraft = config.provider,
                    sshPortDraft = config.targetPort.toString(),
                    sshError = null,
                )
            }
        }
    }

    fun onSshProviderSelected(provider: String) {
        _uiState.update {
            it.copy(sshProviderDraft = SshTunnelModule.normalizeProvider(provider))
        }
    }

    fun onSshPortDraftChanged(draft: String) {
        _uiState.update {
            it.copy(
                sshPortDraft = draft,
                sshError = SshTunnelModule.validateTargetPort(draft),
            )
        }
    }

    fun onSaveSshConfig() {
        val state = _uiState.value
        val error = SshTunnelModule.validateTargetPort(state.sshPortDraft)
        if (error != null) {
            _uiState.update { it.copy(sshError = error) }
            return
        }
        val port = state.sshPortDraft.trim().toInt()
        val provider = state.sshProviderDraft
        val active = state.modules.any {
            it.id == SshTunnelModule.MODULE_ID &&
                (it.status == ModuleStatus.RUNNING || it.status == ModuleStatus.STARTING)
        }
        viewModelScope.launch {
            modulesRepository.saveSshTunnelConfig(provider = provider, targetPort = port)
            _uiState.update {
                it.copy(
                    sshDialogOpen = false,
                    sshError = null,
                    userMessage = if (active) {
                        "SSH tunnel settings saved. Restart SSH Tunnel to apply."
                    } else {
                        "SSH tunnel settings saved"
                    },
                )
            }
        }
    }

    fun onDismissSshDialog() {
        _uiState.update {
            it.copy(
                sshDialogOpen = false,
                sshError = null,
            )
        }
    }

    fun onVerifyModuleUrl(moduleId: String, url: String) {
        if (moduleId in _uiState.value.verifyingModuleIds) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(verifyingModuleIds = it.verifyingModuleIds + moduleId)
            }
            val result = modulesRepository.verifyModuleRoute(moduleId, url)
            _uiState.update {
                it.copy(
                    verifyingModuleIds = it.verifyingModuleIds - moduleId,
                    routeChecks = it.routeChecks + (moduleId to result),
                )
            }
        }
    }

    fun onOpenTailscaleConfig() {
        viewModelScope.launch {
            val config = modulesRepository.getTailscaleConfig()
            _uiState.update {
                it.copy(
                    tailscaleDialogOpen = true,
                    tailscaleLoginServerDraft = config.loginServer,
                    tailscalePortDraft = config.targetPort.toString(),
                    tailscaleAuthKeyDraft = "",
                    tailscaleHasSavedAuthKey = config.hasAuthKey,
                    tailscaleError = null,
                )
            }
        }
    }

    fun onTailscaleLoginServerDraftChanged(draft: String) {
        _uiState.update {
            it.copy(
                tailscaleLoginServerDraft = draft,
                tailscaleError = TailscaleModule.validateLoginServer(draft)
                    ?: TailscaleModule.validateTargetPort(it.tailscalePortDraft),
            )
        }
    }

    fun onTailscalePortDraftChanged(draft: String) {
        _uiState.update {
            it.copy(
                tailscalePortDraft = draft,
                tailscaleError = TailscaleModule.validateTargetPort(draft)
                    ?: TailscaleModule.validateLoginServer(it.tailscaleLoginServerDraft),
            )
        }
    }

    fun onTailscaleAuthKeyDraftChanged(draft: String) {
        _uiState.update { it.copy(tailscaleAuthKeyDraft = draft) }
    }

    fun onSaveTailscaleConfig() {
        val state = _uiState.value
        val error = TailscaleModule.validateLoginServer(state.tailscaleLoginServerDraft)
            ?: TailscaleModule.validateTargetPort(state.tailscalePortDraft)
        if (error != null) {
            _uiState.update { it.copy(tailscaleError = error) }
            return
        }
        val port = state.tailscalePortDraft.trim().toInt()
        val server = state.tailscaleLoginServerDraft.trim()
        val newAuthKey = state.tailscaleAuthKeyDraft.trim().ifEmpty { null }
        val active = state.modules.any {
            it.id == TailscaleModule.MODULE_ID &&
                (it.status == ModuleStatus.RUNNING || it.status == ModuleStatus.STARTING)
        }
        viewModelScope.launch {
            modulesRepository.saveTailscaleConfig(
                loginServer = server,
                targetPort = port,
                newAuthKey = newAuthKey,
            )
            _uiState.update {
                it.copy(
                    tailscaleDialogOpen = false,
                    tailscaleAuthKeyDraft = "",
                    tailscaleError = null,
                    userMessage = if (active) {
                        "Tailscale options saved. Restart Private Access to apply."
                    } else {
                        "Tailscale options saved"
                    },
                )
            }
        }
    }

    fun onClearTailscaleAuthKey() {
        viewModelScope.launch {
            modulesRepository.clearTailscaleAuthKey()
            _uiState.update {
                it.copy(
                    tailscaleAuthKeyDraft = "",
                    tailscaleHasSavedAuthKey = false,
                    userMessage = "Cleared saved Tailscale auth key",
                )
            }
        }
    }

    fun onDismissTailscaleDialog() {
        _uiState.update {
            it.copy(
                tailscaleDialogOpen = false,
                tailscaleAuthKeyDraft = "",
                tailscaleError = null,
            )
        }
    }

    fun onMessageConsumed() {
        _uiState.update { it.copy(userMessage = null) }
    }

    fun onErrorDismissed() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    companion object {
        private val POLL_INTERVAL = 3.seconds

        internal fun isWebhookUrlActive(candidateUrl: String, savedWebhookUrl: String): Boolean {
            val normalizedCandidate = candidateUrl.trim().trimEnd('/')
            val normalizedSaved = savedWebhookUrl.trim().trimEnd('/')
            return normalizedCandidate.isNotEmpty() &&
                normalizedSaved.isNotEmpty() &&
                normalizedCandidate.equals(normalizedSaved, ignoreCase = false)
        }

        internal fun applyQueueState(
            modules: List<ModuleInfo>,
            activeId: String?,
            queuedIds: List<String>,
        ): List<ModuleInfo> {
            return modules.map { module ->
                val queueIndex = queuedIds.indexOf(module.id)
                val isQueued = queueIndex >= 0 && module.id != activeId
                val updatedStatus = if (module.id == activeId && module.status != ModuleStatus.RUNNING) {
                    ModuleStatus.INSTALLING
                } else {
                    module.status
                }
                module.copy(
                    status = updatedStatus,
                    isQueued = isQueued,
                    queuePosition = if (isQueued) queueIndex + 1 else null,
                )
            }
        }
    }
}
