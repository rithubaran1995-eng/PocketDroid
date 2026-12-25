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
    val createdAtIso: String,
    val appVersionName: String,
    val alpineVersion: String? = null,
    val n8nVersion: String? = null,
    val includesN8nData: Boolean = true,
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
)

data class BackupPreview(
    val fileName: String,
    val format: BackupFormat,
    val createdAtIso: String?,
    val appVersionName: String?,
    val alpineVersion: String?,
    val n8nVersion: String?,
    val hasN8nData: Boolean,
    val hasOperations: Boolean,
    val operationSummary: String?,
    val archiveSizeBytes: Long,
)

data class BackupSummary(
    val fileName: String,
    val entryCount: Int,
    val archiveSizeBytes: Long,
    val destinationLabel: String,
)

data class RestoreSummary(
    val restoredData: Boolean,
    val restoredOperations: Boolean,
    val preRestoreBackupPath: String?,
)

object BackupBundle {
    const val CURRENT_FORMAT_VERSION = 1
    const val MANIFEST_ENTRY_NAME = "pocketdroid-backup.json"
    const val DATA_ROOT_PREFIX = "n8n-data"
    const val MAX_MANIFEST_BYTES = 1024 * 1024 // 1 MiB safety cap

    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }

    fun encodeManifest(manifest: BackupManifest): String {
        return json.encodeToString(BackupManifest.serializer(), manifest)
    }

    fun decodeManifest(raw: String): BackupManifest {
        return json.decodeFromString(BackupManifest.serializer(), raw)
    }

    fun buildBackupFileName(now: Date = Date()): String {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(now)
        return "pocketdroid-backup-$stamp.tar.gz"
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

        // 1. New full bundle: n8n-data/.n8n/{config,database.sqlite}
        val fullHasConfig = "$DATA_ROOT_PREFIX/.n8n/config" in normalized
        val fullHasDb = "$DATA_ROOT_PREFIX/.n8n/database.sqlite" in normalized
        if (hasManifest) {
            return BackupInspection(
                format = BackupFormat.FULL_BUNDLE,
                hasManifest = true,
                hasN8nData = fullHasConfig && fullHasDb,
                n8nDataRootRelPath = if (fullHasConfig && fullHasDb) DATA_ROOT_PREFIX else null,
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
            )
        }

        throw IOException(
            "Unrecognized backup archive. Expected pocketdroid-backup.json or .n8n/config and .n8n/database.sqlite."
        )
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
