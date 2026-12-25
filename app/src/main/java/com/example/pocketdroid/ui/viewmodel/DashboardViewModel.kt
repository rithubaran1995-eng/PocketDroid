package com.example.pocketdroid.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.pocketdroid.LogStore
import com.example.pocketdroid.ModuleStatus
import com.example.pocketdroid.N8nModule
import com.example.pocketdroid.data.BatteryStats
import com.example.pocketdroid.data.LocalNetworkAddress
import com.example.pocketdroid.data.LocalNetworkAddressMonitor
import com.example.pocketdroid.data.ModuleInfo
import com.example.pocketdroid.data.ModulesRepository
import com.example.pocketdroid.data.NetworkStats
import com.example.pocketdroid.data.RamStats
import com.example.pocketdroid.data.RuntimeRepository
import com.example.pocketdroid.data.SettingsRepository
import com.example.pocketdroid.data.StorageStats
import com.example.pocketdroid.data.SupervisorRepository
import com.example.pocketdroid.data.SystemMonitor
import com.example.pocketdroid.runtime.AlpineInstaller
import com.example.pocketdroid.runtime.BundleFallbackException
import com.example.pocketdroid.runtime.BundleInstallState
import com.example.pocketdroid.runtime.ChunkedDownloader
import com.example.pocketdroid.runtime.InsufficientStorageException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

sealed interface GuidedSetupState {
    data object Idle : GuidedSetupState
    data class PreparingSystem(
        val stepLabel: String = "Step 1 of 2: Preparing system…",
        val progressPercent: Int = -1,
    ) : GuidedSetupState
    data class InstallingN8n(
        val stepLabel: String = "Step 2 of 2: Installing n8n…",
    ) : GuidedSetupState
    data object Completed : GuidedSetupState
    data class Failed(
        val stepLabel: String,
        val message: String,
    ) : GuidedSetupState
}

data class DashboardUiState(
    val isLoading: Boolean = true,
    val developerMode: Boolean = false,
    val nativeBinariesReady: Boolean = false,
    val nativeSummary: String = "",
    val alpineState: AlpineInstaller.InstallState = AlpineInstaller.InstallState.Idle,
    val bundleState: BundleInstallState = BundleInstallState.Idle,
    val guidedSetupState: GuidedSetupState = GuidedSetupState.Idle,
    val isRunningSmokeTest: Boolean = false,
    val supervisorRunning: Boolean = false,
    val batteryOptExempt: Boolean = false,
    val modules: List<ModuleInfo> = emptyList(),
    val ramStats: RamStats? = null,
    val appCpuPercent: Double? = null,
    val networkStats: NetworkStats? = null,
    val storageStats: StorageStats? = null,
    val batteryStats: BatteryStats? = null,
    val localAddresses: List<LocalNetworkAddress> = emptyList(),
    val allowLanAccess: Boolean = true,
    val errorMessage: String? = null,
    val userMessage: String? = null,
    val openUrlEvent: String? = null,
    val copyLinkEvent: String? = null,
    val shareLinkEvent: String? = null,
    val requestBatterySettingsEvent: Boolean = false,
) {
    val isSystemReady: Boolean
        get() = nativeBinariesReady && alpineState is AlpineInstaller.InstallState.Ready

    val isN8nInstalled: Boolean
        get() = modules.any { it.id == N8nModule.MODULE_ID && it.isInstalled }

    val needsGuidedSetup: Boolean
        get() = !isSystemReady || !isN8nInstalled

    val isGuidedSetupRunning: Boolean
        get() = guidedSetupState is GuidedSetupState.PreparingSystem ||
            guidedSetupState is GuidedSetupState.InstallingN8n

    val isN8nRunning: Boolean
        get() = modules.any { it.id == N8nModule.MODULE_ID && it.status == ModuleStatus.RUNNING }

    val isN8nStarting: Boolean
        get() = modules.any { it.id == N8nModule.MODULE_ID && it.status == ModuleStatus.STARTING }

    val isN8nFailed: Boolean
        get() = modules.any {
            it.id == N8nModule.MODULE_ID &&
                (it.status == ModuleStatus.FAILED || it.status == ModuleStatus.ERROR)
        }

    val n8nPort: Int
        get() = modules.firstOrNull { it.id == N8nModule.MODULE_ID }?.port ?: N8nModule.DEFAULT_PORT

    val canOpenN8n: Boolean
        get() = modules.any { it.id == N8nModule.MODULE_ID && it.canOpen }

    val canRestartN8n: Boolean
        get() = modules.any { it.id == N8nModule.MODULE_ID && it.isInstalled }

    val runningModuleCount: Int
        get() = modules.count { it.status == ModuleStatus.RUNNING }

    val isBundleBusy: Boolean
        get() = bundleState is BundleInstallState.Checking ||
            bundleState is BundleInstallState.Downloading ||
            bundleState is BundleInstallState.Verifying ||
            bundleState is BundleInstallState.Extracting ||
            bundleState is BundleInstallState.Finalizing

    val isAlpineBusy: Boolean
        get() = alpineState is AlpineInstaller.InstallState.Downloading ||
            alpineState is AlpineInstaller.InstallState.Verifying ||
            alpineState is AlpineInstaller.InstallState.Extracting ||
            alpineState is AlpineInstaller.InstallState.Configuring
}

class DashboardViewModel(
    private val runtimeRepository: RuntimeRepository,
    private val supervisorRepository: SupervisorRepository,
    private val modulesRepository: ModulesRepository,
    private val systemMonitor: SystemMonitor,
    private val localNetworkAddressMonitor: LocalNetworkAddressMonitor,
    private val settingsRepository: SettingsRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow(DashboardUiState())
    val uiState: StateFlow<DashboardUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            runtimeRepository.alpineState.collect { alpineState ->
                _uiState.update { current ->
                    val updatedSetup = if (
                        !current.isBundleBusy &&
                        current.guidedSetupState is GuidedSetupState.PreparingSystem
                    ) {
                        val progress = (alpineState as? AlpineInstaller.InstallState.Downloading)
                            ?.progressPercent ?: -1
                        GuidedSetupState.PreparingSystem(progressPercent = progress)
                    } else {
                        current.guidedSetupState
                    }
                    current.copy(alpineState = alpineState, guidedSetupState = updatedSetup)
                }
            }
        }
        viewModelScope.launch {
            runtimeRepository.bundleState.collect { bundleState ->
                _uiState.update { current ->
                    val updatedSetup = if (current.isGuidedSetupRunning) {
                        when (bundleState) {
                            BundleInstallState.Checking ->
                                GuidedSetupState.PreparingSystem(
                                    stepLabel = "Step 1 of 2: Checking server bundle…",
                                    progressPercent = -1,
                                )
                            is BundleInstallState.Downloading -> {
                                val dlMb = bundleState.downloadedBytes / (1024L * 1024L)
                                val totalMb = (bundleState.totalBytes / (1024L * 1024L)).coerceAtLeast(1L)
                                val speedText = ChunkedDownloader.formatSpeed(bundleState.bytesPerSecond)
                                val etaText = ChunkedDownloader.formatEta(bundleState.etaSeconds)
                                val extras = listOfNotNull(
                                    speedText.takeIf { it.isNotEmpty() },
                                    etaText.takeIf { it.isNotEmpty() },
                                ).joinToString(" • ")
                                val label = buildString {
                                    append("Step 1 of 2: Downloading (")
                                    append("$dlMb MB / $totalMb MB")
                                    if (bundleState.progressPercent in 0..100) {
                                        append(" • ${bundleState.progressPercent}%")
                                    }
                                    if (extras.isNotEmpty()) {
                                        append(" • $extras")
                                    }
                                    append(")")
                                }
                                GuidedSetupState.PreparingSystem(
                                    stepLabel = label,
                                    progressPercent = bundleState.progressPercent,
                                )
                            }
                            BundleInstallState.Verifying ->
                                GuidedSetupState.PreparingSystem(
                                    stepLabel = "Step 1 of 2: Verifying server bundle…",
                                    progressPercent = -1,
                                )
                            is BundleInstallState.Extracting -> {
                                val countText = String.format(Locale.US, "%,d", bundleState.entriesExtracted)
                                GuidedSetupState.InstallingN8n(
                                    stepLabel = "Step 2 of 2: Unpacking server files ($countText files unpacked…)",
                                )
                            }
                            BundleInstallState.Finalizing ->
                                GuidedSetupState.InstallingN8n(
                                    stepLabel = "Step 2 of 2: Finishing server setup…",
                                )
                            else -> current.guidedSetupState
                        }
                    } else {
                        current.guidedSetupState
                    }
                    current.copy(bundleState = bundleState, guidedSetupState = updatedSetup)
                }
            }
        }
        viewModelScope.launch {
            supervisorRepository.isRunning.collect { running ->
                _uiState.update { it.copy(supervisorRunning = running) }
                modulesRepository.refreshModules()
            }
        }
        viewModelScope.launch {
            modulesRepository.modules.collect { modules ->
                _uiState.update { current ->
                    if (current.modules == modules) current else current.copy(modules = modules)
                }
            }
        }
        viewModelScope.launch {
            settingsRepository.settings.collect { settings ->
                _uiState.update { current ->
                    if (current.allowLanAccess == settings.allowLanAccess &&
                        current.developerMode == settings.developerMode
                    ) {
                        current
                    } else {
                        current.copy(
                            allowLanAccess = settings.allowLanAccess,
                            developerMode = settings.developerMode,
                        )
                    }
                }
            }
        }
        refreshAll()
    }

    fun refreshAll() {
        viewModelScope.launch {
            try {
                val nativeCheck = runtimeRepository.checkNativeBinaries()
                val modules = modulesRepository.refreshModules()
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        nativeBinariesReady = nativeCheck.allReady,
                        nativeSummary = nativeCheck.summary,
                        batteryOptExempt = supervisorRepository.isIgnoringBatteryOptimizations(),
                        modules = modules,
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = e.message ?: "Failed to load runtime status",
                    )
                }
            }
        }
    }

    suspend fun sampleFastMetrics() {
        val snapshot = systemMonitor.sampleFastMetrics()
        _uiState.update {
            it.copy(
                ramStats = snapshot.ram,
                appCpuPercent = snapshot.appCpuPercent,
                networkStats = snapshot.network,
            )
        }
    }

    suspend fun sampleSlowMetrics() {
        val snapshot = systemMonitor.sampleSlowMetrics()
        _uiState.update {
            it.copy(
                storageStats = snapshot.storage,
                batteryStats = snapshot.battery,
            )
        }
    }

    suspend fun refreshStatusTick() {
        modulesRepository.refreshModules()
        val exempt = withContext(Dispatchers.IO) {
            supervisorRepository.isIgnoringBatteryOptimizations()
        }
        _uiState.update { current ->
            if (current.batteryOptExempt == exempt) current else current.copy(batteryOptExempt = exempt)
        }
    }

    suspend fun refreshLocalAddresses() {
        val addresses = localNetworkAddressMonitor.readAddresses()
        _uiState.update { current ->
            if (current.localAddresses == addresses) current else current.copy(localAddresses = addresses)
        }
    }

    suspend fun observeLocalAddresses() {
        localNetworkAddressMonitor.observeChanges().collect { addresses ->
            _uiState.update { current ->
                if (current.localAddresses == addresses) current else current.copy(localAddresses = addresses)
            }
        }
    }

    fun onRunGuidedSetup() {
        if (_uiState.value.isGuidedSetupRunning || _uiState.value.isAlpineBusy || _uiState.value.isBundleBusy) return
        viewModelScope.launch {
            _uiState.update { it.copy(errorMessage = null) }
            if (!_uiState.value.nativeBinariesReady) {
                val msg = "This phone build is missing required server components. Reinstall the latest Pocket Droid release."
                _uiState.update {
                    it.copy(
                        guidedSetupState = GuidedSetupState.Failed(
                            stepLabel = "Step 1 of 2: Preparing system…",
                            message = msg,
                        ),
                    )
                }
                return@launch
            }

            val alpineReady = _uiState.value.alpineState is AlpineInstaller.InstallState.Ready
            val n8nInstalled = _uiState.value.isN8nInstalled
            if (!alpineReady && !n8nInstalled) {
                _uiState.update {
                    it.copy(
                        guidedSetupState = GuidedSetupState.PreparingSystem(
                            stepLabel = "Step 1 of 2: Checking server bundle…",
                        ),
                    )
                }
                val bundleResult = runtimeRepository.installRuntimeBundle()
                if (bundleResult.isSuccess) {
                    _uiState.update {
                        it.copy(
                            guidedSetupState = GuidedSetupState.Completed,
                            userMessage = "Your server is ready to start!",
                        )
                    }
                    refreshAll()
                    return@launch
                }
                val bundleErr = bundleResult.exceptionOrNull()
                if (bundleErr is InsufficientStorageException) {
                    _uiState.update {
                        it.copy(
                            guidedSetupState = GuidedSetupState.Failed(
                                stepLabel = "Step 1 of 2: Preparing system…",
                                message = bundleErr.message ?: "Not enough free storage.",
                            ),
                        )
                    }
                    refreshAll()
                    return@launch
                }
                if (bundleErr is BundleFallbackException) {
                    LogStore.append(
                        "GuidedSetup",
                        "Pre-built runtime bundle unavailable (${bundleErr.message}); falling back to standard Alpine + n8n setup",
                        LogStore.Level.INFO,
                    )
                } else {
                    val errMsg = bundleErr?.message ?: "Could not unpack server bundle."
                    _uiState.update {
                        it.copy(
                            guidedSetupState = GuidedSetupState.Failed(
                                stepLabel = "Step 2 of 2: Unpacking server files…",
                                message = errMsg,
                            ),
                        )
                    }
                    refreshAll()
                    return@launch
                }
            }

            if (_uiState.value.alpineState !is AlpineInstaller.InstallState.Ready) {
                _uiState.update { it.copy(guidedSetupState = GuidedSetupState.PreparingSystem()) }
                val alpineResult = runtimeRepository.installAlpine()
                if (alpineResult.isFailure) {
                    val errMsg = alpineResult.exceptionOrNull()?.message ?: "Could not prepare system."
                    _uiState.update {
                        it.copy(
                            guidedSetupState = GuidedSetupState.Failed(
                                stepLabel = "Step 1 of 2: Preparing system…",
                                message = errMsg,
                            ),
                        )
                    }
                    refreshAll()
                    return@launch
                }
            }
            if (!_uiState.value.isN8nInstalled) {
                _uiState.update { it.copy(guidedSetupState = GuidedSetupState.InstallingN8n()) }
                val n8nResult = modulesRepository.installModule(N8nModule.MODULE_ID)
                if (n8nResult.isFailure) {
                    val errMsg = n8nResult.exceptionOrNull()?.message ?: "Could not install n8n."
                    _uiState.update {
                        it.copy(
                            guidedSetupState = GuidedSetupState.Failed(
                                stepLabel = "Step 2 of 2: Installing n8n…",
                                message = errMsg,
                            ),
                        )
                    }
                    refreshAll()
                    return@launch
                }
            }
            _uiState.update {
                it.copy(
                    guidedSetupState = GuidedSetupState.Completed,
                    userMessage = "Your server is ready to start!",
                )
            }
            refreshAll()
        }
    }

    fun onSetupAlpine() {
        viewModelScope.launch {
            val result = runtimeRepository.installAlpine()
            result.onSuccess { version ->
                _uiState.update { it.copy(userMessage = "Alpine $version is ready") }
            }.onFailure { err ->
                _uiState.update { it.copy(errorMessage = err.message ?: "Alpine setup failed") }
            }
            refreshAll()
        }
    }

    fun onRunSmokeTest() {
        if (_uiState.value.isRunningSmokeTest) return
        viewModelScope.launch {
            _uiState.update { it.copy(isRunningSmokeTest = true, errorMessage = null) }
            val result = runtimeRepository.runSmokeTest()
            _uiState.update { state ->
                result.fold(
                    onSuccess = { exitCode ->
                        if (exitCode == 0) {
                            state.copy(
                                isRunningSmokeTest = false,
                                userMessage = "Alpine smoke test passed (exit 0)",
                            )
                        } else {
                            state.copy(
                                isRunningSmokeTest = false,
                                errorMessage = "Alpine smoke test exited with code $exitCode",
                            )
                        }
                    },
                    onFailure = { err ->
                        state.copy(
                            isRunningSmokeTest = false,
                            errorMessage = err.message ?: "Alpine smoke test failed",
                        )
                    },
                )
            }
        }
    }

    fun onStartServer() {
        supervisorRepository.startSupervisor()
    }

    fun onStopServer() {
        supervisorRepository.stopSupervisor()
    }

    fun onRestartN8n() {
        supervisorRepository.restartModule(N8nModule.MODULE_ID)
        _uiState.update { it.copy(userMessage = "Restarting n8n (failure counter reset)") }
    }

    fun onOpenN8n() {
        _uiState.update { it.copy(openUrlEvent = N8N_LOCAL_URL) }
    }

    fun onCopyLocalLink(url: String) {
        _uiState.update { it.copy(copyLinkEvent = url) }
    }

    fun onCopyLinkConsumed() {
        _uiState.update { it.copy(copyLinkEvent = null) }
    }

    fun onShareLocalLink(url: String) {
        _uiState.update { it.copy(shareLinkEvent = url) }
    }

    fun onShareLinkConsumed() {
        _uiState.update { it.copy(shareLinkEvent = null) }
    }

    fun onRequestBatterySettings() {
        _uiState.update { it.copy(requestBatterySettingsEvent = true) }
    }

    fun onToggleModule(moduleId: String, enabled: Boolean) {
        viewModelScope.launch {
            modulesRepository.setModuleEnabled(moduleId, enabled)
        }
    }

    fun onMessageConsumed() {
        _uiState.update { it.copy(userMessage = null) }
    }

    fun onErrorDismissed() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    fun onOpenUrlConsumed() {
        _uiState.update { it.copy(openUrlEvent = null) }
    }

    fun onBatterySettingsConsumed() {
        _uiState.update { it.copy(requestBatterySettingsEvent = false) }
    }

    companion object {
        const val N8N_LOCAL_URL = "http://127.0.0.1:${N8nModule.DEFAULT_PORT}"
    }
}
