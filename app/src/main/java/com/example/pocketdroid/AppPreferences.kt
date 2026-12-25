package com.example.pocketdroid

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

class AppPreferences internal constructor(
    private val prefs: SharedPreferences,
) {
    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences(
            PREFS_NAME,
            Context.MODE_PRIVATE
        )
    )

    var startOnBoot: Boolean
        get() = prefs.getBoolean(KEY_START_ON_BOOT, false)
        set(value) = prefs.edit { putBoolean(KEY_START_ON_BOOT, value) }

    var onlyWhileCharging: Boolean
        get() = prefs.getBoolean(KEY_ONLY_WHILE_CHARGING, false)
        set(value) = prefs.edit { putBoolean(KEY_ONLY_WHILE_CHARGING, value) }

    var nodeMaxOldSpaceMb: Int
        get() = prefs.getInt(KEY_NODE_MAX_OLD_SPACE_MB, DEFAULT_NODE_MAX_OLD_SPACE_MB)
        set(value) = prefs.edit { putInt(KEY_NODE_MAX_OLD_SPACE_MB, value) }

    var allowLanAccess: Boolean
        get() = prefs.getBoolean(KEY_ALLOW_LAN_ACCESS, true)
        set(value) = prefs.edit { putBoolean(KEY_ALLOW_LAN_ACCESS, value) }

    var webhookBaseUrl: String
        get() = prefs.getString(KEY_WEBHOOK_BASE_URL, "") ?: ""
        set(value) = prefs.edit { putString(KEY_WEBHOOK_BASE_URL, value.trim()) }

    var cloudflaredToken: String
        get() = prefs.getString(KEY_CLOUDFLARED_TOKEN, "") ?: ""
        set(value) = prefs.edit { putString(KEY_CLOUDFLARED_TOKEN, value.trim()) }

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

    var developerMode: Boolean
        get() = prefs.getBoolean(KEY_DEVELOPER_MODE, false)
        set(value) = prefs.edit { putBoolean(KEY_DEVELOPER_MODE, value) }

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
        private const val KEY_ALLOW_LAN_ACCESS = "allow_lan_access"
        private const val KEY_WEBHOOK_BASE_URL = "webhook_base_url"
        private const val KEY_CLOUDFLARED_TOKEN = "cloudflared_token"
        private const val KEY_CLOUDFLARED_TARGET_PORT = "cloudflared_target_port"
        private const val KEY_SSH_TUNNEL_PROVIDER = "ssh_tunnel_provider"
        private const val KEY_SSH_TUNNEL_TARGET_PORT = "ssh_tunnel_target_port"
        private const val KEY_ALPINE_VERSION = "alpine_version"
        private const val KEY_DEVELOPER_MODE = "developer_mode"
        private const val KEY_MODULE_ENABLED_PREFIX = "module_enabled_"
        private const val DEFAULT_NODE_MAX_OLD_SPACE_MB = 1024
    }
}
