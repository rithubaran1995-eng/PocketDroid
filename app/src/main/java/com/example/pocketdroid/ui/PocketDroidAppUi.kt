package com.example.pocketdroid.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.PermanentDrawerSheet
import androidx.compose.material3.PermanentNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.pocketdroid.ui.navigation.CliRoute
import com.example.pocketdroid.ui.navigation.DashboardRoute
import com.example.pocketdroid.ui.navigation.LogsRoute
import com.example.pocketdroid.ui.navigation.ModulesRoute
import com.example.pocketdroid.ui.navigation.SettingsRoute
import com.example.pocketdroid.ui.navigation.topLevelDestinations
import com.example.pocketdroid.ui.screens.CliRoute
import com.example.pocketdroid.ui.screens.DashboardRoute
import com.example.pocketdroid.ui.screens.LogsRoute
import com.example.pocketdroid.ui.screens.ModulesRoute
import com.example.pocketdroid.ui.screens.SettingsRoute
import com.example.pocketdroid.ui.viewmodel.CliViewModel
import com.example.pocketdroid.ui.viewmodel.DashboardViewModel
import com.example.pocketdroid.ui.viewmodel.LogsViewModel
import com.example.pocketdroid.ui.viewmodel.ModulesViewModel
import com.example.pocketdroid.ui.viewmodel.PocketDroidViewModelFactory
import com.example.pocketdroid.ui.viewmodel.SettingsViewModel
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PocketDroidAppUi(
    widthSizeClass: WindowWidthSizeClass,
    viewModelFactory: PocketDroidViewModelFactory,
    onRequestNotificationPermission: () -> Unit,
) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = backStackEntry?.destination
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    val showMessage: (String) -> Unit = { message ->
        scope.launch { snackbarHostState.showSnackbar(message) }
    }

    val navigateTo: (Any) -> Unit = { route ->
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    val currentTitle = when {
        currentDestination.isRoute(ModulesRoute::class) -> "Modules"
        currentDestination.isRoute(CliRoute::class) -> "Alpine CLI"
        currentDestination.isRoute(LogsRoute::class) -> "Live Logs"
        currentDestination.isRoute(SettingsRoute::class) -> "Settings"
        else -> "Pocket Droid"
    }

    val dashboardViewModel: DashboardViewModel = viewModel(factory = viewModelFactory)
    val modulesViewModel: ModulesViewModel = viewModel(factory = viewModelFactory)
    val cliViewModel: CliViewModel = viewModel(factory = viewModelFactory)
    val logsViewModel: LogsViewModel = viewModel(factory = viewModelFactory)
    val settingsViewModel: SettingsViewModel = viewModel(factory = viewModelFactory)

    when (widthSizeClass) {
        WindowWidthSizeClass.Compact -> {
            Scaffold(
                topBar = { TopAppBar(title = { Text(text = currentTitle) }) },
                snackbarHost = { SnackbarHost(snackbarHostState) },
                bottomBar = {
                    NavigationBar {
                        topLevelDestinations.forEach { dest ->
                            NavigationBarItem(
                                selected = currentDestination.isRoute(dest.route::class),
                                onClick = { navigateTo(dest.route) },
                                icon = {
                                    Icon(
                                        imageVector = dest.icon,
                                        contentDescription = dest.contentDescription,
                                    )
                                },
                                label = { Text(text = dest.label) },
                            )
                        }
                    }
                },
            ) { innerPadding ->
                PocketDroidNavHost(
                    navController = navController,
                    dashboardViewModel = dashboardViewModel,
                    modulesViewModel = modulesViewModel,
                    cliViewModel = cliViewModel,
                    logsViewModel = logsViewModel,
                    settingsViewModel = settingsViewModel,
                    expandedTwoPane = false,
                    onRequestNotificationPermission = onRequestNotificationPermission,
                    onShowMessage = showMessage,
                    onNavigateToModules = { navigateTo(ModulesRoute) },
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .imePadding(),
                )
            }
        }
        WindowWidthSizeClass.Medium -> {
            Scaffold(
                topBar = { TopAppBar(title = { Text(text = currentTitle) }) },
                snackbarHost = { SnackbarHost(snackbarHostState) },
            ) { innerPadding ->
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .imePadding(),
                ) {
                    NavigationRail {
                        Spacer(modifier = Modifier.height(8.dp))
                        topLevelDestinations.forEach { dest ->
                            NavigationRailItem(
                                selected = currentDestination.isRoute(dest.route::class),
                                onClick = { navigateTo(dest.route) },
                                icon = {
                                    Icon(
                                        imageVector = dest.icon,
                                        contentDescription = dest.contentDescription,
                                    )
                                },
                                label = { Text(text = dest.label) },
                            )
                        }
                    }
                    Box(modifier = Modifier.weight(1f)) {
                        PocketDroidNavHost(
                            navController = navController,
                            dashboardViewModel = dashboardViewModel,
                            modulesViewModel = modulesViewModel,
                            cliViewModel = cliViewModel,
                            logsViewModel = logsViewModel,
                            settingsViewModel = settingsViewModel,
                            expandedTwoPane = false,
                            onRequestNotificationPermission = onRequestNotificationPermission,
                            onShowMessage = showMessage,
                            onNavigateToModules = { navigateTo(ModulesRoute) },
                        )
                    }
                }
            }
        }
        else -> {
            PermanentNavigationDrawer(
                drawerContent = {
                    PermanentDrawerSheet(modifier = Modifier.width(240.dp)) {
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = "Pocket Droid",
                            style = MaterialTheme.typography.headlineSmall,
                            modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
                        )
                        topLevelDestinations.forEach { dest ->
                            NavigationDrawerItem(
                                selected = currentDestination.isRoute(dest.route::class),
                                onClick = { navigateTo(dest.route) },
                                icon = {
                                    Icon(
                                        imageVector = dest.icon,
                                        contentDescription = dest.contentDescription,
                                    )
                                },
                                label = { Text(text = dest.label) },
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                            )
                        }
                    }
                },
            ) {
                Scaffold(
                    topBar = { TopAppBar(title = { Text(text = currentTitle) }) },
                    snackbarHost = { SnackbarHost(snackbarHostState) },
                ) { innerPadding ->
                    PocketDroidNavHost(
                        navController = navController,
                        dashboardViewModel = dashboardViewModel,
                        modulesViewModel = modulesViewModel,
                        cliViewModel = cliViewModel,
                        logsViewModel = logsViewModel,
                        settingsViewModel = settingsViewModel,
                        expandedTwoPane = true,
                        onRequestNotificationPermission = onRequestNotificationPermission,
                        onShowMessage = showMessage,
                        onNavigateToModules = { navigateTo(ModulesRoute) },
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                            .imePadding(),
                    )
                }
            }
        }
    }
}

@Composable
private fun PocketDroidNavHost(
    navController: NavHostController,
    dashboardViewModel: DashboardViewModel,
    modulesViewModel: ModulesViewModel,
    cliViewModel: CliViewModel,
    logsViewModel: LogsViewModel,
    settingsViewModel: SettingsViewModel,
    expandedTwoPane: Boolean,
    onRequestNotificationPermission: () -> Unit,
    onShowMessage: (String) -> Unit,
    onNavigateToModules: () -> Unit,
    modifier: Modifier = Modifier,
) {
    NavHost(
        navController = navController,
        startDestination = DashboardRoute,
        modifier = modifier,
    ) {
        composable<DashboardRoute> {
            if (expandedTwoPane) {
                Row(
                    modifier = Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DashboardRoute(
                        viewModel = dashboardViewModel,
                        onRequestNotificationPermission = onRequestNotificationPermission,
                        onShowMessage = onShowMessage,
                        onOpenModules = onNavigateToModules,
                        modifier = Modifier.weight(1f),
                    )
                    LogsRoute(
                        viewModel = logsViewModel,
                        onShowMessage = onShowMessage,
                        modifier = Modifier.weight(1f),
                    )
                }
            } else {
                DashboardRoute(
                    viewModel = dashboardViewModel,
                    onRequestNotificationPermission = onRequestNotificationPermission,
                    onShowMessage = onShowMessage,
                    onOpenModules = onNavigateToModules,
                )
            }
        }
        composable<ModulesRoute> {
            ModulesRoute(
                viewModel = modulesViewModel,
                onShowMessage = onShowMessage,
            )
        }
        composable<CliRoute> {
            CliRoute(
                viewModel = cliViewModel,
                onShowMessage = onShowMessage,
            )
        }
        composable<LogsRoute> {
            LogsRoute(
                viewModel = logsViewModel,
                onShowMessage = onShowMessage,
            )
        }
        composable<SettingsRoute> {
            SettingsRoute(
                viewModel = settingsViewModel,
                onShowMessage = onShowMessage,
            )
        }
    }
}

private fun NavDestination?.isRoute(routeClass: kotlin.reflect.KClass<*>): Boolean {
    return this?.hasRoute(routeClass) == true
}
