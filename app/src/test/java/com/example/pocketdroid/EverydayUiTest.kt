package com.example.pocketdroid

import android.content.SharedPreferences
import com.example.pocketdroid.data.BackupBundle
import com.example.pocketdroid.data.BackupManifest
import com.example.pocketdroid.data.BackupOperations
import com.example.pocketdroid.data.ModuleInfo
import com.example.pocketdroid.runtime.RootfsEntry
import com.example.pocketdroid.ui.model.EverydayPresentation
import com.example.pocketdroid.ui.navigation.visibleDestinations
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EverydayUiTest {

    @Test
    fun developerModePreferenceDefaultsFalseAndPersists() {
        val fakePrefs = InMemorySharedPreferences()
        val appPrefs = AppPreferences(fakePrefs)

        assertFalse(appPrefs.developerMode)

        appPrefs.developerMode = true
        assertTrue(appPrefs.developerMode)
        // Verify a new AppPreferences instance reading the same store sees persisted value.
        assertTrue(AppPreferences(fakePrefs).developerMode)

        appPrefs.developerMode = false
        assertFalse(AppPreferences(fakePrefs).developerMode)
    }

    @Test
    fun backupOperationsRoundTripsDeveloperModeAndStaysBackwardCompatible() {
        val manifest = BackupManifest(
            createdAtIso = "2026-12-24T12:00:00Z",
            appVersionName = "1.0.3",
            operations = BackupOperations(
                startOnBoot = true,
                developerMode = true,
            ),
        )
        val encoded = BackupBundle.encodeManifest(manifest)
        val decoded = BackupBundle.decodeManifest(encoded)
        assertTrue(decoded.operations?.developerMode == true)
        assertTrue(BackupBundle.formatOperationsSummary(decoded.operations!!).contains("Dev mode ON"))

        // Older backups without "developerMode" key default cleanly to false.
        val legacyJson = """
            {
              "formatVersion": 1,
              "createdAtIso": "2026-12-23T12:00:00Z",
              "appVersionName": "1.0.2",
              "includesN8nData": true,
              "operations": {
                "startOnBoot": false,
                "onlyWhileCharging": false,
                "nodeMaxOldSpaceMb": 1024,
                "allowLanAccess": true,
                "webhookBaseUrl": ""
              }
            }
        """.trimIndent()
        val legacyDecoded = BackupBundle.decodeManifest(legacyJson)
        assertFalse(legacyDecoded.operations?.developerMode ?: true)
    }

    @Test
    fun visibleDestinationsSwitchBetweenEverydayFourAndDeveloperSix() {
        val everyday = visibleDestinations(developerMode = false)
        assertEquals(listOf("Home", "Apps", "Files", "Settings"), everyday.map { it.label })

        val dev = visibleDestinations(developerMode = true)
        assertEquals(listOf("Home", "Apps", "Files", "CLI", "Logs", "Settings"), dev.map { it.label })
    }

    @Test
    fun friendlyFileTypeMapsCommonExtensionsAndSpecialEntries() {
        assertEquals("Folder", EverydayPresentation.friendlyFileType("reports", isDirectory = true, isSymlink = false))
        assertEquals("Shortcut", EverydayPresentation.friendlyFileType("latest", isDirectory = false, isSymlink = true))
        assertEquals("CSV Spreadsheet", EverydayPresentation.friendlyFileType("news.csv", isDirectory = false, isSymlink = false))
        assertEquals("JSON Data", EverydayPresentation.friendlyFileType("config.JSON", isDirectory = false, isSymlink = false))
        assertEquals("Text Document", EverydayPresentation.friendlyFileType("notes.txt", isDirectory = false, isSymlink = false))
        assertEquals("Text Document", EverydayPresentation.friendlyFileType("README.md", isDirectory = false, isSymlink = false))
        assertEquals("Script", EverydayPresentation.friendlyFileType("n8n-ctl.sh", isDirectory = false, isSymlink = false))
        assertEquals("Database", EverydayPresentation.friendlyFileType("database.sqlite", isDirectory = false, isSymlink = false))
        assertEquals("n8n App Backup", EverydayPresentation.friendlyFileType("n8n-backup-20261225-120000.tar.gz", isDirectory = false, isSymlink = false))
        assertEquals("n8n App Backup", EverydayPresentation.friendlyFileType("pocketdroid-backup-20261220-120000.tar.gz", isDirectory = false, isSymlink = false))
        assertEquals("Backup Archive", EverydayPresentation.friendlyFileType("backup.tar.gz", isDirectory = false, isSymlink = false))
        assertEquals("File", EverydayPresentation.friendlyFileType("LICENSE", isDirectory = false, isSymlink = false))
    }

    @Test
    fun buildBreadcrumbsProducesFriendlyEverydayAndRawDeveloperSegments() {
        val workflow = EverydayPresentation.buildBreadcrumbs("/root/.n8n-files", developerMode = false)
        assertEquals(listOf("This Server", "Workflows"), workflow.map { it.label })
        assertEquals("/root/.n8n-files", workflow.last().alpinePath)

        val xdgWorkflow = EverydayPresentation.buildBreadcrumbs("/Workflows/archive/2026", developerMode = false)
        assertEquals(listOf("This Server", "Workflows", "archive", "2026"), xdgWorkflow.map { it.label })
        assertEquals("/Workflows/archive", xdgWorkflow[2].alpinePath)

        val appData = EverydayPresentation.buildBreadcrumbs("/root/.n8n", developerMode = false)
        assertEquals(listOf("This Server", "System Internals"), appData.map { it.label })

        val xdgAppData = EverydayPresentation.buildBreadcrumbs(EverydayPresentation.APP_DATA_PATH, developerMode = false)
        assertEquals(listOf("This Server", "System Internals"), xdgAppData.map { it.label })

        val backups = EverydayPresentation.buildBreadcrumbs(
            EverydayPresentation.BACKUPS_VIRTUAL_PATH,
            developerMode = false,
        )
        assertEquals(listOf("Phone Storage", "Backups"), backups.map { it.label })
        assertEquals("@backups", EverydayPresentation.BACKUPS_VIRTUAL_PATH)

        val backupsDev = EverydayPresentation.buildBreadcrumbs(
            EverydayPresentation.BACKUPS_VIRTUAL_PATH,
            developerMode = true,
        )
        assertEquals(listOf("Phone Storage", "Backups"), backupsDev.map { it.label })

        val myFolder = EverydayPresentation.buildBreadcrumbs("/root", developerMode = false)
        assertEquals(listOf("This Server", "My Folder"), myFolder.map { it.label })

        val devRaw = EverydayPresentation.buildBreadcrumbs("/etc/ssl", developerMode = true)
        assertEquals(listOf("/", "etc", "ssl"), devRaw.map { it.label })
        assertEquals("/etc/ssl", devRaw.last().alpinePath)
    }

    @Test
    fun quickAccessFilteringHidesSystemPathsInEverydayModeUnlessToggled() {
        val everyday = EverydayPresentation.quickAccessItems(developerMode = false, showSystemAndHidden = false)
        assertEquals(
            listOf("Workflows", "Logs", "Configs", "Backups"),
            everyday.map { it.label },
        )
        assertTrue(everyday.none { it.alpinePath in listOf("/etc", "/tmp", "/") })

        val withHidden = EverydayPresentation.quickAccessItems(developerMode = false, showSystemAndHidden = true)
        assertEquals(9, withHidden.size)

        val devHiddenOff = EverydayPresentation.quickAccessItems(developerMode = true, showSystemAndHidden = false)
        assertEquals(listOf("Workflows", "Logs", "Configs", "Backups"), devHiddenOff.map { it.label })
    }

    @Test
    fun filterEntriesByNameMatchesCaseInsensitively() {
        val entries = listOf(
            RootfsEntry("tech_news_log.csv", "/root/.n8n-files/tech_news_log.csv", false, false, null, 100, 0),
            RootfsEntry("config.json", "/root/.n8n-files/config.json", false, false, null, 50, 0),
            RootfsEntry("Notes", "/root/.n8n-files/Notes", true, false, null, 0, 0),
        )
        assertEquals(3, EverydayPresentation.filterEntriesByName(entries, "  ").size)
        assertEquals(listOf("tech_news_log.csv"), EverydayPresentation.filterEntriesByName(entries, "NEWS").map { it.name })
        assertTrue(EverydayPresentation.filterEntriesByName(entries, "missing").isEmpty())
    }

    @Test
    fun describeModuleAndSummarizeActivityProduceFriendlyCopy() {
        val n8n = EverydayPresentation.describeModule(
            ModuleInfo("n8n", "n8n", 5678, true, ModuleStatus.RUNNING, true),
            developerMode = false,
        )
        assertEquals("n8n Automation", n8n.title)
        assertEquals("Running", n8n.statusLabel)

        val ssh = EverydayPresentation.describeModule(
            ModuleInfo(SshTunnelModule.MODULE_ID, "SSH Tunnel", 5678, false, ModuleStatus.FAILED, true),
            developerMode = false,
        )
        assertEquals("Instant Web Link", ssh.title)
        assertEquals("Needs Attention", ssh.statusLabel)

        val cf = EverydayPresentation.describeModule(
            ModuleInfo(CloudflareTunnelModule.MODULE_ID, "Cloudflare Tunnel", 5678, false, ModuleStatus.STOPPED, false),
            developerMode = false,
        )
        assertEquals("Cloudflare Link", cf.title)
        assertEquals("Ready", cf.statusLabel)

        val activity = EverydayPresentation.summarizeActivity(
            listOf(
                LogStore.LogEntry(1L, "n8n", LogStore.Level.INFO, "Scheduler pass tick"),
                LogStore.LogEntry(2L, "SupervisorService", LogStore.Level.INFO, "Module n8n passed health check and is now Running"),
                LogStore.LogEntry(3L, "Backup", LogStore.Level.INFO, "Exported backup (196 entries) to file.tar.gz"),
            )
        )
        assertEquals(2, activity.size)
        assertEquals("Backup saved", activity[0].title)
        assertEquals("n8n Automation is running", activity[1].title)
    }

    @Test
    fun sortModulesOrdersRunningThenStartingThenInstalledThenNotInstalled() {
        val input = listOf(
            ModuleInfo("ssh_tunnel", "SSH Tunnel", 5678, false, ModuleStatus.NOT_INSTALLED, isInstalled = false),
            ModuleInfo("tailscale", "Tailscale", 5678, false, ModuleStatus.STOPPED, isInstalled = true),
            ModuleInfo("cloudflared", "Cloudflare Tunnel", 5678, false, ModuleStatus.STARTING, isInstalled = true),
            ModuleInfo("n8n", "n8n", 5678, true, ModuleStatus.RUNNING, isInstalled = true),
        )
        val sorted = com.example.pocketdroid.data.ModulesRepository.sortModules(input)
        assertEquals(
            listOf("n8n", "cloudflared", "tailscale", "ssh_tunnel"),
            sorted.map { it.id },
        )
    }

    @Test
    fun moduleCategoriesAndAttachmentsMatchExpectedGroups() {
        val n8n = N8nModule()
        assertEquals(ModuleCategory.APP, n8n.category)
        assertEquals(null, n8n.attachedToModuleId)

        val searxng = SearxngModule()
        assertEquals(ModuleCategory.N8N_TOOL, searxng.category)
        assertEquals(N8nModule.MODULE_ID, searxng.attachedToModuleId)

        assertEquals(ModuleCategory.NETWORKING, SshTunnelModule().category)
        assertEquals(ModuleCategory.NETWORKING, CloudflareTunnelModule().category)
        assertEquals(ModuleCategory.NETWORKING, TailscaleModule().category)
    }

    @Test
    fun groupModulesByCategoryOrdersSectionsAndSkipsEmptyGroups() {
        val modules = listOf(
            ModuleInfo(
                id = TailscaleModule.MODULE_ID,
                displayName = "Tailscale",
                port = 5678,
                enabled = false,
                status = ModuleStatus.STOPPED,
                category = ModuleCategory.NETWORKING,
            ),
            ModuleInfo(
                id = SearxngModule.MODULE_ID,
                displayName = "SearXNG Search",
                port = 8888,
                enabled = false,
                status = ModuleStatus.RUNNING,
                category = ModuleCategory.N8N_TOOL,
                attachedToModuleId = N8nModule.MODULE_ID,
            ),
            ModuleInfo(
                id = N8nModule.MODULE_ID,
                displayName = "n8n",
                port = 5678,
                enabled = true,
                status = ModuleStatus.RUNNING,
                category = ModuleCategory.APP,
            ),
            ModuleInfo(
                id = SshTunnelModule.MODULE_ID,
                displayName = "SSH Tunnel",
                port = 5678,
                enabled = false,
                status = ModuleStatus.NOT_INSTALLED,
                category = ModuleCategory.NETWORKING,
            ),
        )

        val sections = EverydayPresentation.groupModulesByCategory(modules)
        assertEquals(
            listOf(ModuleCategory.APP, ModuleCategory.N8N_TOOL, ModuleCategory.NETWORKING),
            sections.map { it.category },
        )
        assertEquals(listOf("Apps", "n8n Tools", "Networking"), sections.map { it.title })
        assertEquals(
            listOf(null, "Starts and stops automatically with n8n", "Public links and private remote access"),
            sections.map { it.subtitle },
        )
        assertEquals(listOf(TailscaleModule.MODULE_ID, SshTunnelModule.MODULE_ID), sections[2].modules.map { it.id })

        // Empty categories are omitted cleanly.
        val appOnly = EverydayPresentation.groupModulesByCategory(modules.filter { it.category == ModuleCategory.APP })
        assertEquals(listOf(ModuleCategory.APP), appOnly.map { it.category })
    }

    @Test
    fun isWebhookUrlActiveMatchesWithNormalizedTrailingSlash() {
        assertTrue(
            com.example.pocketdroid.ui.viewmodel.ModulesViewModel.isWebhookUrlActive(
                candidateUrl = "https://demo.trycloudflare.com",
                savedWebhookUrl = "https://demo.trycloudflare.com/",
            ),
        )
        assertTrue(
            com.example.pocketdroid.ui.viewmodel.ModulesViewModel.isWebhookUrlActive(
                candidateUrl = " https://demo.trycloudflare.com/ ",
                savedWebhookUrl = "https://demo.trycloudflare.com",
            ),
        )
        assertFalse(
            com.example.pocketdroid.ui.viewmodel.ModulesViewModel.isWebhookUrlActive(
                candidateUrl = "https://other.trycloudflare.com",
                savedWebhookUrl = "https://demo.trycloudflare.com",
            ),
        )
        assertFalse(
            com.example.pocketdroid.ui.viewmodel.ModulesViewModel.isWebhookUrlActive(
                candidateUrl = "",
                savedWebhookUrl = "",
            ),
        )
    }

    @Test
    fun n8nConcurrencyLimitPreferenceDefaultsPersistsAndClamps() {
        val fakePrefs = InMemorySharedPreferences()
        val appPrefs = AppPreferences(fakePrefs)
        assertEquals(AppPreferences.AUTO_VALUE, appPrefs.n8nConcurrencyLimit)

        appPrefs.n8nConcurrencyLimit = 6
        assertEquals(6, AppPreferences(fakePrefs).n8nConcurrencyLimit)

        appPrefs.n8nConcurrencyLimit = -1
        assertEquals(1, appPrefs.n8nConcurrencyLimit)

        appPrefs.n8nConcurrencyLimit = 99
        assertEquals(10, appPrefs.n8nConcurrencyLimit)

        appPrefs.n8nConcurrencyLimit = AppPreferences.AUTO_VALUE
        assertEquals(AppPreferences.AUTO_VALUE, AppPreferences(fakePrefs).n8nConcurrencyLimit)
    }

    @Test
    fun nodeMaxOldSpaceMbPreferenceDefaultsToAutoAndPreservesManualOverride() {
        val fakePrefs = InMemorySharedPreferences()
        val appPrefs = AppPreferences(fakePrefs)
        assertEquals(AppPreferences.AUTO_VALUE, appPrefs.nodeMaxOldSpaceMb)

        appPrefs.nodeMaxOldSpaceMb = 2048
        assertEquals(2048, AppPreferences(fakePrefs).nodeMaxOldSpaceMb)

        appPrefs.nodeMaxOldSpaceMb = 64
        assertEquals(256, appPrefs.nodeMaxOldSpaceMb)

        appPrefs.nodeMaxOldSpaceMb = 8192
        assertEquals(4096, appPrefs.nodeMaxOldSpaceMb)

        appPrefs.nodeMaxOldSpaceMb = AppPreferences.AUTO_VALUE
        assertEquals(AppPreferences.AUTO_VALUE, AppPreferences(fakePrefs).nodeMaxOldSpaceMb)

        val autoOps = BackupOperations(nodeMaxOldSpaceMb = AppPreferences.AUTO_VALUE)
        assertTrue(BackupBundle.formatOperationsSummary(autoOps).contains("Heap Auto"))
    }

    @Test
    fun n8nExecutionTimeoutSecPreferenceDefaultsPersistsAndClamps() {
        val fakePrefs = InMemorySharedPreferences()
        val appPrefs = AppPreferences(fakePrefs)
        assertEquals(N8nModule.DEFAULT_EXECUTION_TIMEOUT_SEC, appPrefs.n8nExecutionTimeoutSec)

        appPrefs.n8nExecutionTimeoutSec = 600
        assertEquals(600, AppPreferences(fakePrefs).n8nExecutionTimeoutSec)

        appPrefs.n8nExecutionTimeoutSec = 0
        assertEquals(0, AppPreferences(fakePrefs).n8nExecutionTimeoutSec)

        appPrefs.n8nExecutionTimeoutSec = -30
        assertEquals(0, AppPreferences(fakePrefs).n8nExecutionTimeoutSec)
    }

    @Test
    fun formatFreedBytesFormatsBytesKbAndMb() {
        assertEquals("0 B", com.example.pocketdroid.ui.viewmodel.SettingsViewModel.formatFreedBytes(0L))
        assertEquals("512 B", com.example.pocketdroid.ui.viewmodel.SettingsViewModel.formatFreedBytes(512L))
        assertEquals("12 KB", com.example.pocketdroid.ui.viewmodel.SettingsViewModel.formatFreedBytes(12L * 1024L))
        assertEquals("1.5 MB", com.example.pocketdroid.ui.viewmodel.SettingsViewModel.formatFreedBytes(1536L * 1024L))
    }
}

internal class InMemorySharedPreferences : SharedPreferences {
        private val data = mutableMapOf<String, Any?>()

        override fun getAll(): MutableMap<String, *> = data.toMutableMap()
        override fun getString(key: String?, defValue: String?): String? = data[key] as? String ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (data[key] as? Set<String>)?.toMutableSet() ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = data[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = data[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = data[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = data[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = data.containsKey(key)
        override fun edit(): SharedPreferences.Editor = InMemoryEditor(data)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}

        private class InMemoryEditor(
            private val target: MutableMap<String, Any?>,
        ) : SharedPreferences.Editor {
            private val pending = mutableMapOf<String, Any?>()
            private var clearAll = false

            override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) pending[key] = values }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
            override fun remove(key: String?) = apply { if (key != null) pending[key] = REMOVED }
            override fun clear() = apply { clearAll = true }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                if (clearAll) {
                    target.clear()
                    clearAll = false
                }
                pending.forEach { (k, v) ->
                    if (v === REMOVED) target.remove(k) else target[k] = v
                }
                pending.clear()
            }
        }

        private companion object {
            val REMOVED = Any()
        }
    }
