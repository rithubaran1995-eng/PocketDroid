package com.example.pocketdroid.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.pocketdroid.LogStore
import com.example.pocketdroid.data.CliLine
import com.example.pocketdroid.data.CliRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class CliUiState(
    val isConnected: Boolean = false,
    val isConnecting: Boolean = false,
    val isCommandRunning: Boolean = false,
    val currentWorkingDir: String = CliRepository.DEFAULT_WORKING_DIR,
    val lastExitCode: Int? = null,
    val lastDurationMs: Long? = null,
    val commandInput: String = "",
    val lines: List<CliLine> = emptyList(),
    val commandHistory: List<String> = emptyList(),
    val historyIndex: Int = -1,
    val errorMessage: String? = null,
    val copyTextEvent: String? = null,
) {
    val canNavigateHistory: Boolean
        get() = commandHistory.isNotEmpty()
}

class CliViewModel(
    private val cliRepository: CliRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow(CliUiState())
    val uiState: StateFlow<CliUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            cliRepository.state.collect { session ->
                _uiState.update {
                    it.copy(
                        isConnected = session.isConnected,
                        isConnecting = session.isConnecting,
                        isCommandRunning = session.isCommandRunning,
                        currentWorkingDir = session.currentWorkingDir,
                        lastExitCode = session.lastExitCode,
                        lastDurationMs = session.lastDurationMs,
                        lines = session.lines,
                        errorMessage = session.lastError ?: it.errorMessage,
                    )
                }
            }
        }
    }

    fun onCommandInputChanged(text: String) {
        _uiState.update { it.copy(commandInput = text, historyIndex = -1) }
    }

    fun onRunCommand(commandOverride: String? = null) {
        if (_uiState.value.isCommandRunning || _uiState.value.isConnecting) return
        val raw = commandOverride ?: _uiState.value.commandInput
        val command = raw.trim()
        if (command.isEmpty()) return

        _uiState.update { state ->
            val updatedHistory = appendHistory(state.commandHistory, command)
            state.copy(
                commandInput = if (commandOverride == null) "" else state.commandInput,
                commandHistory = updatedHistory,
                historyIndex = -1,
                errorMessage = null,
            )
        }
        viewModelScope.launch {
            cliRepository.sendCommand(command)
        }
    }

    fun onConnect() {
        viewModelScope.launch {
            _uiState.update { it.copy(errorMessage = null) }
            cliRepository.connect()
        }
    }

    fun onRestart() {
        viewModelScope.launch {
            _uiState.update { it.copy(errorMessage = null) }
            cliRepository.restart()
        }
    }

    fun onDisconnect() {
        viewModelScope.launch {
            cliRepository.disconnect()
        }
    }

    fun openInDirectory(alpinePath: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(errorMessage = null) }
            val result = cliRepository.setWorkingDirectory(alpinePath)
            result.onFailure { err ->
                _uiState.update {
                    it.copy(
                        errorMessage = err.message ?: "Unable to switch directory to $alpinePath",
                    )
                }
            }
        }
    }

    fun onPreviousCommand() {
        _uiState.update { state ->
            if (state.commandHistory.isEmpty()) return@update state
            val nextIndex = if (state.historyIndex == -1) {
                state.commandHistory.lastIndex
            } else {
                (state.historyIndex - 1).coerceAtLeast(0)
            }
            state.copy(
                historyIndex = nextIndex,
                commandInput = state.commandHistory[nextIndex],
            )
        }
    }

    fun onNextCommand() {
        _uiState.update { state ->
            if (state.commandHistory.isEmpty() || state.historyIndex == -1) return@update state
            val nextIndex = state.historyIndex + 1
            if (nextIndex >= state.commandHistory.size) {
                state.copy(historyIndex = -1, commandInput = "")
            } else {
                state.copy(
                    historyIndex = nextIndex,
                    commandInput = state.commandHistory[nextIndex],
                )
            }
        }
    }

    fun onClearOutput() {
        cliRepository.clearOutput()
    }

    fun onCopyOutput() {
        val raw = _uiState.value.lines.joinToString("\n") { it.text }
        if (raw.isNotEmpty()) {
            _uiState.update { it.copy(copyTextEvent = LogStore.redactSensitiveText(raw)) }
        }
    }

    fun onCopyEventConsumed() {
        _uiState.update { it.copy(copyTextEvent = null) }
    }

    fun onErrorDismissed() {
        cliRepository.clearError()
        _uiState.update { it.copy(errorMessage = null) }
    }

    companion object {
        const val MAX_HISTORY = 50

        val QUICK_COMMANDS: List<String> = listOf(
            "ls -la",
            "pwd",
            "df -h",
            "free -m",
            "ps",
            "uname -a",
            "node -v",
            "n8n --version",
        )

        internal fun appendHistory(existing: List<String>, command: String): List<String> {
            if (existing.lastOrNull() == command) return existing
            val next = existing + command
            return if (next.size > MAX_HISTORY) next.takeLast(MAX_HISTORY) else next
        }
    }
}
