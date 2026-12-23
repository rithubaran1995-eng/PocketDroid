package com.example.pocketdroid

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.example.pocketdroid.runtime.ProcessManager
import com.example.pocketdroid.runtime.ProotExecutor
import com.example.pocketdroid.runtime.RuntimePaths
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
    override val startupGraceMs: Long = STARTUP_GRACE_MS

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
        val appContext = context.applicationContext
        val runtimePaths = RuntimePaths(appContext)
        paths = runtimePaths
        executor = ProotExecutor(appContext, runtimePaths)
        preferences = AppPreferences(appContext)
    }

    override fun isInstalled(): Boolean {
        val runtimePaths = paths ?: return false
        val binFile = File(runtimePaths.rootfsDir, N8N_BIN_REL_PATH)
        val markerFile = File(runtimePaths.rootfsDir, N8N_MARKER_REL_PATH)
        return markerFile.isFile || binFile.exists()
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
            LogStore.append(TAG, "Installing Node.js, npm, and n8n inside Alpine...", LogStore.Level.INFO)
            val nodeExit = runBlocking {
                proot.execBlocking(
                    tag = TAG,
                    shellCommand = INSTALL_NODE_COMMAND,
                )
            }
            if (nodeExit != 0) {
                throw IllegalStateException("Failed to install Node.js/npm (exit $nodeExit)")
            }

            val installEnv = mapOf("NODE_OPTIONS" to "--max-old-space-size=${prefs.nodeMaxOldSpaceMb}")
            val n8nExit = runBlocking {
                proot.execBlocking(
                    tag = TAG,
                    shellCommand = INSTALL_N8N_COMMAND,
                    extraEnv = installEnv,
                )
            }
            if (n8nExit != 0) {
                throw IllegalStateException("Failed to install n8n via npm (exit $n8nExit)")
            }

            val markerFile = File(runtimePaths.rootfsDir, N8N_MARKER_REL_PATH)
            markerFile.parentFile?.mkdirs()
            markerFile.writeText("installed")
            LogStore.append(TAG, "n8n installation completed", LogStore.Level.INFO)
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
            val env = buildStartEnvironment(
                port = port,
                maxOldSpaceMb = prefs.nodeMaxOldSpaceMb,
                allowLanAccess = prefs.allowLanAccess,
                webhookBaseUrl = prefs.webhookBaseUrl,
            )
            LogStore.append(TAG, "Starting n8n on port $port", LogStore.Level.INFO)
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
            )
        } catch (e: Exception) {
            val message = e.message ?: e::class.java.simpleName
            lastError = message
            failedReason = message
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
        const val N8N_VERSION = "2.50.16"
        private const val INSTALL_NODE_COMMAND = "apk update && apk add --no-cache nodejs npm"
        internal const val INSTALL_N8N_COMMAND =
            "npm install -g n8n@$N8N_VERSION --no-audit --no-fund --fetch-retries=5 --fetch-retry-mintimeout=5000"
        private const val START_COMMAND = "mkdir -p /root/.n8n && exec n8n start"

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
            allowLanAccess: Boolean = true,
            webhookBaseUrl: String = "",
        ): Map<String, String> = buildMap {
            put("N8N_PORT", port.toString())
            put("N8N_LISTEN_ADDRESS", if (allowLanAccess) "0.0.0.0" else "127.0.0.1")
            put("N8N_USER_FOLDER", "/root/.n8n")
            put("N8N_SECURE_COOKIE", "false")
            put("NODE_OPTIONS", "--max-old-space-size=${maxOldSpaceMb.coerceAtLeast(256)}")
            put("EXECUTIONS_DATA_PRUNE", "true")
            put("EXECUTIONS_DATA_MAX_AGE", "168")
            put("N8N_DIAGNOSTICS_ENABLED", "false")
            put("N8N_METRICS", "false")
            put("DB_SQLITE_VACUUM_ON_STARTUP", "false")

            val trimmedWebhookUrl = webhookBaseUrl.trim()
            if (trimmedWebhookUrl.isNotEmpty() &&
                com.example.pocketdroid.data.LocalNetworkAddressMonitor.isValidWebhookAddress(trimmedWebhookUrl)
            ) {
                put("N8N_WEBHOOK_URL", trimmedWebhookUrl)
                put("N8N_EDITOR_BASE_URL", trimmedWebhookUrl)
            }
        }
    }
}
