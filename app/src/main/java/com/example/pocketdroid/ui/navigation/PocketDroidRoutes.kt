package com.example.pocketdroid.ui.navigation

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.ui.graphics.vector.ImageVector
import kotlinx.serialization.Serializable

@Serializable
data object DashboardRoute

@Serializable
data object ModulesRoute

@Serializable
data object FilesRoute

@Serializable
data object TaskManagerRoute

@Serializable
data object CliRoute

@Serializable
data object LogsRoute

@Serializable
data object SettingsRoute

data class TopLevelDestination(
    val route: Any,
    val label: String,
    val icon: ImageVector,
    val contentDescription: String,
    val developerOnly: Boolean = false,
)

val topLevelDestinations: List<TopLevelDestination> = listOf(
    TopLevelDestination(
        route = DashboardRoute,
        label = "Home",
        icon = Icons.Outlined.Home,
        contentDescription = "Open Home",
    ),
    TopLevelDestination(
        route = ModulesRoute,
        label = "Apps",
        icon = Icons.Outlined.Apps,
        contentDescription = "Open Apps",
    ),
    TopLevelDestination(
        route = FilesRoute,
        label = "Files",
        icon = Icons.Outlined.Folder,
        contentDescription = "Open File Explorer",
    ),
    TopLevelDestination(
        route = CliRoute,
        label = "CLI",
        icon = Icons.Outlined.Terminal,
        contentDescription = "Open Alpine Terminal",
        developerOnly = true,
    ),
    TopLevelDestination(
        route = LogsRoute,
        label = "Logs",
        icon = Icons.AutoMirrored.Outlined.ReceiptLong,
        contentDescription = "Open Logs",
        developerOnly = true,
    ),
    TopLevelDestination(
        route = SettingsRoute,
        label = "Settings",
        icon = Icons.Outlined.Settings,
        contentDescription = "Open Settings",
    ),
)

fun visibleDestinations(developerMode: Boolean): List<TopLevelDestination> {
    return if (developerMode) {
        topLevelDestinations
    } else {
        topLevelDestinations.filterNot { it.developerOnly }
    }
}
