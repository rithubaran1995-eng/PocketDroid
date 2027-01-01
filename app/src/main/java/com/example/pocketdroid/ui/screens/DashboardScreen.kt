package com.example.pocketdroid.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BatterySaver
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material.icons.outlined.OpenInBrowser
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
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
import com.example.pocketdroid.runtime.DownloadProgressSnapshot
import com.example.pocketdroid.runtime.DownloadProgressTracker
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
import com.example.pocketdroid.ui.model.EverydayPresentation
import com.example.pocketdroid.ui.theme.PocketDroidTheme
import com.example.pocketdroid.ui.viewmodel.DashboardUiState
import com.example.pocketdroid.ui.viewmodel.DashboardViewModel
import com.example.pocketdroid.ui.viewmodel.GuidedSetupState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.time.Duration.Companion.seconds

@Composable
fun DashboardRoute(
    viewModel: DashboardViewModel,
    onRequestNotificationPermission: () -> Unit,
    onShowMessage: (String) -> Unit,
    onOpenModules: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenWorkflowFiles: () -> Unit = {},
    onOpenTaskManager: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    // Lifecycle-aware monitoring: only polls while the Home screen is STARTED.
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
        onRunGuidedSetup = viewModel::onRunGuidedSetup,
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
        onOpenWorkflowFiles = onOpenWorkflowFiles,
        onOpenTaskManager = onOpenTaskManager,
        onOpenSettings = onOpenSettings,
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
    onRunGuidedSetup: () -> Unit = onSetupAlpine,
    onOpenWorkflowFiles: () -> Unit = {},
    onOpenTaskManager: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onRestartN8n: () -> Unit = {},
    onCopyLocalLink: (String) -> Unit = {},
    onShareLocalLink: (String) -> Unit = {},
) {
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    LazyColumn(
        state = listState,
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
                LoadingStateCard(
                    message = if (uiState.developerMode) {
                        "Checking proot runtime and modules…"
                    } else {
                        "Getting your server ready…"
                    },
                )
            }
            return@LazyColumn
        }

        if (!uiState.developerMode) {
            // === EVERYDAY MODE (Windows-Style Start & Control Center) ===
            if (uiState.needsGuidedSetup || uiState.isGuidedSetupRunning ||
                uiState.guidedSetupState is GuidedSetupState.Failed
            ) {
                item(key = "guided_setup") {
                    GuidedSetupCard(
                        uiState = uiState,
                        onStartSetup = onRunGuidedSetup,
                    )
                }
            } else {
                item(key = "server_power") {
                    ServerPowerCard(
                        uiState = uiState,
                        onStartServer = onStartServer,
                        onStopServer = onStopServer,
                        onRestartN8n = onRestartN8n,
                        onOpenN8n = onOpenN8n,
                        onOpenWorkflowFiles = onOpenWorkflowFiles,
                        onShareLinkClick = {
                            val localNetworkIndex = if (uiState.errorMessage != null) 2 else 1
                            scope.launch {
                                listState.animateScrollToItem(index = localNetworkIndex)
                            }
                        },
                        onOpenTaskManager = onOpenTaskManager,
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
                    developerMode = false,
                    onOpenSettings = onOpenSettings,
                    onOpenRemoteLinkApps = onOpenModules,
                )
            }

            item(key = "health_summary") {
                CompactHealthSummaryCard(
                    ram = uiState.ramStats,
                    storage = uiState.storageStats,
                    battery = uiState.batteryStats,
                    onViewDetails = onOpenTaskManager,
                )
            }
        } else {
            // === DEVELOPER MODE (Full Runtime & Diagnostics) ===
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
                        if (dlState != null) {
                            val summary = DownloadProgressTracker.formatSummary(
                                DownloadProgressSnapshot(
                                    downloadedBytes = dlState.downloadedBytes,
                                    totalBytes = dlState.totalBytes,
                                    progressPercent = dlState.progressPercent,
                                    bytesPerSecond = dlState.bytesPerSecond,
                                    etaSeconds = dlState.etaSeconds,
                                )
                            )
                            Text(
                                text = summary,
                                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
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
                            label = when {
                                uiState.supervisorStopping -> "Stopping…"
                                uiState.supervisorRunning -> "Running"
                                else -> "Stopped"
                            },
                            tone = when {
                                uiState.supervisorStopping -> BadgeTone.TERTIARY
                                uiState.supervisorRunning -> BadgeTone.PRIMARY
                                else -> BadgeTone.NEUTRAL
                            },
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
                            enabled = !uiState.supervisorRunning && !uiState.supervisorStopping,
                            icon = Icons.Outlined.PlayArrow,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedActionButton(
                            text = if (uiState.supervisorStopping) "Stopping…" else "Stop server",
                            onClick = onStopServer,
                            enabled = uiState.supervisorRunning && !uiState.supervisorStopping,
                            icon = Icons.Outlined.Stop,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    OutlinedActionButton(
                        text = "Restart n8n",
                        onClick = onRestartN8n,
                        enabled = uiState.canRestartN8n && !uiState.supervisorStopping,
                        icon = Icons.Outlined.Refresh,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    TonalActionButton(
                        text = "Open n8n (localhost:5678)",
                        onClick = onOpenN8n,
                        enabled = uiState.canOpenN8n && !uiState.supervisorStopping,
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
                    developerMode = true,
                    onOpenSettings = onOpenSettings,
                    onOpenRemoteLinkApps = onOpenModules,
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
}

@Composable
private fun GuidedSetupCard(
    uiState: DashboardUiState,
    onStartSetup: () -> Unit,
) {
    val setupState = uiState.guidedSetupState
    val isBusy = uiState.isGuidedSetupRunning || uiState.isAlpineBusy || uiState.isBundleBusy
    SectionCard(
        title = "Welcome to Pocket Droid",
        trailing = {
            StatusBadge(
                label = when (setupState) {
                    is GuidedSetupState.PreparingSystem -> "Step 1/2"
                    is GuidedSetupState.InstallingN8n -> "Step 2/2"
                    is GuidedSetupState.Failed -> "Needs Retry"
                    is GuidedSetupState.Completed -> "Ready"
                    GuidedSetupState.Idle -> "Setup"
                },
                tone = when (setupState) {
                    is GuidedSetupState.Failed -> BadgeTone.ERROR
                    is GuidedSetupState.Completed -> BadgeTone.PRIMARY
                    else -> BadgeTone.TERTIARY
                },
            )
        },
    ) {
        Text(
            text = "Get your personal automation server ready in two quick steps. Keep Pocket Droid open and stay on Wi-Fi.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        val step1Done = uiState.isSystemReady
        val step2Done = uiState.isN8nInstalled
        SetupStepRow(label = "Step 1 of 2: Preparing system", done = step1Done, active = setupState is GuidedSetupState.PreparingSystem)
        SetupStepRow(label = "Step 2 of 2: Installing n8n", done = step2Done, active = setupState is GuidedSetupState.InstallingN8n)

        when (setupState) {
            is GuidedSetupState.PreparingSystem -> {
                Text(
                    text = setupState.stepLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                if (setupState.progressPercent in 0..100) {
                    LinearProgressIndicator(
                        progress = { setupState.progressPercent / 100f },
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                if (!setupState.phaseDetail.isNullOrBlank()) {
                    Text(
                        text = setupState.phaseDetail,
                        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            is GuidedSetupState.InstallingN8n -> {
                Text(
                    text = setupState.stepLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                if (setupState.progressPercent in 0..100) {
                    LinearProgressIndicator(
                        progress = { setupState.progressPercent / 100f },
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                if (!setupState.phaseDetail.isNullOrBlank()) {
                    Text(
                        text = setupState.phaseDetail,
                        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            is GuidedSetupState.Failed -> {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "${setupState.stepLabel} — ${setupState.message}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }
            else -> Unit
        }

        PrimaryActionButton(
            text = when {
                isBusy -> "Setting Up…"
                setupState is GuidedSetupState.Failed -> "Try Again"
                else -> "Set Up My Server"
            },
            onClick = onStartSetup,
            enabled = !isBusy,
            icon = Icons.Outlined.Download,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun SetupStepRow(
    label: String,
    done: Boolean,
    active: Boolean,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = Icons.Outlined.CheckCircle,
            contentDescription = if (done) "Completed" else "Pending",
            tint = when {
                done -> MaterialTheme.colorScheme.primary
                active -> MaterialTheme.colorScheme.tertiary
                else -> MaterialTheme.colorScheme.outlineVariant
            },
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
            color = if (done || active) {
                MaterialTheme.colorScheme.onSurface
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
    }
}

@Composable
private fun ServerPowerCard(
    uiState: DashboardUiState,
    onStartServer: () -> Unit,
    onStopServer: () -> Unit,
    onRestartN8n: () -> Unit,
    onOpenN8n: () -> Unit,
    onOpenWorkflowFiles: () -> Unit,
    onShareLinkClick: () -> Unit,
    onOpenTaskManager: () -> Unit,
) {
    // Check supervisorStopping FIRST so Stopping… wins while n8n finishes exiting on SIGTERM.
    val (headline, subtitle, badgeLabel, badgeTone) = when {
        uiState.supervisorStopping -> PowerHeaderState(
            title = "Stopping Your Server…",
            subtitle = "Finishing background tasks and closing cleanly.",
            badge = "Stopping…",
            tone = BadgeTone.TERTIARY,
        )
        uiState.isN8nRunning -> PowerHeaderState(
            title = "Your Server is Running",
            subtitle = "Everything is up and ready for your workflows.",
            badge = "Running",
            tone = BadgeTone.PRIMARY,
        )
        uiState.isN8nStarting || (uiState.supervisorRunning && !uiState.isN8nFailed) -> PowerHeaderState(
            title = "Starting Your Server…",
            subtitle = "This usually takes about a minute on a phone.",
            badge = "Starting…",
            tone = BadgeTone.TERTIARY,
        )
        uiState.isN8nFailed -> PowerHeaderState(
            title = "Server Needs Attention",
            subtitle = "Tap Restart to start it fresh.",
            badge = "Needs Attention",
            tone = BadgeTone.ERROR,
        )
        else -> PowerHeaderState(
            title = "Server is Off",
            subtitle = "Tap Start Server whenever you're ready.",
            badge = "Ready",
            tone = BadgeTone.NEUTRAL,
        )
    }

    SectionCard(
        title = headline,
        trailing = { StatusBadge(label = badgeLabel, tone = badgeTone) },
    ) {
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        if (uiState.supervisorStopping || uiState.isN8nStarting || (uiState.supervisorRunning && !uiState.isN8nRunning && !uiState.isN8nFailed)) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        if (uiState.supervisorStopping) {
            OutlinedActionButton(
                text = "Stopping…",
                onClick = {},
                enabled = false,
                icon = Icons.Outlined.PowerSettingsNew,
                modifier = Modifier.fillMaxWidth(),
            )
        } else if (uiState.supervisorRunning) {
            val showRestart = uiState.isN8nRunning || uiState.isN8nFailed
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedActionButton(
                    text = if (showRestart) "Stop" else "Stop Server",
                    onClick = onStopServer,
                    icon = Icons.Outlined.PowerSettingsNew,
                    modifier = Modifier.weight(1f),
                )
                if (showRestart) {
                    TonalActionButton(
                        text = "Restart",
                        onClick = onRestartN8n,
                        icon = Icons.Outlined.Refresh,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        } else {
            PrimaryActionButton(
                text = "Start Server",
                onClick = onStartServer,
                icon = Icons.Outlined.PowerSettingsNew,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        Text(
            text = "Quick Launch",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                QuickLaunchTile(
                    icon = Icons.Outlined.OpenInBrowser,
                    title = "Open n8n",
                    subtitle = if (uiState.canOpenN8n) "Open editor" else "Start server first",
                    enabled = uiState.canOpenN8n,
                    onClick = onOpenN8n,
                    modifier = Modifier.weight(1f),
                )
                QuickLaunchTile(
                    icon = Icons.Outlined.Folder,
                    title = "Workflow Files",
                    subtitle = "Browse & edit",
                    enabled = uiState.isSystemReady,
                    onClick = onOpenWorkflowFiles,
                    modifier = Modifier.weight(1f),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                QuickLaunchTile(
                    icon = Icons.Outlined.Share,
                    title = "Share Link",
                    subtitle = if (uiState.isN8nRunning) "Show QR code" else "Wi-Fi & remote",
                    enabled = true,
                    onClick = onShareLinkClick,
                    modifier = Modifier.weight(1f),
                )
                QuickLaunchTile(
                    icon = Icons.Outlined.MonitorHeart,
                    title = "Task Manager",
                    subtitle = "Apps & health",
                    enabled = true,
                    onClick = onOpenTaskManager,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

private data class PowerHeaderState(
    val title: String,
    val subtitle: String,
    val badge: String,
    val tone: BadgeTone,
)

@Composable
private fun QuickLaunchTile(
    icon: ImageVector,
    title: String,
    subtitle: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    OutlinedCard(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.defaultMinSize(minHeight = 84.dp),
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.outlinedCardColors(
            containerColor = if (enabled) {
                MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)
            } else {
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
            },
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = title,
                tint = if (enabled) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                },
                modifier = Modifier.size(22.dp),
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun CompactHealthSummaryCard(
    ram: RamStats?,
    storage: StorageStats?,
    battery: BatteryStats?,
    onViewDetails: () -> Unit,
) {
    SectionCard(
        title = "System Health",
        trailing = {
            OutlinedActionButton(
                text = "Details",
                onClick = onViewDetails,
            )
        },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            HealthMetricChip(
                label = "Memory",
                value = ram?.let { String.format(Locale.US, "%.0f%%", it.usedPercent) } ?: "—",
                alert = (ram?.usedPercent ?: 0.0) >= 90.0,
                modifier = Modifier.weight(1f),
            )
            HealthMetricChip(
                label = "Storage",
                value = storage?.let { String.format(Locale.US, "%.0f%%", it.usedPercent) } ?: "—",
                alert = (storage?.usedPercent ?: 0.0) >= 90.0,
                modifier = Modifier.weight(1f),
            )
            HealthMetricChip(
                label = "Battery",
                value = battery?.levelPercent?.let { "$it%" } ?: "—",
                alert = battery?.isOverheating == true,
                modifier = Modifier.weight(1f),
            )
        }
        if (battery?.isOverheating == true) {
            StatusBadge(
                label = "Phone is warm (above 40 °C). Consider unplugging or pausing.",
                tone = BadgeTone.ERROR,
            )
        }
    }
}

@Composable
private fun HealthMetricChip(
    label: String,
    value: String,
    alert: Boolean,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(10.dp),
        color = if (alert) {
            MaterialTheme.colorScheme.errorContainer
        } else {
            MaterialTheme.colorScheme.surfaceVariant
        },
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium,
                color = if (alert) {
                    MaterialTheme.colorScheme.onErrorContainer
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = if (alert) {
                    MaterialTheme.colorScheme.onErrorContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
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

internal fun moduleStatusLabel(status: ModuleStatus): String =
    EverydayPresentation.friendlyStatusLabel(status)

@Preview(showBackground = true, widthDp = 360)
@Composable
private fun EverydayHomeRunningPreview() {
    PocketDroidTheme(dynamicColor = false) {
        DashboardContent(
            uiState = DashboardUiState(
                isLoading = false,
                developerMode = false,
                nativeBinariesReady = true,
                alpineState = AlpineInstaller.InstallState.Ready("3.23.8"),
                supervisorRunning = true,
                ramStats = RamStats(60.0, 4_800_000_000L, 8_000_000_000L, 3_200_000_000L),
                storageStats = StorageStats(32_000_000_000L, 128_000_000_000L, 96_000_000_000L),
                batteryStats = BatteryStats(78, true, 36.5),
                localAddresses = listOf(
                    LocalNetworkAddress("ap0", "192.168.43.1", NetworkAddressType.HOTSPOT),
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

@Preview(showBackground = true, widthDp = 360)
@Composable
private fun EverydayHomeSetupPreview() {
    PocketDroidTheme(dynamicColor = false) {
        DashboardContent(
            uiState = DashboardUiState(
                isLoading = false,
                developerMode = false,
                nativeBinariesReady = true,
                alpineState = AlpineInstaller.InstallState.Downloading(
                    progressPercent = 42,
                    downloadedBytes = (81.9 * 1024 * 1024).toLong(),
                    totalBytes = (195.0 * 1024 * 1024).toLong(),
                    bytesPerSecond = 3.2 * 1024 * 1024,
                    etaSeconds = 36L,
                ),
                guidedSetupState = GuidedSetupState.PreparingSystem(
                    stepLabel = "Step 1 of 2: Downloading server bundle…",
                    progressPercent = 42,
                    phaseDetail = "81.9 MB / 195.0 MB • 3.2 MB/s • ~36s left",
                ),
                modules = listOf(
                    ModuleInfo("n8n", "n8n", 5678, enabled = true, status = ModuleStatus.NOT_INSTALLED, isInstalled = false),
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

@Preview(showBackground = true, widthDp = 360)
@Composable
private fun DashboardPreview() {
    PocketDroidTheme(dynamicColor = false) {
        DashboardContent(
            uiState = DashboardUiState(
                isLoading = false,
                developerMode = true,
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

@Preview(showBackground = true, widthDp = 360)
@Composable
private fun DashboardStoppingPreview() {
    PocketDroidTheme(dynamicColor = false) {
        DashboardContent(
            uiState = DashboardUiState(
                isLoading = false,
                developerMode = false,
                nativeBinariesReady = true,
                alpineState = AlpineInstaller.InstallState.Ready("3.23.8"),
                supervisorRunning = true,
                supervisorStopping = true,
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
