package com.example.pocketdroid.data

import android.net.TrafficStats
import android.os.Process
import com.example.pocketdroid.AppPreferences
import com.example.pocketdroid.LogStore
import com.example.pocketdroid.ModuleCategory
import com.example.pocketdroid.ModuleRegistry
import com.example.pocketdroid.ModuleStatus
import com.example.pocketdroid.N8nModule
import com.example.pocketdroid.SearxngModule
import com.example.pocketdroid.SshTunnelModule
import com.example.pocketdroid.SupervisorService
import com.example.pocketdroid.TailscaleModule
import com.example.pocketdroid.network.RouteCheckKind
import com.example.pocketdroid.network.RouteCheckResult
import com.example.pocketdroid.network.RouteVerifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

data class ModuleInfo(
    val id: String,
    val displayName: String,
    val port: Int,
    val enabled: Boolean,
    val status: ModuleStatus,
    val isInstalled: Boolean = status != ModuleStatus.NOT_INSTALLED,
    val canOpen: Boolean = status == ModuleStatus.RUNNING,
    val publicUrl: String? = null,
    val authUrl: String? = null,
    val statusDetail: String? = null,
    val waitingReason: String? = null,
    val typicalMemoryLabel: String = "",
    val typicalCpuLabel: String = "",
    val category: ModuleCategory = ModuleCategory.APP,
    val attachedToModuleId: String? = null,
)

data class ModuleInstallProgress(
    val moduleId: String,
    val phaseLabel: String,
    val bytesPerSecond: Double = 0.0,
    val elapsedSeconds: Long = 0L,
    val progressPercent: Int = -1,
    val etaSeconds: Long? = null,
)

data class CloudflareTunnelConfig(
    val targetPort: Int = N8nModule.DEFAULT_PORT,
    val hasToken: Boolean = false,
)

data class SshTunnelConfig(
    val provider: String = SshTunnelModule.PROVIDER_PINGGY,
    val targetPort: Int = N8nModule.DEFAULT_PORT,
)

data class TailscaleConfig(
    val loginServer: String = "",
    val targetPort: Int = N8nModule.DEFAULT_PORT,
    val hasAuthKey: Boolean = false,
)

class ModulesRepository(
    private val supervisorRepository: SupervisorRepository,
    private val preferences: AppPreferences? = null,
) {
    private val _modules = MutableStateFlow<List<ModuleInfo>>(emptyList())
    val modules: StateFlow<List<ModuleInfo>> = _modules.asStateFlow()

    private val _installProgress = MutableStateFlow<Map<String, ModuleInstallProgress>>(emptyMap())
    val installProgress: StateFlow<Map<String, ModuleInstallProgress>> = _installProgress.asStateFlow()

    private val installedCache = ConcurrentHashMap<String, Boolean>()

    fun invalidateInstalledCache(moduleId: String? = null) {
        if (moduleId == null) {
            installedCache.clear()
        } else {
            installedCache.remove(moduleId)
        }
    }

    suspend fun refreshModules(): List<ModuleInfo> = withContext(Dispatchers.IO) {
        val waitingMap = SupervisorService.waitingReasons.value
        val snapshot = ModuleRegistry.modules.map { module ->
            val waiting = waitingMap[module.id]
            val installed = installedCache[module.id] ?: module.isInstalled().also { value ->
                // Cache only positive results so fresh Guided Setup never sticks on a stale false.
                if (value) installedCache[module.id] = true
            }
            ModuleInfo(
                id = module.id,
                displayName = module.displayName,
                port = module.port,
                enabled = ModuleRegistry.isEnabled(module.id),
                status = module.status(),
                isInstalled = installed,
                canOpen = module.canOpenInBrowser(),
                publicUrl = module.publicUrl,
                authUrl = module.authUrl,
                statusDetail = waiting ?: module.statusDetail,
                waitingReason = waiting,
                typicalMemoryLabel = module.typicalMemoryLabel,
                typicalCpuLabel = module.typicalCpuLabel,
                category = module.category,
                attachedToModuleId = module.attachedToModuleId,
            )
        }
        val sorted = sortModules(snapshot)
        _modules.value = sorted
        sorted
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

    suspend fun getTailscaleConfig(): TailscaleConfig = withContext(Dispatchers.IO) {
        TailscaleConfig(
            loginServer = preferences?.tailscaleLoginServer.orEmpty(),
            targetPort = preferences?.tailscaleTargetPort ?: N8nModule.DEFAULT_PORT,
            hasAuthKey = preferences?.tailscaleAuthKey?.isNotBlank() == true,
        )
    }

    suspend fun saveTailscaleConfig(
        loginServer: String,
        targetPort: Int,
        newAuthKey: String?,
    ) = withContext(Dispatchers.IO) {
        val prefs = preferences ?: return@withContext
        prefs.tailscaleLoginServer = loginServer.trim()
        prefs.tailscaleTargetPort = targetPort.coerceIn(1, 65535)
        if (newAuthKey != null) {
            prefs.tailscaleAuthKey = newAuthKey.trim()
        }
        refreshModules()
    }

    suspend fun clearTailscaleAuthKey() = withContext(Dispatchers.IO) {
        preferences?.tailscaleAuthKey = ""
        refreshModules()
    }

    suspend fun verifyModuleRoute(moduleId: String, url: String): RouteCheckResult {
        if (moduleId == TailscaleModule.MODULE_ID) {
            val tsModule = ModuleRegistry.findById(TailscaleModule.MODULE_ID) as? TailscaleModule
            return tsModule?.verifyTailscale() ?: RouteCheckResult(
                kind = RouteCheckKind.CONNECTION_FAILED,
                summary = "Tailscale module not available",
            )
        }
        return RouteVerifier.verify(url)
    }

    suspend fun installModule(moduleId: String): Result<Unit> = withContext(Dispatchers.IO) {
        val module = ModuleRegistry.findById(moduleId)
            ?: return@withContext Result.failure(IllegalArgumentException("Unknown module: $moduleId"))
        val startedAtMs = System.nanoTime() / 1_000_000L
        var monitorJob: Job? = null
        _installProgress.update { current ->
            current + (
                moduleId to ModuleInstallProgress(
                    moduleId = moduleId,
                    phaseLabel = defaultPhaseLabel(moduleId),
                )
            )
        }
        try {
            monitorJob = launch(Dispatchers.IO) {
                var prevRxBytes = readUidRxBytes()
                var prevSampleMs = startedAtMs
                var emaSpeed = 0.0
                var sawDownloadTraffic = false
                var currentPhase = defaultPhaseLabel(moduleId)
                while (isActive) {
                    delay(PROGRESS_SAMPLE_MS)
                    val nowMs = System.nanoTime() / 1_000_000L
                    val elapsedSec = ((nowMs - startedAtMs) / 1_000L).coerceAtLeast(0L)
                    val currRxBytes = readUidRxBytes()
                    val dtMs = (nowMs - prevSampleMs).coerceAtLeast(1L)
                    if (currRxBytes != null && prevRxBytes != null && currRxBytes >= prevRxBytes) {
                        val instant = (currRxBytes - prevRxBytes).toDouble() / (dtMs.toDouble() / 1000.0)
                        emaSpeed = if (emaSpeed <= 0.0) instant else 0.3 * instant + 0.7 * emaSpeed
                        if (emaSpeed >= DOWNLOAD_ACTIVE_BYTES_PER_SEC) {
                            sawDownloadTraffic = true
                        }
                    }
                    prevRxBytes = currRxBytes
                    prevSampleMs = nowMs

                    currentPhase = detectInstallPhase(
                        moduleId = moduleId,
                        latestLogMessage = LogStore.entries.value.lastOrNull()?.message,
                        bytesPerSecond = emaSpeed,
                        sawDownloadTraffic = sawDownloadTraffic,
                        previousPhase = currentPhase,
                    )
                    _installProgress.update { current ->
                        current + (
                            moduleId to ModuleInstallProgress(
                                moduleId = moduleId,
                                phaseLabel = currentPhase,
                                bytesPerSecond = emaSpeed,
                                elapsedSeconds = elapsedSec,
                            )
                        )
                    }
                }
            }
            module.install()
            invalidateInstalledCache(moduleId)
            val status = module.status()
            refreshModules()
            if (status == ModuleStatus.FAILED || status == ModuleStatus.ERROR) {
                Result.failure(IllegalStateException("${module.displayName} installation failed. Check logs for details."))
            } else {
                Result.success(Unit)
            }
        } catch (e: Exception) {
            invalidateInstalledCache(moduleId)
            refreshModules()
            Result.failure(e)
        } finally {
            monitorJob?.cancel()
            _installProgress.update { it - moduleId }
        }
    }

    private fun readUidRxBytes(): Long? {
        return try {
            val raw = TrafficStats.getUidRxBytes(Process.myUid())
            if (raw == TrafficStats.UNSUPPORTED.toLong() || raw < 0L) null else raw
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        private const val PROGRESS_SAMPLE_MS = 1_000L
        private const val DOWNLOAD_ACTIVE_BYTES_PER_SEC = 16.0 * 1024.0

        internal fun sortModules(list: List<ModuleInfo>): List<ModuleInfo> {
            return list.sortedBy { module ->
                when {
                    module.status == ModuleStatus.RUNNING -> 0
                    module.status == ModuleStatus.STARTING || module.status == ModuleStatus.INSTALLING -> 1
                    module.isInstalled -> 2
                    else -> 3
                }
            }
        }

        private fun defaultPhaseLabel(moduleId: String): String = when (moduleId) {
            N8nModule.MODULE_ID -> "Preparing Node.js…"
            TailscaleModule.MODULE_ID -> "Installing tailscale…"
            SearxngModule.MODULE_ID -> "Installing SearXNG…"
            else -> "Installing…"
        }

        internal fun detectInstallPhase(
            moduleId: String,
            latestLogMessage: String?,
            bytesPerSecond: Double,
            sawDownloadTraffic: Boolean,
            previousPhase: String,
        ): String {
            if (moduleId == N8nModule.MODULE_ID) {
                val msg = latestLogMessage.orEmpty()
                return when {
                    msg.contains("npm install", ignoreCase = true) ||
                        msg.contains("registry.npmjs.org", ignoreCase = true) ||
                        msg.contains("Still installing n8n", ignoreCase = true) ->
                        if (sawDownloadTraffic && bytesPerSecond < DOWNLOAD_ACTIVE_BYTES_PER_SEC) {
                            "Unpacking packages…"
                        } else {
                            "Downloading n8n packages…"
                        }
                    msg.contains("apk fetch", ignoreCase = true) ||
                        msg.contains("apk update", ignoreCase = true) ||
                        msg.contains("Still preparing Node.js", ignoreCase = true) ->
                        "Downloading Node.js…"
                    msg.contains("apk add", ignoreCase = true) -> "Unpacking Node.js…"
                    sawDownloadTraffic && bytesPerSecond < DOWNLOAD_ACTIVE_BYTES_PER_SEC -> "Unpacking packages…"
                    else -> previousPhase
                }
            }
            return if (sawDownloadTraffic && bytesPerSecond < DOWNLOAD_ACTIVE_BYTES_PER_SEC) {
                "Unpacking packages…"
            } else {
                previousPhase
            }
        }
    }
}
