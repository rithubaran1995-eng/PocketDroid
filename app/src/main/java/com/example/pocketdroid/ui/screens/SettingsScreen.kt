package com.example.pocketdroid.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.BatterySaver
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.pocketdroid.data.RuntimePathsInfo
import com.example.pocketdroid.ui.components.BadgeTone
import com.example.pocketdroid.ui.components.ErrorBanner
import com.example.pocketdroid.ui.components.LabeledSwitchRow
import com.example.pocketdroid.ui.components.LoadingStateCard
import com.example.pocketdroid.ui.components.OutlinedActionButton
import com.example.pocketdroid.ui.components.SectionCard
import com.example.pocketdroid.ui.components.StatusBadge
import com.example.pocketdroid.ui.components.TonalActionButton
import com.example.pocketdroid.ui.theme.MonospaceBodyStyle
import com.example.pocketdroid.ui.theme.PocketDroidTheme
import com.example.pocketdroid.ui.viewmodel.SettingsUiState
import com.example.pocketdroid.ui.viewmodel.SettingsViewModel

@Composable
fun SettingsRoute(
    viewModel: SettingsViewModel,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    LaunchedEffect(uiState.requestBatterySettingsEvent) {
        if (uiState.requestBatterySettingsEvent) {
            context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            viewModel.onBatterySettingsConsumed()
        }
    }

    LaunchedEffect(uiState.copyTextEvent) {
        val text = uiState.copyTextEvent ?: return@LaunchedEffect
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        clipboard.setPrimaryClip(ClipData.newPlainText("ADB command", text))
        onShowMessage("ADB command copied to clipboard")
        viewModel.onCopyEventConsumed()
    }

    LaunchedEffect(uiState.userMessage) {
        val msg = uiState.userMessage ?: return@LaunchedEffect
        onShowMessage(msg)
        viewModel.onMessageConsumed()
    }

    SettingsContent(
        uiState = uiState,
        onStartOnBootChanged = viewModel::onStartOnBootChanged,
        onOnlyWhileChargingChanged = viewModel::onOnlyWhileChargingChanged,
        onAllowLanAccessChanged = viewModel::onAllowLanAccessChanged,
        onWebhookUrlDraftChanged = viewModel::onWebhookUrlDraftChanged,
        onSaveWebhookUrl = viewModel::onSaveWebhookUrl,
        onClearWebhookUrl = viewModel::onClearWebhookUrl,
        onRestartN8n = viewModel::onRestartN8n,
        onNodeHeapChanged = viewModel::onNodeHeapChanged,
        onBackupN8nData = viewModel::onBackupN8nData,
        onDismissBackupError = viewModel::onBackupErrorDismissed,
        onRequestBatterySettings = viewModel::onRequestBatterySettings,
        onCopyAdbCommand = viewModel::onCopyAdbCommand,
        modifier = modifier,
    )
}

@Composable
fun SettingsContent(
    uiState: SettingsUiState,
    onStartOnBootChanged: (Boolean) -> Unit,
    onOnlyWhileChargingChanged: (Boolean) -> Unit,
    onNodeHeapChanged: (Int) -> Unit,
    onRequestBatterySettings: () -> Unit,
    onCopyAdbCommand: () -> Unit,
    modifier: Modifier = Modifier,
    onAllowLanAccessChanged: (Boolean) -> Unit = {},
    onWebhookUrlDraftChanged: (String) -> Unit = {},
    onSaveWebhookUrl: () -> Unit = {},
    onClearWebhookUrl: () -> Unit = {},
    onRestartN8n: () -> Unit = {},
    onBackupN8nData: () -> Unit = {},
    onDismissBackupError: () -> Unit = {},
) {
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (uiState.isLoading) {
            item(key = "loading") {
                LoadingStateCard(message = "Loading settings…")
            }
            return@LazyColumn
        }

        item(key = "power") {
            SectionCard(
                title = "Power & Boot",
                trailing = {
                    StatusBadge(
                        label = if (uiState.batteryOptExempt) "Unrestricted" else "Optimized",
                        tone = if (uiState.batteryOptExempt) BadgeTone.PRIMARY else BadgeTone.TERTIARY,
                    )
                },
            ) {
                LabeledSwitchRow(
                    title = "Start server on boot",
                    subtitle = "Automatically launch SupervisorService after device reboot.",
                    checked = uiState.startOnBoot,
                    onCheckedChange = onStartOnBootChanged,
                    switchContentDescription = "Start server on boot",
                )
                LabeledSwitchRow(
                    title = "Run only while charging",
                    subtitle = "Pause modules when unplugged and resume when power connects.",
                    checked = uiState.onlyWhileCharging,
                    onCheckedChange = onOnlyWhileChargingChanged,
                    switchContentDescription = "Run only while charging",
                )
                OutlinedActionButton(
                    text = if (uiState.batteryOptExempt) {
                        "Battery optimization: Unrestricted"
                    } else {
                        "Battery optimization settings"
                    },
                    onClick = onRequestBatterySettings,
                    icon = Icons.Outlined.BatterySaver,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        item(key = "local_network") {
            SectionCard(
                title = "Local Network",
                trailing = {
                    StatusBadge(
                        label = if (uiState.allowLanAccess) "LAN ON" else "Local only",
                        tone = if (uiState.allowLanAccess) BadgeTone.PRIMARY else BadgeTone.NEUTRAL,
                    )
                },
            ) {
                LabeledSwitchRow(
                    title = "Allow other devices on the network",
                    subtitle = if (uiState.allowLanAccess) {
                        "n8n listens on all interfaces (0.0.0.0)."
                    } else {
                        "n8n listens only on 127.0.0.1."
                    },
                    checked = uiState.allowLanAccess,
                    onCheckedChange = onAllowLanAccessChanged,
                    switchContentDescription = "Allow other devices on the network",
                )

                OutlinedTextField(
                    value = uiState.webhookBaseUrlDraft,
                    onValueChange = onWebhookUrlDraftChanged,
                    label = { Text(text = "Address for webhook links") },
                    placeholder = { Text(text = "http://192.168.43.1:5678/") },
                    supportingText = {
                        Text(
                            text = uiState.webhookBaseUrlError
                                ?: "Optional. Leave empty to let n8n use its defaults. Sets N8N_WEBHOOK_URL and N8N_EDITOR_BASE_URL on start.",
                        )
                    },
                    isError = uiState.webhookBaseUrlError != null,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TonalActionButton(
                        text = "Save",
                        onClick = onSaveWebhookUrl,
                        enabled = uiState.webhookBaseUrlError == null &&
                            uiState.webhookBaseUrlDraft.trim() != uiState.webhookBaseUrl,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedActionButton(
                        text = "Clear",
                        onClick = onClearWebhookUrl,
                        enabled = uiState.webhookBaseUrl.isNotEmpty() || uiState.webhookBaseUrlDraft.isNotEmpty(),
                        modifier = Modifier.weight(1f),
                    )
                }

                if (uiState.restartN8nNeeded) {
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        androidx.compose.foundation.layout.Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = "Restart n8n to apply",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                            TonalActionButton(
                                text = "Restart",
                                onClick = onRestartN8n,
                                icon = Icons.Outlined.Refresh,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
        }

        item(key = "backup") {
            SectionCard(title = "n8n Data Backup") {
                Text(
                    text = "Exports /root/.n8n (workflows, credentials, and SQLite database) as a .tar.gz archive in this app's external backups folder.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (uiState.backupError != null) {
                    ErrorBanner(
                        message = uiState.backupError,
                        onDismiss = onDismissBackupError,
                    )
                }
                if (uiState.isBackingUp) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                TonalActionButton(
                    text = if (uiState.isBackingUp) "Backing up…" else "Backup n8n data",
                    onClick = onBackupN8nData,
                    enabled = !uiState.isBackingUp,
                    icon = Icons.Outlined.Backup,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (uiState.lastBackupPath != null) {
                    Text(
                        text = "Last backup saved to:",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    SelectionContainer {
                        Text(
                            text = uiState.lastBackupPath,
                            style = MonospaceBodyStyle,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }

        item(key = "node_heap") {
            SectionCard(title = "Node.js Memory Limit (n8n)") {
                Text(
                    text = "Sets NODE_OPTIONS=--max-old-space-size=${uiState.nodeMaxOldSpaceMb} MB for n8n.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(SettingsViewModel.NODE_HEAP_OPTIONS_MB) { mb ->
                        FilterChip(
                            selected = uiState.nodeMaxOldSpaceMb == mb,
                            onClick = { onNodeHeapChanged(mb) },
                            label = { Text(text = "$mb MB") },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                        )
                    }
                }
            }
        }

        item(key = "ppk") {
            SectionCard(title = "Android 12+ Phantom Process Killer") {
                Text(
                    text = "If child processes are killed under heavy load, run this once via ADB:",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SelectionContainer {
                    Text(
                        text = SettingsViewModel.PPK_ADB_COMMAND,
                        style = MonospaceBodyStyle,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                OutlinedActionButton(
                    text = "Copy ADB command",
                    onClick = onCopyAdbCommand,
                    icon = Icons.Outlined.ContentCopy,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        if (uiState.pathsInfo != null) {
            item(key = "paths") {
                SectionCard(title = "Runtime Paths") {
                    SelectionContainer {
                        Text(
                            text = buildString {
                                appendLine("nativeLibDir: ${uiState.pathsInfo.nativeLibDir}")
                                appendLine("rootfsDir: ${uiState.pathsInfo.rootfsDir}")
                                append("prootTmpDir: ${uiState.pathsInfo.prootTmpDir}")
                            },
                            style = MonospaceBodyStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun SettingsPreview() {
    PocketDroidTheme(dynamicColor = false) {
        SettingsContent(
            uiState = SettingsUiState(
                isLoading = false,
                startOnBoot = true,
                onlyWhileCharging = true,
                nodeMaxOldSpaceMb = 1024,
                allowLanAccess = true,
                webhookBaseUrl = "http://192.168.43.1:5678/",
                webhookBaseUrlDraft = "http://192.168.43.1:5678/",
                restartN8nNeeded = true,
                batteryOptExempt = true,
                lastBackupPath = "/storage/emulated/0/Android/data/com.example.pocketdroid/files/backups/n8n-backup-20261220-120000.tar.gz",
                pathsInfo = RuntimePathsInfo(
                    nativeLibDir = "/data/app/.../lib/arm64",
                    rootfsDir = "/data/user/0/.../files/alpine-rootfs",
                    prootTmpDir = "/data/user/0/.../files/proot-tmp",
                ),
            ),
            onStartOnBootChanged = {},
            onOnlyWhileChargingChanged = {},
            onAllowLanAccessChanged = {},
            onWebhookUrlDraftChanged = {},
            onSaveWebhookUrl = {},
            onClearWebhookUrl = {},
            onRestartN8n = {},
            onNodeHeapChanged = {},
            onBackupN8nData = {},
            onDismissBackupError = {},
            onRequestBatterySettings = {},
            onCopyAdbCommand = {},
        )
    }
}
