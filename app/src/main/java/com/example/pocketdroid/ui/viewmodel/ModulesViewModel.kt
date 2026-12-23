package com.example.pocketdroid.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.pocketdroid.data.ModuleInfo
import com.example.pocketdroid.data.ModulesRepository
import com.example.pocketdroid.data.SupervisorRepository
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
    val errorMessage: String? = null,
    val userMessage: String? = null,
    val openUrlEvent: String? = null,
)

class ModulesViewModel(
    private val modulesRepository: ModulesRepository,
    private val supervisorRepository: SupervisorRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow(ModulesUiState())
    val uiState: StateFlow<ModulesUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            modulesRepository.modules.collect { list ->
                _uiState.update { it.copy(isLoading = false, modules = list) }
            }
        }
        viewModelScope.launch {
            refresh()
            while (true) {
                delay(POLL_INTERVAL)
                modulesRepository.refreshModules()
            }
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
            val result = modulesRepository.installModule(moduleId)
            result.onSuccess {
                _uiState.update { it.copy(userMessage = "$moduleId installation completed") }
            }.onFailure { err ->
                _uiState.update { it.copy(errorMessage = err.message ?: "Module installation failed") }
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

    fun onOpenUrlConsumed() {
        _uiState.update { it.copy(openUrlEvent = null) }
    }

    fun onMessageConsumed() {
        _uiState.update { it.copy(userMessage = null) }
    }

    fun onErrorDismissed() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    companion object {
        private val POLL_INTERVAL = 3.seconds
    }
}
