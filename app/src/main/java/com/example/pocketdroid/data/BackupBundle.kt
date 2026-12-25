package com.example.pocketdroid.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Serializable
data class BackupManifest(
    val formatVersion: Int = BackupBundle.CURRENT_FORMAT_VERSION,
    val scope: String = BackupBundle.APP_DATA_SCOPE,
    val modules: List<String> = listOf("n8n"),
    val createdAtIso: String,
    val appVersionName: String,
    val alpineVersion: String? = null,
    val n8nVersion: String? = null,
    val includesN8nData: Boolean = true,
    val includesWorkflowFiles: Boolean = false,
    // Kept nullable strictly for backward-compatible reading of legacy v1.0.3–v1.0.10 archives.
    // New backups always leave this null, and restore never applies PocketDroid settings.
    val operations: BackupOperations? = null,
)

@Serializable
data class BackupOperations(
    val startOnBoot: Boolean = false,
    val onlyWhileCharging: Boolean = false,
    val nodeMaxOldSpaceMb: Int = 1024,
    val allowLanAccess: Boolean = true,
    val webhookBaseUrl: String = "",
    val developerMode: Boolean = false,
    val logsInMemoryOnly: Boolean = false,
    val enabledModules: Map<String, Boolean> = emptyMap(),
)

enum class BackupFormat {
    FULL_BUNDLE,
    LEGACY_N8N_ONLY,
    LEGACY_ROOT_CONTENTS,
}

data class BackupInspection(
    val format: BackupFormat,
    val hasManifest: Boolean,
    val hasN8nData: Boolean,
    val n8nDataRootRelPath: String?,
    val hasWorkflowFiles: Boolean = false,
    val workflowFilesRootRelPath: String? = null,
)

data class BackupPreview(
    val fileName: String,
    val format: BackupFormat,
    val createdAtIso: String?,
    val appVersionName: String?,
    val alpineVersion: String?,
    val n8nVersion: String?,
    val hasN8nData: Boolean,
    val hasWorkflowFiles: Boolean = false,
    val hasLegacySettingsIgnored: Boolean = false,
    val archiveSizeBytes: Long,
)

data class BackupSummary(
    val fileName: String,
    val entryCount: Int,
    val archiveSizeBytes: Long,
    val destinationLabel: String,
    val includesWorkflowFiles: Boolean = false,
)

data class RestoreSummary(
    val restoredData: Boolean,
    val restoredWorkflowFiles: Boolean = false,
    val preRestoreBackupPath: String?,
)

object BackupBundle {
    const val CURRENT_FORMAT_VERSION = 1
    const val APP_DATA_SCOPE = "app_data"
    const val MANIFEST_ENTRY_NAME = "pocketdroid-backup.json"
    const val DATA_ROOT_PREFIX = "n8n-data"
    const val WORKFLOW_FILES_ROOT_PREFIX = "n8n-files"
    const val BACKUP_PREFIX = "n8n-backup-"
    const val LEGACY_BACKUP_PREFIX = "pocketdroid-backup-"
    const val BACKUPS_ALPINE_PATH = "/root/backups"
    const val N8N_BACKUPS_ALPINE_PATH = "/root/backups/n8n"
    const val N8N_BACKUPS_REL_PATH = "root/backups/n8n"
    const val LEGACY_BACKUPS_REL_PATH = "root/backups"
    const val MAX_MANIFEST_BYTES = 1024 * 1024 // 1 MiB safety cap

    private val STAMP_REGEX = Regex("""(\d{8}-\d{6})""")

    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
        explicitNulls = false
    }

    fun encodeManifest(manifest: BackupManifest): String {
        return json.encodeToString(BackupManifest.serializer(), manifest)
    }

    fun decodeManifest(raw: String): BackupManifest {
        return json.decodeFromString(BackupManifest.serializer(), raw)
    }

    fun buildBackupFileName(now: Date = Date()): String {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(now)
        return "$BACKUP_PREFIX$stamp.tar.gz"
    }

    fun isBackupFileName(name: String): Boolean {
        val lower = name.lowercase(Locale.US)
        return (lower.startsWith(BACKUP_PREFIX) || lower.startsWith(LEGACY_BACKUP_PREFIX)) &&
            (lower.endsWith(".tar.gz") || lower.endsWith(".tgz"))
    }

    /**
     * Extracts the ISO-sortable yyyyMMdd-HHmmss timestamp so new n8n-backup-* and legacy
     * pocketdroid-backup-* archives sort chronologically together.
     */
    fun extractBackupSortKey(name: String): String {
        return STAMP_REGEX.find(name)?.groupValues?.get(1) ?: name.lowercase(Locale.US)
    }

    fun selectBackupsToPrune(names: Collection<String>, maxKeep: Int): List<String> {
        val keep = maxKeep.coerceAtLeast(1)
        val matching = names.filter { isBackupFileName(it) }
            .sortedWith(compareBy<String> { extractBackupSortKey(it) }.thenBy { it })
        val excess = matching.size - keep
        return if (excess > 0) matching.take(excess) else emptyList()
    }

    fun buildIsoTimestamp(now: Date = Date()): String {
        return SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = java.util.TimeZone.getTimeZone("UTC")
        }.format(now)
    }

    fun detectBackupLayout(entryNames: Collection<String>): BackupInspection {
        val normalized = entryNames.map { raw ->
            val cleaned = raw.trim().replace('\\', '/').removePrefix("./")
            if (isUnsafeEntryPath(cleaned)) {
                throw IOException("Blocked unsafe path in backup archive: $raw")
            }
            cleaned
        }.toSet()

        val hasManifest = MANIFEST_ENTRY_NAME in normalized
        val hasWorkflowFiles = normalized.any {
            it == WORKFLOW_FILES_ROOT_PREFIX ||
                it == "$WORKFLOW_FILES_ROOT_PREFIX/" ||
                it.startsWith("$WORKFLOW_FILES_ROOT_PREFIX/")
        }

        // 1. Standard PocketDroid bundle: n8n-data/.n8n/{config,database.sqlite} (+ optional n8n-files/)
        val fullHasConfig = "$DATA_ROOT_PREFIX/.n8n/config" in normalized
        val fullHasDb = "$DATA_ROOT_PREFIX/.n8n/database.sqlite" in normalized
        if (hasManifest) {
            val hasN8n = fullHasConfig && fullHasDb
            return BackupInspection(
                format = BackupFormat.FULL_BUNDLE,
                hasManifest = true,
                hasN8nData = hasN8n,
                n8nDataRootRelPath = if (hasN8n) DATA_ROOT_PREFIX else null,
                hasWorkflowFiles = hasWorkflowFiles,
                workflowFilesRootRelPath = if (hasWorkflowFiles) WORKFLOW_FILES_ROOT_PREFIX else null,
            )
        }

        // 2. Legacy manual tar of /root/.n8n: .n8n/.n8n/{config,database.sqlite}
        val legacyNestedHasConfig = ".n8n/.n8n/config" in normalized
        val legacyNestedHasDb = ".n8n/.n8n/database.sqlite" in normalized
        if (legacyNestedHasConfig && legacyNestedHasDb) {
            return BackupInspection(
                format = BackupFormat.LEGACY_N8N_ONLY,
                hasManifest = false,
                hasN8nData = true,
                n8nDataRootRelPath = ".n8n",
                hasWorkflowFiles = false,
                workflowFilesRootRelPath = null,
            )
        }

        // 3. Legacy archive created directly inside /root/.n8n: .n8n/{config,database.sqlite}
        val legacyRootHasConfig = ".n8n/config" in normalized
        val legacyRootHasDb = ".n8n/database.sqlite" in normalized
        if (legacyRootHasConfig && legacyRootHasDb) {
            return BackupInspection(
                format = BackupFormat.LEGACY_ROOT_CONTENTS,
                hasManifest = false,
                hasN8nData = true,
                n8nDataRootRelPath = "",
                hasWorkflowFiles = false,
                workflowFilesRootRelPath = null,
            )
        }

        throw IOException(
            "Unrecognized backup archive. Expected pocketdroid-backup.json or .n8n/config and .n8n/database.sqlite."
        )
    }

    /**
     * Returns true if an archive entry belongs strictly inside an app's restore workspace.
     * Silently ignores manifest/legacy operations metadata and rejects unrelated paths.
     */
    fun isAllowedWorkspaceRestoreEntry(
        normalizedPath: String,
        inspection: BackupInspection,
    ): Boolean {
        val cleaned = normalizedPath.trim().replace('\\', '/').removePrefix("./")
        if (cleaned.isEmpty() || cleaned == ".") return false
        if (isUnsafeEntryPath(cleaned)) return false
        if (cleaned == MANIFEST_ENTRY_NAME || cleaned == "operations.json") return false
        if (cleaned == "root/backups" || cleaned.startsWith("root/backups/")) return false

        val dataRoot = inspection.n8nDataRootRelPath
        if (dataRoot != null) {
            if (dataRoot.isEmpty()) {
                // Legacy archive rooted directly inside /root/.n8n
                return cleaned == ".n8n" || cleaned == ".n8n/" || cleaned.startsWith(".n8n/")
            }
            if (cleaned == dataRoot || cleaned == "$dataRoot/" || cleaned.startsWith("$dataRoot/")) {
                return true
            }
        }
        val wfRoot = inspection.workflowFilesRootRelPath
        if (wfRoot != null && (cleaned == wfRoot || cleaned == "$wfRoot/" || cleaned.startsWith("$wfRoot/"))) {
            return true
        }
        return false
    }

    fun isUnsafeEntryPath(normalizedPath: String): Boolean {
        if (normalizedPath.isEmpty()) return false
        if (normalizedPath.startsWith("/")) return true
        // Reject Windows drive prefixes like C:/...
        if (normalizedPath.length >= 2 && normalizedPath[1] == ':' && normalizedPath[0].isLetter()) {
            return true
        }
        return normalizedPath.split('/').any { it == ".." }
    }

    fun formatOperationsSummary(operations: BackupOperations): String {
        val parts = mutableListOf<String>()
        if (operations.startOnBoot) parts.add("Boot start ON")
        if (operations.onlyWhileCharging) parts.add("Charging-only ON")
        parts.add("LAN ${if (operations.allowLanAccess) "ON" else "OFF"}")
        parts.add("Heap ${operations.nodeMaxOldSpaceMb} MB")
        if (operations.webhookBaseUrl.isNotBlank()) parts.add("Webhook URL set")
        if (operations.developerMode) parts.add("Dev mode ON")
        if (operations.logsInMemoryOnly) parts.add("RAM-only logs ON")
        if (operations.enabledModules.isNotEmpty()) {
            val enabledList = operations.enabledModules.filterValues { it }.keys.sorted()
            parts.add("Modules: ${if (enabledList.isEmpty()) "none" else enabledList.joinToString(", ")}")
        }
        return parts.joinToString(" • ")
    }

    /**
     * Atomically replaces [liveDir] with [stagedDir], keeping a rolling copy at [backupDir].
     * If moving [stagedDir] into place fails, attempts to restore [backupDir] back to [liveDir].
     */
    fun swapDirectoryWithRollback(
        liveDir: File,
        stagedDir: File,
        backupDir: File,
    ): File? {
        if (!stagedDir.isDirectory) {
            throw IOException("Staged restore directory is missing: ${stagedDir.absolutePath}")
        }
        val hadLiveDir = liveDir.exists()
        if (hadLiveDir) {
            if (backupDir.exists() && !backupDir.deleteRecursively()) {
                throw IOException("Unable to clear previous pre-restore backup: ${backupDir.absolutePath}")
            }
            if (!liveDir.renameTo(backupDir)) {
                throw IOException("Failed to move existing data aside to ${backupDir.absolutePath}")
            }
        }
        if (!stagedDir.renameTo(liveDir)) {
            // Roll back original directory if possible
            if (hadLiveDir && backupDir.exists()) {
                backupDir.renameTo(liveDir)
            }
            throw IOException("Failed to move restored data into place at ${liveDir.absolutePath}")
        }
        return if (hadLiveDir && backupDir.exists()) backupDir else null
    }
}
