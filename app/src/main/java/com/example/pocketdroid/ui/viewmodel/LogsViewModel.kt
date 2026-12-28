package com.example.pocketdroid.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.pocketdroid.LogStore
import com.example.pocketdroid.data.LogsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.sample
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
    SEARXNG,
}

data class LogLineUi(
    val id: Long,
    val text: String,
)

data class LogsUiState(
    val filter: LogFilter = LogFilter.ALL,
    val lines: List<String> = emptyList(),
    val keyedLines: List<LogLineUi> = emptyList(),
    val copyTextEvent: String? = null,
)

@OptIn(FlowPreview::class)
class LogsViewModel(
    private val logsRepository: LogsRepository,
) : ViewModel() {

    private val filterFlow = MutableStateFlow(LogFilter.ALL)
    private val _uiState = MutableStateFlow(LogsUiState())
    val uiState: StateFlow<LogsUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            val formatter = SimpleDateFormat("HH:mm:ss", Locale.US)
            combine(
                logsRepository.entries.sample(LOG_UI_SAMPLE_MS).distinctUntilChanged(),
                filterFlow,
            ) { entries, activeFilter ->
                val filtered = entries.filter { entry ->
                    matchesFilter(entry.tag, activeFilter)
                }
                val slice = if (filtered.size > MAX_VISIBLE_LINES) {
                    filtered.takeLast(MAX_VISIBLE_LINES)
                } else {
                    filtered
                }
                val keyed = slice.map { entry ->
                    val time = formatter.format(Date(entry.timestampMs))
                    LogLineUi(
                        id = entry.id,
                        text = "$time [${entry.level.name.first()}/${entry.tag}] ${entry.message}",
                    )
                }
                Triple(activeFilter, keyed.map { it.text }, keyed)
            }
                .conflate()
                .flowOn(Dispatchers.Default)
                .collect { (activeFilter, formatted, keyed) ->
                    _uiState.update { current ->
                        if (current.filter == activeFilter && current.keyedLines == keyed) {
                            current
                        } else {
                            current.copy(filter = activeFilter, lines = formatted, keyedLines = keyed)
                        }
                    }
                }
        }
    }

    fun onSelectFilter(filter: LogFilter) {
        filterFlow.value = filter
        _uiState.update { it.copy(filter = filter) }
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

    companion object {
        private const val MAX_VISIBLE_LINES = 250
        private const val LOG_UI_SAMPLE_MS = 200L

        internal fun matchesFilter(tag: String, filter: LogFilter): Boolean = when (filter) {
            LogFilter.ALL -> true
            LogFilter.SUPERVISOR -> tag.equals("SupervisorService", ignoreCase = true)
            LogFilter.ALPINE -> tag.startsWith("Alpine", ignoreCase = true)
            LogFilter.N8N -> tag.equals("n8n", ignoreCase = true)
            LogFilter.SEARXNG -> tag.equals("searxng", ignoreCase = true)
        }
    }
}
