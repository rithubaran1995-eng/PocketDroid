package com.example.pocketdroid.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.example.pocketdroid.data.BatteryStats
import com.example.pocketdroid.data.NetworkStats
import com.example.pocketdroid.data.RamStats
import com.example.pocketdroid.data.StorageStats
import com.example.pocketdroid.data.SystemMonitor
import com.example.pocketdroid.ui.theme.PocketDroidTheme
import java.util.Locale

private const val UNAVAILABLE = "Unavailable"

@Composable
fun RamMonitorCard(
    ram: RamStats?,
    modifier: Modifier = Modifier,
) {
    SectionCard(
        title = "RAM",
        modifier = modifier,
        trailing = {
            val badgeLabel = ram?.let { String.format(Locale.US, "%.0f%%", it.usedPercent) } ?: UNAVAILABLE
            val tone = when {
                ram == null -> BadgeTone.NEUTRAL
                ram.usedPercent >= 90.0 -> BadgeTone.ERROR
                ram.usedPercent >= 75.0 -> BadgeTone.TERTIARY
                else -> BadgeTone.PRIMARY
            }
            StatusBadge(label = badgeLabel, tone = tone)
        },
    ) {
        if (ram == null) {
            Text(text = UNAVAILABLE, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            LinearProgressIndicator(
                progress = { (ram.usedPercent / 100.0).toFloat().coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth(),
            )
            MetricRow(label = "Used", value = "${SystemMonitor.formatBytes(ram.usedBytes)} (${String.format(Locale.US, "%.1f%%", ram.usedPercent)})")
            MetricRow(label = "Available", value = SystemMonitor.formatBytes(ram.availableBytes))
            MetricRow(label = "Total", value = SystemMonitor.formatBytes(ram.totalBytes))
        }
    }
}

@Composable
fun CpuMonitorCard(
    appCpuPercent: Double?,
    modifier: Modifier = Modifier,
) {
    SectionCard(
        title = "CPU",
        modifier = modifier,
        trailing = {
            val label = appCpuPercent?.let { String.format(Locale.US, "%.1f%%", it) } ?: UNAVAILABLE
            StatusBadge(
                label = label,
                tone = if (appCpuPercent == null) BadgeTone.NEUTRAL else BadgeTone.SECONDARY,
            )
        },
    ) {
        if (appCpuPercent != null) {
            LinearProgressIndicator(
                progress = { (appCpuPercent / 100.0).toFloat().coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        MetricRow(
            label = "PocketDroid process",
            value = appCpuPercent?.let { String.format(Locale.US, "%.1f%%", it) } ?: UNAVAILABLE,
        )
        Text(
            text = "Measures this app only (Android restricts whole-device CPU access).",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
fun StorageMonitorCard(
    storage: StorageStats?,
    modifier: Modifier = Modifier,
) {
    SectionCard(
        title = "Storage",
        modifier = modifier,
        trailing = {
            val label = storage?.let { String.format(Locale.US, "%.0f%%", it.usedPercent) } ?: UNAVAILABLE
            val tone = when {
                storage == null -> BadgeTone.NEUTRAL
                storage.usedPercent >= 90.0 -> BadgeTone.ERROR
                storage.usedPercent >= 80.0 -> BadgeTone.TERTIARY
                else -> BadgeTone.PRIMARY
            }
            StatusBadge(label = label, tone = tone)
        },
    ) {
        if (storage == null) {
            Text(text = UNAVAILABLE, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            LinearProgressIndicator(
                progress = { (storage.usedPercent / 100.0).toFloat().coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth(),
            )
            MetricRow(label = "Used", value = SystemMonitor.formatBytes(storage.usedBytes))
            MetricRow(label = "Available", value = SystemMonitor.formatBytes(storage.availableBytes))
            MetricRow(label = "Total", value = SystemMonitor.formatBytes(storage.totalBytes))
        }
    }
}

@Composable
fun NetworkMonitorCard(
    network: NetworkStats?,
    modifier: Modifier = Modifier,
) {
    val wifiLabel = when (network?.wifiConnected) {
        true -> "Wi-Fi"
        false -> "No Wi-Fi"
        null -> UNAVAILABLE
    }
    val wifiTone = when (network?.wifiConnected) {
        true -> BadgeTone.PRIMARY
        false -> BadgeTone.NEUTRAL
        null -> BadgeTone.NEUTRAL
    }
    SectionCard(
        title = "Network",
        modifier = modifier,
        trailing = { StatusBadge(label = wifiLabel, tone = wifiTone) },
    ) {
        MetricRow(
            label = "Wi-Fi connected",
            value = when (network?.wifiConnected) {
                true -> "Yes"
                false -> "No"
                null -> UNAVAILABLE
            },
        )
        MetricRow(
            label = "Wi-Fi IP",
            value = network?.wifiIpAddress ?: UNAVAILABLE,
        )
        MetricRow(
            label = "App RX rate",
            value = SystemMonitor.formatRate(network?.rxBytesPerSec),
        )
        MetricRow(
            label = "App TX rate",
            value = SystemMonitor.formatRate(network?.txBytesPerSec),
        )
    }
}

@Composable
fun BatteryMonitorCard(
    battery: BatteryStats?,
    modifier: Modifier = Modifier,
) {
    val badgeLabel = battery?.levelPercent?.let { "$it%" } ?: UNAVAILABLE
    val badgeTone = when {
        battery?.isOverheating == true -> BadgeTone.ERROR
        battery?.isCharging == true -> BadgeTone.PRIMARY
        else -> BadgeTone.NEUTRAL
    }
    SectionCard(
        title = "Battery",
        modifier = modifier,
        trailing = { StatusBadge(label = badgeLabel, tone = badgeTone) },
    ) {
        MetricRow(
            label = "Level",
            value = battery?.levelPercent?.let { "$it%" } ?: UNAVAILABLE,
        )
        MetricRow(
            label = "Charging",
            value = when (battery?.isCharging) {
                true -> "Yes"
                false -> "No"
                null -> UNAVAILABLE
            },
        )
        MetricRow(
            label = "Temperature",
            value = battery?.temperatureCelsius?.let { String.format(Locale.US, "%.1f °C", it) } ?: UNAVAILABLE,
        )
        if (battery?.isOverheating == true) {
            StatusBadge(
                label = "Warning: Battery temperature above 40 °C",
                tone = BadgeTone.ERROR,
            )
        }
    }
}

@Composable
private fun MetricRow(
    label: String,
    value: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun MonitoringCardsPreview() {
    PocketDroidTheme(dynamicColor = false) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            RamMonitorCard(
                ram = RamStats(usedPercent = 62.5, usedBytes = 5_000_000_000L, totalBytes = 8_000_000_000L, availableBytes = 3_000_000_000L),
            )
            CpuMonitorCard(appCpuPercent = 8.4)
            StorageMonitorCard(
                storage = StorageStats(usedBytes = 40_000_000_000L, totalBytes = 128_000_000_000L, availableBytes = 88_000_000_000L),
            )
            NetworkMonitorCard(
                network = NetworkStats(wifiConnected = true, wifiIpAddress = "192.168.1.42", rxBytesPerSec = 12_400.0, txBytesPerSec = 3_200.0),
            )
            BatteryMonitorCard(
                battery = BatteryStats(levelPercent = 84, isCharging = true, temperatureCelsius = 41.5),
            )
        }
    }
}
