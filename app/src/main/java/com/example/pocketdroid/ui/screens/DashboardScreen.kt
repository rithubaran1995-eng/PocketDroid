package com.example.pocketdroid.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BatterySaver
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.OpenInBrowser
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.example.pocketdroid.ModuleStatus
import com.example.pocketdroid.data.BatteryStats
import com.example.pocketdroid.data.LocalNetworkAddress
import com.example.pocketdroid.data.ModuleInfo
import com.example.pocketdroid.data.NetworkAddressType
import com.example.pocketdroid.data.NetworkStats
import com.example.pocketdroid.data.RamStats
import com.example.pocketdroid.data.StorageStats
import com.example.pocketdroid.runtime.AlpineInstaller
import com.example.pocketdroid.ui.components.BadgeTone
import com.example.pocketdroid.ui.components.BatteryMonitorCard
import com.example.pocketdroid.ui.components.CpuMonitorCard
import com.example.pocketdroid.ui.components.EmptyStateCard
import com.example.pocketdroid.ui.components.ErrorBanner
import com.example.pocketdroid.ui.components.LabeledSwitchRow
import com.example.pocketdroid.ui.components.LoadingStateCard
import com.example.pocketdroid.ui.components.LocalNetworkCard
import com.example.pocketdroid.ui.components.NetworkMonitorCard
import com.example.pocketdroid.ui.components.OutlinedActionButton
import com.example.pocketdroid.ui.components.PrimaryActionButton
import com.example.pocketdroid.ui.components.RamMonitorCard
import com.example.pocketdroid.ui.components.SectionCard
import com.example.pocketdroid.ui.components.StatusBadge
import com.example.pocketdroid.ui.components.StorageMonitorCard
import com.example.pocketdroid.ui.components.TonalActionButton
import com.example.pocketdroid.ui.theme.PocketDroidTheme
import com.example.pocketdroid.ui.viewmodel.DashboardUiState
import com.example.pocketdroid.ui.viewmodel.DashboardViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds

@Composable
fun DashboardRoute(
    viewModel: DashboardViewModel,
    onRequestNotificationPermission: () -> Unit,
    onShowMessage: (String) -> Unit,
    onOpenModules: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    // Lifecycle-aware monitoring: only polls while the Dashboard screen is STARTED.
    LaunchedEffect(lifecycleOwner, viewModel) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            launch {
                while (true) {
                    viewModel.sampleFastMetrics()
                    delay(1.seconds)
                }
            }
            launch {
                while (true) {
                    viewModel.sampleSlowMetrics()
                    delay(5.seconds)
                }
            }
            launch {
                while (true) {
                    viewModel.refreshStatusTick()
                    delay(3.seconds)
                }
            }
            launch {
                viewModel.observeLocalAddresses()
            }
            launch {
                while (true) {
                    viewModel.refreshLocalAddresses()
                    delay(5.seconds)
                }
            }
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

    LaunchedEffect(uiState.copyLinkEvent) {
        val url = uiState.copyLinkEvent ?: return@LaunchedEffect
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        clipboard.setPrimaryClip(ClipData.newPlainText("n8n link", url))
        onShowMessage("Link copied to clipboard")
        viewModel.onCopyLinkConsumed()
    }

    LaunchedEffect(uiState.shareLinkEvent) {
        val url = uiState.shareLinkEvent ?: return@LaunchedEffect
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, url)
        }
        context.startActivity(Intent.createChooser(shareIntent, "Share n8n link"))
        viewModel.onShareLinkConsumed()
    }

    LaunchedEffect(uiState.requestBatterySettingsEvent) {
        if (uiState.requestBatterySettingsEvent) {
            context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            viewModel.onBatterySettingsConsumed()
        }
    }

    DashboardContent(
        uiState = uiState,
        onSetupAlpine = viewModel::onSetupAlpine,
        onRunSmokeTest = viewModel::onRunSmokeTest,
        onStartServer = {
            onRequestNotificationPermission()
            viewModel.onStartServer()
        },
        onStopServer = viewModel::onStopServer,
        onRestartN8n = viewModel::onRestartN8n,
        onOpenN8n = viewModel::onOpenN8n,
        onRequestBatterySettings = viewModel::onRequestBatterySettings,
        onToggleModule = viewModel::onToggleModule,
        onOpenModules = onOpenModules,
        onDismissError = viewModel::onErrorDismissed,
        onCopyLocalLink = viewModel::onCopyLocalLink,
        onShareLocalLink = viewModel::onShareLocalLink,
        modifier = modifier,
    )
}

@Composable
fun DashboardContent(
    uiState: DashboardUiState,
    onSetupAlpine: () -> Unit,
    onRunSmokeTest: () -> Unit,
    onStartServer: () -> Unit,
    onStopServer: () -> Unit,
    onOpenN8n: () -> Unit,
    onRequestBatterySettings: () -> Unit,
    onToggleModule: (String, Boolean) -> Unit,
    onOpenModules: () -> Unit,
    onDismissError: () -> Unit,
    modifier: Modifier = Modifier,
    onRestartN8n: () -> Unit = {},
    onCopyLocalLink: (String) -> Unit = {},
    onShareLocalLink: (String) -> Unit = {},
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

        if (uiState.isLoading) {
            item(key = "loading") {
                LoadingStateCard(message = "Checking proot runtime and modules…")
            }
            return@LazyColumn
        }

        item(key = "runtime") {
            val alpineReady = uiState.alpineState is AlpineInstaller.InstallState.Ready
            SectionCard(
                title = "Linux Runtime (proot + Alpine)",
                trailing = {
                    StatusBadge(
                        label = if (uiState.nativeBinariesReady && alpineReady) "Ready" else "Setup",
                        tone = if (uiState.nativeBinariesReady && alpineReady) {
                            BadgeTone.PRIMARY
                        } else {
                            BadgeTone.TERTIARY
                        },
                    )
                },
            ) {
                Text(
                    text = "proot: ${uiState.nativeSummary}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "Alpine rootfs: ${formatAlpineState(uiState.alpineState)}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (uiState.isAlpineBusy) {
                    val dlState = uiState.alpineState as? AlpineInstaller.InstallState.Downloading
                    if (dlState != null && dlState.progressPercent >= 0) {
                        LinearProgressIndicator(
                            progress = { dlState.progressPercent / 100f },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PrimaryActionButton(
                        text = if (alpineReady) "Re-verify" else "Setup Alpine",
                        onClick = onSetupAlpine,
                        enabled = !uiState.isAlpineBusy,
                        icon = Icons.Outlined.Download,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedActionButton(
                        text = if (uiState.isRunningSmokeTest) "Testing…" else "Test Alpine",
                        onClick = onRunSmokeTest,
                        enabled = !uiState.isRunningSmokeTest && uiState.nativeBinariesReady && alpineReady,
                        icon = Icons.Outlined.Terminal,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        item(key = "supervisor") {
            SectionCard(
                title = "Supervisor",
                trailing = {
                    StatusBadge(
                        label = if (uiState.supervisorRunning) "Running" else "Stopped",
                        tone = if (uiState.supervisorRunning) BadgeTone.PRIMARY else BadgeTone.NEUTRAL,
                    )
                },
            ) {
                Text(
                    text = "${uiState.runningModuleCount} of ${uiState.modules.size} module(s) healthy",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PrimaryActionButton(
                        text = "Start server",
                        onClick = onStartServer,
                        enabled = !uiState.supervisorRunning,
                        icon = Icons.Outlined.PlayArrow,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedActionButton(
                        text = "Stop server",
                        onClick = onStopServer,
                        enabled = uiState.supervisorRunning,
                        icon = Icons.Outlined.Stop,
                        modifier = Modifier.weight(1f),
                    )
                }
                OutlinedActionButton(
                    text = "Restart n8n",
                    onClick = onRestartN8n,
                    enabled = uiState.canRestartN8n,
                    icon = Icons.Outlined.Refresh,
                    modifier = Modifier.fillMaxWidth(),
                )
                TonalActionButton(
                    text = "Open n8n (localhost:5678)",
                    onClick = onOpenN8n,
                    enabled = uiState.canOpenN8n,
                    icon = Icons.Outlined.OpenInBrowser,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedActionButton(
                    text = if (uiState.batteryOptExempt) {
                        "Battery optimization: Unrestricted"
                    } else {
                        "Allow background battery use"
                    },
                    onClick = onRequestBatterySettings,
                    icon = Icons.Outlined.BatterySaver,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        item(key = "local_network") {
            LocalNetworkCard(
                isN8nRunning = uiState.isN8nRunning,
                port = uiState.n8nPort,
                allowLanAccess = uiState.allowLanAccess,
                addresses = uiState.localAddresses,
                onCopyLink = onCopyLocalLink,
                onShareLink = onShareLocalLink,
            )
        }

        item(key = "monitor_ram") {
            RamMonitorCard(ram = uiState.ramStats)
        }

        item(key = "monitor_cpu") {
            CpuMonitorCard(appCpuPercent = uiState.appCpuPercent)
        }

        item(key = "monitor_storage") {
            StorageMonitorCard(storage = uiState.storageStats)
        }

        item(key = "monitor_network") {
            NetworkMonitorCard(network = uiState.networkStats)
        }

        item(key = "monitor_battery") {
            BatteryMonitorCard(battery = uiState.batteryStats)
        }

        item(key = "modules_header") {
            SectionCard(
                title = "Quick Module Controls",
                trailing = {
                    OutlinedActionButton(
                        text = "Manage",
                        onClick = onOpenModules,
                    )
                },
            ) {
                if (uiState.modules.isEmpty()) {
                    EmptyStateCard(
                        title = "No modules registered",
                        message = "Register a service module in ModuleRegistry to manage it here.",
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        uiState.modules.forEach { module ->
                            LabeledSwitchRow(
                                title = "${module.displayName} (port ${module.port})",
                                subtitle = moduleStatusLabel(module.status),
                                checked = module.enabled,
                                onCheckedChange = { enabled -> onToggleModule(module.id, enabled) },
                                switchContentDescription = "Enable ${module.displayName}",
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun formatAlpineState(state: AlpineInstaller.InstallState): String = when (state) {
    is AlpineInstaller.InstallState.Idle -> "Not installed"
    is AlpineInstaller.InstallState.Downloading -> {
        if (state.progressPercent >= 0) {
            "Downloading (${state.progressPercent}%)"
        } else {
            "Downloading (${state.downloadedBytes / 1024L} KB)"
        }
    }
    is AlpineInstaller.InstallState.Verifying -> "Verifying SHA-256…"
    is AlpineInstaller.InstallState.Extracting -> "Extracting (${state.entriesExtracted} entries)"
    is AlpineInstaller.InstallState.Configuring -> "Configuring rootfs…"
    is AlpineInstaller.InstallState.Ready -> "Installed (${state.version})"
    is AlpineInstaller.InstallState.Error -> "Error: ${state.message}"
}

internal fun moduleStatusLabel(status: ModuleStatus): String = when (status) {
    ModuleStatus.NOT_INSTALLED -> "Not installed"
    ModuleStatus.INSTALLING -> "Installing…"
    ModuleStatus.STOPPED -> "Stopped"
    ModuleStatus.STARTING -> "Starting…"
    ModuleStatus.RUNNING -> "Running"
    ModuleStatus.FAILED, ModuleStatus.ERROR -> "Failed"
}

@Preview(showBackground = true)
@Composable
private fun DashboardPreview() {
    PocketDroidTheme(dynamicColor = false) {
        DashboardContent(
            uiState = DashboardUiState(
                isLoading = false,
                nativeBinariesReady = true,
                nativeSummary = "Native binaries ready",
                alpineState = AlpineInstaller.InstallState.Ready("3.23.8"),
                supervisorRunning = true,
                batteryOptExempt = true,
                ramStats = RamStats(60.0, 4_800_000_000L, 8_000_000_000L, 3_200_000_000L),
                appCpuPercent = 6.2,
                storageStats = StorageStats(32_000_000_000L, 128_000_000_000L, 96_000_000_000L),
                networkStats = NetworkStats(true, "192.168.1.42", 8_192.0, 2_048.0),
                batteryStats = BatteryStats(78, true, 36.5),
                localAddresses = listOf(
                    LocalNetworkAddress("ap0", "192.168.43.1", NetworkAddressType.HOTSPOT),
                    LocalNetworkAddress("wlan0", "192.168.1.42", NetworkAddressType.WIFI_OR_HOTSPOT),
                ),
                allowLanAccess = true,
                modules = listOf(
                    ModuleInfo("n8n", "n8n", 5678, enabled = true, status = ModuleStatus.RUNNING, isInstalled = true),
                ),
            ),
            onSetupAlpine = {},
            onRunSmokeTest = {},
            onStartServer = {},
            onStopServer = {},
            onOpenN8n = {},
            onRequestBatterySettings = {},
            onToggleModule = { _, _ -> },
            onOpenModules = {},
            onDismissError = {},
        )
    }
}
