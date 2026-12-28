package com.example.pocketdroid.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.pocketdroid.ui.components.EmptyStateCard
import com.example.pocketdroid.ui.components.OutlinedActionButton
import com.example.pocketdroid.ui.theme.MonospaceBodyStyle
import com.example.pocketdroid.ui.theme.PocketDroidTheme
import com.example.pocketdroid.ui.viewmodel.LogFilter
import com.example.pocketdroid.ui.viewmodel.LogsUiState
import com.example.pocketdroid.ui.viewmodel.LogsViewModel

@Composable
fun LogsRoute(
    viewModel: LogsViewModel,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    LaunchedEffect(uiState.copyTextEvent) {
        val text = uiState.copyTextEvent ?: return@LaunchedEffect
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        clipboard.setPrimaryClip(ClipData.newPlainText("PocketDroid logs", text))
        onShowMessage("Logs copied to clipboard")
        viewModel.onCopyEventConsumed()
    }

    LogsContent(
        uiState = uiState,
        onSelectFilter = viewModel::onSelectFilter,
        onCopyLogs = viewModel::onCopyLogs,
        onClearLogs = viewModel::onClearLogs,
        modifier = modifier,
    )
}

@Composable
fun LogsContent(
    uiState: LogsUiState,
    onSelectFilter: (LogFilter) -> Unit,
    onCopyLogs: () -> Unit,
    onClearLogs: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()

    LaunchedEffect(uiState.lines.size) {
        if (uiState.lines.isNotEmpty()) {
            listState.animateScrollToItem(uiState.lines.lastIndex)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedActionButton(
                text = "Copy",
                onClick = onCopyLogs,
                enabled = uiState.lines.isNotEmpty(),
                icon = Icons.Outlined.ContentCopy,
                modifier = Modifier.weight(1f),
            )
            OutlinedActionButton(
                text = "Clear",
                onClick = onClearLogs,
                enabled = uiState.lines.isNotEmpty(),
                icon = Icons.Outlined.DeleteOutline,
                modifier = Modifier.weight(1f),
            )
        }

        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(LogFilter.entries) { filter ->
                FilterChip(
                    selected = uiState.filter == filter,
                    onClick = { onSelectFilter(filter) },
                    label = { Text(text = filter.displayLabel()) },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                )
            }
        }

        if (uiState.lines.isEmpty()) {
            EmptyStateCard(
                icon = Icons.Outlined.Terminal,
                title = "No log entries yet",
                message = "Logs from Alpine setup, SupervisorService, n8n, and SearXNG will stream here live.",
            )
        } else {
            OutlinedCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                shape = MaterialTheme.shapes.large,
            ) {
                SelectionContainer {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (uiState.keyedLines.isNotEmpty()) {
                            items(
                                items = uiState.keyedLines,
                                key = { it.id },
                            ) { item ->
                                Text(
                                    text = item.text,
                                    style = MonospaceBodyStyle,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                        } else {
                            items(
                                count = uiState.lines.size,
                                key = { index -> "${index}_${uiState.lines[index].hashCode()}" },
                            ) { index ->
                                Text(
                                    text = uiState.lines[index],
                                    style = MonospaceBodyStyle,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun LogFilter.displayLabel(): String = when (this) {
    LogFilter.ALL -> "All"
    LogFilter.SUPERVISOR -> "Supervisor"
    LogFilter.ALPINE -> "Alpine"
    LogFilter.N8N -> "n8n"
    LogFilter.SEARXNG -> "SearXNG"
}

@Preview(showBackground = true)
@Composable
private fun LogsPreview() {
    PocketDroidTheme(dynamicColor = false) {
        LogsContent(
            uiState = LogsUiState(
                filter = LogFilter.ALL,
                lines = listOf(
                    "00:45:04 [I/AlpineInstaller] Alpine 3.23.8 is ready",
                    "00:45:13 [I/SupervisorService] SupervisorService started",
                    "01:06:00 [I/n8n] Editor is now accessible via http://localhost:5678",
                ),
            ),
            onSelectFilter = {},
            onCopyLogs = {},
            onClearLogs = {},
        )
    }
}
