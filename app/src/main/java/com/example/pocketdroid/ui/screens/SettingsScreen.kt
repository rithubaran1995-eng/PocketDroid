package com.example.pocketdroid.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.BatterySaver
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.pocketdroid.data.BackupBundle
import com.example.pocketdroid.data.BackupFormat
import com.example.pocketdroid.data.BackupSchedule
import com.example.pocketdroid.data.DdnsProvider
import com.example.pocketdroid.data.DeviceRamTuner
import com.example.pocketdroid.data.RuntimePathsInfo
import com.example.pocketdroid.data.StorageBreakdown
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

    LaunchedEffect(uiState.requestBackupFolderEvent) {
        if (uiState.requestBackupFolderEvent) {
            backupFolderLauncher.launch(null)
            viewModel.onBackupFolderRequestConsumed()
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
        onChooseBackupFolder = viewModel::onRequestChooseBackupFolder,
        onDeveloperModeChanged = viewModel::onDeveloperModeChanged,
        onAllowLanAccessChanged = viewModel::onAllowLanAccessChanged,
        onWebhookUrlDraftChanged = viewModel::onWebhookUrlDraftChanged,
        onSaveWebhookUrl = viewModel::onSaveWebhookUrl,
        onClearWebhookUrl = viewModel::onClearWebhookUrl,
        onVerifyWebhookUrl = viewModel::onVerifyWebhookUrl,
        onToggleDdnsExpanded = viewModel::onToggleDdnsExpanded,
        onDdnsProviderSelected = viewModel::onDdnsProviderSelected,
        onDdnsDuckDnsDomainChanged = viewModel::onDdnsDuckDnsDomainChanged,
        onDdnsDuckDnsTokenChanged = viewModel::onDdnsDuckDnsTokenChanged,
        onDdnsCloudflareZoneIdChanged = viewModel::onDdnsCloudflareZoneIdChanged,
        onDdnsCloudflareRecordNameChanged = viewModel::onDdnsCloudflareRecordNameChanged,
        onDdnsCloudflareTokenChanged = viewModel::onDdnsCloudflareTokenChanged,
        onSaveDdnsConfig = viewModel::onSaveDdnsConfig,
        onClearDdnsToken = viewModel::onClearDdnsToken,
        onUpdateDdnsNow = viewModel::onUpdateDdnsNow,
        onRestartN8n = viewModel::onRestartN8n,
        onNodeHeapChanged = viewModel::onNodeHeapChanged,
        onN8nConcurrencyChanged = viewModel::onN8nConcurrencyChanged,
        onN8nExecutionTimeoutChanged = viewModel::onN8nExecutionTimeoutChanged,
        onRefreshStorageBreakdown = viewModel::onRefreshStorageBreakdown,
        onClearBinaryCache = viewModel::onClearBinaryCacheClicked,
        onClearV8Cache = viewModel::onClearV8CacheClicked,
        onClearDiskLogs = viewModel::onClearDiskLogsClicked,
        onBackupN8nData = viewModel::onBackUpN8nDataClicked,
        onExportBackupToPhone = { exportBackupLauncher.launch(BackupBundle.buildBackupFileName()) },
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
    onN8nConcurrencyChanged: (Int) -> Unit = {},
    onN8nExecutionTimeoutChanged: (Int) -> Unit = {},
    onRefreshStorageBreakdown: () -> Unit = {},
    onClearBinaryCache: () -> Unit = {},
    onClearV8Cache: () -> Unit = {},
    onClearDiskLogs: () -> Unit = {},
    onLogsInMemoryOnlyChanged: (Boolean) -> Unit = {},
    onBackupScheduleChanged: (BackupSchedule) -> Unit = {},
    onChooseBackupFolder: () -> Unit = {},
    onDeveloperModeChanged: (Boolean) -> Unit = {},
    onAllowLanAccessChanged: (Boolean) -> Unit = {},
    onWebhookUrlDraftChanged: (String) -> Unit = {},
    onSaveWebhookUrl: () -> Unit = {},
    onClearWebhookUrl: () -> Unit = {},
    onVerifyWebhookUrl: () -> Unit = {},
    onToggleDdnsExpanded: () -> Unit = {},
    onDdnsProviderSelected: (DdnsProvider) -> Unit = {},
    onDdnsDuckDnsDomainChanged: (String) -> Unit = {},
    onDdnsDuckDnsTokenChanged: (String) -> Unit = {},
    onDdnsCloudflareZoneIdChanged: (String) -> Unit = {},
    onDdnsCloudflareRecordNameChanged: (String) -> Unit = {},
    onDdnsCloudflareTokenChanged: (String) -> Unit = {},
    onSaveDdnsConfig: () -> Unit = {},
    onClearDdnsToken: (DdnsProvider) -> Unit = {},
    onUpdateDdnsNow: () -> Unit = {},
    onRestartN8n: () -> Unit = {},
    onBackupN8nData: () -> Unit = {},
    onExportBackupToPhone: () -> Unit = {},
    onImportBackup: () -> Unit = {},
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

                if (uiState.webhookBaseUrl.isNotBlank()) {
                    OutlinedActionButton(
                        text = if (uiState.isVerifyingWebhook) "Verifying…" else "Verify",
                        onClick = onVerifyWebhookUrl,
                        enabled = !uiState.isVerifyingWebhook,
                        icon = Icons.Outlined.VerifiedUser,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (uiState.isVerifyingWebhook) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    val verifyResult = uiState.webhookVerifyResult
                    if (verifyResult != null) {
                        StatusBadge(
                            label = if (verifyResult.isReachable) "Reachable" else "Check failed",
                            tone = if (verifyResult.isReachable) BadgeTone.PRIMARY else BadgeTone.ERROR,
                        )
                        Text(
                            text = verifyResult.summary,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (verifyResult.isReachable) {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            } else {
                                MaterialTheme.colorScheme.error
                            },
                        )
                    }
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

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                TextButton(
                    onClick = onToggleDdnsExpanded,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Dynamic DNS (Optional)",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            StatusBadge(
                                label = uiState.ddnsProvider.label,
                                tone = if (uiState.ddnsProvider == DdnsProvider.OFF) {
                                    BadgeTone.NEUTRAL
                                } else {
                                    BadgeTone.PRIMARY
                                },
                            )
                            Icon(
                                imageVector = if (uiState.ddnsExpanded) {
                                    Icons.Outlined.ExpandLess
                                } else {
                                    Icons.Outlined.ExpandMore
                                },
                                contentDescription = if (uiState.ddnsExpanded) "Collapse Dynamic DNS" else "Expand Dynamic DNS",
                            )
                        }
                    }
                }

                if (uiState.ddnsExpanded) {
                    Text(
                        text = "For home Wi-Fi with a public IP only — Dynamic DNS does not bypass mobile CGNAT; use Private Access or Cloudflare Link instead.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(DdnsProvider.entries) { provider ->
                            FilterChip(
                                selected = uiState.ddnsProviderDraft == provider,
                                onClick = { onDdnsProviderSelected(provider) },
                                label = { Text(text = provider.label) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                            )
                        }
                    }
                    when (uiState.ddnsProviderDraft) {
                        DdnsProvider.DUCKDNS -> {
                            OutlinedTextField(
                                value = uiState.ddnsDuckDnsDomainDraft,
                                onValueChange = onDdnsDuckDnsDomainChanged,
                                label = { Text(text = "DuckDNS subdomain") },
                                placeholder = { Text(text = "myserver") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedTextField(
                                value = uiState.ddnsDuckDnsTokenDraft,
                                onValueChange = onDdnsDuckDnsTokenChanged,
                                label = {
                                    Text(
                                        text = if (uiState.ddnsHasDuckDnsToken) {
                                            "Replace DuckDNS token (optional)"
                                        } else {
                                            "DuckDNS token"
                                        },
                                    )
                                },
                                supportingText = {
                                    Text(
                                        text = if (uiState.ddnsHasDuckDnsToken) {
                                            "Encrypted in Android Keystore. Leave blank to keep it."
                                        } else {
                                            "Stored encrypted in Android Keystore (excluded from backups)."
                                        },
                                    )
                                },
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation(),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            if (uiState.ddnsHasDuckDnsToken) {
                                TextButton(onClick = { onClearDdnsToken(DdnsProvider.DUCKDNS) }) {
                                    Text(text = "Clear DuckDNS token")
                                }
                            }
                        }
                        DdnsProvider.CLOUDFLARE -> {
                            OutlinedTextField(
                                value = uiState.ddnsCloudflareZoneIdDraft,
                                onValueChange = onDdnsCloudflareZoneIdChanged,
                                label = { Text(text = "Cloudflare Zone ID") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedTextField(
                                value = uiState.ddnsCloudflareRecordNameDraft,
                                onValueChange = onDdnsCloudflareRecordNameChanged,
                                label = { Text(text = "DNS A record name") },
                                placeholder = { Text(text = "n8n.example.com") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedTextField(
                                value = uiState.ddnsCloudflareTokenDraft,
                                onValueChange = onDdnsCloudflareTokenChanged,
                                label = {
                                    Text(
                                        text = if (uiState.ddnsHasCloudflareToken) {
                                            "Replace API token (optional)"
                                        } else {
                                            "Cloudflare API token"
                                        },
                                    )
                                },
                                supportingText = {
                                    Text(
                                        text = if (uiState.ddnsHasCloudflareToken) {
                                            "Encrypted in Android Keystore. DNS-only A record (proxied: false)."
                                        } else {
                                            "Needs Zone DNS Edit scope. Stored in Android Keystore."
                                        },
                                    )
                                },
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation(),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            if (uiState.ddnsHasCloudflareToken) {
                                TextButton(onClick = { onClearDdnsToken(DdnsProvider.CLOUDFLARE) }) {
                                    Text(text = "Clear Cloudflare token")
                                }
                            }
                        }
                        DdnsProvider.OFF -> Unit
                    }

                    if (uiState.ddnsProviderDraft != DdnsProvider.OFF) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            TonalActionButton(
                                text = "Save",
                                onClick = onSaveDdnsConfig,
                                modifier = Modifier.weight(1f),
                            )
                            OutlinedActionButton(
                                text = if (uiState.isUpdatingDdns) "Updating…" else "Update Now",
                                onClick = onUpdateDdnsNow,
                                enabled = !uiState.isUpdatingDdns,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }

                    if (uiState.isUpdatingDdns) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    if (uiState.ddnsLastPublicIp.isNotBlank() || uiState.ddnsLastUpdateStatus.isNotBlank()) {
                        val fmt = remember { SimpleDateFormat("MMM d, HH:mm", Locale.US) }
                        val timeText = if (uiState.ddnsLastUpdateAtMs > 0L) {
                            " • ${fmt.format(Date(uiState.ddnsLastUpdateAtMs))}"
                        } else {
                            ""
                        }
                        Text(
                            text = buildString {
                                if (uiState.ddnsLastPublicIp.isNotBlank()) {
                                    append("IP: ${uiState.ddnsLastPublicIp}")
                                }
                                if (uiState.ddnsLastUpdateStatus.isNotBlank()) {
                                    if (isNotEmpty()) append(" • ")
                                    append(uiState.ddnsLastUpdateStatus)
                                }
                                append(timeText)
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        // 3. Backup & Restore
        item(key = "backup") {
            SectionCard(title = "Backup & Restore") {
                Text(
                    text = if (uiState.developerMode) {
                        "Backs up and restores n8n app data only (/root/.n8n excluding .cache, plus /root/.n8n-files) to your linked phone folder so backups survive uninstalls. Never alters Pocket Droid settings."
                    } else {
                        "Backs up and restores n8n app data only (workflows, credentials, database, and workflow files) to a folder on your phone so backups survive uninstalls. Pocket Droid settings are never changed."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (uiState.backupFolderPermissionRevoked) {
                    Text(
                        text = "Permission for your previous backup folder was revoked. Please choose your folder again.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (uiState.backupError != null) {
                    ErrorBanner(
                        message = uiState.backupError,
                        onDismiss = onDismissBackupError,
                    )
                }
                if (uiState.isBackingUp || uiState.isImporting) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                OutlinedActionButton(
                    text = if (uiState.isBackupFolderLinked && uiState.backupFolderLabel != null) {
                        "Backup folder: ${uiState.backupFolderLabel}"
                    } else {
                        "Choose Phone Backup Folder"
                    },
                    onClick = onChooseBackupFolder,
                    icon = Icons.Outlined.FolderOpen,
                    modifier = Modifier.fillMaxWidth(),
                )
                TonalActionButton(
                    text = if (uiState.isBackingUp) "Backing up n8n data…" else "Back Up n8n Data",
                    onClick = onBackupN8nData,
                    enabled = !uiState.isBackingUp && !uiState.isImporting,
                    icon = Icons.Outlined.Backup,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedActionButton(
                    text = if (uiState.isImporting) "Restoring n8n data…" else "Restore from Phone File",
                    onClick = onImportBackup,
                    enabled = !uiState.isBackingUp && !uiState.isImporting,
                    icon = Icons.Outlined.Restore,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedActionButton(
                    text = "Save Copy Elsewhere…",
                    onClick = onExportBackupToPhone,
                    enabled = !uiState.isBackingUp && !uiState.isImporting,
                    icon = Icons.Outlined.FileUpload,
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
                    text = if (uiState.isBackupFolderLinked && uiState.backupFolderLabel != null) {
                        "Saves automatically to ${uiState.backupFolderLabel} when battery is not low and keeps the last 3 copies."
                    } else {
                        "Choose a phone backup folder above to turn on Daily or Weekly automatic backups (keeps the last 3 copies)."
                    },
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

        // 4. Performance (n8n)
        item(key = "performance") {
            val isHeapAuto = uiState.nodeMaxOldSpaceMb == DeviceRamTuner.AUTO_VALUE
            val isConcurrencyAuto = uiState.n8nConcurrencyLimit == DeviceRamTuner.AUTO_VALUE
            SectionCard(title = "Performance") {
                Text(
                    text = when {
                        isHeapAuto && uiState.developerMode ->
                            "Node.js Memory Limit — Auto (${uiState.effectiveNodeHeapMb} MB for ${uiState.detectedTotalRamGb} GB RAM) • NODE_OPTIONS=--max-old-space-size=${uiState.effectiveNodeHeapMb}."
                        isHeapAuto ->
                            "Node.js Memory Limit — Auto (${uiState.effectiveNodeHeapMb} MB for ${uiState.detectedTotalRamGb} GB RAM), tuned automatically for your phone."
                        uiState.developerMode ->
                            "Node.js Memory Limit — Manual • NODE_OPTIONS=--max-old-space-size=${uiState.effectiveNodeHeapMb} MB."
                        else ->
                            "Node.js Memory Limit — Manual limit: ${uiState.effectiveNodeHeapMb} MB."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        SettingsViewModel.NODE_HEAP_OPTIONS_MB.forEach { mb ->
                            FilterChip(
                                selected = uiState.nodeMaxOldSpaceMb == mb,
                                onClick = { onNodeHeapChanged(mb) },
                                label = { Text(text = if (mb == DeviceRamTuner.AUTO_VALUE) "Auto" else "$mb MB") },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                            )
                        }
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                Text(
                    text = "Max parallel executions",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = when {
                        isConcurrencyAuto && uiState.developerMode ->
                            "Auto (${uiState.effectiveConcurrencyLimit} parallel runs) • N8N_CONCURRENCY_PRODUCTION_LIMIT=${uiState.effectiveConcurrencyLimit}."
                        isConcurrencyAuto ->
                            "Auto (${uiState.effectiveConcurrencyLimit} parallel runs) — prevents out-of-memory crashes on heavy workflows."
                        uiState.developerMode ->
                            "Manual • N8N_CONCURRENCY_PRODUCTION_LIMIT=${uiState.effectiveConcurrencyLimit}."
                        else ->
                            "Limits simultaneous workflow runs to prevent out-of-memory crashes on heavy workflows."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        SettingsViewModel.CONCURRENCY_OPTIONS.forEach { limit ->
                            FilterChip(
                                selected = uiState.n8nConcurrencyLimit == limit,
                                onClick = { onN8nConcurrencyChanged(limit) },
                                label = { Text(text = if (limit == DeviceRamTuner.AUTO_VALUE) "Auto" else "$limit") },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                            )
                        }
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                Text(
                    text = "Execution timeout",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = when {
                        uiState.n8nExecutionTimeoutSec == 0 && uiState.developerMode ->
                            "Off • EXECUTIONS_TIMEOUT unset (unlimited). Stuck workflows may drain battery and RAM."
                        uiState.n8nExecutionTimeoutSec == 0 ->
                            "Off — stuck workflows will not be stopped automatically."
                        uiState.developerMode ->
                            "Stops stuck workflows after ${uiState.n8nExecutionTimeoutSec / 60} min • EXECUTIONS_TIMEOUT=${uiState.n8nExecutionTimeoutSec}, MAX=${uiState.n8nExecutionTimeoutSec.toLong() * 2L}."
                        else ->
                            "Stops stuck workflows after ${uiState.n8nExecutionTimeoutSec / 60} min to protect battery and RAM."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        SettingsViewModel.EXECUTION_TIMEOUT_OPTIONS_SEC.forEach { sec ->
                            val chipLabel = if (sec == 0) "Off" else "${sec / 60}m"
                            FilterChip(
                                selected = uiState.n8nExecutionTimeoutSec == sec,
                                onClick = { onN8nExecutionTimeoutChanged(sec) },
                                label = { Text(text = chipLabel) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                            )
                        }
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Storage & Cache",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    IconButton(
                        onClick = onRefreshStorageBreakdown,
                        enabled = !uiState.isRefreshingStorage,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = "Refresh storage usage",
                        )
                    }
                }

                val storage = uiState.storageBreakdown
                StorageBreakdownRow(
                    label = "n8n database",
                    subtitle = "Display only — never cleared",
                    sizeBytes = storage?.n8nDatabaseBytes,
                )
                StorageBreakdownRow(
                    label = "Binary cache",
                    subtitle = if (uiState.developerMode) "/root/.n8n/binaryData • auto-pruned after 24h" else "Auto-pruned after 24h on start",
                    sizeBytes = storage?.binaryCacheBytes,
                )
                StorageBreakdownRow(
                    label = "V8 compile cache",
                    subtitle = "Regenerates automatically on next n8n start",
                    sizeBytes = storage?.v8CompileCacheBytes,
                )
                StorageBreakdownRow(
                    label = "Disk logs",
                    sizeBytes = storage?.appLogsBytes,
                )

                Text(
                    text = if (uiState.developerMode) {
                        "Workflows, database.sqlite, and /root/.n8n-files stay untouched."
                    } else {
                        "Your workflows, database, and saved files stay untouched."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                OutlinedActionButton(
                    text = if (uiState.isClearingBinaryCache) "Clearing binary cache…" else "Clear binary cache",
                    onClick = onClearBinaryCache,
                    enabled = !uiState.isClearingBinaryCache,
                    icon = Icons.Outlined.DeleteSweep,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedActionButton(
                    text = if (uiState.isClearingV8Cache) "Clearing V8 cache…" else "Clear V8 cache",
                    onClick = onClearV8Cache,
                    enabled = !uiState.isClearingV8Cache,
                    icon = Icons.Outlined.DeleteSweep,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedActionButton(
                    text = if (uiState.isClearingDiskLogs) "Clearing disk logs…" else "Clear disk logs",
                    onClick = onClearDiskLogs,
                    enabled = !uiState.isClearingDiskLogs,
                    icon = Icons.Outlined.DeleteSweep,
                    modifier = Modifier.fillMaxWidth(),
                )

                if (uiState.restartN8nNeeded) {
                    TonalActionButton(
                        text = "Restart n8n to apply",
                        onClick = onRestartN8n,
                        icon = Icons.Outlined.Refresh,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        // 5. Advanced / Developer Mode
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
                                    appendLine("prootTmpDir: ${uiState.pathsInfo.prootTmpDir}")
                                    append("prootShmDir: ${uiState.pathsInfo.prootShmDir}")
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
            BackupFormat.FULL_BUNDLE -> "n8n app backup"
            BackupFormat.LEGACY_N8N_ONLY -> "Legacy n8n backup (.n8n/.n8n)"
            BackupFormat.LEGACY_ROOT_CONTENTS -> "Legacy n8n backup (.n8n)"
        }
        AlertDialog(
            onDismissRequest = onCancelImport,
            title = { Text(text = "Restore n8n data?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatusBadge(label = "n8n app data only", tone = BadgeTone.PRIMARY)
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
                    Text(
                        text = buildString {
                            append("Restores workflows, credentials, and database")
                            if (pending.hasWorkflowFiles) append(" plus workflow files")
                            append(". Pocket Droid settings will not be changed.")
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    if (pending.hasLegacySettingsIgnored) {
                        Text(
                            text = "Note: Legacy settings inside this older backup are ignored automatically.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        text = if (uiState.developerMode) {
                            "Stop n8n before restoring app data. Previous data is kept at root/.n8n.pre-restore-bak."
                        } else {
                            "Stop n8n before restoring app data. Your previous data is kept safely as a backup copy."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = onConfirmImport,
                    enabled = pending.hasN8nData,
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
                isBackupFolderLinked = true,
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
                nodeMaxOldSpaceMb = DeviceRamTuner.AUTO_VALUE,
                n8nConcurrencyLimit = DeviceRamTuner.AUTO_VALUE,
                detectedTotalRamGb = 8L,
                effectiveNodeHeapMb = 2048,
                effectiveConcurrencyLimit = 4,
                storageBreakdown = StorageBreakdown(
                    n8nDatabaseBytes = 14L * 1024L * 1024L,
                    binaryCacheBytes = 6L * 1024L * 1024L,
                    v8CompileCacheBytes = 28L * 1024L * 1024L,
                    appLogsBytes = 512L * 1024L,
                ),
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
                    prootShmDir = "<app-files>/proot-shm",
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

@Composable
internal fun StorageBreakdownRow(
    label: String,
    sizeBytes: Long?,
    subtitle: String? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Text(
                text = sizeBytes?.let { SettingsViewModel.formatFreedBytes(it) } ?: "—",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}
