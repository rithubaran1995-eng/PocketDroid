package com.example.pocketdroid

import android.content.Context
import android.system.Os
import android.util.Log
import com.example.pocketdroid.runtime.InstallNetworkGuard
import com.example.pocketdroid.runtime.ProcessManager
import com.example.pocketdroid.runtime.ProotExecutor
import com.example.pocketdroid.runtime.RuntimePaths
import kotlinx.coroutines.runBlocking
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean

class SearxngModule : Module {
    override val id: String = MODULE_ID
    override val displayName: String = "SearXNG Search"
    override val port: Int = DEFAULT_PORT
    override val category: ModuleCategory = ModuleCategory.N8N_TOOL
    override val attachedToModuleId: String = N8nModule.MODULE_ID
    override val defaultEnabled: Boolean = false
    override val startupGraceMs: Long = STARTUP_GRACE_MS
    override val typicalMemoryLabel: String = "~120–200 MB RAM"
    override val typicalCpuLabel: String = "Low CPU"
    override val dependsOn: List<String> = emptyList()

    override val publicUrl: String?
        get() = if (isRunning()) LOCAL_URL else null

    override val statusDetail: String?
        get() = when {
            installing.get() -> "Installing SearXNG…"
            failedReason != null -> failedReason
            !isInstalled() -> "Local search engine for n8n Assistant ($LOCAL_URL)"
            isRunning() && isHealthy() -> "Running ($LOCAL_URL)"
            isRunning() -> "Starting ($LOCAL_URL)…"
            else -> "Local search engine ($LOCAL_URL)"
        }

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var paths: RuntimePaths? = null

    @Volatile
    private var executor: ProotExecutor? = null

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
    }

    override fun isInstalled(): Boolean {
        val runtimePaths = paths ?: return false
        val markerFile = File(runtimePaths.rootfsDir, MARKER_REL_PATH)
        val pythonBin = File(runtimePaths.rootfsDir, VENV_PYTHON_REL_PATH)
        val webappFile = File(runtimePaths.rootfsDir, WEBAPP_REL_PATH)
        return markerFile.isFile || (pythonBin.exists() && webappFile.isFile)
    }

    override fun install() {
        val runtimePaths = paths ?: run {
            lastError = "SearxngModule not initialized"
            LogStore.append(TAG, lastError.orEmpty(), LogStore.Level.ERROR)
            return
        }
        val proot = executor ?: return

        if (!installing.compareAndSet(false, true)) {
            LogStore.append(TAG, "SearXNG install already in progress", LogStore.Level.WARN)
            return
        }

        lastError = null
        failedReason = null
        try {
            val ctx = appContext
            val runInstall: () -> Unit = {
                LogStore.append(TAG, "Installing SearXNG inside Alpine (pinned $PINNED_COMMIT_SHORT)…", LogStore.Level.INFO)
                val exitCode = runBlocking {
                    proot.execBlocking(
                        tag = TAG,
                        shellCommand = buildInstallCommand(),
                        heartbeatIntervalMs = INSTALL_HEARTBEAT_INTERVAL_MS,
                        heartbeatMessage = { sec -> "Still installing SearXNG (${sec}s elapsed)…" },
                    )
                }
                if (exitCode != 0) {
                    throw IllegalStateException("Failed to install SearXNG (exit $exitCode)")
                }

                val markerFile = File(runtimePaths.rootfsDir, MARKER_REL_PATH)
                markerFile.parentFile?.mkdirs()
                markerFile.writeText(PINNED_COMMIT)
                LogStore.append(TAG, "SearXNG installation completed", LogStore.Level.INFO)
            }
            if (ctx != null) {
                InstallNetworkGuard(ctx).withHighSpeedLocksBlocking("SearxngInstall", runInstall)
            } else {
                runInstall()
            }
        } catch (e: Exception) {
            val message = e.message ?: e::class.java.simpleName
            lastError = message
            failedReason = message
            Log.e(TAG, "install() failed", e)
            LogStore.append(TAG, "SearXNG install failed: $message", LogStore.Level.ERROR)
        } finally {
            installing.set(false)
        }
    }

    override fun start() {
        val runtimePaths = paths ?: run {
            lastError = "SearxngModule not initialized"
            failedReason = lastError
            LogStore.append(TAG, lastError.orEmpty(), LogStore.Level.ERROR)
            return
        }
        val proot = executor ?: return

        if (!isInstalled()) {
            val message = "SearXNG is not installed yet"
            lastError = message
            LogStore.append(TAG, message, LogStore.Level.WARN)
            return
        }

        if (ProcessManager.isAlive(id)) {
            LogStore.append(TAG, "SearXNG is already running", LogStore.Level.DEBUG)
            return
        }

        if (isPortInUse(LOCAL_HOST, port)) {
            val message = "Port $port is already in use by another process; refusing to launch a second SearXNG instance"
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
            ensureSettingsFile(runtimePaths.rootfsDir)
            LogStore.append(TAG, "Starting SearXNG on $LOCAL_URL", LogStore.Level.INFO)
            val process = proot.spawn(
                tag = TAG,
                shellCommand = buildStartCommand(),
                workDir = "/root",
            )
            ProcessManager.register(
                id = id,
                process = process,
                portFreeCheck = { !isPortInUse(LOCAL_HOST, port) },
                cmdlineSignature = "searx.webapp",
            )
        } catch (e: Exception) {
            val message = e.message ?: e::class.java.simpleName
            lastError = message
            failedReason = message
            nonRetryableFailure = N8nModule.isFatalStartError(message)
            Log.e(TAG, "start() failed", e)
            LogStore.append(TAG, "Failed to start SearXNG: $message", LogStore.Level.ERROR)
        }
    }

    override fun stop() {
        Log.d(TAG, "stop() called for $displayName")
        LogStore.append(TAG, "Stopping SearXNG", LogStore.Level.INFO)
        val result = ProcessManager.stop(id)
        healthTracker.reset()
        lastHealthError = null
        if (result.stopped) {
            val portBusy = isPortInUse(LOCAL_HOST, port)
            if (portBusy) {
                LogStore.append(
                    TAG,
                    "No managed SearXNG process running, but port $port is still in use by another process",
                    LogStore.Level.WARN,
                )
            } else {
                LogStore.append(TAG, "SearXNG stopped cleanly (port $port free)", LogStore.Level.INFO)
            }
        } else {
            val message = "SearXNG did not stop cleanly: ${result.error ?: "unknown error"}"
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
        return N8nModule.shouldReportHealthy(launchedProcessAlive = alive) {
            healthTracker.evaluate {
                val result = checkSearxngHealth(LOCAL_URL, HEALTH_CHECK_TIMEOUT_MS)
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

    override fun canOpenInBrowser(): Boolean = isRunning() && healthTracker.isRecentlyHealthy()

    override fun markFailed(reason: String?) {
        failedReason = reason ?: "SearXNG failed"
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
        const val MODULE_ID = "searxng"
        const val DEFAULT_PORT = 8888
        const val LOCAL_HOST = "127.0.0.1"
        const val LOCAL_URL = "http://$LOCAL_HOST:$DEFAULT_PORT"
        const val STARTUP_GRACE_MS = 120_000L
        const val HEALTH_CHECK_TIMEOUT_MS = 3_000
        const val PORT_PROBE_TIMEOUT_MS = 500
        const val INSTALL_HEARTBEAT_INTERVAL_MS = 15_000L
        const val REPO_URL = "https://github.com/searxng/searxng.git"
        const val PINNED_COMMIT = "34c191342322802232b0769e07c3bf5c48e22a93"
        const val PINNED_COMMIT_SHORT = "34c1913"

        private const val TAG = "searxng"
        private const val MARKER_REL_PATH = "root/.searxng/.pocketdroid_installed"
        private const val SETTINGS_REL_PATH = "root/.searxng/settings.yml"
        private const val SETTINGS_GUEST_PATH = "/root/.searxng/settings.yml"
        private const val VENV_PYTHON_REL_PATH = "usr/local/searxng/venv/bin/python"
        private const val WEBAPP_REL_PATH = "usr/local/searxng/src/searx/webapp.py"
        private const val SECRET_KEY_BYTES = 32

        internal fun buildInstallCommand(pinnedCommit: String = PINNED_COMMIT): String =
            "apk add --no-cache python3 py3-pip py3-lxml py3-babel py3-yaml git gcc g++ musl-dev python3-dev libxml2-dev libxslt-dev libffi-dev openssl-dev && " +
                "rm -rf /usr/local/searxng/src /usr/local/searxng/venv && " +
                "mkdir -p /usr/local/searxng /root/.searxng && " +
                "git init /usr/local/searxng/src && " +
                "git -C /usr/local/searxng/src remote add origin $REPO_URL && " +
                "git -C /usr/local/searxng/src fetch --depth 1 origin $pinnedCommit && " +
                "git -C /usr/local/searxng/src checkout FETCH_HEAD && " +
                "python3 -m venv --system-site-packages /usr/local/searxng/venv && " +
                "/usr/local/searxng/venv/bin/pip install --no-cache-dir -U pip setuptools wheel msgspec typing-extensions pybind11 && " +
                "/usr/local/searxng/venv/bin/pip install --no-cache-dir --use-pep517 --no-build-isolation -e /usr/local/searxng/src && " +
                "rm -rf /root/.cache/pip"

        internal fun buildStartCommand(): String =
            "export SEARXNG_SETTINGS_PATH=$SETTINGS_GUEST_PATH && exec /usr/local/searxng/venv/bin/python -m searx.webapp"

        internal fun generateSecretKey(random: SecureRandom = SecureRandom()): String {
            val bytes = ByteArray(SECRET_KEY_BYTES)
            random.nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(it) }
        }

        internal fun buildSettingsYaml(secretKey: String = generateSecretKey()): String {
            require(secretKey.isNotBlank() && !secretKey.contains('"') && !secretKey.contains('\n')) {
                "Invalid SearXNG secret key"
            }
            return """
                use_default_settings: true
                server:
                  secret_key: "$secretKey"
                  bind_address: "127.0.0.1"
                  port: $DEFAULT_PORT
                  limiter: false
                  public_instance: false
                search:
                  formats:
                    - html
                    - json
            """.trimIndent() + "\n"
        }

        internal fun ensureSettingsFile(rootfsDir: File): File {
            val settingsFile = File(rootfsDir, SETTINGS_REL_PATH)
            if (settingsFile.isFile && settingsFile.length() > 0L) {
                return settingsFile
            }
            writeOwnerOnlyFile(settingsFile, buildSettingsYaml(generateSecretKey()))
            return settingsFile
        }

        private fun writeOwnerOnlyFile(file: File, content: String) {
            val parent = file.parentFile
            if (parent != null) {
                parent.mkdirs()
                parent.setReadable(false, false)
                parent.setReadable(true, true)
                parent.setWritable(false, false)
                parent.setWritable(true, true)
                parent.setExecutable(false, false)
                parent.setExecutable(true, true)
                runCatching { Os.chmod(parent.absolutePath, 448) } // 0700
            }
            if (file.exists()) file.delete()
            file.createNewFile()
            file.setReadable(false, false)
            file.setReadable(true, true)
            file.setWritable(false, false)
            file.setWritable(true, true)
            file.setExecutable(false, false)
            runCatching { Os.chmod(file.absolutePath, 384) } // 0600
            file.writeText(content, Charsets.UTF_8)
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

        internal fun checkSearxngHealth(
            baseUrl: String = LOCAL_URL,
            timeoutMs: Int = HEALTH_CHECK_TIMEOUT_MS,
        ): N8nModule.Companion.HealthCheckResult {
            val cleanBase = baseUrl.trimEnd('/')
            val healthz = N8nModule.checkHttpHealthDetailed("$cleanBase/healthz", timeoutMs)
            if (healthz.healthy) return healthz
            if (healthz.statusCode == HttpURLConnection.HTTP_NOT_FOUND) {
                val root = N8nModule.checkHttpHealthDetailed("$cleanBase/", timeoutMs)
                return if (root.statusCode == HttpURLConnection.HTTP_OK) {
                    N8nModule.Companion.HealthCheckResult(healthy = true, statusCode = HttpURLConnection.HTTP_OK)
                } else {
                    root
                }
            }
            return healthz
        }
    }
}
