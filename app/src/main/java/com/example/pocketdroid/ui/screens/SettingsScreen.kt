package com.example.pocketdroid.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.BatterySaver
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.pocketdroid.data.BackupBundle
import com.example.pocketdroid.data.BackupFormat
import com.example.pocketdroid.data.BackupSchedule
import com.example.pocketdroid.data.RuntimePathsInfo
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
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
    onOpenCli: () -> Unit = {},
    onOpenLogs: () -> Unit = {},
    onVerifyLinuxEngine: () -> Unit = {},
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    val exportBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/gzip"),
    ) { uri ->
        if (uri != null) {
            viewModel.onExportBackupToUri(uri)
        }
    }

    val importBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            viewModel.onImportBackupUriSelected(uri)
        }
    }

    val backupFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            runCatching { context.contentResolver.takePersistableUriPermission(uri, flags) }
            val label = uri.lastPathSegment
                ?.substringAfter(':')
                ?.ifBlank { null }
                ?: uri.toString()
            viewModel.onBackupFolderSelected(uri, label)
        }
    }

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
        onLogsInMemoryOnlyChanged = viewModel::onLogsInMemoryOnlyChanged,
        onBackupScheduleChanged = viewModel::onBackupScheduleChanged,
        onChooseBackupFolder = { backupFolderLauncher.launch(null) },
        onDeveloperModeChanged = viewModel::onDeveloperModeChanged,
        onAllowLanAccessChanged = viewModel::onAllowLanAccessChanged,
        onWebhookUrlDraftChanged = viewModel::onWebhookUrlDraftChanged,
        onSaveWebhookUrl = viewModel::onSaveWebhookUrl,
        onClearWebhookUrl = viewModel::onClearWebhookUrl,
        onRestartN8n = viewModel::onRestartN8n,
        onNodeHeapChanged = viewModel::onNodeHeapChanged,
        onBackupN8nData = { exportBackupLauncher.launch(BackupBundle.buildBackupFileName()) },
        onImportBackup = {
            importBackupLauncher.launch(
                arrayOf(
                    "application/gzip",
                    "application/x-gzip",
                    "application/x-compressed-tar",
                    "application/octet-stream",
                    "*/*",
                )
            )
        },
        onRestoreDataToggle = viewModel::onRestoreDataToggle,
        onRestoreOperationsToggle = viewModel::onRestoreOperationsToggle,
        onConfirmImport = viewModel::onConfirmImport,
        onCancelImport = viewModel::onCancelImport,
        onDismissBackupError = viewModel::onBackupErrorDismissed,
        onRequestBatterySettings = viewModel::onRequestBatterySettings,
        onCopyAdbCommand = viewModel::onCopyAdbCommand,
        onOpenCli = onOpenCli,
        onOpenLogs = onOpenLogs,
        onVerifyLinuxEngine = onVerifyLinuxEngine,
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
    onLogsInMemoryOnlyChanged: (Boolean) -> Unit = {},
    onBackupScheduleChanged: (BackupSchedule) -> Unit = {},
    onChooseBackupFolder: () -> Unit = {},
    onDeveloperModeChanged: (Boolean) -> Unit = {},
    onAllowLanAccessChanged: (Boolean) -> Unit = {},
    onWebhookUrlDraftChanged: (String) -> Unit = {},
    onSaveWebhookUrl: () -> Unit = {},
    onClearWebhookUrl: () -> Unit = {},
    onRestartN8n: () -> Unit = {},
    onBackupN8nData: () -> Unit = {},
    onImportBackup: () -> Unit = {},
    onRestoreDataToggle: (Boolean) -> Unit = {},
    onRestoreOperationsToggle: (Boolean) -> Unit = {},
    onConfirmImport: () -> Unit = {},
    onCancelImport: () -> Unit = {},
    onDismissBackupError: () -> Unit = {},
    onOpenCli: () -> Unit = {},
    onOpenLogs: () -> Unit = {},
    onVerifyLinuxEngine: () -> Unit = {},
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

        // 1. Startup & Power
        item(key = "power") {
            SectionCard(
                title = "Startup & Power",
                trailing = {
                    StatusBadge(
                        label = if (uiState.batteryOptExempt) "Unrestricted" else "Optimized",
                        tone = if (uiState.batteryOptExempt) BadgeTone.PRIMARY else BadgeTone.TERTIARY,
                    )
                },
            ) {
                LabeledSwitchRow(
                    title = "Start automatically with phone",
                    subtitle = "Turn your server on after your phone restarts.",
                    checked = uiState.startOnBoot,
                    onCheckedChange = onStartOnBootChanged,
                    switchContentDescription = "Start automatically with phone",
                )
                LabeledSwitchRow(
                    title = "Run only while charging",
                    subtitle = "Pause apps when unplugged and resume when charging.",
                    checked = uiState.onlyWhileCharging,
                    onCheckedChange = onOnlyWhileChargingChanged,
                    switchContentDescription = "Run only while charging",
                )
                LabeledSwitchRow(
                    title = "Keep logs in memory only",
                    subtitle = "Reduces phone storage wear during 24/7 hosting. Logs still show live while the app runs.",
                    checked = uiState.logsInMemoryOnly,
                    onCheckedChange = onLogsInMemoryOnlyChanged,
                    switchContentDescription = "Keep logs in memory only",
                )
                OutlinedActionButton(
                    text = if (uiState.batteryOptExempt) {
                        "Background battery: Allowed"
                    } else {
                        "Background battery permission"
                    },
                    onClick = onRequestBatterySettings,
                    icon = Icons.Outlined.BatterySaver,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        // 2. Network & Sharing
        item(key = "local_network") {
            SectionCard(
                title = "Network & Sharing",
                trailing = {
                    StatusBadge(
                        label = if (uiState.allowLanAccess) "Wi-Fi ON" else "This Phone Only",
                        tone = if (uiState.allowLanAccess) BadgeTone.PRIMARY else BadgeTone.NEUTRAL,
                    )
                },
            ) {
                LabeledSwitchRow(
                    title = "Allow Wi-Fi devices",
                    subtitle = if (uiState.developerMode) {
                        if (uiState.allowLanAccess) {
                            "n8n listens on all interfaces (0.0.0.0)."
                        } else {
                            "n8n listens only on 127.0.0.1."
                        }
                    } else {
                        if (uiState.allowLanAccess) {
                            "Other devices on your Wi-Fi or hotspot can connect."
                        } else {
                            "Only this phone can access your server."
                        }
                    },
                    checked = uiState.allowLanAccess,
                    onCheckedChange = onAllowLanAccessChanged,
                    switchContentDescription = "Allow Wi-Fi devices",
                )

                OutlinedTextField(
                    value = uiState.webhookBaseUrlDraft,
                    onValueChange = onWebhookUrlDraftChanged,
                    label = { Text(text = "Custom web address (optional)") },
                    placeholder = { Text(text = "https://your-link.example/") },
                    supportingText = {
                        Text(
                            text = uiState.webhookBaseUrlError ?: if (uiState.developerMode) {
                                "Optional. Passed as N8N_WEBHOOK_URL and N8N_EDITOR_BASE_URL."
                            } else {
                                "Optional. Paste your public link here if your workflows use webhooks."
                            },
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
                        Column(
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

        // 3. Backup & Restore
        item(key = "backup") {
            SectionCard(title = "Backup & Restore") {
                Text(
                    text = if (uiState.developerMode) {
                        "Saves n8n data (/root/.n8n, excluding .cache) and Pocket Droid operations/settings (boot, charging, heap, LAN, webhook URL, developer mode, enabled modules) to a folder you choose."
                    } else {
                        "Save a copy of your workflows, data, and settings to your phone so you can restore them anytime."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (uiState.backupError != null) {
                    ErrorBanner(
                        message = uiState.backupError,
                        onDismiss = onDismissBackupError,
                    )
                }
                if (uiState.isBackingUp || uiState.isImporting) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                TonalActionButton(
                    text = if (uiState.isBackingUp) "Saving backup…" else "Save Backup to Phone",
                    onClick = onBackupN8nData,
                    enabled = !uiState.isBackingUp && !uiState.isImporting,
                    icon = Icons.Outlined.Backup,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedActionButton(
                    text = if (uiState.isImporting) "Restoring backup…" else "Restore from Backup",
                    onClick = onImportBackup,
                    enabled = !uiState.isBackingUp && !uiState.isImporting,
                    icon = Icons.Outlined.Restore,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (uiState.lastBackupPath != null) {
                    Text(
                        text = "Last backup saved:",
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
                if (uiState.lastRestoreSummary != null) {
                    Text(
                        text = uiState.lastRestoreSummary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Text(
                    text = "Automatic Backups",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "Automatically saves a backup when battery is not low and keeps the last 3 copies.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BackupSchedule.entries.forEach { schedule ->
                        FilterChip(
                            selected = uiState.backupSchedule == schedule,
                            onClick = { onBackupScheduleChanged(schedule) },
                            label = { Text(text = schedule.label) },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                        )
                    }
                }
                OutlinedActionButton(
                    text = if (uiState.backupFolderLabel != null) {
                        "Folder: ${uiState.backupFolderLabel}"
                    } else {
                        "Choose backup folder"
                    },
                    onClick = onChooseBackupFolder,
                    icon = Icons.Outlined.FolderOpen,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (uiState.lastAutoBackupAtMs > 0L) {
                    val fmt = remember { SimpleDateFormat("MMM d, yyyy HH:mm", Locale.US) }
                    Text(
                        text = "Last auto-backup: ${fmt.format(Date(uiState.lastAutoBackupAtMs))}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // 4. Advanced / Developer Mode
        item(key = "developer_mode") {
            SectionCard(
                title = "Advanced / Developer Mode",
                trailing = {
                    StatusBadge(
                        label = if (uiState.developerMode) "ON" else "OFF",
                        tone = if (uiState.developerMode) BadgeTone.PRIMARY else BadgeTone.NEUTRAL,
                    )
                },
            ) {
                LabeledSwitchRow(
                    title = "Developer Mode",
                    subtitle = "Show Linux terminal, raw logs, system paths, and technical diagnostics.",
                    checked = uiState.developerMode,
                    onCheckedChange = onDeveloperModeChanged,
                    switchContentDescription = "Developer Mode",
                )

                if (uiState.developerMode) {
                    TonalActionButton(
                        text = "Alpine Terminal (CLI)",
                        onClick = onOpenCli,
                        icon = Icons.Outlined.Terminal,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedActionButton(
                        text = "Raw System Logs",
                        onClick = onOpenLogs,
                        icon = Icons.AutoMirrored.Outlined.ReceiptLong,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedActionButton(
                        text = "Verify Linux Engine",
                        onClick = onVerifyLinuxEngine,
                        icon = Icons.Outlined.VerifiedUser,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        if (uiState.developerMode) {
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

    val pending = uiState.pendingImport
    if (pending != null) {
        val formatLabel = when (pending.format) {
            BackupFormat.FULL_BUNDLE -> "Full Pocket Droid backup"
            BackupFormat.LEGACY_N8N_ONLY -> "Legacy n8n backup (.n8n/.n8n)"
            BackupFormat.LEGACY_ROOT_CONTENTS -> "Legacy n8n backup (.n8n)"
        }
        AlertDialog(
            onDismissRequest = onCancelImport,
            title = { Text(text = "Restore backup?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "$formatLabel • ${pending.fileName}",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    if (pending.createdAtIso != null) {
                        Text(
                            text = "Created: ${pending.createdAtIso}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .toggleable(
                                value = uiState.restoreDataChecked && pending.hasN8nData,
                                enabled = pending.hasN8nData,
                                role = Role.Checkbox,
                                onValueChange = onRestoreDataToggle,
                            ),
                    ) {
                        Checkbox(
                            checked = uiState.restoreDataChecked && pending.hasN8nData,
                            onCheckedChange = null,
                            enabled = pending.hasN8nData,
                        )
                        Text(
                            text = if (pending.hasN8nData) "Restore workflows & data" else "No data in archive",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(start = 12.dp),
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .toggleable(
                                value = uiState.restoreOperationsChecked && pending.hasOperations,
                                enabled = pending.hasOperations,
                                role = Role.Checkbox,
                                onValueChange = onRestoreOperationsToggle,
                            ),
                    ) {
                        Checkbox(
                            checked = uiState.restoreOperationsChecked && pending.hasOperations,
                            onCheckedChange = null,
                            enabled = pending.hasOperations,
                        )
                        Text(
                            text = if (pending.hasOperations) "Restore settings" else "No settings in archive",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(start = 12.dp),
                        )
                    }
                    if (pending.operationSummary != null && uiState.restoreOperationsChecked) {
                        Text(
                            text = pending.operationSummary,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        text = if (uiState.developerMode) {
                            "Stop the server before restoring n8n data. Previous data is kept at root/.n8n.pre-restore-bak."
                        } else {
                            "Stop the server before restoring your data. Your previous data is kept safely as a backup copy."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = onConfirmImport,
                    enabled = (uiState.restoreDataChecked && pending.hasN8nData) ||
                        (uiState.restoreOperationsChecked && pending.hasOperations),
                ) {
                    Text(text = "Restore")
                }
            },
            dismissButton = {
                TextButton(onClick = onCancelImport) {
                    Text(text = "Cancel")
                }
            },
        )
    }
}

@Preview(showBackground = true, widthDp = 360)
@Composable
private fun SettingsEverydayPreview() {
    PocketDroidTheme(dynamicColor = false) {
        SettingsContent(
            uiState = SettingsUiState(
                isLoading = false,
                developerMode = false,
                startOnBoot = true,
                onlyWhileCharging = false,
                logsInMemoryOnly = false,
                backupSchedule = BackupSchedule.DAILY,
                backupFolderLabel = "PocketDroidBackups",
                allowLanAccess = true,
                batteryOptExempt = true,
            ),
            onStartOnBootChanged = {},
            onOnlyWhileChargingChanged = {},
            onNodeHeapChanged = {},
            onRequestBatterySettings = {},
            onCopyAdbCommand = {},
        )
    }
}

@Preview(showBackground = true, widthDp = 360)
@Composable
private fun SettingsPreview() {
    PocketDroidTheme(dynamicColor = false) {
        SettingsContent(
            uiState = SettingsUiState(
                isLoading = false,
                developerMode = true,
                startOnBoot = true,
                onlyWhileCharging = true,
                nodeMaxOldSpaceMb = 1024,
                allowLanAccess = true,
                webhookBaseUrl = "http://192.168.43.1:5678/",
                webhookBaseUrlDraft = "http://192.168.43.1:5678/",
                restartN8nNeeded = true,
                batteryOptExempt = true,
                lastBackupPath = "/storage/emulated/0/Android/data/.../backups/pocketdroid-backup-20261224.tar.gz",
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
