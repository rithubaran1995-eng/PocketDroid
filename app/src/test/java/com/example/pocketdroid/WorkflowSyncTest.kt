package com.example.pocketdroid

import com.example.pocketdroid.data.FilesRepository
import com.example.pocketdroid.runtime.RootfsEntry
import com.example.pocketdroid.ui.viewmodel.FilesUiState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class WorkflowSyncTest {

    @Test
    fun isWorkflowsDirectoryMatchesCanonicalAndLegacyPathsOnly() {
        assertTrue(FilesRepository.isWorkflowsDirectory("/Workflows"))
        assertTrue(FilesRepository.isWorkflowsDirectory("/Workflows/"))
        assertTrue(FilesRepository.isWorkflowsDirectory("/root/.n8n-files"))
        assertTrue(FilesRepository.isWorkflowsDirectory("/root/.n8n-files/"))
        assertFalse(FilesRepository.isWorkflowsDirectory("/Workflows/subfolder"))
        assertFalse(FilesRepository.isWorkflowsDirectory("/Logs"))
        assertFalse(FilesRepository.isWorkflowsDirectory("/pocketdroid/data/n8n"))
    }

    @Test
    fun isWorkflowJsonEntryValidatesDirectoryTypeAndFilename() {
        val validJson = RootfsEntry("weather.json", "/Workflows/weather.json", false, false, null, 100, 0)
        val hiddenJson = RootfsEntry(".secret.json", "/Workflows/.secret.json", false, false, null, 100, 0)
        val csvFile = RootfsEntry("data.csv", "/Workflows/data.csv", false, false, null, 100, 0)
        val folder = RootfsEntry("sub.json", "/Workflows/sub.json", true, false, null, 0, 0)
        val symlink = RootfsEntry("link.json", "/Workflows/link.json", false, true, "/etc/passwd", 0, 0)

        assertTrue(FilesRepository.isWorkflowJsonEntry("/Workflows", validJson))
        assertTrue(FilesRepository.isWorkflowJsonEntry("/root/.n8n-files", validJson))
        assertFalse(FilesRepository.isWorkflowJsonEntry("/Logs", validJson))
        assertFalse(FilesRepository.isWorkflowJsonEntry("/Workflows", hiddenJson))
        assertFalse(FilesRepository.isWorkflowJsonEntry("/Workflows", csvFile))
        assertFalse(FilesRepository.isWorkflowJsonEntry("/Workflows", folder))
        assertFalse(FilesRepository.isWorkflowJsonEntry("/Workflows", symlink))
    }

    @Test
    fun buildExportAllWorkflowsFileNameUsesExpectedPattern() {
        val now = Date(1767225600000L)
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(now)
        val name = FilesRepository.buildExportAllWorkflowsFileName(now)
        assertEquals("workflows-$stamp.json", name)
        assertEquals(name, N8nModule.sanitizeWorkflowExportFileName(name))
    }

    @Test
    fun workflowCliEnvSetsXdgUserFolderAndRestrictPath() {
        val env = N8nModule.buildWorkflowCliEnv()
        assertEquals(N8nModule.N8N_USER_FOLDER, env["N8N_USER_FOLDER"])
        assertEquals(N8nModule.N8N_FILES_DIR, env["N8N_RESTRICT_FILE_ACCESS_TO"])
        assertEquals("false", env["N8N_DIAGNOSTICS_ENABLED"])
        assertEquals("false", env["N8N_METRICS"])
        assertTrue(env["NODE_OPTIONS"].orEmpty().contains("--max-old-space-size=512"))
    }

    @Test
    fun filesUiStateDisablesWorkflowActionsWhenBusyOrNotReadyOrN8nMissing() {
        val ready = FilesUiState(
            isRootfsReady = true,
            isN8nInstalled = true,
            currentPath = "/Workflows",
        )
        assertTrue(ready.isWorkflowsView)
        assertTrue(ready.canRunWorkflowActions)

        val legacyReady = ready.copy(currentPath = "/root/.n8n-files")
        assertTrue(legacyReady.isWorkflowsView)
        assertTrue(legacyReady.canRunWorkflowActions)

        assertFalse(ready.copy(currentPath = "/Logs").isWorkflowsView)
        assertFalse(ready.copy(isRootfsReady = false).canRunWorkflowActions)
        assertFalse(ready.copy(isN8nInstalled = false).canRunWorkflowActions)
        assertFalse(ready.copy(isRunningWorkflowAction = true).canRunWorkflowActions)
        assertFalse(ready.copy(isBackingUp = true).canRunWorkflowActions)
        assertFalse(ready.copy(isRestoring = true).canRunWorkflowActions)
    }

    @Test
    fun commandExecutionGuardsRejectMissingRootfsMissingN8nBadNamesAndNonZeroExit() = runBlocking {
        var called = false

        val exportNoRootfs = FilesRepository.runExportAllWorkflows(
            fileName = "out.json",
            isRootfsReady = false,
            isN8nInstalled = true,
            runner = { _, _ -> called = true; 0 },
        )
        val importNoRootfs = FilesRepository.runImportWorkflowFromFile(
            fileName = "in.json",
            isRootfsReady = false,
            isN8nInstalled = true,
            runner = { _, _ -> called = true; 0 },
        )
        assertTrue(exportNoRootfs.isFailure)
        assertTrue(importNoRootfs.isFailure)
        assertFalse(called)

        val exportNoN8n = FilesRepository.runExportAllWorkflows(
            fileName = "out.json",
            isRootfsReady = true,
            isN8nInstalled = false,
            runner = { _, _ -> called = true; 0 },
        )
        val importNoN8n = FilesRepository.runImportWorkflowFromFile(
            fileName = "in.json",
            isRootfsReady = true,
            isN8nInstalled = false,
            runner = { _, _ -> called = true; 0 },
        )
        assertTrue(exportNoN8n.isFailure)
        assertTrue(importNoN8n.isFailure)
        assertFalse(called)

        val exportBadName = FilesRepository.runExportAllWorkflows(
            fileName = "../escape.json",
            isRootfsReady = true,
            isN8nInstalled = true,
            runner = { _, _ -> called = true; 0 },
        )
        val importHidden = FilesRepository.runImportWorkflowFromFile(
            fileName = ".hidden.json",
            isRootfsReady = true,
            isN8nInstalled = true,
            runner = { _, _ -> called = true; 0 },
        )
        assertTrue(exportBadName.isFailure)
        assertTrue(importHidden.isFailure)
        assertFalse(called)

        val exportFail = FilesRepository.runExportAllWorkflows(
            fileName = "out.json",
            isRootfsReady = true,
            isN8nInstalled = true,
            runner = { _, _ -> 2 },
        )
        assertTrue(exportFail.isFailure)
        assertTrue(exportFail.exceptionOrNull()?.message.orEmpty().contains("exit 2"))

        var capturedCmd = ""
        var capturedEnv: Map<String, String> = emptyMap()
        val okExport = FilesRepository.runExportAllWorkflows(
            fileName = "all-20270101.json",
            isRootfsReady = true,
            isN8nInstalled = true,
            runner = { cmd, env ->
                capturedCmd = cmd
                capturedEnv = env
                0
            },
        )
        assertEquals("all-20270101.json", okExport.getOrThrow())
        assertTrue(capturedCmd.contains("n8n export:workflow --all --output=/Workflows/all-20270101.json"))
        assertEquals(N8nModule.N8N_USER_FOLDER, capturedEnv["N8N_USER_FOLDER"])

        val okImport = FilesRepository.runImportWorkflowFromFile(
            fileName = "weather.json",
            isRootfsReady = true,
            isN8nInstalled = true,
            runner = { cmd, env ->
                capturedCmd = cmd
                capturedEnv = env
                0
            },
        )
        assertEquals("weather.json", okImport.getOrThrow())
        assertTrue(capturedCmd.contains("n8n import:workflow --input=/Workflows/weather.json"))
        assertEquals(N8nModule.N8N_FILES_DIR, capturedEnv["N8N_RESTRICT_FILE_ACCESS_TO"])
    }
}
