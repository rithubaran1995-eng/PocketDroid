package com.example.pocketdroid

import android.content.Context
import android.system.Os
import android.util.Log
import com.example.pocketdroid.runtime.ProcessManager
import com.example.pocketdroid.runtime.ProotExecutor
import com.example.pocketdroid.runtime.RuntimePaths
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

class CloudflareTunnelModule : Module {
    override val id: String = MODULE_ID
    override val displayName: String = "Cloudflare Tunnel"
    override val category: ModuleCategory = ModuleCategory.NETWORKING
    override val defaultEnabled: Boolean = false
    override val startupGraceMs: Long = STARTUP_GRACE_MS
    override val typicalMemoryLabel: String = "~45–75 MB RAM"
    override val typicalCpuLabel: String = "Low CPU"
    override val dependsOn: List<String>
        get() = if (port == N8nModule.DEFAULT_PORT) listOf(N8nModule.MODULE_ID) else emptyList()

    override val port: Int
        get() = preferences?.cloudflaredTargetPort ?: N8nModule.DEFAULT_PORT

    override val publicUrl: String?
        get() = if (isRunning()) quickTunnelUrl else null

    override val statusDetail: String?
        get() {
            val hasToken = preferences?.cloudflaredToken?.isNotBlank() == true
            val targetPort = port
            val modeLabel = if (hasToken) "Named tunnel" else "Quick tunnel → localhost:$targetPort"
            return when {
                installing.get() -> "Downloading cloudflared…"
                failedReason != null -> failedReason
                !isInstalled() -> "Installs cloudflared (linux-arm64) into Alpine"
                isRunning() && quickTunnelUrl != null -> "Active ($modeLabel)"
                isRunning() && connectionRegistered -> "Connected (Named tunnel)"
                isRunning() -> "Connecting ($modeLabel)…"
                else -> modeLabel
            }
        }

    @Volatile
    private var paths: RuntimePaths? = null

    @Volatile
    private var executor: ProotExecutor? = null

    @Volatile
    private var preferences: AppPreferences? = null

    @Volatile
    private var quickTunnelUrl: String? = null

    @Volatile
    private var connectionRegistered: Boolean = false

    @Volatile
    private var lastError: String? = null

    @Volatile
    private var failedReason: String? = null

    @Volatile
    private var usingNamedTunnel: Boolean = false

    private val installing = AtomicBoolean(false)

    override fun init(context: Context) {
        val appContext = context.applicationContext
        val runtimePaths = RuntimePaths(appContext)
        paths = runtimePaths
        executor = ProotExecutor(appContext, runtimePaths)
        preferences = AppPreferences(appContext)
        if (!isRunning()) {
            runCatching {
                val tokenFile = File(runtimePaths.rootfsDir, TOKEN_FILE_REL_PATH)
                if (tokenFile.exists()) tokenFile.delete()
            }
        }
    }

    override fun isInstalled(): Boolean {
        val runtimePaths = paths ?: return false
        val binFile = File(runtimePaths.rootfsDir, CLOUDFLARED_BIN_REL_PATH)
        val markerFile = File(runtimePaths.rootfsDir, CLOUDFLARED_MARKER_REL_PATH)
        return markerFile.isFile || binFile.exists()
    }

    override fun install() {
        val runtimePaths = paths ?: run {
            lastError = "CloudflareTunnelModule not initialized"
            LogStore.append(TAG, lastError.orEmpty(), LogStore.Level.ERROR)
            return
        }
        val proot = executor ?: return

        if (!installing.compareAndSet(false, true)) {
            LogStore.append(TAG, "cloudflared install already in progress", LogStore.Level.WARN)
            return
        }

        lastError = null
        failedReason = null
        try {
            LogStore.append(TAG, "Installing cloudflared (linux-arm64) inside Alpine...", LogStore.Level.INFO)
            val exitCode = runBlocking {
                proot.execBlocking(
                    tag = TAG,
                    shellCommand = buildInstallCommand(),
                )
            }
            if (exitCode != 0) {
                throw IllegalStateException("Failed to install cloudflared (exit $exitCode)")
            }

            val markerFile = File(runtimePaths.rootfsDir, CLOUDFLARED_MARKER_REL_PATH)
            markerFile.parentFile?.mkdirs()
            markerFile.writeText("installed")
            LogStore.append(TAG, "cloudflared installation completed", LogStore.Level.INFO)
        } catch (e: Exception) {
            val message = e.message ?: e::class.java.simpleName
            lastError = message
            failedReason = message
            Log.e(TAG, "install() failed", e)
            LogStore.append(TAG, "cloudflared install failed: $message", LogStore.Level.ERROR)
        } finally {
            installing.set(false)
        }
    }

    override fun start() {
        val runtimePaths = paths ?: run {
            lastError = "CloudflareTunnelModule not initialized"
            failedReason = lastError
            LogStore.append(TAG, lastError.orEmpty(), LogStore.Level.ERROR)
            return
        }
        val proot = executor ?: return
        val prefs = preferences ?: return

        if (!isInstalled()) {
            val message = "cloudflared is not installed yet"
            lastError = message
            LogStore.append(TAG, message, LogStore.Level.WARN)
            return
        }

        if (ProcessManager.isAlive(id)) {
            LogStore.append(TAG, "cloudflared is already running", LogStore.Level.DEBUG)
            return
        }

        lastError = null
        failedReason = null
        quickTunnelUrl = null
        connectionRegistered = false

        val token = prefs.cloudflaredToken.trim()
        val targetPort = prefs.cloudflaredTargetPort.coerceIn(1, 65535)
        val useTokenFile = token.isNotEmpty()
        usingNamedTunnel = useTokenFile

        val tokenFile = File(runtimePaths.rootfsDir, TOKEN_FILE_REL_PATH)
        try {
            if (tokenFile.exists()) {
                tokenFile.delete()
            }
            if (useTokenFile) {
                writeOwnerOnlyFile(tokenFile, token)
                LogStore.append(TAG, "Starting Cloudflare named tunnel (token read from protected file)", LogStore.Level.INFO)
            } else {
                LogStore.append(TAG, "Starting Cloudflare quick tunnel to http://127.0.0.1:$targetPort", LogStore.Level.INFO)
            }

            val process = proot.spawn(
                tag = TAG,
                shellCommand = buildStartCommand(targetPort = targetPort, useTokenFile = useTokenFile),
                workDir = "/root",
                onOutputLine = { line -> handleOutputLine(line) },
            )
            ProcessManager.register(
                id = id,
                process = process,
                cmdlineSignature = "cloudflared",
            )
        } catch (e: Exception) {
            runCatching { if (tokenFile.exists()) tokenFile.delete() }
            val message = e.message ?: e::class.java.simpleName
            lastError = message
            failedReason = message
            Log.e(TAG, "start() failed", e)
            LogStore.append(TAG, "Failed to start cloudflared: $message", LogStore.Level.ERROR)
        }
    }

    override fun stop() {
        Log.d(TAG, "stop() called for $displayName")
        LogStore.append(TAG, "Stopping cloudflared", LogStore.Level.INFO)
        val result = ProcessManager.stop(id)
        quickTunnelUrl = null
        connectionRegistered = false
        // Always remove ephemeral plaintext token file when stopping the tunnel.
        paths?.let { runtimePaths ->
            runCatching {
                val tokenFile = File(runtimePaths.rootfsDir, TOKEN_FILE_REL_PATH)
                if (tokenFile.exists()) tokenFile.delete()
            }
        }
        if (result.stopped) {
            LogStore.append(TAG, "cloudflared stopped cleanly", LogStore.Level.INFO)
        } else {
            val message = "cloudflared did not stop cleanly: ${result.error ?: "unknown error"}"
            failedReason = message
            lastError = message
            Log.e(TAG, message)
            LogStore.append(TAG, message, LogStore.Level.ERROR)
        }
    }

    override fun isRunning(): Boolean = ProcessManager.isAlive(id)

    override fun isHealthy(): Boolean {
        if (!isRunning()) return false
        return if (usingNamedTunnel) connectionRegistered else quickTunnelUrl != null
    }

    override fun canOpenInBrowser(): Boolean = isRunning() && quickTunnelUrl != null

    override fun markFailed(reason: String?) {
        failedReason = reason ?: "Cloudflare Tunnel failed"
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
        if (!usingNamedTunnel && quickTunnelUrl == null) {
            val url = parseQuickTunnelUrl(line)
            if (url != null) {
                quickTunnelUrl = url
                LogStore.append(TAG, "Quick tunnel URL ready: $url", LogStore.Level.INFO)
            }
        }
        if (isConnectionRegisteredLine(line)) {
            connectionRegistered = true
        }
    }

    companion object {
        const val MODULE_ID = "cloudflared"
        const val STARTUP_GRACE_MS = 90_000L
        const val PINNED_VERSION = "2026.12.2"
        const val PINNED_SHA256 = "4dcab96c353485a9b7f3919c2762f2875560553469460c821a696b6f16e2d947"
        const val DOWNLOAD_URL =
            "https://github.com/cloudflare/cloudflared/releases/download/$PINNED_VERSION/cloudflared-linux-arm64"

        private const val TAG = "cloudflared"
        private const val CLOUDFLARED_BIN_REL_PATH = "usr/local/bin/cloudflared"
        private const val CLOUDFLARED_MARKER_REL_PATH = "root/.cloudflared/.pocketdroid_installed"
        private const val TOKEN_FILE_REL_PATH = "root/.cloudflared/token"
        private const val TOKEN_FILE_GUEST_PATH = "/root/.cloudflared/token"
        private val QUICK_TUNNEL_URL_REGEX = Regex("""https://[a-z0-9-]+\.trycloudflare\.com""", RegexOption.IGNORE_CASE)

        internal fun buildInstallCommand(): String =
            "apk add --no-cache ca-certificates wget && " +
                "mkdir -p /root/.cloudflared && " +
                "wget -q --tries=3 --timeout=30 -O /usr/local/bin/cloudflared.tmp $DOWNLOAD_URL && " +
                "echo '$PINNED_SHA256  /usr/local/bin/cloudflared.tmp' | sha256sum -c - && " +
                "chmod +x /usr/local/bin/cloudflared.tmp && " +
                "mv /usr/local/bin/cloudflared.tmp /usr/local/bin/cloudflared && " +
                "/usr/local/bin/cloudflared --version || (rm -f /usr/local/bin/cloudflared.tmp; exit 1)"

        internal fun buildStartCommand(targetPort: Int, useTokenFile: Boolean): String {
            return if (useTokenFile) {
                "chmod 600 $TOKEN_FILE_GUEST_PATH && " +
                    "exec /usr/local/bin/cloudflared tunnel --no-autoupdate --protocol http2 run --token-file $TOKEN_FILE_GUEST_PATH"
            } else {
                val safePort = targetPort.coerceIn(1, 65535)
                "exec /usr/local/bin/cloudflared tunnel --no-autoupdate --protocol http2 --url http://127.0.0.1:$safePort"
            }
        }

        internal fun parseQuickTunnelUrl(line: String): String? {
            return QUICK_TUNNEL_URL_REGEX.find(line)?.value?.lowercase()
        }

        internal fun isConnectionRegisteredLine(line: String): Boolean {
            return line.contains("Registered tunnel connection", ignoreCase = true)
        }

        internal fun validateToken(raw: String): String? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null
            if (trimmed.any { it.isWhitespace() }) {
                return "Tunnel token cannot contain spaces or line breaks."
            }
            return null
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
            file.writeText(content)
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
