package com.example.pocketdroid.ui.screens

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.Build
import android.os.PersistableBundle
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.pocketdroid.LogStore
import com.example.pocketdroid.data.CliLine
import com.example.pocketdroid.data.CliLineKind
import com.example.pocketdroid.data.CliRepository
import com.example.pocketdroid.ui.components.BadgeTone
import com.example.pocketdroid.ui.components.EmptyStateCard
import com.example.pocketdroid.ui.components.ErrorBanner
import com.example.pocketdroid.ui.components.StatusBadge
import com.example.pocketdroid.ui.theme.MonospaceBodyStyle
import com.example.pocketdroid.ui.theme.PocketDroidTheme
import com.example.pocketdroid.ui.viewmodel.CliUiState
import com.example.pocketdroid.ui.viewmodel.CliViewModel

@Composable
fun CliRoute(
    viewModel: CliViewModel,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    LaunchedEffect(uiState.copyTextEvent) {
        val text = uiState.copyTextEvent ?: return@LaunchedEffect
        val redacted = LogStore.redactSensitiveText(text)
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        val clip = ClipData.newPlainText("PocketDroid CLI output", redacted)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description.extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        }
        clipboard.setPrimaryClip(clip)
        onShowMessage("CLI output copied to clipboard")
        viewModel.onCopyEventConsumed()
    }

    CliContent(
        uiState = uiState,
        onConnect = viewModel::onConnect,
        onRestart = viewModel::onRestart,
        onDisconnect = viewModel::onDisconnect,
        onCommandInputChanged = viewModel::onCommandInputChanged,
        onRunCommand = { viewModel.onRunCommand() },
        onRunQuickCommand = { cmd -> viewModel.onRunCommand(cmd) },
        onPreviousCommand = viewModel::onPreviousCommand,
        onNextCommand = viewModel::onNextCommand,
        onCopyOutput = viewModel::onCopyOutput,
        onClearOutput = viewModel::onClearOutput,
        onDismissError = viewModel::onErrorDismissed,
        modifier = modifier,
    )
}

@Composable
fun CliContent(
    uiState: CliUiState,
    onConnect: () -> Unit,
    onRestart: () -> Unit,
    onDisconnect: () -> Unit,
    onCommandInputChanged: (String) -> Unit,
    onRunCommand: () -> Unit,
    onRunQuickCommand: (String) -> Unit,
    onPreviousCommand: () -> Unit,
    onNextCommand: () -> Unit,
    onCopyOutput: () -> Unit,
    onClearOutput: () -> Unit,
    onDismissError: () -> Unit,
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
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (uiState.errorMessage != null) {
            ErrorBanner(
                message = uiState.errorMessage,
                onDismiss = onDismissError,
            )
        }

        // Session header & toolbar (2 compact rows so action icons never clip on narrow screens)
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val (label, tone) = when {
                    uiState.isConnecting -> "Connecting…" to BadgeTone.TERTIARY
                    uiState.isConnected -> CliRepository.formatPrompt(uiState.currentWorkingDir).trimEnd() to BadgeTone.PRIMARY
                    else -> "Stopped" to BadgeTone.NEUTRAL
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(rememberScrollState()),
                ) {
                    StatusBadge(
                        label = label,
                        tone = tone,
                    )
                }
                if (uiState.isConnected) {
                    if (uiState.isCommandRunning) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                            )
                            Text(
                                text = "Running…",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.tertiary,
                            )
                        }
                    } else {
                        StatusBadge(
                            label = "Ready",
                            tone = BadgeTone.SECONDARY,
                        )
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.End,
            ) {
                if (uiState.isConnected) {
                    IconButton(
                        onClick = onRestart,
                        modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                    ) {
                        Icon(Icons.Outlined.Refresh, contentDescription = "Restart shell")
                    }
                    IconButton(
                        onClick = onDisconnect,
                        modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                    ) {
                        Icon(Icons.Outlined.Stop, contentDescription = "Stop shell")
                    }
                } else {
                    IconButton(
                        onClick = onConnect,
                        enabled = !uiState.isConnecting,
                        modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                    ) {
                        Icon(Icons.Outlined.PlayArrow, contentDescription = "Start shell")
                    }
                }
                IconButton(
                    onClick = onCopyOutput,
                    enabled = uiState.lines.isNotEmpty(),
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                ) {
                    Icon(Icons.Outlined.ContentCopy, contentDescription = "Copy output")
                }
                IconButton(
                    onClick = onClearOutput,
                    enabled = uiState.lines.isNotEmpty(),
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                ) {
                    Icon(Icons.Outlined.DeleteOutline, contentDescription = "Clear output")
                }
            }
        }

        if (uiState.isCommandRunning || uiState.isConnecting) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        // Terminal output
        if (uiState.lines.isEmpty()) {
            EmptyStateCard(
                icon = Icons.Outlined.Terminal,
                title = "Alpine Shell Ready",
                message = "Tap Start or send a command below to run commands inside Alpine Linux (proot). Session state such as cd and env vars persists until stopped.",
                modifier = Modifier.weight(1f),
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
                        items(items = uiState.lines, key = { it.id }) { line ->
                            val color = when (line.kind) {
                                CliLineKind.COMMAND -> MaterialTheme.colorScheme.primary
                                CliLineKind.PROMPT -> MaterialTheme.colorScheme.secondary
                                CliLineKind.ERROR -> MaterialTheme.colorScheme.error
                                CliLineKind.SYSTEM -> MaterialTheme.colorScheme.onSurfaceVariant
                                CliLineKind.OUTPUT -> MaterialTheme.colorScheme.onSurface
                            }
                            Text(
                                text = line.text,
                                style = MonospaceBodyStyle.copy(
                                    fontWeight = when (line.kind) {
                                        CliLineKind.COMMAND, CliLineKind.PROMPT -> FontWeight.SemiBold
                                        else -> FontWeight.Normal
                                    },
                                ),
                                color = color,
                            )
                        }
                    }
                }
            }
        }

        // Quick command chips
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(CliViewModel.QUICK_COMMANDS) { cmd ->
                AssistChip(
                    onClick = { onRunQuickCommand(cmd) },
                    enabled = !uiState.isCommandRunning && !uiState.isConnecting,
                    label = { Text(text = cmd, style = MonospaceBodyStyle) },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                )
            }
        }

        // Command input bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            OutlinedTextField(
                value = uiState.commandInput,
                onValueChange = onCommandInputChanged,
                modifier = Modifier.weight(1f),
                singleLine = true,
                textStyle = MonospaceBodyStyle,
                placeholder = { Text(text = "Enter command…", style = MonospaceBodyStyle) },
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Ascii,
                    imeAction = ImeAction.Send,
                ),
                keyboardActions = KeyboardActions(
                    onSend = {
                        if (!uiState.isCommandRunning && !uiState.isConnecting) {
                            onRunCommand()
                        }
                    },
                ),
            )
            if (uiState.canNavigateHistory) {
                IconButton(
                    onClick = onPreviousCommand,
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                ) {
                    Icon(Icons.Outlined.KeyboardArrowUp, contentDescription = "Previous command")
                }
                IconButton(
                    onClick = onNextCommand,
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                ) {
                    Icon(Icons.Outlined.KeyboardArrowDown, contentDescription = "Next command")
                }
            }
            FilledIconButton(
                onClick = onRunCommand,
                enabled = uiState.commandInput.isNotBlank() &&
                    !uiState.isConnecting &&
                    !uiState.isCommandRunning,
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
            ) {
                Icon(Icons.AutoMirrored.Outlined.Send, contentDescription = "Run command")
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun CliPreview() {
    PocketDroidTheme(dynamicColor = false) {
        CliContent(
            uiState = CliUiState(
                isConnected = true,
                commandInput = "ls -la /root/.n8n",
                commandHistory = listOf("uname -a", "node -v"),
                lines = listOf(
                    CliLine(1L, "Connected to Alpine shell (/bin/sh as root)", CliLineKind.SYSTEM),
                    CliLine(2L, "# uname -a", CliLineKind.COMMAND),
                    CliLine(3L, "Linux localhost 6.6.118-android15 aarch64 Linux", CliLineKind.OUTPUT),
                    CliLine(4L, "root@alpine:~# node -v", CliLineKind.COMMAND),
                    CliLine(5L, "v24.24.0", CliLineKind.OUTPUT),
                    CliLine(6L, "[exit 0 • 85ms]", CliLineKind.SYSTEM),
                ),
            ),
            onConnect = {},
            onRestart = {},
            onDisconnect = {},
            onCommandInputChanged = {},
            onRunCommand = {},
            onRunQuickCommand = {},
            onPreviousCommand = {},
            onNextCommand = {},
            onCopyOutput = {},
            onClearOutput = {},
            onDismissError = {},
        )
    }
}
