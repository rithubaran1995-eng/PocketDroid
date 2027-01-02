package com.example.pocketdroid.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.OpenInBrowser
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.example.pocketdroid.CloudflareTunnelModule
import com.example.pocketdroid.ModuleCategory
import com.example.pocketdroid.ModuleStatus
import com.example.pocketdroid.N8nModule
import com.example.pocketdroid.SearxngModule
import com.example.pocketdroid.SshTunnelModule
import com.example.pocketdroid.TailscaleModule
import com.example.pocketdroid.data.LocalNetworkAddressMonitor
import com.example.pocketdroid.data.ModuleInfo
import com.example.pocketdroid.data.ModuleInstallProgress
import com.example.pocketdroid.network.RouteCheckKind
import com.example.pocketdroid.network.RouteCheckResult
import com.example.pocketdroid.runtime.DownloadProgressTracker
import com.example.pocketdroid.ui.components.BadgeTone
import com.example.pocketdroid.ui.components.EmptyStateCard
import com.example.pocketdroid.ui.components.ErrorBanner
import com.example.pocketdroid.ui.components.LabeledSwitchRow
import com.example.pocketdroid.ui.components.LoadingStateCard
import com.example.pocketdroid.ui.components.OutlinedActionButton
import com.example.pocketdroid.ui.components.SectionCard
import com.example.pocketdroid.ui.components.StatusBadge
import com.example.pocketdroid.ui.components.TonalActionButton
import com.example.pocketdroid.ui.model.EverydayPresentation
import com.example.pocketdroid.ui.theme.MonospaceBodyStyle
import com.example.pocketdroid.ui.theme.PocketDroidTheme
import com.example.pocketdroid.ui.viewmodel.ModulesUiState
import com.example.pocketdroid.ui.viewmodel.ModulesViewModel

@Composable
fun ModulesRoute(
    viewModel: ModulesViewModel,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier,
    developerMode: Boolean = false,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            viewModel.pollWhileVisible()
        }
    }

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

    LaunchedEffect(uiState.copyTextEvent) {
        val text = uiState.copyTextEvent ?: return@LaunchedEffect
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        clipboard.setPrimaryClip(ClipData.newPlainText("App link", text))
        onShowMessage("Link copied to clipboard")
        viewModel.onCopyEventConsumed()
    }

    LaunchedEffect(uiState.shareUrlEvent) {
        val url = uiState.shareUrlEvent ?: return@LaunchedEffect
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, url)
        }
        context.startActivity(Intent.createChooser(shareIntent, "Share link"))
        viewModel.onShareEventConsumed()
    }

    ModulesContent(
        uiState = uiState,
        developerMode = developerMode,
        onToggleEnabled = viewModel::onToggleEnabled,
        onInstallModule = viewModel::onInstallModule,
        onCancelQueuedInstall = viewModel::onCancelQueuedInstall,
        onStartModule = viewModel::onStartModule,
        onRestartModule = viewModel::onRestartModule,
        onStopModule = viewModel::onStopModule,
        onOpenN8n = viewModel::onOpenN8n,
        onOpenUrl = viewModel::onOpenUrl,
        onCopyUrl = viewModel::onCopyUrl,
        onShareUrl = viewModel::onShareUrl,
        onUseForWebhooks = viewModel::onUseForWebhooks,
        onOpenTunnelConfig = viewModel::onOpenTunnelConfig,
        onTunnelPortDraftChanged = viewModel::onTunnelPortDraftChanged,
        onTunnelTokenDraftChanged = viewModel::onTunnelTokenDraftChanged,
        onSaveTunnelConfig = viewModel::onSaveTunnelConfig,
        onClearTunnelToken = viewModel::onClearTunnelToken,
        onDismissTunnelDialog = viewModel::onDismissTunnelDialog,
        onOpenSshConfig = viewModel::onOpenSshConfig,
        onSshProviderSelected = viewModel::onSshProviderSelected,
        onSshPortDraftChanged = viewModel::onSshPortDraftChanged,
        onSaveSshConfig = viewModel::onSaveSshConfig,
        onDismissSshDialog = viewModel::onDismissSshDialog,
        onVerifyModuleUrl = viewModel::onVerifyModuleUrl,
        onOpenTailscaleConfig = viewModel::onOpenTailscaleConfig,
        onTailscaleLoginServerDraftChanged = viewModel::onTailscaleLoginServerDraftChanged,
        onTailscalePortDraftChanged = viewModel::onTailscalePortDraftChanged,
        onTailscaleAuthKeyDraftChanged = viewModel::onTailscaleAuthKeyDraftChanged,
        onSaveTailscaleConfig = viewModel::onSaveTailscaleConfig,
        onClearTailscaleAuthKey = viewModel::onClearTailscaleAuthKey,
        onDismissTailscaleDialog = viewModel::onDismissTailscaleDialog,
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
    developerMode: Boolean = false,
    onCancelQueuedInstall: (String) -> Unit = {},
    onRestartModule: (String) -> Unit = {},
    onOpenN8n: () -> Unit = {},
    onOpenUrl: (String) -> Unit = {},
    onCopyUrl: (String) -> Unit = {},
    onShareUrl: (String) -> Unit = {},
    onUseForWebhooks: (String) -> Unit = {},
    onVerifyModuleUrl: (String, String) -> Unit = { _, _ -> },
    onOpenTunnelConfig: () -> Unit = {},
    onTunnelPortDraftChanged: (String) -> Unit = {},
    onTunnelTokenDraftChanged: (String) -> Unit = {},
    onSaveTunnelConfig: () -> Unit = {},
    onClearTunnelToken: () -> Unit = {},
    onDismissTunnelDialog: () -> Unit = {},
    onOpenSshConfig: () -> Unit = {},
    onSshProviderSelected: (String) -> Unit = {},
    onSshPortDraftChanged: (String) -> Unit = {},
    onSaveSshConfig: () -> Unit = {},
    onDismissSshDialog: () -> Unit = {},
    onOpenTailscaleConfig: () -> Unit = {},
    onTailscaleLoginServerDraftChanged: (String) -> Unit = {},
    onTailscalePortDraftChanged: (String) -> Unit = {},
    onTailscaleAuthKeyDraftChanged: (String) -> Unit = {},
    onSaveTailscaleConfig: () -> Unit = {},
    onClearTailscaleAuthKey: () -> Unit = {},
    onDismissTailscaleDialog: () -> Unit = {},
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
                    LoadingStateCard(message = if (developerMode) "Loading registered modules…" else "Loading your apps…")
                }
            }
            uiState.modules.isEmpty() -> {
                item(key = "empty") {
                    EmptyStateCard(
                        icon = Icons.Outlined.Apps,
                        title = "No apps available",
                        message = if (developerMode) {
                            "Add services like PostgreSQL, file server, or tunnels via ModuleRegistry."
                        } else {
                            "Apps you install for your server will appear here."
                        },
                    )
                }
            }
            else -> {
                val sections = EverydayPresentation.groupModulesByCategory(uiState.modules)
                sections.forEachIndexed { index, section ->
                    item(key = "section_${section.category.name}") {
                        ModuleSectionHeader(
                            title = section.title,
                            subtitle = section.subtitle,
                            topSpacing = index > 0,
                        )
                    }
                    items(items = section.modules, key = { it.id }) { module ->
                        ModuleCard(
                            module = module,
                            installProgress = uiState.installProgress[module.id],
                            routeCheck = uiState.routeChecks[module.id],
                            isVerifyingRoute = module.id in uiState.verifyingModuleIds,
                            webhookBaseUrl = uiState.webhookBaseUrl,
                            developerMode = developerMode,
                            onToggleEnabled = { enabled -> onToggleEnabled(module.id, enabled) },
                            onInstall = { onInstallModule(module.id) },
                            onCancelQueued = { onCancelQueuedInstall(module.id) },
                            onStart = { onStartModule(module.id) },
                            onRestart = { onRestartModule(module.id) },
                            onStop = { onStopModule(module.id) },
                            onOpenN8n = onOpenN8n,
                            onOpenUrl = onOpenUrl,
                            onCopyUrl = onCopyUrl,
                            onShareUrl = onShareUrl,
                            onUseForWebhooks = onUseForWebhooks,
                            onVerifyUrl = { url -> onVerifyModuleUrl(module.id, url) },
                            onConfigure = when (module.id) {
                                CloudflareTunnelModule.MODULE_ID -> onOpenTunnelConfig
                                SshTunnelModule.MODULE_ID -> onOpenSshConfig
                                TailscaleModule.MODULE_ID -> onOpenTailscaleConfig
                                else -> null
                            },
                        )
                    }
                }
            }
        }
    }

    if (uiState.tunnelDialogOpen) {
        AlertDialog(
            onDismissRequest = onDismissTunnelDialog,
            title = { Text(text = if (developerMode) "Configure Cloudflare Tunnel" else "Cloudflare Link Options") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = if (developerMode) {
                            "Leave the token empty for a free Quick Tunnel (*.trycloudflare.com). Paste a Cloudflare Zero Trust token to run a persistent Named Tunnel (stored in a protected 0600 file inside Alpine)."
                        } else {
                            "Leave the token blank for a quick temporary link, or paste your Cloudflare domain token for a permanent address."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = uiState.tunnelPortDraft,
                        onValueChange = onTunnelPortDraftChanged,
                        label = { Text(text = if (developerMode) "Local target port" else "App port") },
                        placeholder = { Text(text = "5678") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = uiState.tunnelTokenDraft,
                        onValueChange = onTunnelTokenDraftChanged,
                        label = {
                            Text(
                                text = if (uiState.tunnelHasSavedToken) {
                                    "Replace token (optional)"
                                } else {
                                    "Cloudflare token (optional)"
                                },
                            )
                        },
                        supportingText = {
                            Text(
                                text = when {
                                    uiState.tunnelError != null -> uiState.tunnelError
                                    uiState.tunnelHasSavedToken -> "A token is saved. Leave blank to keep it, or clear it below."
                                    else -> "Optional. No account needed for a quick link."
                                },
                            )
                        },
                        isError = uiState.tunnelError != null,
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (uiState.tunnelHasSavedToken) {
                        TextButton(onClick = onClearTunnelToken) {
                            Text(text = "Clear saved token")
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = onSaveTunnelConfig,
                    enabled = uiState.tunnelError == null,
                ) {
                    Text(text = "Save")
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissTunnelDialog) {
                    Text(text = "Cancel")
                }
            },
        )
    }

    if (uiState.sshDialogOpen) {
        AlertDialog(
            onDismissRequest = onDismissSshDialog,
            title = { Text(text = if (developerMode) "Configure SSH Tunnel" else "Instant Web Link Options") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = "Choose a free link service to share your server securely over the internet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = uiState.sshProviderDraft == SshTunnelModule.PROVIDER_LOCALHOST_RUN,
                            onClick = { onSshProviderSelected(SshTunnelModule.PROVIDER_LOCALHOST_RUN) },
                            label = { Text(text = "localhost.run") },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                        )
                        FilterChip(
                            selected = uiState.sshProviderDraft == SshTunnelModule.PROVIDER_PINGGY,
                            onClick = { onSshProviderSelected(SshTunnelModule.PROVIDER_PINGGY) },
                            label = { Text(text = "pinggy.io") },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                        )
                    }
                    OutlinedTextField(
                        value = uiState.sshPortDraft,
                        onValueChange = onSshPortDraftChanged,
                        label = { Text(text = if (developerMode) "Local target port" else "App port") },
                        placeholder = { Text(text = "5678") },
                        supportingText = {
                            Text(text = uiState.sshError ?: "Default n8n port is 5678.")
                        },
                        isError = uiState.sshError != null,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = onSaveSshConfig,
                    enabled = uiState.sshError == null,
                ) {
                    Text(text = "Save")
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissSshDialog) {
                    Text(text = "Cancel")
                }
            },
        )
    }

    if (uiState.tailscaleDialogOpen) {
        AlertDialog(
            onDismissRequest = onDismissTailscaleDialog,
            title = { Text(text = if (developerMode) "Configure Tailscale" else "Private Access Options") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = "Runs Tailscale inside Alpine with userspace networking (no root, no Android VPN slot). Optional Headscale login server and auth key are stored securely on this phone.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = uiState.tailscalePortDraft,
                        onValueChange = onTailscalePortDraftChanged,
                        label = { Text(text = if (developerMode) "Local target port" else "App port") },
                        placeholder = { Text(text = "5678") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = uiState.tailscaleLoginServerDraft,
                        onValueChange = onTailscaleLoginServerDraftChanged,
                        label = { Text(text = "Custom login server (optional)") },
                        placeholder = { Text(text = "https://headscale.example.com") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = uiState.tailscaleAuthKeyDraft,
                        onValueChange = onTailscaleAuthKeyDraftChanged,
                        label = {
                            Text(
                                text = if (uiState.tailscaleHasSavedAuthKey) {
                                    "Replace auth key (optional)"
                                } else {
                                    "Auth key (optional)"
                                },
                            )
                        },
                        supportingText = {
                            Text(
                                text = when {
                                    uiState.tailscaleError != null -> uiState.tailscaleError
                                    uiState.tailscaleHasSavedAuthKey -> "Encrypted in Android Keystore. Leave blank to keep it."
                                    else -> "Optional. Leave blank to sign in via browser."
                                },
                            )
                        },
                        isError = uiState.tailscaleError != null,
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (uiState.tailscaleHasSavedAuthKey) {
                        TextButton(onClick = onClearTailscaleAuthKey) {
                            Text(text = "Clear saved auth key")
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = onSaveTailscaleConfig,
                    enabled = uiState.tailscaleError == null,
                ) {
                    Text(text = "Save")
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissTailscaleDialog) {
                    Text(text = "Cancel")
                }
            },
        )
    }
}

@Composable
private fun ModuleSectionHeader(
    title: String,
    subtitle: String?,
    topSpacing: Boolean,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = if (topSpacing) 8.dp else 0.dp, bottom = 2.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
        )
        if (!subtitle.isNullOrBlank()) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ModuleCard(
    module: ModuleInfo,
    installProgress: ModuleInstallProgress?,
    routeCheck: RouteCheckResult?,
    isVerifyingRoute: Boolean,
    webhookBaseUrl: String,
    developerMode: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
    onInstall: () -> Unit,
    onCancelQueued: () -> Unit,
    onStart: () -> Unit,
    onRestart: () -> Unit,
    onStop: () -> Unit,
    onOpenN8n: () -> Unit,
    onOpenUrl: (String) -> Unit,
    onCopyUrl: (String) -> Unit,
    onShareUrl: (String) -> Unit,
    onUseForWebhooks: (String) -> Unit,
    onVerifyUrl: (String) -> Unit,
    onConfigure: (() -> Unit)?,
) {
    val presentation = EverydayPresentation.describeModule(module, developerMode)

    SectionCard(
        title = presentation.title,
        trailing = {
            StatusBadge(
                label = presentation.statusLabel,
                tone = presentation.badgeTone,
            )
        },
    ) {
        Text(
            text = presentation.description,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        if (module.category == ModuleCategory.N8N_TOOL && module.attachedToModuleId == N8nModule.MODULE_ID) {
            Text(
                text = "Linked to n8n — starts with n8n",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        val resourceEstimate = listOf(module.typicalMemoryLabel, module.typicalCpuLabel)
            .filter { it.isNotBlank() }
            .joinToString(" • ")
        if (resourceEstimate.isNotEmpty()) {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = RoundedCornerShape(8.dp),
                ) {
                    Text(
                        text = resourceEstimate,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
        }

        LabeledSwitchRow(
            title = if (developerMode) "Auto-start with supervisor" else "Start automatically",
            subtitle = presentation.detailLabel ?: if (module.enabled) {
                "Starts when your server turns on"
            } else {
                "Starts only when you tap Start"
            },
            checked = module.enabled,
            onCheckedChange = onToggleEnabled,
            switchContentDescription = "Enable ${presentation.title}",
        )

        if (module.authUrl != null) {
            TonalActionButton(
                text = "Sign in to Tailscale",
                onClick = { onOpenUrl(module.authUrl) },
                icon = Icons.Outlined.OpenInBrowser,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        if (module.publicUrl != null) {
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SelectionContainer {
                        Text(
                            text = module.publicUrl,
                            style = MonospaceBodyStyle,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedActionButton(
                            text = "Copy",
                            onClick = { onCopyUrl(module.publicUrl) },
                            icon = Icons.Outlined.ContentCopy,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedActionButton(
                            text = "Share",
                            onClick = { onShareUrl(module.publicUrl) },
                            icon = Icons.Outlined.Share,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    OutlinedActionButton(
                        text = if (isVerifyingRoute) "Verifying…" else "Verify",
                        onClick = { onVerifyUrl(module.publicUrl) },
                        enabled = !isVerifyingRoute,
                        icon = Icons.Outlined.VerifiedUser,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    val supportsWebhookSync = (module.id == SshTunnelModule.MODULE_ID ||
                        module.id == CloudflareTunnelModule.MODULE_ID) &&
                        module.publicUrl.startsWith("https://", ignoreCase = true) &&
                        LocalNetworkAddressMonitor.isValidWebhookAddress(module.publicUrl)
                    if (supportsWebhookSync) {
                        val isActiveForWebhooks = ModulesViewModel.isWebhookUrlActive(
                            candidateUrl = module.publicUrl,
                            savedWebhookUrl = webhookBaseUrl,
                        )
                        OutlinedActionButton(
                            text = if (isActiveForWebhooks) "Active for webhooks" else "Use for n8n Webhooks",
                            onClick = { onUseForWebhooks(module.publicUrl) },
                            enabled = !isActiveForWebhooks,
                            icon = if (isActiveForWebhooks) Icons.Outlined.Check else Icons.Outlined.Link,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (isVerifyingRoute) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    if (routeCheck != null) {
                        StatusBadge(
                            label = if (routeCheck.isReachable) "Reachable" else "Check failed",
                            tone = if (routeCheck.isReachable) BadgeTone.PRIMARY else BadgeTone.ERROR,
                        )
                        Text(
                            text = routeCheck.summary,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (routeCheck.isReachable) {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            } else {
                                MaterialTheme.colorScheme.error
                            },
                        )
                    }
                    Text(
                        text = when {
                            module.id == SearxngModule.MODULE_ID ->
                                "Paste into n8n → Settings → Assistant → Add web search → SearXNG."
                            module.id == TailscaleModule.MODULE_ID ->
                                "Use this 100.x.y.z link from other devices on your Tailscale network."
                            developerMode ->
                                "Tip: For HTTPS n8n webhooks, copy this link into Settings → Address for webhook links."
                            else ->
                                "Tip: Paste this link in Settings → Custom web address if your workflows use webhooks."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }
        }

        if (module.status == ModuleStatus.INSTALLING) {
            if (installProgress != null && installProgress.progressPercent in 0..100) {
                LinearProgressIndicator(
                    progress = { installProgress.progressPercent / 100f },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            if (installProgress != null) {
                val elapsed = DownloadProgressTracker.formatElapsed(installProgress.elapsedSeconds)
                val caption = if (installProgress.bytesPerSecond >= 16.0 * 1024.0) {
                    val speed = DownloadProgressTracker.formatSpeed(installProgress.bytesPerSecond)
                    "${installProgress.phaseLabel} • $speed • $elapsed"
                } else {
                    "${installProgress.phaseLabel} • $elapsed"
                }
                Text(
                    text = caption,
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (module.isQueued) {
            OutlinedActionButton(
                text = "Cancel",
                onClick = onCancelQueued,
                icon = Icons.Outlined.Close,
                modifier = Modifier.fillMaxWidth(),
            )
        } else when (module.status) {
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
                        text = "Restart",
                        onClick = onRestart,
                        icon = Icons.Outlined.Refresh,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    TonalActionButton(
                        text = "Install",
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
                    text = "Start",
                    onClick = onStart,
                    icon = Icons.Outlined.PlayArrow,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            ModuleStatus.STARTING -> {
                if (module.id == N8nModule.MODULE_ID && module.canOpen) {
                    TonalActionButton(
                        text = "Open",
                        onClick = onOpenN8n,
                        icon = Icons.Outlined.OpenInBrowser,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                OutlinedActionButton(
                    text = "Stop",
                    onClick = onStop,
                    icon = Icons.Outlined.Stop,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            ModuleStatus.RUNNING -> {
                if (module.publicUrl != null) {
                    TonalActionButton(
                        text = "Open",
                        onClick = { onOpenUrl(module.publicUrl) },
                        icon = Icons.Outlined.OpenInBrowser,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else if (module.id == N8nModule.MODULE_ID && module.canOpen) {
                    TonalActionButton(
                        text = "Open",
                        onClick = onOpenN8n,
                        icon = Icons.Outlined.OpenInBrowser,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                OutlinedActionButton(
                    text = "Stop",
                    onClick = onStop,
                    icon = Icons.Outlined.Stop,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        if (onConfigure != null && module.status != ModuleStatus.INSTALLING) {
            OutlinedActionButton(
                text = "Options",
                onClick = onConfigure,
                icon = Icons.Outlined.Tune,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Preview(showBackground = true, widthDp = 360)
@Composable
private fun ModulesPreview() {
    PocketDroidTheme(dynamicColor = false) {
        ModulesContent(
            uiState = ModulesUiState(
                isLoading = false,
                modules = listOf(
                    ModuleInfo(
                        id = "n8n",
                        displayName = "n8n",
                        port = 5678,
                        enabled = true,
                        status = ModuleStatus.RUNNING,
                        isInstalled = true,
                        typicalMemoryLabel = "~450–650 MB RAM",
                        typicalCpuLabel = "Medium CPU",
                        category = ModuleCategory.APP,
                    ),
                    ModuleInfo(
                        id = SearxngModule.MODULE_ID,
                        displayName = "SearXNG Search",
                        port = SearxngModule.DEFAULT_PORT,
                        enabled = false,
                        status = ModuleStatus.RUNNING,
                        isInstalled = true,
                        publicUrl = SearxngModule.LOCAL_URL,
                        typicalMemoryLabel = "~120–200 MB RAM",
                        typicalCpuLabel = "Low CPU",
                        category = ModuleCategory.N8N_TOOL,
                        attachedToModuleId = N8nModule.MODULE_ID,
                    ),
                    ModuleInfo(
                        id = SshTunnelModule.MODULE_ID,
                        displayName = "SSH Tunnel",
                        port = 5678,
                        enabled = true,
                        status = ModuleStatus.RUNNING,
                        isInstalled = true,
                        publicUrl = "https://demo-123.run.pinggy-free.link",
                        typicalMemoryLabel = "~45 MB RAM",
                        typicalCpuLabel = "Low CPU",
                        category = ModuleCategory.NETWORKING,
                    ),
                    ModuleInfo(
                        id = CloudflareTunnelModule.MODULE_ID,
                        displayName = "Cloudflare Tunnel",
                        port = 5678,
                        enabled = false,
                        status = ModuleStatus.RUNNING,
                        isInstalled = true,
                        publicUrl = "https://active.trycloudflare.com",
                        typicalMemoryLabel = "~45–75 MB RAM",
                        typicalCpuLabel = "Low CPU",
                        category = ModuleCategory.NETWORKING,
                    ),
                    ModuleInfo(
                        id = TailscaleModule.MODULE_ID,
                        displayName = "Tailscale",
                        port = 5678,
                        enabled = true,
                        status = ModuleStatus.RUNNING,
                        isInstalled = true,
                        publicUrl = "http://100.64.12.34:5678",
                        typicalMemoryLabel = "~50–80 MB RAM",
                        typicalCpuLabel = "Low CPU",
                        category = ModuleCategory.NETWORKING,
                    ),
                ),
                webhookBaseUrl = "https://active.trycloudflare.com/",
                routeChecks = mapOf(
                    TailscaleModule.MODULE_ID to RouteCheckResult(
                        kind = RouteCheckKind.OK,
                        summary = "Tailnet connected & local app OK (124 ms) — open 100.x link from another device",
                        httpCode = 200,
                        latencyMs = 124L,
                    ),
                ),
            ),
            developerMode = false,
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

@Preview(showBackground = true, widthDp = 360)
@Composable
private fun ModulesInstallingPreview() {
    PocketDroidTheme(dynamicColor = false) {
        ModulesContent(
            uiState = ModulesUiState(
                isLoading = false,
                modules = listOf(
                    ModuleInfo("n8n", "n8n", 5678, enabled = true, status = ModuleStatus.INSTALLING, isInstalled = false),
                ),
                installProgress = mapOf(
                    "n8n" to ModuleInstallProgress(
                        moduleId = "n8n",
                        phaseLabel = "Downloading n8n packages…",
                        bytesPerSecond = 1.8 * 1024 * 1024,
                        elapsedSeconds = 80L,
                    ),
                ),
            ),
            developerMode = false,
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

@Preview(showBackground = true, widthDp = 360)
@Composable
private fun ModulesInstallQueuePreview() {
    PocketDroidTheme(dynamicColor = false) {
        ModulesContent(
            uiState = ModulesUiState(
                isLoading = false,
                activeInstallModuleId = SearxngModule.MODULE_ID,
                queuedModuleIds = listOf(
                    SshTunnelModule.MODULE_ID,
                    CloudflareTunnelModule.MODULE_ID,
                ),
                modules = listOf(
                    ModuleInfo(
                        id = SearxngModule.MODULE_ID,
                        displayName = "SearXNG Search",
                        port = SearxngModule.DEFAULT_PORT,
                        enabled = false,
                        status = ModuleStatus.INSTALLING,
                        isInstalled = false,
                        typicalMemoryLabel = "~120–200 MB RAM",
                        typicalCpuLabel = "Low CPU",
                        category = ModuleCategory.N8N_TOOL,
                        attachedToModuleId = N8nModule.MODULE_ID,
                    ),
                    ModuleInfo(
                        id = SshTunnelModule.MODULE_ID,
                        displayName = "SSH Tunnel",
                        port = 5678,
                        enabled = false,
                        status = ModuleStatus.NOT_INSTALLED,
                        isInstalled = false,
                        typicalMemoryLabel = "~45 MB RAM",
                        typicalCpuLabel = "Low CPU",
                        category = ModuleCategory.NETWORKING,
                        isQueued = true,
                        queuePosition = 1,
                    ),
                    ModuleInfo(
                        id = CloudflareTunnelModule.MODULE_ID,
                        displayName = "Cloudflare Tunnel",
                        port = 5678,
                        enabled = false,
                        status = ModuleStatus.FAILED,
                        isInstalled = false,
                        typicalMemoryLabel = "~45–75 MB RAM",
                        typicalCpuLabel = "Low CPU",
                        category = ModuleCategory.NETWORKING,
                        isQueued = true,
                        queuePosition = 2,
                    ),
                ),
                installProgress = mapOf(
                    SearxngModule.MODULE_ID to ModuleInstallProgress(
                        moduleId = SearxngModule.MODULE_ID,
                        phaseLabel = "Installing SearXNG…",
                        bytesPerSecond = 2.4 * 1024 * 1024,
                        elapsedSeconds = 27L,
                    ),
                ),
            ),
            developerMode = false,
            onToggleEnabled = { _, _ -> },
            onInstallModule = {},
            onCancelQueuedInstall = {},
            onStartModule = {},
            onRestartModule = {},
            onStopModule = {},
            onOpenN8n = {},
            onDismissError = {},
        )
    }
}
