package com.example.pocketdroid.ui.model

import com.example.pocketdroid.CloudflareTunnelModule
import com.example.pocketdroid.LogStore
import com.example.pocketdroid.ModuleCategory
import com.example.pocketdroid.ModuleStatus
import com.example.pocketdroid.N8nModule
import com.example.pocketdroid.SearxngModule
import com.example.pocketdroid.SshTunnelModule
import com.example.pocketdroid.TailscaleModule
import com.example.pocketdroid.data.BackupBundle
import com.example.pocketdroid.data.ModuleInfo
import com.example.pocketdroid.runtime.RootfsEntry
import com.example.pocketdroid.ui.components.BadgeTone

data class FriendlyModulePresentation(
    val title: String,
    val description: String,
    val statusLabel: String,
    val badgeTone: BadgeTone,
    val detailLabel: String?,
)

data class ModuleSection(
    val category: ModuleCategory,
    val title: String,
    val subtitle: String?,
    val modules: List<ModuleInfo>,
)

data class QuickAccessItem(
    val label: String,
    val alpinePath: String,
    val isSystem: Boolean = false,
)

data class BreadcrumbSegment(
    val label: String,
    val alpinePath: String,
)

data class ActivityItem(
    val id: String,
    val timestampMs: Long,
    val title: String,
    val detail: String,
    val isWarning: Boolean = false,
)

object EverydayPresentation {

    const val WORKFLOW_FILES_PATH = com.example.pocketdroid.runtime.XdgLayout.WORKFLOWS_GUEST_DIR
    const val LOGS_PATH = com.example.pocketdroid.runtime.XdgLayout.LOGS_GUEST_DIR
    const val CONFIGS_PATH = com.example.pocketdroid.runtime.XdgLayout.CONFIGS_GUEST_DIR
    const val APP_DATA_PATH = com.example.pocketdroid.runtime.XdgLayout.N8N_DATA_GUEST_DIR
    const val LEGACY_WORKFLOW_FILES_PATH = "/root/.n8n-files"
    const val LEGACY_APP_DATA_PATH = "/root/.n8n"
    const val MY_FOLDER_PATH = "/root"
    const val BACKUPS_VIRTUAL_PATH = "@backups"

    val ALL_QUICK_ACCESS: List<QuickAccessItem> = listOf(
        QuickAccessItem(label = "Workflows", alpinePath = WORKFLOW_FILES_PATH, isSystem = false),
        QuickAccessItem(label = "Logs", alpinePath = LOGS_PATH, isSystem = false),
        QuickAccessItem(label = "Configs", alpinePath = CONFIGS_PATH, isSystem = false),
        QuickAccessItem(label = "Backups", alpinePath = BACKUPS_VIRTUAL_PATH, isSystem = false),
        QuickAccessItem(label = "System Internals", alpinePath = APP_DATA_PATH, isSystem = true),
        QuickAccessItem(label = "My Folder", alpinePath = MY_FOLDER_PATH, isSystem = true),
        QuickAccessItem(label = "System Config", alpinePath = "/etc", isSystem = true),
        QuickAccessItem(label = "Temporary", alpinePath = "/tmp", isSystem = true),
        QuickAccessItem(label = "All Files", alpinePath = "/", isSystem = true),
    )

    fun friendlyStatusLabel(status: ModuleStatus): String = when (status) {
        ModuleStatus.NOT_INSTALLED -> "Not Installed"
        ModuleStatus.INSTALLING -> "Installing…"
        ModuleStatus.STOPPED -> "Ready"
        ModuleStatus.STARTING -> "Starting…"
        ModuleStatus.RUNNING -> "Running"
        ModuleStatus.FAILED, ModuleStatus.ERROR -> "Needs Attention"
    }

    fun statusBadgeTone(status: ModuleStatus): BadgeTone = when (status) {
        ModuleStatus.RUNNING -> BadgeTone.PRIMARY
        ModuleStatus.STARTING, ModuleStatus.INSTALLING -> BadgeTone.TERTIARY
        ModuleStatus.FAILED, ModuleStatus.ERROR -> BadgeTone.ERROR
        ModuleStatus.STOPPED, ModuleStatus.NOT_INSTALLED -> BadgeTone.NEUTRAL
    }

    fun friendlyAppTitle(moduleId: String, fallbackName: String): String = when (moduleId) {
        N8nModule.MODULE_ID -> "n8n Automation"
        SshTunnelModule.MODULE_ID -> "Instant Web Link"
        CloudflareTunnelModule.MODULE_ID -> "Cloudflare Link"
        TailscaleModule.MODULE_ID -> "Private Access (Tailscale)"
        SearxngModule.MODULE_ID -> "Private Web Search (SearXNG)"
        else -> fallbackName
    }

    fun friendlyAppDescription(moduleId: String): String = when (moduleId) {
        N8nModule.MODULE_ID -> "Run automated workflows and schedules"
        SshTunnelModule.MODULE_ID -> "Access your server securely from anywhere"
        CloudflareTunnelModule.MODULE_ID -> "Connect your own custom domain"
        TailscaleModule.MODULE_ID -> "Reach your server privately from your own devices without opening ports"
        SearxngModule.MODULE_ID -> "Local search engine for n8n Assistant (http://127.0.0.1:8888)"
        else -> "Additional server app"
    }

    fun describeModule(
        module: ModuleInfo,
        developerMode: Boolean,
    ): FriendlyModulePresentation {
        val title = friendlyAppTitle(module.id, module.displayName)
        val description = friendlyAppDescription(module.id)
        val queueDetail = "Waiting in install queue…"
        val detail = if (developerMode) {
            buildList {
                add("Port ${module.port}")
                when {
                    module.isQueued -> add(queueDetail)
                    !module.waitingReason.isNullOrBlank() -> add(module.waitingReason)
                    !module.statusDetail.isNullOrBlank() -> add(module.statusDetail)
                }
            }.joinToString(" • ")
        } else {
            when {
                module.isQueued -> queueDetail
                !module.waitingReason.isNullOrBlank() -> module.waitingReason
                module.authUrl != null && module.status == ModuleStatus.STARTING -> "Sign in required to connect"
                module.status == ModuleStatus.RUNNING && module.id == TailscaleModule.MODULE_ID ->
                    "Private link ready for your other Tailscale devices"
                module.status == ModuleStatus.RUNNING && module.id == SearxngModule.MODULE_ID ->
                    "Local search ready on this phone (127.0.0.1:8888)"
                module.status == ModuleStatus.RUNNING && module.publicUrl != null -> "Secure link is active"
                module.status == ModuleStatus.RUNNING && module.id == N8nModule.MODULE_ID -> "Ready on this phone and Wi-Fi"
                module.status == ModuleStatus.STARTING -> "Getting ready, this may take a moment"
                module.status == ModuleStatus.FAILED || module.status == ModuleStatus.ERROR -> "Tap Restart to try again"
                else -> null
            }
        }
        val statusLabel = when {
            module.isQueued -> if (module.queuePosition != null) "Queued #${module.queuePosition}" else "Queued"
            !module.waitingReason.isNullOrBlank() && module.status == ModuleStatus.STOPPED -> "Waiting…"
            module.authUrl != null && module.status == ModuleStatus.STARTING -> "Sign in required"
            else -> friendlyStatusLabel(module.status)
        }
        val badgeTone = when {
            module.isQueued -> BadgeTone.TERTIARY
            !module.waitingReason.isNullOrBlank() && module.status == ModuleStatus.STOPPED -> BadgeTone.TERTIARY
            else -> statusBadgeTone(module.status)
        }
        return FriendlyModulePresentation(
            title = title,
            description = description,
            statusLabel = statusLabel,
            badgeTone = badgeTone,
            detailLabel = detail,
        )
    }

    fun groupModulesByCategory(modules: List<ModuleInfo>): List<ModuleSection> {
        val ordered = listOf(
            Triple(ModuleCategory.APP, "Apps", null),
            Triple(ModuleCategory.N8N_TOOL, "n8n Tools", "Starts and stops automatically with n8n"),
            Triple(ModuleCategory.NETWORKING, "Networking", "Public links and private remote access"),
        )
        return ordered.mapNotNull { (category, title, subtitle) ->
            val items = modules.filter { it.category == category }
            if (items.isEmpty()) null else ModuleSection(category, title, subtitle, items)
        }
    }

    fun quickAccessItems(
        developerMode: Boolean,
        showSystemAndHidden: Boolean,
    ): List<QuickAccessItem> {
        return if (showSystemAndHidden) {
            ALL_QUICK_ACCESS
        } else {
            ALL_QUICK_ACCESS.filterNot { it.isSystem }
        }
    }

    fun buildBreadcrumbs(
        alpinePath: String,
        developerMode: Boolean,
    ): List<BreadcrumbSegment> {
        if (alpinePath == BACKUPS_VIRTUAL_PATH) {
            return listOf(
                BreadcrumbSegment("Phone Storage", BACKUPS_VIRTUAL_PATH),
                BreadcrumbSegment("Backups", BACKUPS_VIRTUAL_PATH),
            )
        }
        val normalized = normalizePath(alpinePath)
        if (developerMode) {
            if (normalized == "/") return listOf(BreadcrumbSegment("/", "/"))
            val segments = mutableListOf(BreadcrumbSegment("/", "/"))
            var acc = ""
            normalized.removePrefix("/").split('/').filter { it.isNotEmpty() }.forEach { part ->
                acc += "/$part"
                segments.add(BreadcrumbSegment(part, acc))
            }
            return segments
        }

        val rootCrumb = BreadcrumbSegment("This Server", MY_FOLDER_PATH)
        return when {
            normalized == WORKFLOW_FILES_PATH || normalized.startsWith("$WORKFLOW_FILES_PATH/") -> {
                val list = mutableListOf(
                    rootCrumb,
                    BreadcrumbSegment("Workflows", WORKFLOW_FILES_PATH),
                )
                val tail = normalized.removePrefix(WORKFLOW_FILES_PATH).removePrefix("/")
                appendSubSegments(list, WORKFLOW_FILES_PATH, tail)
                list
            }
            normalized == LOGS_PATH || normalized.startsWith("$LOGS_PATH/") -> {
                val list = mutableListOf(
                    rootCrumb,
                    BreadcrumbSegment("Logs", LOGS_PATH),
                )
                val tail = normalized.removePrefix(LOGS_PATH).removePrefix("/")
                appendSubSegments(list, LOGS_PATH, tail)
                list
            }
            normalized == CONFIGS_PATH || normalized.startsWith("$CONFIGS_PATH/") -> {
                val list = mutableListOf(
                    rootCrumb,
                    BreadcrumbSegment("Configs", CONFIGS_PATH),
                )
                val tail = normalized.removePrefix(CONFIGS_PATH).removePrefix("/")
                appendSubSegments(list, CONFIGS_PATH, tail)
                list
            }
            normalized == LEGACY_WORKFLOW_FILES_PATH || normalized.startsWith("$LEGACY_WORKFLOW_FILES_PATH/") -> {
                val list = mutableListOf(
                    rootCrumb,
                    BreadcrumbSegment("Workflows", LEGACY_WORKFLOW_FILES_PATH),
                )
                val tail = normalized.removePrefix(LEGACY_WORKFLOW_FILES_PATH).removePrefix("/")
                appendSubSegments(list, LEGACY_WORKFLOW_FILES_PATH, tail)
                list
            }
            normalized == APP_DATA_PATH || normalized.startsWith("$APP_DATA_PATH/") -> {
                val list = mutableListOf(
                    rootCrumb,
                    BreadcrumbSegment("System Internals", APP_DATA_PATH),
                )
                val tail = normalized.removePrefix(APP_DATA_PATH).removePrefix("/")
                appendSubSegments(list, APP_DATA_PATH, tail)
                list
            }
            normalized == LEGACY_APP_DATA_PATH || normalized.startsWith("$LEGACY_APP_DATA_PATH/") -> {
                val list = mutableListOf(
                    rootCrumb,
                    BreadcrumbSegment("System Internals", LEGACY_APP_DATA_PATH),
                )
                val tail = normalized.removePrefix(LEGACY_APP_DATA_PATH).removePrefix("/")
                appendSubSegments(list, LEGACY_APP_DATA_PATH, tail)
                list
            }
            normalized == MY_FOLDER_PATH -> listOf(
                rootCrumb,
                BreadcrumbSegment("My Folder", MY_FOLDER_PATH),
            )
            normalized.startsWith("$MY_FOLDER_PATH/") -> {
                val list = mutableListOf(
                    rootCrumb,
                    BreadcrumbSegment("My Folder", MY_FOLDER_PATH),
                )
                val tail = normalized.removePrefix(MY_FOLDER_PATH).removePrefix("/")
                appendSubSegments(list, MY_FOLDER_PATH, tail)
                list
            }
            normalized == "/" -> listOf(BreadcrumbSegment("This Server", "/"))
            else -> {
                val list = mutableListOf(BreadcrumbSegment("This Server", "/"))
                appendSubSegments(list, "", normalized.removePrefix("/"))
                list
            }
        }
    }

    fun friendlyFileType(
        name: String,
        isDirectory: Boolean,
        isSymlink: Boolean,
    ): String {
        if (isSymlink) return "Shortcut"
        if (isDirectory) return "Folder"
        val lower = name.lowercase()
        return when {
            BackupBundle.isBackupFileName(name) -> "n8n App Backup"
            lower.endsWith(".tar.gz") || lower.endsWith(".tgz") -> "Backup Archive"
            lower.endsWith(".csv") -> "CSV Spreadsheet"
            lower.endsWith(".json") -> "JSON Data"
            lower.endsWith(".txt") || lower.endsWith(".md") -> "Text Document"
            lower.endsWith(".sh") -> "Script"
            lower.endsWith(".sqlite") || lower.endsWith(".db") ||
                lower.endsWith(".sqlite-wal") || lower.endsWith(".sqlite-shm") -> "Database"
            lower.endsWith(".log") -> "Log File"
            lower.endsWith(".yml") || lower.endsWith(".yaml") -> "Config File"
            lower.endsWith(".xml") -> "XML Document"
            lower.endsWith(".zip") || lower.endsWith(".gz") -> "Archive"
            lower.endsWith(".png") || lower.endsWith(".jpg") ||
                lower.endsWith(".jpeg") || lower.endsWith(".webp") -> "Image"
            else -> {
                val dot = lower.lastIndexOf('.')
                if (dot > 0 && dot < lower.lastIndex) {
                    "${lower.substring(dot + 1).uppercase()} File"
                } else {
                    "File"
                }
            }
        }
    }

    fun filterEntriesByName(
        entries: List<RootfsEntry>,
        query: String,
    ): List<RootfsEntry> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return entries
        return entries.filter { it.name.contains(trimmed, ignoreCase = true) }
    }

    fun summarizeActivity(
        entries: List<LogStore.LogEntry>,
        maxItems: Int = 20,
    ): List<ActivityItem> {
        val results = mutableListOf<ActivityItem>()
        for (index in entries.indices.reversed()) {
            if (results.size >= maxItems) break
            val entry = entries[index]
            val item = translateLogEntry(entry, index) ?: continue
            if (results.lastOrNull()?.let { it.title == item.title && it.detail == item.detail } == true) {
                continue
            }
            results.add(item)
        }
        return results
    }

    private fun translateLogEntry(entry: LogStore.LogEntry, index: Int): ActivityItem? {
        val msg = entry.message
        val tag = entry.tag
        val id = "${entry.timestampMs}-$index"
        return when {
            tag == "SupervisorService" && msg == "SupervisorService started" ->
                ActivityItem(id, entry.timestampMs, "Server started", "Background service is active.")
            tag == "SupervisorService" && msg == "SupervisorService stopping" ->
                ActivityItem(id, entry.timestampMs, "Server stopped", "Background service shut down.")
            tag == "SupervisorService" && msg.contains("passed health check and is now Running") -> {
                val app = extractAppName(msg)
                ActivityItem(id, entry.timestampMs, "$app is running", "Ready to use.")
            }
            tag == "SupervisorService" && msg.startsWith("Starting module ") -> {
                val moduleId = msg.removePrefix("Starting module ").trim()
                val app = friendlyAppTitle(moduleId, moduleId)
                ActivityItem(id, entry.timestampMs, "Starting $app", "Preparing app in the background.")
            }
            tag == "SupervisorService" && msg.startsWith("Stopping module ") -> {
                val moduleId = msg.removePrefix("Stopping module ").trim()
                val app = friendlyAppTitle(moduleId, moduleId)
                ActivityItem(id, entry.timestampMs, "Stopping $app", "Shutting down cleanly.")
            }
            tag == "SupervisorService" && msg.contains("failed 5 times in a row") ->
                ActivityItem(id, entry.timestampMs, "App needs attention", msg, isWarning = true)
            tag == "SupervisorService" && msg.contains("fatal error") ->
                ActivityItem(id, entry.timestampMs, "Startup stopped", msg, isWarning = true)
            tag == "Backup" && (msg.startsWith("Exported backup") || msg.startsWith("Backed up ")) ->
                ActivityItem(id, entry.timestampMs, "Backup saved", "Your data and settings were saved safely.")
            tag == "Backup" && msg.startsWith("Restore complete") ->
                ActivityItem(id, entry.timestampMs, "Backup restored", msg)
            tag == "Backup" && entry.level == LogStore.Level.ERROR ->
                ActivityItem(id, entry.timestampMs, "Backup issue", msg, isWarning = true)
            tag == "n8n" && msg.startsWith("n8n stopped cleanly") ->
                ActivityItem(id, entry.timestampMs, "n8n Automation stopped", "Closed cleanly.")
            tag == "n8n" && msg.startsWith("Port ") && msg.contains("already in use") ->
                ActivityItem(id, entry.timestampMs, "Port conflict", "Another copy is already using the server port.", isWarning = true)
            tag == "ssh-tunnel" && msg.startsWith("Tunnel URL ready:") ->
                ActivityItem(id, entry.timestampMs, "Instant Web Link ready", msg.removePrefix("Tunnel URL ready:").trim())
            tag == "cloudflared" && msg.startsWith("Quick tunnel URL ready:") ->
                ActivityItem(id, entry.timestampMs, "Cloudflare Link ready", msg.removePrefix("Quick tunnel URL ready:").trim())
            tag == "AlpineInstaller" && msg.contains("installed") ->
                ActivityItem(id, entry.timestampMs, "System ready", msg)
            entry.level == LogStore.Level.ERROR ->
                ActivityItem(id, entry.timestampMs, "Needs attention", msg, isWarning = true)
            else -> null
        }
    }

    private fun extractAppName(msg: String): String {
        val raw = msg.removePrefix("Module ").substringBefore(" passed health check").trim()
        return friendlyAppTitle(raw, raw)
    }

    private fun appendSubSegments(
        target: MutableList<BreadcrumbSegment>,
        basePath: String,
        tail: String,
    ) {
        if (tail.isEmpty()) return
        var acc = basePath
        tail.split('/').filter { it.isNotEmpty() }.forEach { part ->
            acc += "/$part"
            target.add(BreadcrumbSegment(part, acc))
        }
    }

    private fun normalizePath(rawPath: String): String {
        val trimmed = rawPath.trim().replace('\\', '/')
        if (trimmed.isEmpty() || trimmed == "/") return "/"
        val leading = if (trimmed.startsWith('/')) trimmed else "/$trimmed"
        val collapsed = leading.replace(Regex("/+"), "/")
        return if (collapsed.length > 1) collapsed.trimEnd('/') else "/"
    }
}
