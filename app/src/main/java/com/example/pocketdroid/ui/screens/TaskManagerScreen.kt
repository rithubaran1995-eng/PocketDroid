package com.example.pocketdroid.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.example.pocketdroid.LogStore
import com.example.pocketdroid.ModuleStatus
import com.example.pocketdroid.data.BatteryStats
import com.example.pocketdroid.data.ModuleInfo
import com.example.pocketdroid.data.NetworkStats
import com.example.pocketdroid.data.RamStats
import com.example.pocketdroid.data.StorageStats
import com.example.pocketdroid.ui.components.BatteryMonitorCard
import com.example.pocketdroid.ui.components.CpuMonitorCard
import com.example.pocketdroid.ui.components.NetworkMonitorCard
import com.example.pocketdroid.ui.components.OutlinedActionButton
import com.example.pocketdroid.ui.components.RamMonitorCard
import com.example.pocketdroid.ui.components.SectionCard
import com.example.pocketdroid.ui.components.StatusBadge
import com.example.pocketdroid.ui.components.StorageMonitorCard
import com.example.pocketdroid.ui.model.ActivityItem
import com.example.pocketdroid.ui.model.EverydayPresentation
import com.example.pocketdroid.ui.theme.PocketDroidTheme
import com.example.pocketdroid.ui.viewmodel.DashboardUiState
import com.example.pocketdroid.ui.viewmodel.DashboardViewModel
import com.example.pocketdroid.ui.viewmodel.ModulesViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.time.Duration.Companion.seconds

@Composable
fun TaskManagerRoute(
    dashboardViewModel: DashboardViewModel,
    modulesViewModel: ModulesViewModel,
    onOpenTechnicalLogs: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val dashboardState by dashboardViewModel.uiState.collectAsStateWithLifecycle()
    val logEntries by LogStore.entries.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current

    LaunchedEffect(lifecycleOwner, dashboardViewModel) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            launch {
                while (true) {
                    dashboardViewModel.sampleFastMetrics()
                    delay(1.seconds)
                }
            }
            launch {
                while (true) {
                    dashboardViewModel.sampleSlowMetrics()
                    delay(5.seconds)
                }
            }
            launch {
                while (true) {
                    dashboardViewModel.refreshStatusTick()
                    delay(3.seconds)
                }
            }
        }
    }

    val activity = remember(logEntries) {
        EverydayPresentation.summarizeActivity(logEntries, maxItems = 20)
    }

    TaskManagerContent(
        uiState = dashboardState,
        recentActivity = activity,
        onStopModule = modulesViewModel::onStopModule,
        onRestartModule = modulesViewModel::onRestartModule,
        onViewTechnicalLogs = onOpenTechnicalLogs,
        modifier = modifier,
    )
}

@Composable
fun TaskManagerContent(
    uiState: DashboardUiState,
    recentActivity: List<ActivityItem>,
    onStopModule: (String) -> Unit,
    onRestartModule: (String) -> Unit,
    onViewTechnicalLogs: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val activeModules = remember(uiState.modules) {
        uiState.modules.filter {
            it.status == ModuleStatus.RUNNING ||
                it.status == ModuleStatus.STARTING ||
                it.status == ModuleStatus.FAILED ||
                it.status == ModuleStatus.ERROR
        }
    }
    val timeFormat = remember { SimpleDateFormat("HH:mm", Locale.US) }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "running_apps") {
            SectionCard(title = "Running Apps") {
                if (activeModules.isEmpty()) {
                    Text(
                        text = "No apps are running right now.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        activeModules.forEachIndexed { index, module ->
                            val presentation = EverydayPresentation.describeModule(
                                module = module,
                                developerMode = uiState.developerMode,
                            )
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = presentation.title,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.weight(1f),
                                    )
                                    StatusBadge(
                                        label = presentation.statusLabel,
                                        tone = presentation.badgeTone,
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    OutlinedActionButton(
                                        text = "Restart",
                                        onClick = { onRestartModule(module.id) },
                                        icon = Icons.Outlined.Refresh,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (module.status == ModuleStatus.RUNNING || module.status == ModuleStatus.STARTING) {
                                        OutlinedActionButton(
                                            text = "Stop",
                                            onClick = { onStopModule(module.id) },
                                            icon = Icons.Outlined.Stop,
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                }
                            }
                            if (index < activeModules.lastIndex) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            }
                        }
                    }
                }
            }
        }

        item(key = "perf_ram") {
            RamMonitorCard(ram = uiState.ramStats)
        }
        item(key = "perf_cpu") {
            CpuMonitorCard(appCpuPercent = uiState.appCpuPercent)
        }
        item(key = "perf_storage") {
            StorageMonitorCard(storage = uiState.storageStats)
        }
        item(key = "perf_network") {
            NetworkMonitorCard(network = uiState.networkStats)
        }
        item(key = "perf_battery") {
            BatteryMonitorCard(battery = uiState.batteryStats)
        }

        item(key = "recent_activity") {
            SectionCard(title = "Recent Activity") {
                if (recentActivity.isEmpty()) {
                    Text(
                        text = "Events like starts, stops, and backups will appear here.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        recentActivity.forEachIndexed { index, item ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 2.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = item.title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = if (item.isWarning) {
                                            MaterialTheme.colorScheme.error
                                        } else {
                                            MaterialTheme.colorScheme.onSurface
                                        },
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        text = timeFormat.format(Date(item.timestampMs)),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Text(
                                    text = item.detail,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (index < recentActivity.lastIndex) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            }
                        }
                    }
                }
                OutlinedActionButton(
                    text = "View Technical Logs",
                    onClick = onViewTechnicalLogs,
                    icon = Icons.AutoMirrored.Outlined.ReceiptLong,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Preview(showBackground = true, widthDp = 360)
@Composable
private fun TaskManagerPreview() {
    PocketDroidTheme(dynamicColor = false) {
        TaskManagerContent(
            uiState = DashboardUiState(
                isLoading = false,
                ramStats = RamStats(58.0, 4_600_000_000L, 8_000_000_000L, 3_400_000_000L),
                appCpuPercent = 4.5,
                storageStats = StorageStats(30_000_000_000L, 128_000_000_000L, 98_000_000_000L),
                networkStats = NetworkStats(true, "192.168.1.42", 4_096.0, 1_024.0),
                batteryStats = BatteryStats(84, true, 35.0),
                modules = listOf(
                    ModuleInfo("n8n", "n8n", 5678, enabled = true, status = ModuleStatus.RUNNING, isInstalled = true),
                ),
            ),
            recentActivity = listOf(
                ActivityItem("1", 1_700_000_000_000L, "n8n Automation is running", "Ready to use."),
                ActivityItem("2", 1_699_999_900_000L, "Backup saved", "Your data and settings were saved safely."),
            ),
            onStopModule = {},
            onRestartModule = {},
            onViewTechnicalLogs = {},
        )
    }
}
