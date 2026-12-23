package com.example.pocketdroid.ui.navigation

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.ui.graphics.vector.ImageVector
import kotlinx.serialization.Serializable

@Serializable
data object DashboardRoute

@Serializable
data object ModulesRoute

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
)

val topLevelDestinations: List<TopLevelDestination> = listOf(
    TopLevelDestination(
        route = DashboardRoute,
        label = "Dashboard",
        icon = Icons.Outlined.Dashboard,
        contentDescription = "Open Dashboard",
    ),
    TopLevelDestination(
        route = ModulesRoute,
        label = "Modules",
        icon = Icons.Outlined.Extension,
        contentDescription = "Open Modules",
    ),
    TopLevelDestination(
        route = CliRoute,
        label = "CLI",
        icon = Icons.Outlined.Terminal,
        contentDescription = "Open Alpine CLI",
    ),
    TopLevelDestination(
        route = LogsRoute,
        label = "Logs",
        icon = Icons.AutoMirrored.Outlined.ReceiptLong,
        contentDescription = "Open Logs",
    ),
    TopLevelDestination(
        route = SettingsRoute,
        label = "Settings",
        icon = Icons.Outlined.Settings,
        contentDescription = "Open Settings",
    ),
)
