package com.example.pocketdroid.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.pocketdroid.LogStore
import com.example.pocketdroid.data.LogsRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class LogFilter {
    ALL,
    SUPERVISOR,
    ALPINE,
    N8N,
}

data class LogsUiState(
    val filter: LogFilter = LogFilter.ALL,
    val lines: List<String> = emptyList(),
    val copyTextEvent: String? = null,
)

class LogsViewModel(
    private val logsRepository: LogsRepository,
) : ViewModel() {

    private var allEntries: List<LogStore.LogEntry> = emptyList()
    private val _uiState = MutableStateFlow(LogsUiState())
    val uiState: StateFlow<LogsUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            logsRepository.entries.collect { entries ->
                allEntries = entries
                updateLines()
            }
        }
    }

    fun onSelectFilter(filter: LogFilter) {
        _uiState.update { it.copy(filter = filter) }
        updateLines()
    }

    fun onClearLogs() {
        logsRepository.clear()
    }

    fun onCopyLogs() {
        val text = _uiState.value.lines.joinToString("\n")
        if (text.isNotEmpty()) {
            _uiState.update { it.copy(copyTextEvent = text) }
        }
    }

    fun onCopyEventConsumed() {
        _uiState.update { it.copy(copyTextEvent = null) }
    }

    private fun updateLines() {
        val activeFilter = _uiState.value.filter
        val filtered = allEntries.filter { entry ->
            when (activeFilter) {
                LogFilter.ALL -> true
                LogFilter.SUPERVISOR -> entry.tag.equals("SupervisorService", ignoreCase = true)
                LogFilter.ALPINE -> entry.tag.startsWith("Alpine", ignoreCase = true)
                LogFilter.N8N -> entry.tag.equals("n8n", ignoreCase = true)
            }
        }
        val slice = if (filtered.size > MAX_VISIBLE_LINES) {
            filtered.takeLast(MAX_VISIBLE_LINES)
        } else {
            filtered
        }
        val formatter = SimpleDateFormat("HH:mm:ss", Locale.US)
        val formatted = slice.map { entry ->
            val time = formatter.format(Date(entry.timestampMs))
            "$time [${entry.level.name.first()}/${entry.tag}] ${entry.message}"
        }
        _uiState.update { it.copy(lines = formatted) }
    }

    companion object {
        private const val MAX_VISIBLE_LINES = 250
    }
}
