package com.example.pocketdroid.data

import com.example.pocketdroid.ModuleRegistry
import com.example.pocketdroid.ModuleStatus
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
)

class ModulesRepository(
    private val supervisorRepository: SupervisorRepository,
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
            )
        }
        _modules.value = snapshot
        snapshot
    }

    suspend fun setModuleEnabled(moduleId: String, enabled: Boolean) {
        withContext(Dispatchers.IO) {
            ModuleRegistry.setEnabled(moduleId, enabled)
            supervisorRepository.reloadConfig()
        }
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
