package com.example.pocketdroid.data

import com.example.pocketdroid.AppPreferences
import com.example.pocketdroid.ModuleRegistry
import com.example.pocketdroid.ModuleStatus
import com.example.pocketdroid.N8nModule
import com.example.pocketdroid.SshTunnelModule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

data class ModuleInfo(
    val id: String,
    val displayName: String,
    val port: Int,
    val enabled: Boolean,
    val status: ModuleStatus,
    val isInstalled: Boolean = status != ModuleStatus.NOT_INSTALLED,
    val canOpen: Boolean = status == ModuleStatus.RUNNING,
    val publicUrl: String? = null,
    val statusDetail: String? = null,
)

data class CloudflareTunnelConfig(
    val targetPort: Int = N8nModule.DEFAULT_PORT,
    val hasToken: Boolean = false,
)

data class SshTunnelConfig(
    val provider: String = SshTunnelModule.PROVIDER_PINGGY,
    val targetPort: Int = N8nModule.DEFAULT_PORT,
)

class ModulesRepository(
    private val supervisorRepository: SupervisorRepository,
    private val preferences: AppPreferences? = null,
) {
    private val _modules = MutableStateFlow<List<ModuleInfo>>(emptyList())
    val modules: StateFlow<List<ModuleInfo>> = _modules.asStateFlow()

    suspend fun refreshModules(): List<ModuleInfo> = withContext(Dispatchers.IO) {
        val snapshot = ModuleRegistry.modules.map { module ->
            ModuleInfo(
                id = module.id,
                displayName = module.displayName,
                port = module.port,
                enabled = ModuleRegistry.isEnabled(module.id),
                status = module.status(),
                isInstalled = module.isInstalled(),
                canOpen = module.canOpenInBrowser(),
                publicUrl = module.publicUrl,
                statusDetail = module.statusDetail,
            )
        }
        _modules.value = snapshot
        snapshot
    }

    suspend fun setModuleEnabled(moduleId: String, enabled: Boolean) {
        withContext(Dispatchers.IO) {
            ModuleRegistry.setEnabled(moduleId, enabled)
            supervisorRepository.reloadConfig(toggledModuleId = moduleId)
        }
        refreshModules()
    }

    suspend fun getCloudflareConfig(): CloudflareTunnelConfig = withContext(Dispatchers.IO) {
        CloudflareTunnelConfig(
            targetPort = preferences?.cloudflaredTargetPort ?: N8nModule.DEFAULT_PORT,
            hasToken = preferences?.cloudflaredToken?.isNotBlank() == true,
        )
    }

    suspend fun saveCloudflareConfig(
        targetPort: Int,
        newToken: String?,
    ) = withContext(Dispatchers.IO) {
        val prefs = preferences ?: return@withContext
        prefs.cloudflaredTargetPort = targetPort.coerceIn(1, 65535)
        if (newToken != null) {
            prefs.cloudflaredToken = newToken.trim()
        }
        refreshModules()
    }

    suspend fun clearCloudflareToken() = withContext(Dispatchers.IO) {
        preferences?.cloudflaredToken = ""
        refreshModules()
    }

    suspend fun getSshTunnelConfig(): SshTunnelConfig = withContext(Dispatchers.IO) {
        SshTunnelConfig(
            provider = SshTunnelModule.normalizeProvider(
                preferences?.sshTunnelProvider ?: SshTunnelModule.PROVIDER_PINGGY
            ),
            targetPort = preferences?.sshTunnelTargetPort ?: N8nModule.DEFAULT_PORT,
        )
    }

    suspend fun saveSshTunnelConfig(
        provider: String,
        targetPort: Int,
    ) = withContext(Dispatchers.IO) {
        val prefs = preferences ?: return@withContext
        prefs.sshTunnelProvider = SshTunnelModule.normalizeProvider(provider)
        prefs.sshTunnelTargetPort = targetPort.coerceIn(1, 65535)
        refreshModules()
    }

    suspend fun installModule(moduleId: String): Result<Unit> = withContext(Dispatchers.IO) {
        val module = ModuleRegistry.findById(moduleId)
            ?: return@withContext Result.failure(IllegalArgumentException("Unknown module: $moduleId"))
        try {
            module.install()
            val status = module.status()
            refreshModules()
            if (status == ModuleStatus.FAILED || status == ModuleStatus.ERROR) {
                Result.failure(IllegalStateException("${module.displayName} installation failed. Check logs for details."))
            } else {
                Result.success(Unit)
            }
        } catch (e: Exception) {
            refreshModules()
            Result.failure(e)
        }
    }
}
