package com.example.pocketdroid.ui.screens

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.OpenInBrowser
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.pocketdroid.ModuleStatus
import com.example.pocketdroid.N8nModule
import com.example.pocketdroid.data.ModuleInfo
import com.example.pocketdroid.ui.components.BadgeTone
import com.example.pocketdroid.ui.components.EmptyStateCard
import com.example.pocketdroid.ui.components.ErrorBanner
import com.example.pocketdroid.ui.components.LabeledSwitchRow
import com.example.pocketdroid.ui.components.LoadingStateCard
import com.example.pocketdroid.ui.components.OutlinedActionButton
import com.example.pocketdroid.ui.components.SectionCard
import com.example.pocketdroid.ui.components.StatusBadge
import com.example.pocketdroid.ui.components.TonalActionButton
import com.example.pocketdroid.ui.theme.PocketDroidTheme
import com.example.pocketdroid.ui.viewmodel.ModulesUiState
import com.example.pocketdroid.ui.viewmodel.ModulesViewModel

@Composable
fun ModulesRoute(
    viewModel: ModulesViewModel,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    LaunchedEffect(uiState.userMessage) {
        val message = uiState.userMessage ?: return@LaunchedEffect
        onShowMessage(message)
        viewModel.onMessageConsumed()
    }

    LaunchedEffect(uiState.openUrlEvent) {
        val url = uiState.openUrlEvent ?: return@LaunchedEffect
        context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
        viewModel.onOpenUrlConsumed()
    }

    ModulesContent(
        uiState = uiState,
        onToggleEnabled = viewModel::onToggleEnabled,
        onInstallModule = viewModel::onInstallModule,
        onStartModule = viewModel::onStartModule,
        onRestartModule = viewModel::onRestartModule,
        onStopModule = viewModel::onStopModule,
        onOpenN8n = viewModel::onOpenN8n,
        onDismissError = viewModel::onErrorDismissed,
        modifier = modifier,
    )
}

@Composable
fun ModulesContent(
    uiState: ModulesUiState,
    onToggleEnabled: (String, Boolean) -> Unit,
    onInstallModule: (String) -> Unit,
    onStartModule: (String) -> Unit,
    onStopModule: (String) -> Unit,
    onDismissError: () -> Unit,
    modifier: Modifier = Modifier,
    onRestartModule: (String) -> Unit = {},
    onOpenN8n: () -> Unit = {},
) {
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (uiState.errorMessage != null) {
            item(key = "error") {
                ErrorBanner(
                    message = uiState.errorMessage,
                    onDismiss = onDismissError,
                )
            }
        }

        when {
            uiState.isLoading -> {
                item(key = "loading") {
                    LoadingStateCard(message = "Loading registered modules…")
                }
            }
            uiState.modules.isEmpty() -> {
                item(key = "empty") {
                    EmptyStateCard(
                        icon = Icons.Outlined.Extension,
                        title = "No modules available",
                        message = "Add services like PostgreSQL, file server, or tunnels via ModuleRegistry.",
                    )
                }
            }
            else -> {
                items(items = uiState.modules, key = { it.id }) { module ->
                    ModuleCard(
                        module = module,
                        onToggleEnabled = { enabled -> onToggleEnabled(module.id, enabled) },
                        onInstall = { onInstallModule(module.id) },
                        onStart = { onStartModule(module.id) },
                        onRestart = { onRestartModule(module.id) },
                        onStop = { onStopModule(module.id) },
                        onOpenN8n = onOpenN8n,
                    )
                }
            }
        }
    }
}

@Composable
private fun ModuleCard(
    module: ModuleInfo,
    onToggleEnabled: (Boolean) -> Unit,
    onInstall: () -> Unit,
    onStart: () -> Unit,
    onRestart: () -> Unit,
    onStop: () -> Unit,
    onOpenN8n: () -> Unit,
) {
    val tone = when (module.status) {
        ModuleStatus.RUNNING -> BadgeTone.PRIMARY
        ModuleStatus.STARTING, ModuleStatus.INSTALLING -> BadgeTone.TERTIARY
        ModuleStatus.FAILED, ModuleStatus.ERROR -> BadgeTone.ERROR
        ModuleStatus.STOPPED, ModuleStatus.NOT_INSTALLED -> BadgeTone.NEUTRAL
    }

    SectionCard(
        title = module.displayName,
        trailing = {
            StatusBadge(
                label = moduleStatusLabel(module.status),
                tone = tone,
            )
        },
    ) {
        LabeledSwitchRow(
            title = "Auto-start with supervisor",
            subtitle = "Port ${module.port}",
            checked = module.enabled,
            onCheckedChange = onToggleEnabled,
            switchContentDescription = "Enable ${module.displayName}",
        )

        if (module.status == ModuleStatus.INSTALLING) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        when (module.status) {
            ModuleStatus.NOT_INSTALLED -> {
                TonalActionButton(
                    text = "Install",
                    onClick = onInstall,
                    icon = Icons.Outlined.Download,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            ModuleStatus.FAILED, ModuleStatus.ERROR -> {
                if (module.isInstalled) {
                    TonalActionButton(
                        text = "Restart ${module.displayName}",
                        onClick = onRestart,
                        icon = Icons.Outlined.Refresh,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    TonalActionButton(
                        text = "Retry install",
                        onClick = onInstall,
                        icon = Icons.Outlined.Download,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            ModuleStatus.INSTALLING -> {
                TonalActionButton(
                    text = "Installing…",
                    onClick = {},
                    enabled = false,
                    icon = Icons.Outlined.Download,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            ModuleStatus.STOPPED -> {
                TonalActionButton(
                    text = "Start ${module.displayName}",
                    onClick = onStart,
                    icon = Icons.Outlined.PlayArrow,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            ModuleStatus.STARTING -> {
                if (module.id == N8nModule.MODULE_ID && module.canOpen) {
                    TonalActionButton(
                        text = "Open n8n (localhost:5678)",
                        onClick = onOpenN8n,
                        icon = Icons.Outlined.OpenInBrowser,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                OutlinedActionButton(
                    text = "Stop ${module.displayName}",
                    onClick = onStop,
                    icon = Icons.Outlined.Stop,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            ModuleStatus.RUNNING -> {
                if (module.id == N8nModule.MODULE_ID && module.canOpen) {
                    TonalActionButton(
                        text = "Open n8n (localhost:5678)",
                        onClick = onOpenN8n,
                        icon = Icons.Outlined.OpenInBrowser,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedActionButton(
                        text = "Stop ${module.displayName}",
                        onClick = onStop,
                        icon = Icons.Outlined.Stop,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun ModulesPreview() {
    PocketDroidTheme(dynamicColor = false) {
        ModulesContent(
            uiState = ModulesUiState(
                isLoading = false,
                modules = listOf(
                    ModuleInfo("n8n", "n8n", 5678, enabled = true, status = ModuleStatus.RUNNING, isInstalled = true),
                    ModuleInfo("failed", "Failed Demo", 9000, enabled = true, status = ModuleStatus.FAILED, isInstalled = true),
                    ModuleInfo("pg", "PostgreSQL", 5432, enabled = false, status = ModuleStatus.NOT_INSTALLED, isInstalled = false),
                ),
            ),
            onToggleEnabled = { _, _ -> },
            onInstallModule = {},
            onStartModule = {},
            onRestartModule = {},
            onStopModule = {},
            onOpenN8n = {},
            onDismissError = {},
        )
    }
}
