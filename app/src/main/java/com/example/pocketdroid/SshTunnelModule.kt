package com.example.pocketdroid

import android.content.Context
import android.util.Log
import com.example.pocketdroid.runtime.ProcessManager
import com.example.pocketdroid.runtime.ProotExecutor
import com.example.pocketdroid.runtime.RuntimePaths
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

class SshTunnelModule : Module {
    override val id: String = MODULE_ID
    override val displayName: String = "SSH Tunnel"
    override val category: ModuleCategory = ModuleCategory.NETWORKING
    override val defaultEnabled: Boolean = false
    override val startupGraceMs: Long = STARTUP_GRACE_MS
    override val typicalMemoryLabel: String = "~45 MB RAM"
    override val typicalCpuLabel: String = "Low CPU"
    override val dependsOn: List<String>
        get() = if (port == N8nModule.DEFAULT_PORT) listOf(N8nModule.MODULE_ID) else emptyList()

    override val port: Int
        get() = preferences?.sshTunnelTargetPort ?: N8nModule.DEFAULT_PORT

    override val publicUrl: String?
        get() = if (isRunning()) tunnelUrl else null

    override val statusDetail: String?
        get() {
            val provider = providerLabel(preferences?.sshTunnelProvider ?: PROVIDER_PINGGY)
            val targetPort = port
            return when {
                installing.get() -> "Installing openssh-client…"
                failedReason != null -> failedReason
                !isInstalled() -> "Zero-account HTTPS tunnel ($provider, ~2 MB)"
                isRunning() && tunnelUrl != null -> "Active ($provider → localhost:$targetPort)"
                isRunning() -> "Connecting ($provider → localhost:$targetPort)…"
                else -> "$provider → localhost:$targetPort"
            }
        }

    @Volatile
    private var paths: RuntimePaths? = null

    @Volatile
    private var executor: ProotExecutor? = null

    @Volatile
    private var preferences: AppPreferences? = null

    @Volatile
    private var tunnelUrl: String? = null

    @Volatile
    private var lastError: String? = null

    @Volatile
    private var failedReason: String? = null

    private val installing = AtomicBoolean(false)

    override fun init(context: Context) {
        val appContext = context.applicationContext
        val runtimePaths = RuntimePaths(appContext)
        paths = runtimePaths
        executor = ProotExecutor(appContext, runtimePaths)
        preferences = AppPreferences(appContext)
    }

    override fun isInstalled(): Boolean {
        val runtimePaths = paths ?: return false
        val binFile = File(runtimePaths.rootfsDir, SSH_BIN_REL_PATH)
        val markerFile = File(runtimePaths.rootfsDir, SSH_MARKER_REL_PATH)
        return markerFile.isFile || binFile.exists()
    }

    override fun install() {
        val runtimePaths = paths ?: run {
            lastError = "SshTunnelModule not initialized"
            LogStore.append(TAG, lastError.orEmpty(), LogStore.Level.ERROR)
            return
        }
        val proot = executor ?: return

        if (!installing.compareAndSet(false, true)) {
            LogStore.append(TAG, "openssh-client install already in progress", LogStore.Level.WARN)
            return
        }

        lastError = null
        failedReason = null
        try {
            LogStore.append(TAG, "Installing openssh-client inside Alpine...", LogStore.Level.INFO)
            val exitCode = runBlocking {
                proot.execBlocking(
                    tag = TAG,
                    shellCommand = INSTALL_COMMAND,
                )
            }
            if (exitCode != 0) {
                throw IllegalStateException("Failed to install openssh-client (exit $exitCode)")
            }

            val markerFile = File(runtimePaths.rootfsDir, SSH_MARKER_REL_PATH)
            markerFile.parentFile?.mkdirs()
            markerFile.writeText("installed")
            LogStore.append(TAG, "openssh-client installation completed", LogStore.Level.INFO)
        } catch (e: Exception) {
            val message = e.message ?: e::class.java.simpleName
            lastError = message
            failedReason = message
            Log.e(TAG, "install() failed", e)
            LogStore.append(TAG, "SSH tunnel install failed: $message", LogStore.Level.ERROR)
        } finally {
            installing.set(false)
        }
    }

    override fun start() {
        val proot = executor ?: run {
            lastError = "SshTunnelModule not initialized"
            failedReason = lastError
            LogStore.append(TAG, lastError.orEmpty(), LogStore.Level.ERROR)
            return
        }
        val prefs = preferences ?: return

        if (!isInstalled()) {
            val message = "openssh-client is not installed yet"
            lastError = message
            LogStore.append(TAG, message, LogStore.Level.WARN)
            return
        }

        if (ProcessManager.isAlive(id)) {
            LogStore.append(TAG, "SSH tunnel is already running", LogStore.Level.DEBUG)
            return
        }

        lastError = null
        failedReason = null
        tunnelUrl = null

        val provider = normalizeProvider(prefs.sshTunnelProvider)
        val targetPort = prefs.sshTunnelTargetPort.coerceIn(1, 65535)

        try {
            LogStore.append(
                TAG,
                "Starting ${providerLabel(provider)} tunnel to http://127.0.0.1:$targetPort",
                LogStore.Level.INFO,
            )
            val process = proot.spawn(
                tag = TAG,
                shellCommand = buildStartCommand(provider = provider, targetPort = targetPort),
                workDir = "/root",
                onOutputLine = { line -> handleOutputLine(line) },
            )
            ProcessManager.register(
                id = id,
                process = process,
                cmdlineSignature = "ssh",
            )
        } catch (e: Exception) {
            val message = e.message ?: e::class.java.simpleName
            lastError = message
            failedReason = message
            Log.e(TAG, "start() failed", e)
            LogStore.append(TAG, "Failed to start SSH tunnel: $message", LogStore.Level.ERROR)
        }
    }

    override fun stop() {
        Log.d(TAG, "stop() called for $displayName")
        LogStore.append(TAG, "Stopping SSH tunnel", LogStore.Level.INFO)
        val result = ProcessManager.stop(id)
        tunnelUrl = null
        if (result.stopped) {
            LogStore.append(TAG, "SSH tunnel stopped cleanly", LogStore.Level.INFO)
        } else {
            val message = "SSH tunnel did not stop cleanly: ${result.error ?: "unknown error"}"
            failedReason = message
            lastError = message
            Log.e(TAG, message)
            LogStore.append(TAG, message, LogStore.Level.ERROR)
        }
    }

    override fun isRunning(): Boolean = ProcessManager.isAlive(id)

    override fun isHealthy(): Boolean = isRunning() && tunnelUrl != null

    override fun canOpenInBrowser(): Boolean = isRunning() && tunnelUrl != null

    override fun markFailed(reason: String?) {
        failedReason = reason ?: "SSH tunnel failed"
    }

    override fun clearFailed() {
        failedReason = null
        lastError = null
    }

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

    private fun handleOutputLine(line: String) {
        val current = tunnelUrl
        if (current != null && isTunnelRemovedLine(line, current)) {
            tunnelUrl = null
            LogStore.append(TAG, "SSH tunnel URL rotated/removed: $current", LogStore.Level.INFO)
            return
        }
        val url = parseTunnelUrl(line)
        if (url != null && url != current) {
            tunnelUrl = url
            val label = if (current == null) "ready" else "updated"
            LogStore.append(TAG, "SSH tunnel URL $label: $url", LogStore.Level.INFO)
        }
    }

    companion object {
        const val MODULE_ID = "ssh_tunnel"
        const val PROVIDER_LOCALHOST_RUN = "localhost_run"
        const val PROVIDER_PINGGY = "pinggy"
        const val STARTUP_GRACE_MS = 45_000L

        internal const val INSTALL_COMMAND = "apk add --no-cache openssh-client && ssh -V"
        private const val TAG = "ssh-tunnel"
        private const val SSH_BIN_REL_PATH = "usr/bin/ssh"
        private const val SSH_MARKER_REL_PATH = "root/.pocketdroid_ssh_tunnel_installed"

        private val LHR_URL_REGEX = Regex(
            """https://[a-z0-9-]+(?:\.[a-z0-9-]+)*\.lhr\.life""",
            RegexOption.IGNORE_CASE,
        )
        private val PINGGY_URL_REGEX = Regex(
            """https://[a-z0-9-]+\.(?:[a-z0-9-]+\.)*(?:free\.pinggy\.link|pinggy-free\.link|pinggy\.link)""",
            RegexOption.IGNORE_CASE,
        )

        fun normalizeProvider(raw: String): String {
            return if (raw == PROVIDER_LOCALHOST_RUN) PROVIDER_LOCALHOST_RUN else PROVIDER_PINGGY
        }

        fun providerLabel(provider: String): String {
            return when (normalizeProvider(provider)) {
                PROVIDER_PINGGY -> "pinggy.io"
                else -> "localhost.run"
            }
        }

        internal fun buildStartCommand(provider: String, targetPort: Int): String {
            val safePort = targetPort.coerceIn(1, 65535)
            val sshSetup = "mkdir -p /root/.ssh && chmod 700 /root/.ssh && "
            val hostKeyOpts = "-o StrictHostKeyChecking=accept-new -o UserKnownHostsFile=/root/.ssh/pocketdroid_known_hosts "
            return when (normalizeProvider(provider)) {
                PROVIDER_PINGGY ->
                    sshSetup +
                        "exec ssh -T -p 443 " +
                        hostKeyOpts +
                        "-o ServerAliveInterval=30 " +
                        "-o ServerAliveCountMax=3 " +
                        "-o ExitOnForwardFailure=yes " +
                        "-R 0:127.0.0.1:$safePort free.pinggy.io"
                else ->
                    sshSetup +
                        "exec ssh -T " +
                        hostKeyOpts +
                        "-o ServerAliveInterval=30 " +
                        "-o ServerAliveCountMax=3 " +
                        "-o ExitOnForwardFailure=yes " +
                        "-R 80:127.0.0.1:$safePort nokey@localhost.run"
            }
        }

        internal fun parseTunnelUrl(line: String): String? {
            if (line.contains("removed", ignoreCase = true)) return null
            return LHR_URL_REGEX.find(line)?.value?.lowercase()
                ?: PINGGY_URL_REGEX.find(line)?.value?.lowercase()
        }

        internal fun isTunnelRemovedLine(line: String, activeUrl: String): Boolean {
            if (!line.contains("removed", ignoreCase = true)) return false
            val host = activeUrl.removePrefix("https://").removePrefix("http://").substringBefore('/')
            return host.isNotEmpty() && line.contains(host, ignoreCase = true)
        }

        internal fun validateTargetPort(raw: String): String? {
            val parsed = raw.trim().toIntOrNull()
                ?: return "Enter a valid port number (1–65535)."
            if (parsed !in 1..65535) {
                return "Port must be between 1 and 65535."
            }
            return null
        }
    }
}
