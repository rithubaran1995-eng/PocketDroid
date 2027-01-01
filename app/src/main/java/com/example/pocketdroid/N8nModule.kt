package com.example.pocketdroid

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.example.pocketdroid.data.DeviceRamTuner
import com.example.pocketdroid.runtime.AlpineInstaller
import com.example.pocketdroid.runtime.InstallNetworkGuard
import com.example.pocketdroid.runtime.ProcessManager
import com.example.pocketdroid.runtime.ProotExecutor
import com.example.pocketdroid.runtime.RuntimePaths
import com.example.pocketdroid.runtime.XdgLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

internal class HealthCheckTracker(
    private val cacheTtlMs: Long = N8nModule.HEALTH_CACHE_TTL_MS,
    private val failuresBeforeUnhealthy: Int = N8nModule.FAILURES_TO_LEAVE_RUNNING,
    private val recentHealthyGraceMs: Long = N8nModule.OPEN_BUTTON_GRACE_MS,
    private val clockMs: () -> Long = { SystemClock.elapsedRealtime() },
) {
    private val lock = Any()
    private var hasChecked: Boolean = false
    private var lastProbeAtMs: Long = 0L
    private var lastSuccessAtMs: Long? = null
    private var consecutiveFailures: Int = 0
    private var debouncedHealthy: Boolean = false

    fun evaluate(probe: () -> Boolean): Boolean {
        val now = clockMs()
        synchronized(lock) {
            if (hasChecked && (now - lastProbeAtMs) < cacheTtlMs) {
                return debouncedHealthy
            }
        }

        val rawHealthy = probe()
        synchronized(lock) {
            val completedAt = clockMs()
            hasChecked = true
            lastProbeAtMs = completedAt
            if (rawHealthy) {
                lastSuccessAtMs = completedAt
                consecutiveFailures = 0
                debouncedHealthy = true
            } else {
                consecutiveFailures += 1
                if (!debouncedHealthy || consecutiveFailures >= failuresBeforeUnhealthy) {
                    debouncedHealthy = false
                }
            }
            return debouncedHealthy
        }
    }

    fun isRecentlyHealthy(
        nowMs: Long = clockMs(),
        maxAgeMs: Long = recentHealthyGraceMs,
    ): Boolean {
        synchronized(lock) {
            val lastOk = lastSuccessAtMs ?: return false
            return (nowMs - lastOk) < maxAgeMs
        }
    }

    fun reset() {
        synchronized(lock) {
            hasChecked = false
            lastProbeAtMs = 0L
            lastSuccessAtMs = null
            consecutiveFailures = 0
            debouncedHealthy = false
        }
    }
}

class N8nModule : Module {
    override val id: String = MODULE_ID
    override val displayName: String = "n8n"
    override val port: Int = DEFAULT_PORT
    override val category: ModuleCategory = ModuleCategory.APP
    override val startupGraceMs: Long = STARTUP_GRACE_MS
    override val typicalMemoryLabel: String = "~450–650 MB RAM"
    override val typicalCpuLabel: String = "Medium CPU"
    override val backupSpec: AppBackupSpec = AppBackupSpec(
        moduleId = MODULE_ID,
        displayName = "n8n",
        includePaths = listOf(XdgLayout.N8N_DATA_GUEST_DIR, XdgLayout.WORKFLOWS_GUEST_DIR),
        excludeSubpaths = listOf("${XdgLayout.N8N_DATA_GUEST_DIR}/.cache"),
        backupFilePrefix = "n8n-backup-",
    )

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var paths: RuntimePaths? = null

    @Volatile
    private var executor: ProotExecutor? = null

    @Volatile
    private var preferences: AppPreferences? = null

    @Volatile
    private var lastError: String? = null

    @Volatile
    private var failedReason: String? = null

    @Volatile
    private var nonRetryableFailure: Boolean = false

    @Volatile
    private var lastHealthError: String? = null

    private val installing = AtomicBoolean(false)
    private val healthTracker = HealthCheckTracker()

    override fun init(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        val runtimePaths = RuntimePaths(ctx)
        paths = runtimePaths
        executor = ProotExecutor(ctx, runtimePaths)
        preferences = AppPreferences(ctx)
    }

    override fun isInstalled(): Boolean {
        val runtimePaths = paths ?: return false
        val binFile = File(runtimePaths.rootfsDir, N8N_BIN_REL_PATH)
        val xdgMarker = XdgLayout.guestToHost(runtimePaths.rootfsDir, N8N_XDG_MARKER_GUEST_PATH)
        val legacyMarker = File(runtimePaths.rootfsDir, N8N_MARKER_REL_PATH)
        return xdgMarker.isFile || legacyMarker.isFile || binFile.exists()
    }

    override fun install() {
        val runtimePaths = paths ?: run {
            lastError = "N8nModule not initialized"
            LogStore.append(TAG, lastError.orEmpty(), LogStore.Level.ERROR)
            return
        }
        val proot = executor ?: return
        val prefs = preferences ?: return

        if (!installing.compareAndSet(false, true)) {
            LogStore.append(TAG, "n8n install already in progress", LogStore.Level.WARN)
            return
        }

        lastError = null
        failedReason = null
        try {
            val ctx = appContext
            val runInstall: () -> Unit = {
                LogStore.append(TAG, "Installing Node.js, npm, and n8n inside Alpine...", LogStore.Level.INFO)
                val rankedMirrors = runBlocking { selectFastestAlpineMirrors() }
                val primaryMirror = rankedMirrors.first()
                val fallbackMirror = rankedMirrors.getOrElse(1) { FALLBACK_ALPINE_MIRROR_BASE }
                LogStore.append(
                    TAG,
                    "Selected Alpine mirror: $primaryMirror (fallback: $fallbackMirror)",
                    LogStore.Level.INFO,
                )
                val nodeExit = runBlocking {
                    proot.execBlocking(
                        tag = TAG,
                        shellCommand = buildInstallNodeCommand(
                            primaryMirrorBase = primaryMirror,
                            fallbackMirrorBase = fallbackMirror,
                        ),
                        heartbeatIntervalMs = INSTALL_HEARTBEAT_INTERVAL_MS,
                        heartbeatMessage = { sec -> "Still preparing Node.js/npm (${sec}s elapsed)…" },
                    )
                }
                if (nodeExit != 0) {
                    throw IllegalStateException("Failed to install Node.js/npm (exit $nodeExit)")
                }

                val totalRamMb = appContext?.let { DeviceRamTuner.readTotalRamMb(it) }
                    ?: DeviceRamTuner.DEFAULT_FALLBACK_RAM_MB
                val effectiveInstallHeapMb = DeviceRamTuner.resolveNodeHeapMb(
                    configuredValue = prefs.nodeMaxOldSpaceMb,
                    totalRamMb = totalRamMb,
                )
                val installEnv = mapOf("NODE_OPTIONS" to buildNodeOptions(effectiveInstallHeapMb))
                val n8nExit = runBlocking {
                    proot.execBlocking(
                        tag = TAG,
                        shellCommand = INSTALL_N8N_COMMAND,
                        extraEnv = installEnv,
                        heartbeatIntervalMs = INSTALL_HEARTBEAT_INTERVAL_MS,
                        heartbeatMessage = { sec -> "Still installing n8n@${N8N_VERSION} (${sec}s elapsed)…" },
                    )
                }
                if (n8nExit != 0) {
                    throw IllegalStateException("Failed to install n8n via npm (exit $n8nExit)")
                }

                val markerFile = XdgLayout.guestToHost(runtimePaths.rootfsDir, N8N_XDG_MARKER_GUEST_PATH)
                markerFile.parentFile?.mkdirs()
                markerFile.writeText("installed")
                LogStore.append(TAG, "n8n installation completed", LogStore.Level.INFO)
            }
            if (ctx != null) {
                InstallNetworkGuard(ctx).withHighSpeedLocksBlocking("N8nInstall", runInstall)
            } else {
                runInstall()
            }
        } catch (e: Exception) {
            val message = e.message ?: e::class.java.simpleName
            lastError = message
            failedReason = message
            Log.e(TAG, "install() failed", e)
            LogStore.append(TAG, "n8n install failed: $message", LogStore.Level.ERROR)
        } finally {
            installing.set(false)
        }
    }

    override fun start() {
        val proot = executor ?: run {
            lastError = "N8nModule not initialized"
            failedReason = lastError
            LogStore.append(TAG, lastError.orEmpty(), LogStore.Level.ERROR)
            return
        }
        val prefs = preferences ?: return

        if (!isInstalled()) {
            val message = "n8n is not installed yet"
            lastError = message
            LogStore.append(TAG, message, LogStore.Level.WARN)
            return
        }

        if (ProcessManager.isAlive(id)) {
            LogStore.append(TAG, "n8n is already running", LogStore.Level.DEBUG)
            return
        }

        if (isPortInUse(LOCAL_HOST, port)) {
            val message = "Port $port is already in use by another process; refusing to launch a second n8n instance"
            lastError = message
            failedReason = message
            nonRetryableFailure = true
            healthTracker.reset()
            Log.e(TAG, message)
            LogStore.append(TAG, message, LogStore.Level.ERROR)
            return
        }

        lastError = null
        failedReason = null
        nonRetryableFailure = false
        lastHealthError = null
        healthTracker.reset()
        try {
            val totalRamMb = appContext?.let { DeviceRamTuner.readTotalRamMb(it) }
                ?: DeviceRamTuner.DEFAULT_FALLBACK_RAM_MB
            val effectiveHeapMb = DeviceRamTuner.resolveNodeHeapMb(
                configuredValue = prefs.nodeMaxOldSpaceMb,
                totalRamMb = totalRamMb,
            )
            val effectiveConcurrency = DeviceRamTuner.resolveConcurrency(
                configuredValue = prefs.n8nConcurrencyLimit,
                totalRamMb = totalRamMb,
            )
            val effectiveTimeoutSec = prefs.n8nExecutionTimeoutSec.coerceAtLeast(0)
            val env = buildStartEnvironment(
                port = port,
                maxOldSpaceMb = effectiveHeapMb,
                allowLanAccess = prefs.allowLanAccess,
                webhookBaseUrl = prefs.webhookBaseUrl,
                concurrencyLimit = effectiveConcurrency,
                executionTimeoutSec = effectiveTimeoutSec,
            )
            val timeoutLabel = if (effectiveTimeoutSec == 0) "off" else "${effectiveTimeoutSec}s"
            LogStore.append(
                TAG,
                "Starting n8n on port $port (heap=${effectiveHeapMb}MB, concurrency=$effectiveConcurrency, timeout=$timeoutLabel)",
                LogStore.Level.INFO,
            )
            val process = proot.spawn(
                tag = TAG,
                shellCommand = START_COMMAND,
                workDir = "/root",
                extraEnv = env,
            )
            ProcessManager.register(
                id = id,
                process = process,
                portFreeCheck = { !isPortInUse(LOCAL_HOST, port) },
                cmdlineSignature = "n8n",
            )
        } catch (e: Exception) {
            val message = e.message ?: e::class.java.simpleName
            lastError = message
            failedReason = message
            nonRetryableFailure = isFatalStartError(message)
            Log.e(TAG, "start() failed", e)
            LogStore.append(TAG, "Failed to start n8n: $message", LogStore.Level.ERROR)
        }
    }

    override fun stop() {
        Log.d(TAG, "stop() called for $displayName")
        LogStore.append(TAG, "Stopping n8n", LogStore.Level.INFO)
        val result = ProcessManager.stop(id)
        healthTracker.reset()
        lastHealthError = null
        if (result.stopped) {
            val portBusy = isPortInUse(LOCAL_HOST, port)
            if (portBusy) {
                LogStore.append(
                    TAG,
                    "No managed n8n process running, but port $port is still in use by another process",
                    LogStore.Level.WARN,
                )
            } else {
                LogStore.append(TAG, "n8n stopped cleanly (port $port free)", LogStore.Level.INFO)
            }
        } else {
            val message = "n8n did not stop cleanly: ${result.error ?: "unknown error"}"
            failedReason = message
            lastError = message
            Log.e(TAG, message)
            LogStore.append(TAG, message, LogStore.Level.ERROR)
        }
    }

    override fun isRunning(): Boolean = ProcessManager.isAlive(id)

    override fun isHealthy(): Boolean {
        val alive = isRunning()
        if (!alive) {
            healthTracker.reset()
            lastHealthError = null
        }
        return shouldReportHealthy(launchedProcessAlive = alive) {
            healthTracker.evaluate {
                val result = checkHttpHealthDetailed(healthCheckUrl(port), HEALTH_CHECK_TIMEOUT_MS)
                if (result.healthy) {
                    lastHealthError = null
                } else if (result.error != null && result.error != lastHealthError) {
                    lastHealthError = result.error
                    Log.w(TAG, "Health check failed: ${result.error}")
                    LogStore.append(TAG, "Health check failed: ${result.error}", LogStore.Level.WARN)
                }
                result.healthy
            }
        }
    }

    override fun canOpenInBrowser(): Boolean {
        return isRunning() && healthTracker.isRecentlyHealthy()
    }

    override fun markFailed(reason: String?) {
        failedReason = reason ?: "n8n failed"
    }

    override fun clearFailed() {
        failedReason = null
        nonRetryableFailure = false
        lastError = null
        lastHealthError = null
        healthTracker.reset()
    }

    override fun isFailureFatal(): Boolean = nonRetryableFailure

    override fun status(): ModuleStatus {
        return when {
            installing.get() -> ModuleStatus.INSTALLING
            failedReason != null -> ModuleStatus.FAILED
            !isInstalled() -> if (lastError != null) ModuleStatus.FAILED else ModuleStatus.NOT_INSTALLED
            isRunning() -> if (isHealthy()) ModuleStatus.RUNNING else ModuleStatus.STARTING
            lastError != null -> ModuleStatus.FAILED
            else -> ModuleStatus.STOPPED
        }
    }

    companion object {
        const val MODULE_ID = "n8n"
        const val DEFAULT_PORT = 5678
        const val HEALTH_CHECK_PATH = "/healthz"
        const val STARTUP_GRACE_MS = 600_000L
        const val HEALTH_CACHE_TTL_MS = 10_000L
        const val FAILURES_TO_LEAVE_RUNNING = 2
        const val OPEN_BUTTON_GRACE_MS = 60_000L
        private const val TAG = "n8n"
        private const val LOCAL_HOST = "127.0.0.1"
        const val HEALTH_CHECK_TIMEOUT_MS = 5_000
        const val PORT_PROBE_TIMEOUT_MS = 500
        private const val N8N_BIN_REL_PATH = "usr/local/bin/n8n"
        private const val N8N_MARKER_REL_PATH = "root/.n8n/.pocketdroid_installed"
        private const val N8N_XDG_MARKER_GUEST_PATH = "${XdgLayout.N8N_DATA_GUEST_DIR}/.pocketdroid_installed"
        const val N8N_VERSION = "2.50.16"
        const val INSTALL_HEARTBEAT_INTERVAL_MS = 15_000L
        const val N8N_USER_FOLDER = XdgLayout.N8N_DATA_GUEST_DIR
        const val N8N_FILES_DIR = XdgLayout.WORKFLOWS_GUEST_DIR
        const val NODE_COMPILE_CACHE_DIR = XdgLayout.N8N_V8_CACHE_GUEST_DIR
        const val BINARY_DATA_DIR = XdgLayout.N8N_BINARY_DATA_GUEST_DIR
        const val DEFAULT_CONCURRENCY_LIMIT = 4
        const val MIN_CONCURRENCY_LIMIT = 1
        const val MAX_CONCURRENCY_LIMIT = 10
        const val DEFAULT_EXECUTION_TIMEOUT_SEC = 1800
        const val FALLBACK_ALPINE_MIRROR_BASE =
            "https://ftp.halifax.rwth-aachen.de/alpine/${AlpineInstaller.DEFAULT_ALPINE_BRANCH}"
        val ALPINE_MIRROR_CANDIDATES: List<String> = listOf(
            "https://dl-cdn.alpinelinux.org/alpine/${AlpineInstaller.DEFAULT_ALPINE_BRANCH}",
            "https://ap.edge.kernel.org/alpine/${AlpineInstaller.DEFAULT_ALPINE_BRANCH}",
            "https://mirror.jingk.ai/alpine/${AlpineInstaller.DEFAULT_ALPINE_BRANCH}",
            FALLBACK_ALPINE_MIRROR_BASE,
        )
        const val MIRROR_PROBE_TIMEOUT_MS = 3_000
        internal const val INSTALL_N8N_COMMAND =
            "npm install -g n8n@$N8N_VERSION --omit=dev --prefer-offline --no-audit --no-fund --maxsockets=8 --loglevel=http --fetch-retries=5 --fetch-retry-mintimeout=3000 --fetch-retry-maxtimeout=20000 && npm cache clean --force"
        internal const val START_COMMAND =
            "mkdir -p $N8N_USER_FOLDER $N8N_FILES_DIR $BINARY_DATA_DIR $NODE_COMPILE_CACHE_DIR && (find $BINARY_DATA_DIR -type f -mmin +1440 -delete 2>/dev/null || true) && ([ -f $N8N_USER_FOLDER/.n8n/config ] && chmod 600 $N8N_USER_FOLDER/.n8n/config || true) && exec n8n start"

        private val SAFE_WORKFLOW_FILENAME_REGEX = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,120}\\.json$")

        internal fun sanitizeWorkflowExportFileName(raw: String): String? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.contains("..") || trimmed.contains('/') || trimmed.contains('\\')) {
                return null
            }
            return if (SAFE_WORKFLOW_FILENAME_REGEX.matches(trimmed)) trimmed else null
        }

        internal fun buildExportWorkflowsCommand(fileName: String): String {
            val safeName = requireNotNull(sanitizeWorkflowExportFileName(fileName)) {
                "Invalid workflow export file name: $fileName"
            }
            return "mkdir -p $N8N_FILES_DIR && exec n8n export:workflow --all --output=$N8N_FILES_DIR/$safeName"
        }

        internal fun buildImportWorkflowsCommand(fileName: String): String {
            val safeName = requireNotNull(sanitizeWorkflowExportFileName(fileName)) {
                "Invalid workflow import file name: $fileName"
            }
            return "exec n8n import:workflow --input=$N8N_FILES_DIR/$safeName"
        }

        internal fun buildWorkflowCliEnv(): Map<String, String> = mapOf(
            "N8N_USER_FOLDER" to N8N_USER_FOLDER,
            "N8N_RESTRICT_FILE_ACCESS_TO" to N8N_FILES_DIR,
            "N8N_DIAGNOSTICS_ENABLED" to "false",
            "N8N_METRICS" to "false",
            "NODE_OPTIONS" to buildNodeOptions(512),
        )

        internal fun buildNodeOptions(maxOldSpaceMb: Int): String =
            "--max-old-space-size=${maxOldSpaceMb.coerceAtLeast(256)} --dns-result-order=ipv4first --no-network-family-autoselection"

        internal fun rankAlpineMirrors(
            probeResults: List<Pair<String, Long?>>,
            defaultOrder: List<String> = ALPINE_MIRROR_CANDIDATES,
        ): List<String> {
            val responding = probeResults
                .filter { it.second != null && it.second!! >= 0L }
                .sortedBy { it.second!! }
                .map { it.first }
                .distinct()
            val remaining = defaultOrder.filter { it !in responding }
            return (responding + remaining).ifEmpty { defaultOrder }
        }

        internal suspend fun selectFastestAlpineMirrors(
            mirrors: List<String> = ALPINE_MIRROR_CANDIDATES,
            timeoutMs: Int = MIRROR_PROBE_TIMEOUT_MS,
        ): List<String> = coroutineScope {
            val results = mirrors.map { baseUrl ->
                async(Dispatchers.IO) {
                    baseUrl to probeMirrorLatencyMs("$baseUrl/main/aarch64/APKINDEX.tar.gz", timeoutMs)
                }
            }.awaitAll()
            rankAlpineMirrors(results, mirrors)
        }

        private fun probeMirrorLatencyMs(urlString: String, timeoutMs: Int): Long? {
            var connection: HttpURLConnection? = null
            return try {
                val startedAt = System.nanoTime()
                connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
                    requestMethod = "HEAD"
                    connectTimeout = timeoutMs
                    readTimeout = timeoutMs
                    instanceFollowRedirects = true
                }
                val code = connection.responseCode
                if (code == HttpURLConnection.HTTP_OK) {
                    ((System.nanoTime() - startedAt) / 1_000_000L).coerceAtLeast(0L)
                } else {
                    null
                }
            } catch (_: Exception) {
                null
            } finally {
                connection?.disconnect()
            }
        }

        internal fun buildInstallNodeCommand(
            resolvConfContent: String = AlpineInstaller.RESOLV_CONF_CONTENT,
            primaryMirrorBase: String = ALPINE_MIRROR_CANDIDATES.first(),
            fallbackMirrorBase: String = FALLBACK_ALPINE_MIRROR_BASE,
        ): String {
            val escapedResolv = resolvConfContent.replace("\n", "\\n")
            return """
                if command -v node >/dev/null 2>&1 && command -v npm >/dev/null 2>&1; then
                  echo "Node.js and npm already installed; skipping apk step"
                  exit 0
                fi
                [ -s /etc/resolv.conf ] || printf '$escapedResolv' > /etc/resolv.conf
                printf '%s\n' \
                  '$primaryMirrorBase/main' \
                  '$primaryMirrorBase/community' \
                  > /etc/apk/repositories
                rm -rf /tmp/apk-dl && mkdir -p /tmp/apk-dl
                if ! (apk update && apk fetch --recursive -o /tmp/apk-dl nodejs npm); then
                  echo "Primary Alpine mirror failed; switching to $fallbackMirrorBase"
                  printf '%s\n' \
                    '$fallbackMirrorBase/main' \
                    '$fallbackMirrorBase/community' \
                    > /etc/apk/repositories
                  rm -rf /tmp/apk-dl && mkdir -p /tmp/apk-dl
                  if ! (apk update && apk fetch --recursive -o /tmp/apk-dl nodejs npm); then
                    rm -rf /tmp/apk-dl
                    exit 1
                  fi
                fi
                apk add --no-cache /tmp/apk-dl/*.apk
                status=${'$'}?
                rm -rf /tmp/apk-dl
                exit ${'$'}status
            """.trimIndent()
        }

        internal fun isPortInUse(
            host: String = LOCAL_HOST,
            port: Int = DEFAULT_PORT,
            timeoutMs: Int = PORT_PROBE_TIMEOUT_MS,
        ): Boolean {
            return try {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress(host, port), timeoutMs)
                    true
                }
            } catch (_: Exception) {
                false
            }
        }

        internal fun isFatalStartError(message: String): Boolean {
            return message.startsWith("Missing/invalid in ") ||
                message.contains("Alpine rootfs is not installed", ignoreCase = true) ||
                message.contains("EADDRINUSE", ignoreCase = true) ||
                message.contains("address already in use", ignoreCase = true) ||
                message.contains("BindException", ignoreCase = true)
        }

        internal fun shouldReportHealthy(
            launchedProcessAlive: Boolean,
            evaluateHealth: () -> Boolean,
        ): Boolean {
            return launchedProcessAlive && evaluateHealth()
        }

        internal data class HealthCheckResult(
            val healthy: Boolean,
            val statusCode: Int? = null,
            val error: String? = null,
        )

        internal fun healthCheckUrl(port: Int = DEFAULT_PORT): String {
            return "http://$LOCAL_HOST:$port$HEALTH_CHECK_PATH"
        }

        internal fun isHealthyStatusCode(code: Int): Boolean = code in 200..299

        internal fun checkHttpHealthDetailed(
            urlString: String,
            timeoutMs: Int = HEALTH_CHECK_TIMEOUT_MS,
        ): HealthCheckResult {
            var connection: HttpURLConnection? = null
            return try {
                connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = timeoutMs
                    readTimeout = timeoutMs
                    instanceFollowRedirects = false
                    useCaches = false
                }
                val code = connection.responseCode
                if (isHealthyStatusCode(code)) {
                    HealthCheckResult(healthy = true, statusCode = code)
                } else {
                    HealthCheckResult(healthy = false, statusCode = code, error = "HTTP $code")
                }
            } catch (e: Exception) {
                val msg = "${e::class.java.simpleName}: ${e.message ?: "unknown error"}"
                HealthCheckResult(healthy = false, error = msg)
            } finally {
                connection?.disconnect()
            }
        }

        internal fun buildStartEnvironment(
            port: Int = DEFAULT_PORT,
            maxOldSpaceMb: Int = 1024,
            allowLanAccess: Boolean = false,
            webhookBaseUrl: String = "",
            timeZoneId: String = java.util.TimeZone.getDefault().id,
            concurrencyLimit: Int = DEFAULT_CONCURRENCY_LIMIT,
            executionTimeoutSec: Int = DEFAULT_EXECUTION_TIMEOUT_SEC,
        ): Map<String, String> = buildMap {
            val effectiveTimeZone = timeZoneId.trim().ifEmpty { "UTC" }
            val effectiveConcurrency = concurrencyLimit.coerceIn(MIN_CONCURRENCY_LIMIT, MAX_CONCURRENCY_LIMIT)
            val effectiveTimeoutSec = executionTimeoutSec.coerceAtLeast(0)
            val trimmedWebhookUrl = webhookBaseUrl.trim()
            val hasValidWebhookUrl = trimmedWebhookUrl.isNotEmpty() &&
                com.example.pocketdroid.data.LocalNetworkAddressMonitor.isValidWebhookAddress(trimmedWebhookUrl)

            put("N8N_PORT", port.toString())
            put("N8N_LISTEN_ADDRESS", if (allowLanAccess) "0.0.0.0" else "127.0.0.1")
            put("N8N_USER_FOLDER", N8N_USER_FOLDER)
            put("N8N_RESTRICT_FILE_ACCESS_TO", N8N_FILES_DIR)
            put("N8N_DEFAULT_BINARY_DATA_MODE", "filesystem")
            put("N8N_BINARY_DATA_STORAGE_PATH", BINARY_DATA_DIR)
            put("N8N_PAYLOAD_SIZE_MAX", "64")
            put("N8N_CONCURRENCY_PRODUCTION_LIMIT", effectiveConcurrency.toString())
            if (effectiveTimeoutSec > 0) {
                put("EXECUTIONS_TIMEOUT", effectiveTimeoutSec.toString())
                put("EXECUTIONS_TIMEOUT_MAX", (effectiveTimeoutSec.toLong() * 2L).toString())
            }
            put("GENERIC_TIMEZONE", effectiveTimeZone)
            put("TZ", effectiveTimeZone)
            put("N8N_SECURE_COOKIE", "false")
            put("N8N_SKIP_AUTH_ON_OAUTH_CALLBACK", "true")
            put("NODE_OPTIONS", buildNodeOptions(maxOldSpaceMb))
            put("NODE_COMPILE_CACHE", NODE_COMPILE_CACHE_DIR)
            put("DB_SQLITE_POOL_SIZE", "4")
            put("DB_SQLITE_VACUUM_ON_STARTUP", "false")
            put("N8N_PYTHON_ENABLED", "false")
            put("N8N_DISABLED_MODULES", "mcp")
            put("N8N_VERIFIED_PACKAGES_ENABLED", "false")
            put("N8N_TEMPLATES_ENABLED", "false")
            put("N8N_DIAGNOSTICS_ENABLED", "false")
            put("N8N_METRICS", "false")
            put("EXECUTIONS_DATA_PRUNE", "true")
            put("EXECUTIONS_DATA_MAX_AGE", "24")
            put("EXECUTIONS_DATA_PRUNE_MAX_COUNT", "200")
            put("EXECUTIONS_DATA_SAVE_ON_SUCCESS", "none")
            put("EXECUTIONS_DATA_SAVE_ON_PROGRESS", "false")
            put("EXECUTIONS_DATA_SAVE_ON_ERROR", "all")
            put("N8N_GRACEFUL_SHUTDOWN_TIMEOUT", "15")

            if (hasValidWebhookUrl) {
                put("N8N_WEBHOOK_URL", trimmedWebhookUrl)
                put("N8N_EDITOR_BASE_URL", trimmedWebhookUrl)
            }
        }
    }
}
