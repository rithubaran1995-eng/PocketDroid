package com.example.pocketdroid

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.example.pocketdroid.data.ModuleInfo
import com.example.pocketdroid.runtime.AlpineInstaller
import com.example.pocketdroid.ui.screens.CliContent
import com.example.pocketdroid.ui.screens.DashboardContent
import com.example.pocketdroid.ui.screens.LogsContent
import com.example.pocketdroid.ui.screens.ModulesContent
import com.example.pocketdroid.ui.theme.PocketDroidTheme
import com.example.pocketdroid.ui.viewmodel.CliUiState
import com.example.pocketdroid.ui.viewmodel.DashboardUiState
import com.example.pocketdroid.ui.viewmodel.LogFilter
import com.example.pocketdroid.ui.viewmodel.LogsUiState
import com.example.pocketdroid.ui.viewmodel.ModulesUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class PocketDroidComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun dashboardShowsErrorAndTriggersStartServer() {
        var started = false
        var dismissed = false

        composeRule.setContent {
            PocketDroidTheme(dynamicColor = false) {
                DashboardContent(
                    uiState = DashboardUiState(
                        isLoading = false,
                        nativeBinariesReady = true,
                        nativeSummary = "Native binaries ready",
                        alpineState = AlpineInstaller.InstallState.Ready("3.23.8"),
                        supervisorRunning = false,
                        errorMessage = "Sample error",
                        modules = listOf(
                            ModuleInfo("n8n", "n8n", 5678, enabled = true, status = ModuleStatus.STOPPED),
                        ),
                    ),
                    onSetupAlpine = {},
                    onRunSmokeTest = {},
                    onStartServer = { started = true },
                    onStopServer = {},
                    onOpenN8n = {},
                    onRequestBatterySettings = {},
                    onToggleModule = { _, _ -> },
                    onOpenModules = {},
                    onDismissError = { dismissed = true },
                )
            }
        }

        composeRule.onNodeWithText("Sample error").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Dismiss error").performClick()
        assertTrue(dismissed)

        composeRule.onNodeWithText("Start server").performClick()
        assertTrue(started)
    }

    @Test
    fun modulesShowsEmptyStateWhenNoModules() {
        composeRule.setContent {
            PocketDroidTheme(dynamicColor = false) {
                ModulesContent(
                    uiState = ModulesUiState(isLoading = false, modules = emptyList()),
                    onToggleEnabled = { _, _ -> },
                    onInstallModule = {},
                    onStartModule = {},
                    onStopModule = {},
                    onDismissError = {},
                )
            }
        }

        composeRule.onNodeWithText("No modules available").assertIsDisplayed()
    }

    @Test
    fun modulesTriggersInstallCallback() {
        var installedId: String? = null

        composeRule.setContent {
            PocketDroidTheme(dynamicColor = false) {
                ModulesContent(
                    uiState = ModulesUiState(
                        isLoading = false,
                        modules = listOf(
                            ModuleInfo("n8n", "n8n", 5678, enabled = true, status = ModuleStatus.NOT_INSTALLED),
                        ),
                    ),
                    onToggleEnabled = { _, _ -> },
                    onInstallModule = { installedId = it },
                    onStartModule = {},
                    onStopModule = {},
                    onDismissError = {},
                )
            }
        }

        composeRule.onNodeWithText("Install").performClick()
        assertEquals("n8n", installedId)
    }

    @Test
    fun logsShowsEmptyStateAndFilterSelection() {
        var selectedFilter: LogFilter? = null

        composeRule.setContent {
            PocketDroidTheme(dynamicColor = false) {
                LogsContent(
                    uiState = LogsUiState(filter = LogFilter.ALL, lines = emptyList()),
                    onSelectFilter = { selectedFilter = it },
                    onCopyLogs = {},
                    onClearLogs = {},
                )
            }
        }

        composeRule.onNodeWithText("No log entries yet").assertIsDisplayed()
        composeRule.onNodeWithText("n8n").performClick()
        assertEquals(LogFilter.N8N, selectedFilter)
    }

    @Test
    fun cliShowsEmptyStateAndRunsQuickCommand() {
        var quickCommand: String? = null

        composeRule.setContent {
            PocketDroidTheme(dynamicColor = false) {
                CliContent(
                    uiState = CliUiState(),
                    onConnect = {},
                    onRestart = {},
                    onDisconnect = {},
                    onCommandInputChanged = {},
                    onRunCommand = {},
                    onRunQuickCommand = { quickCommand = it },
                    onPreviousCommand = {},
                    onNextCommand = {},
                    onCopyOutput = {},
                    onClearOutput = {},
                    onDismissError = {},
                )
            }
        }

        composeRule.onNodeWithText("Alpine Shell Ready").assertIsDisplayed()
        composeRule.onNodeWithText("uname -a").performClick()
        assertEquals("uname -a", quickCommand)
    }
}
