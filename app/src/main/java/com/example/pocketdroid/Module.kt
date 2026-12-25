package com.example.pocketdroid

import android.content.Context

enum class ModuleStatus {
    NOT_INSTALLED,
    INSTALLING,
    STOPPED,
    STARTING,
    RUNNING,
    FAILED,
    ERROR,
}

data class AppBackupSpec(
    val moduleId: String,
    val displayName: String,
    val includePaths: List<String>,
    val excludeSubpaths: List<String> = emptyList(),
    val backupFilePrefix: String,
)

interface Module {
    val id: String
    val displayName: String
    val port: Int
    val defaultEnabled: Boolean
        get() = true
    val publicUrl: String?
        get() = null
    val authUrl: String?
        get() = null
    val statusDetail: String?
        get() = null
    val startupGraceMs: Long
        get() = DEFAULT_STARTUP_GRACE_MS
    val dependsOn: List<String>
        get() = emptyList()
    val typicalMemoryLabel: String
        get() = "~100 MB RAM"
    val typicalCpuLabel: String
        get() = "Low CPU"
    val backupSpec: AppBackupSpec?
        get() = null

    fun init(context: Context) {}

    fun isInstalled(): Boolean = false

    fun install() {}

    fun start() {}

    fun stop() {}

    fun isRunning(): Boolean = false

    fun isHealthy(): Boolean = isRunning()

    fun canOpenInBrowser(): Boolean = isRunning() && isHealthy()

    fun markFailed(reason: String?) {}

    fun clearFailed() {}

    fun isFailureFatal(): Boolean = false

    fun status(): ModuleStatus {
        return when {
            !isInstalled() -> ModuleStatus.NOT_INSTALLED
            isRunning() -> if (isHealthy()) ModuleStatus.RUNNING else ModuleStatus.STARTING
            else -> ModuleStatus.STOPPED
        }
    }

    companion object {
        const val DEFAULT_STARTUP_GRACE_MS = 600_000L
    }
}
