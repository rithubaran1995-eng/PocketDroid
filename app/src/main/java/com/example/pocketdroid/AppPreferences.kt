package com.example.pocketdroid

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.example.pocketdroid.data.BackupSchedule
import com.example.pocketdroid.data.DdnsProvider
import com.example.pocketdroid.data.DeviceRamTuner
import com.example.pocketdroid.security.SecretStore

class AppPreferences internal constructor(
    private val prefs: SharedPreferences,
    private val secretStore: SecretStore? = null,
) {
    constructor(context: Context) : this(
        prefs = context.applicationContext.getSharedPreferences(
            PREFS_NAME,
            Context.MODE_PRIVATE,
        ),
        secretStore = SecretStore(context.applicationContext),
    )

    init {
        // One-time automatic migration of plaintext Cloudflare token into Keystore storage.
        secretStore?.migrateLegacySecret(
            key = SecretStore.KEY_CLOUDFLARED_TOKEN,
            legacyRead = { prefs.getString(KEY_CLOUDFLARED_TOKEN, "") ?: "" },
            legacyClear = { prefs.edit { remove(KEY_CLOUDFLARED_TOKEN) } },
        )
    }

    var startOnBoot: Boolean
        get() = prefs.getBoolean(KEY_START_ON_BOOT, false)
        set(value) = prefs.edit { putBoolean(KEY_START_ON_BOOT, value) }

    var onlyWhileCharging: Boolean
        get() = prefs.getBoolean(KEY_ONLY_WHILE_CHARGING, false)
        set(value) = prefs.edit { putBoolean(KEY_ONLY_WHILE_CHARGING, value) }

    var nodeMaxOldSpaceMb: Int
        get() {
            val raw = prefs.getInt(KEY_NODE_MAX_OLD_SPACE_MB, AUTO_VALUE)
            return if (raw == AUTO_VALUE) AUTO_VALUE else raw.coerceIn(256, 4096)
        }
        set(value) = prefs.edit {
            val normalized = if (value == AUTO_VALUE) AUTO_VALUE else value.coerceIn(256, 4096)
            putInt(KEY_NODE_MAX_OLD_SPACE_MB, normalized)
        }

    var n8nConcurrencyLimit: Int
        get() {
            val raw = prefs.getInt(KEY_N8N_CONCURRENCY_LIMIT, AUTO_VALUE)
            return if (raw == AUTO_VALUE) {
                AUTO_VALUE
            } else {
                raw.coerceIn(N8nModule.MIN_CONCURRENCY_LIMIT, N8nModule.MAX_CONCURRENCY_LIMIT)
            }
        }
        set(value) = prefs.edit {
            val normalized = if (value == AUTO_VALUE) {
                AUTO_VALUE
            } else {
                value.coerceIn(N8nModule.MIN_CONCURRENCY_LIMIT, N8nModule.MAX_CONCURRENCY_LIMIT)
            }
            putInt(KEY_N8N_CONCURRENCY_LIMIT, normalized)
        }

    var n8nExecutionTimeoutSec: Int
        get() = prefs.getInt(KEY_N8N_EXECUTION_TIMEOUT_SEC, N8nModule.DEFAULT_EXECUTION_TIMEOUT_SEC)
            .coerceAtLeast(0)
        set(value) = prefs.edit {
            putInt(KEY_N8N_EXECUTION_TIMEOUT_SEC, value.coerceAtLeast(0))
        }

    var allowLanAccess: Boolean
        get() = prefs.getBoolean(KEY_ALLOW_LAN_ACCESS, false)
        set(value) = prefs.edit { putBoolean(KEY_ALLOW_LAN_ACCESS, value) }

    var webhookBaseUrl: String
        get() = prefs.getString(KEY_WEBHOOK_BASE_URL, "") ?: ""
        set(value) = prefs.edit { putString(KEY_WEBHOOK_BASE_URL, value.trim()) }

    var cloudflaredToken: String
        get() {
            val store = secretStore
            return if (store != null) {
                store.getSecret(SecretStore.KEY_CLOUDFLARED_TOKEN) ?: ""
            } else {
                prefs.getString(KEY_CLOUDFLARED_TOKEN, "") ?: ""
            }
        }
        set(value) {
            val trimmed = value.trim()
            val store = secretStore
            if (store != null) {
                store.putSecret(SecretStore.KEY_CLOUDFLARED_TOKEN, trimmed)
                if (prefs.contains(KEY_CLOUDFLARED_TOKEN)) {
                    prefs.edit { remove(KEY_CLOUDFLARED_TOKEN) }
                }
            } else {
                prefs.edit { putString(KEY_CLOUDFLARED_TOKEN, trimmed) }
            }
        }

    var cloudflaredTargetPort: Int
        get() = prefs.getInt(KEY_CLOUDFLARED_TARGET_PORT, N8nModule.DEFAULT_PORT)
        set(value) = prefs.edit { putInt(KEY_CLOUDFLARED_TARGET_PORT, value.coerceIn(1, 65535)) }

    var sshTunnelProvider: String
        get() = prefs.getString(KEY_SSH_TUNNEL_PROVIDER, SshTunnelModule.PROVIDER_PINGGY)
            ?: SshTunnelModule.PROVIDER_PINGGY
        set(value) = prefs.edit { putString(KEY_SSH_TUNNEL_PROVIDER, value) }

    var sshTunnelTargetPort: Int
        get() = prefs.getInt(KEY_SSH_TUNNEL_TARGET_PORT, N8nModule.DEFAULT_PORT)
        set(value) = prefs.edit { putInt(KEY_SSH_TUNNEL_TARGET_PORT, value.coerceIn(1, 65535)) }

    var tailscaleLoginServer: String
        get() = prefs.getString(KEY_TAILSCALE_LOGIN_SERVER, "") ?: ""
        set(value) = prefs.edit { putString(KEY_TAILSCALE_LOGIN_SERVER, value.trim()) }

    var tailscaleTargetPort: Int
        get() = prefs.getInt(KEY_TAILSCALE_TARGET_PORT, N8nModule.DEFAULT_PORT)
        set(value) = prefs.edit { putInt(KEY_TAILSCALE_TARGET_PORT, value.coerceIn(1, 65535)) }

    var tailscaleAuthKey: String
        get() = secretStore?.getSecret(SecretStore.KEY_TAILSCALE_AUTH_KEY) ?: ""
        set(value) {
            secretStore?.putSecret(SecretStore.KEY_TAILSCALE_AUTH_KEY, value.trim())
        }

    var ddnsProvider: DdnsProvider
        get() = DdnsProvider.fromStorageValue(prefs.getString(KEY_DDNS_PROVIDER, DdnsProvider.OFF.name))
        set(value) = prefs.edit { putString(KEY_DDNS_PROVIDER, value.name) }

    var ddnsDuckDnsDomain: String
        get() = prefs.getString(KEY_DDNS_DUCKDNS_DOMAIN, "") ?: ""
        set(value) = prefs.edit { putString(KEY_DDNS_DUCKDNS_DOMAIN, value.trim()) }

    var ddnsDuckDnsToken: String
        get() = secretStore?.getSecret(SecretStore.KEY_DDNS_DUCKDNS_TOKEN) ?: ""
        set(value) {
            secretStore?.putSecret(SecretStore.KEY_DDNS_DUCKDNS_TOKEN, value.trim())
        }

    var ddnsCloudflareZoneId: String
        get() = prefs.getString(KEY_DDNS_CLOUDFLARE_ZONE_ID, "") ?: ""
        set(value) = prefs.edit { putString(KEY_DDNS_CLOUDFLARE_ZONE_ID, value.trim()) }

    var ddnsCloudflareRecordName: String
        get() = prefs.getString(KEY_DDNS_CLOUDFLARE_RECORD_NAME, "") ?: ""
        set(value) = prefs.edit { putString(KEY_DDNS_CLOUDFLARE_RECORD_NAME, value.trim()) }

    var ddnsCloudflareToken: String
        get() = secretStore?.getSecret(SecretStore.KEY_DDNS_CLOUDFLARE_TOKEN) ?: ""
        set(value) {
            secretStore?.putSecret(SecretStore.KEY_DDNS_CLOUDFLARE_TOKEN, value.trim())
        }

    var ddnsLastPublicIp: String
        get() = prefs.getString(KEY_DDNS_LAST_PUBLIC_IP, "") ?: ""
        set(value) = prefs.edit { putString(KEY_DDNS_LAST_PUBLIC_IP, value.trim()) }

    var ddnsLastUpdateAtMs: Long
        get() = prefs.getLong(KEY_DDNS_LAST_UPDATE_AT_MS, 0L)
        set(value) = prefs.edit { putLong(KEY_DDNS_LAST_UPDATE_AT_MS, value) }

    var ddnsLastUpdateStatus: String
        get() = prefs.getString(KEY_DDNS_LAST_UPDATE_STATUS, "") ?: ""
        set(value) = prefs.edit { putString(KEY_DDNS_LAST_UPDATE_STATUS, value) }

    var developerMode: Boolean
        get() = prefs.getBoolean(KEY_DEVELOPER_MODE, false)
        set(value) = prefs.edit { putBoolean(KEY_DEVELOPER_MODE, value) }

    var logsInMemoryOnly: Boolean
        get() = prefs.getBoolean(KEY_LOGS_IN_MEMORY_ONLY, false)
        set(value) = prefs.edit { putBoolean(KEY_LOGS_IN_MEMORY_ONLY, value) }

    var backupSchedule: BackupSchedule
        get() = BackupSchedule.fromStorageValue(prefs.getString(KEY_BACKUP_SCHEDULE, BackupSchedule.OFF.name))
        set(value) = prefs.edit { putString(KEY_BACKUP_SCHEDULE, value.name) }

    var backupFolderUri: String?
        get() = prefs.getString(KEY_BACKUP_FOLDER_URI, null)?.takeIf { it.isNotBlank() }
        set(value) = prefs.edit {
            if (value.isNullOrBlank()) remove(KEY_BACKUP_FOLDER_URI) else putString(KEY_BACKUP_FOLDER_URI, value)
        }

    var backupFolderLabel: String?
        get() = prefs.getString(KEY_BACKUP_FOLDER_LABEL, null)?.takeIf { it.isNotBlank() }
        set(value) = prefs.edit {
            if (value.isNullOrBlank()) remove(KEY_BACKUP_FOLDER_LABEL) else putString(KEY_BACKUP_FOLDER_LABEL, value)
        }

    var lastAutoBackupAtMs: Long
        get() = prefs.getLong(KEY_LAST_AUTO_BACKUP_AT_MS, 0L)
        set(value) = prefs.edit { putLong(KEY_LAST_AUTO_BACKUP_AT_MS, value) }

    var alpineVersion: String?
        get() = prefs.getString(KEY_ALPINE_VERSION, null)
        set(value) = prefs.edit {
            if (value == null) remove(KEY_ALPINE_VERSION) else putString(KEY_ALPINE_VERSION, value)
        }

    fun isModuleEnabled(moduleId: String, default: Boolean = true): Boolean {
        return prefs.getBoolean(moduleEnabledKey(moduleId), default)
    }

    fun setModuleEnabled(moduleId: String, enabled: Boolean) {
        prefs.edit { putBoolean(moduleEnabledKey(moduleId), enabled) }
    }

    private fun moduleEnabledKey(moduleId: String): String = "$KEY_MODULE_ENABLED_PREFIX$moduleId"

    companion object {
        private const val PREFS_NAME = "pocketdroid_prefs"
        private const val KEY_START_ON_BOOT = "start_on_boot"
        private const val KEY_ONLY_WHILE_CHARGING = "only_while_charging"
        private const val KEY_NODE_MAX_OLD_SPACE_MB = "node_max_old_space_mb"
        private const val KEY_N8N_CONCURRENCY_LIMIT = "n8n_concurrency_limit"
        private const val KEY_N8N_EXECUTION_TIMEOUT_SEC = "n8n_execution_timeout_sec"
        private const val KEY_ALLOW_LAN_ACCESS = "allow_lan_access"
        private const val KEY_WEBHOOK_BASE_URL = "webhook_base_url"
        private const val KEY_CLOUDFLARED_TOKEN = "cloudflared_token"
        private const val KEY_CLOUDFLARED_TARGET_PORT = "cloudflared_target_port"
        private const val KEY_SSH_TUNNEL_PROVIDER = "ssh_tunnel_provider"
        private const val KEY_SSH_TUNNEL_TARGET_PORT = "ssh_tunnel_target_port"
        private const val KEY_TAILSCALE_LOGIN_SERVER = "tailscale_login_server"
        private const val KEY_TAILSCALE_TARGET_PORT = "tailscale_target_port"
        private const val KEY_DDNS_PROVIDER = "ddns_provider"
        private const val KEY_DDNS_DUCKDNS_DOMAIN = "ddns_duckdns_domain"
        private const val KEY_DDNS_CLOUDFLARE_ZONE_ID = "ddns_cloudflare_zone_id"
        private const val KEY_DDNS_CLOUDFLARE_RECORD_NAME = "ddns_cloudflare_record_name"
        private const val KEY_DDNS_LAST_PUBLIC_IP = "ddns_last_public_ip"
        private const val KEY_DDNS_LAST_UPDATE_AT_MS = "ddns_last_update_at_ms"
        private const val KEY_DDNS_LAST_UPDATE_STATUS = "ddns_last_update_status"
        private const val KEY_ALPINE_VERSION = "alpine_version"
        private const val KEY_DEVELOPER_MODE = "developer_mode"
        private const val KEY_LOGS_IN_MEMORY_ONLY = "logs_in_memory_only"
        private const val KEY_BACKUP_SCHEDULE = "backup_schedule"
        private const val KEY_BACKUP_FOLDER_URI = "backup_folder_uri"
        private const val KEY_BACKUP_FOLDER_LABEL = "backup_folder_label"
        private const val KEY_LAST_AUTO_BACKUP_AT_MS = "last_auto_backup_at_ms"
        private const val KEY_MODULE_ENABLED_PREFIX = "module_enabled_"
        const val AUTO_VALUE = DeviceRamTuner.AUTO_VALUE
    }
}
