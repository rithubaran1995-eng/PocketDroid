package com.example.pocketdroid

import com.example.pocketdroid.data.BackupSchedule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SupervisorDependencyTest {

    private class FakeModule(
        override val id: String,
        override val displayName: String,
        override val port: Int = 5678,
        override val dependsOn: List<String> = emptyList(),
        override val category: ModuleCategory = ModuleCategory.APP,
        override val attachedToModuleId: String? = null,
        var installed: Boolean = true,
        var healthy: Boolean = false,
    ) : Module {
        override fun isInstalled(): Boolean = installed
        override fun isHealthy(): Boolean = healthy
    }

    @Test
    fun dependentModuleWaitsUntilPrerequisiteIsHealthy() {
        val n8n = FakeModule(id = "n8n", displayName = "n8n", healthy = false)
        val tunnel = FakeModule(id = "ssh_tunnel", displayName = "SSH Tunnel", dependsOn = listOf("n8n"))
        val modules = mapOf(n8n.id to n8n, tunnel.id to tunnel)

        val missingBefore = SupervisorService.unresolvedDependencies(tunnel, modules::get)
        assertEquals(listOf("n8n"), missingBefore.map { it.id })
        assertEquals("Waiting for n8n…", SupervisorService.waitingDetailFor(missingBefore))

        // Once prerequisite becomes healthy, dependency gate clears.
        n8n.healthy = true
        val missingAfter = SupervisorService.unresolvedDependencies(tunnel, modules::get)
        assertTrue(missingAfter.isEmpty())
        assertNull(SupervisorService.waitingDetailFor(missingAfter))
    }

    @Test
    fun moduleWithoutDependenciesStartsImmediately() {
        val standalone = FakeModule(id = "ssh_tunnel", displayName = "SSH Tunnel", dependsOn = emptyList())
        val missing = SupervisorService.unresolvedDependencies(standalone) { null }
        assertTrue(missing.isEmpty())
        assertNull(SupervisorService.waitingDetailFor(missing))
    }

    @Test
    fun backupScheduleParsesFallbackSafely() {
        assertEquals(BackupSchedule.OFF, BackupSchedule.fromStorageValue(null))
        assertEquals(BackupSchedule.OFF, BackupSchedule.fromStorageValue("unknown"))
        assertEquals(BackupSchedule.DAILY, BackupSchedule.fromStorageValue("daily"))
        assertEquals(BackupSchedule.WEEKLY, BackupSchedule.fromStorageValue("WEEKLY"))
    }

    @Test
    fun shouldReconcileModuleLimitsToToggledModuleWhenSpecified() {
        assertTrue(SupervisorService.shouldReconcileModule("n8n", onlyModuleId = null))
        assertTrue(SupervisorService.shouldReconcileModule("cloudflared", onlyModuleId = null))
        assertTrue(SupervisorService.shouldReconcileModule("cloudflared", onlyModuleId = "cloudflared"))
        assertFalse(SupervisorService.shouldReconcileModule("n8n", onlyModuleId = "cloudflared"))
    }

    @Test
    fun shouldTreatStoppedAsCrashSkipsDeferredNeverStartedAndBackoffModules() {
        // Deferred dependsOn module becomes eligible without ever having started -> clean immediate start (no failure 1/5).
        assertFalse(SupervisorService.shouldTreatStoppedAsCrash(wasStarted = false, waitingForRestart = false))
        // Previously started module exited unexpectedly -> count failure & schedule backoff.
        assertTrue(SupervisorService.shouldTreatStoppedAsCrash(wasStarted = true, waitingForRestart = false))
        // Module already waiting inside backoff delay -> do not double-count failure.
        assertFalse(SupervisorService.shouldTreatStoppedAsCrash(wasStarted = true, waitingForRestart = true))
        assertFalse(SupervisorService.shouldTreatStoppedAsCrash(wasStarted = false, waitingForRestart = true))
    }

    @Test
    fun resolveCompanionModuleIdsReturnsInstalledAttachedToolsEvenWhenDisabled() {
        val n8n = FakeModule(
            id = "n8n",
            displayName = "n8n",
            category = ModuleCategory.APP,
            attachedToModuleId = "n8n", // self-reference must be ignored
        )
        val searxng = FakeModule(
            id = "searxng",
            displayName = "SearXNG Search",
            category = ModuleCategory.N8N_TOOL,
            attachedToModuleId = "n8n",
            installed = true,
        )
        val uninstalledTool = FakeModule(
            id = "future_tool",
            displayName = "Future Tool",
            category = ModuleCategory.N8N_TOOL,
            attachedToModuleId = "n8n",
            installed = false,
        )
        val tunnel = FakeModule(
            id = "ssh_tunnel",
            displayName = "SSH Tunnel",
            category = ModuleCategory.NETWORKING,
            attachedToModuleId = null,
            installed = true,
        )
        val all = listOf(n8n, searxng, uninstalledTool, tunnel)

        val companions = SupervisorService.resolveCompanionModuleIds(
            parentId = "n8n",
            modules = all,
            installedCheck = Module::isInstalled,
            enabledCheck = { false },
        )
        assertEquals(listOf("searxng"), companions)

        val toolCompanions = SupervisorService.resolveCompanionModuleIds(
            parentId = "searxng",
            modules = all,
            installedCheck = Module::isInstalled,
            enabledCheck = { true },
        )
        assertTrue(toolCompanions.isEmpty())
    }
}
