package com.example.pocketdroid

import android.content.Context
import android.system.Os
import android.util.Log
import com.example.pocketdroid.network.RouteCheckKind
import com.example.pocketdroid.network.RouteCheckResult
import com.example.pocketdroid.network.RouteVerifier
import com.example.pocketdroid.runtime.ProcessManager
import com.example.pocketdroid.runtime.ProotExecutor
import com.example.pocketdroid.runtime.RuntimePaths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.net.URI
import java.util.concurrent.atomic.AtomicBoolean

class TailscaleModule : Module {
    override val id: String = MODULE_ID
    override val displayName: String = "Tailscale"
    override val category: ModuleCategory = ModuleCategory.NETWORKING
    override val defaultEnabled: Boolean = false
    override val startupGraceMs: Long = STARTUP_GRACE_MS
    override val typicalMemoryLabel: String = "~50–80 MB RAM"
    override val typicalCpuLabel: String = "Low CPU"
    override val dependsOn: List<String>
        get() = if (port == N8nModule.DEFAULT_PORT) listOf(N8nModule.MODULE_ID) else emptyList()

    override val port: Int
        get() = preferences?.tailscaleTargetPort ?: N8nModule.DEFAULT_PORT

    override val publicUrl: String?
        get() {
            val ip = tailscaleIpv4 ?: return null
            return if (isRunning()) "http://$ip:$port" else null
        }

    override val authUrl: String?
        get() = if (isRunning() && tailscaleIpv4 == null) loginUrl else null

    override val statusDetail: String?
        get() = when {
            installing.get() -> "Installing tailscale via apk…"
            failedReason != null -> failedReason
            !isInstalled() -> "Installs tailscale inside Alpine (userspace networking)"
            isRunning() && tailscaleIpv4 != null -> {
                val dns = magicDnsHost?.let { " • $it" }.orEmpty()
                "Connected ($tailscaleIpv4$dns)"
            }
            isRunning() && loginUrl != null -> "Sign in required to join your tailnet"
            isRunning() -> "Starting tailscaled…"
            else -> "Userspace networking (no VPN slot)"
        }

    @Volatile
    private var paths: RuntimePaths? = null

    @Volatile
    private var executor: ProotExecutor? = null

    @Volatile
    private var preferences: AppPreferences? = null

    @Volatile
    private var tailscaleIpv4: String? = null

    @Volatile
    private var magicDnsHost: String? = null

    @Volatile
    private var loginUrl: String? = null

    @Volatile
    private var lastError: String? = null

    @Volatile
    private var failedReason: String? = null

    @Volatile
    private var nonRetryableFailure: Boolean = false

    private val installing = AtomicBoolean(false)

    override fun init(context: Context) {
        val appContext = context.applicationContext
        val runtimePaths = RuntimePaths(appContext)
        paths = runtimePaths
        executor = ProotExecutor(appContext, runtimePaths)
        preferences = AppPreferences(appContext)
        if (!isRunning()) {
            runCatching {
                val authKeyFile = File(runtimePaths.rootfsDir, AUTH_KEY_REL_PATH)
                if (authKeyFile.exists()) authKeyFile.delete()
            }
        }
    }

    override fun isInstalled(): Boolean {
        val runtimePaths = paths ?: return false
        val binFile = File(runtimePaths.rootfsDir, TAILSCALE_BIN_REL_PATH)
        val daemonFile = File(runtimePaths.rootfsDir, TAILSCALED_BIN_REL_PATH)
        val markerFile = File(runtimePaths.rootfsDir, TAILSCALE_MARKER_REL_PATH)
        return markerFile.isFile || (binFile.exists() && daemonFile.exists())
    }

    override fun install() {
        val runtimePaths = paths ?: run {
            lastError = "TailscaleModule not initialized"
            LogStore.append(TAG, lastError.orEmpty(), LogStore.Level.ERROR)
            return
        }
        val proot = executor ?: return

        if (!installing.compareAndSet(false, true)) {
            LogStore.append(TAG, "tailscale install already in progress", LogStore.Level.WARN)
            return
        }

        lastError = null
        failedReason = null
        try {
            Log.i(TAG, "Installing tailscale inside Alpine...")
            LogStore.append(TAG, "Installing tailscale inside Alpine...", LogStore.Level.INFO)
            val exitCode = runBlocking {
                proot.execBlocking(
                    tag = TAG,
                    shellCommand = INSTALL_COMMAND,
                )
            }
            if (exitCode != 0) {
                throw IllegalStateException("Failed to install tailscale (exit $exitCode)")
            }

            val markerFile = File(runtimePaths.rootfsDir, TAILSCALE_MARKER_REL_PATH)
            markerFile.parentFile?.mkdirs()
            markerFile.writeText("installed")
            Log.i(TAG, "tailscale installation completed")
            LogStore.append(TAG, "tailscale installation completed", LogStore.Level.INFO)
        } catch (e: Exception) {
            val message = e.message ?: e::class.java.simpleName
            lastError = message
            failedReason = message
            Log.e(TAG, "install() failed", e)
            LogStore.append(TAG, "tailscale install failed: $message", LogStore.Level.ERROR)
        } finally {
            installing.set(false)
        }
    }

    override fun start() {
        val runtimePaths = paths ?: run {
            lastError = "TailscaleModule not initialized"
            failedReason = lastError
            LogStore.append(TAG, lastError.orEmpty(), LogStore.Level.ERROR)
            return
        }
        val proot = executor ?: return
        val prefs = preferences ?: return

        if (!isInstalled()) {
            val message = "tailscale is not installed yet"
            lastError = message
            LogStore.append(TAG, message, LogStore.Level.WARN)
            return
        }

        if (ProcessManager.isAlive(id)) {
            LogStore.append(TAG, "tailscaled is already running", LogStore.Level.DEBUG)
            return
        }

        lastError = null
        failedReason = null
        nonRetryableFailure = false
        tailscaleIpv4 = null
        magicDnsHost = null
        loginUrl = null

        val loginServer = prefs.tailscaleLoginServer.trim()
        val serverError = validateLoginServer(loginServer)
        if (serverError != null) {
            failedReason = serverError
            lastError = serverError
            LogStore.append(TAG, "Invalid Tailscale login server: $serverError", LogStore.Level.ERROR)
            return
        }

        val authKey = prefs.tailscaleAuthKey.trim()
        val useAuthKeyFile = authKey.isNotEmpty()
        val authKeyFile = File(runtimePaths.rootfsDir, AUTH_KEY_REL_PATH)

        try {
            // Always remove any stale auth key left over from a prior force-kill.
            if (authKeyFile.exists()) authKeyFile.delete()
            if (useAuthKeyFile) {
                writeOwnerOnlyFile(authKeyFile, authKey)
                LogStore.append(
                    TAG,
                    "Starting tailscaled (--tun=userspace-networking) with encrypted auth key",
                    LogStore.Level.INFO,
                )
            } else {
                LogStore.append(
                    TAG,
                    "Starting tailscaled (--tun=userspace-networking)",
                    LogStore.Level.INFO,
                )
            }

            val process = proot.spawn(
                tag = TAG,
                shellCommand = buildStartCommand(
                    loginServer = loginServer,
                    useAuthKeyFile = useAuthKeyFile,
                ),
                workDir = "/root",
                onOutputLine = { line -> handleOutputLine(line) },
            )
            ProcessManager.register(
                id = id,
                process = process,
                cmdlineSignature = "tailscaled",
            )
        } catch (e: Exception) {
            if (authKeyFile.exists()) authKeyFile.delete()
            val message = e.message ?: e::class.java.simpleName
            lastError = message
            failedReason = message
            Log.e(TAG, "start() failed", e)
            LogStore.append(TAG, "Failed to start tailscaled: $message", LogStore.Level.ERROR)
        }
    }

    override fun stop() {
        Log.i(TAG, "stop() called for $displayName")
        LogStore.append(TAG, "Stopping tailscaled", LogStore.Level.INFO)
        val result = ProcessManager.stop(id, gracePeriodMs = 8_000L)
        tailscaleIpv4 = null
        magicDnsHost = null
        loginUrl = null
        paths?.let { runtimePaths ->
            runCatching {
                val authKeyFile = File(runtimePaths.rootfsDir, AUTH_KEY_REL_PATH)
                if (authKeyFile.exists()) authKeyFile.delete()
                val sockFile = File(runtimePaths.rootfsDir, SOCKET_REL_PATH)
                if (sockFile.exists()) sockFile.delete()
            }
        }
        if (result.stopped) {
            Log.i(TAG, "tailscaled stopped cleanly")
            LogStore.append(TAG, "tailscaled stopped cleanly", LogStore.Level.INFO)
        } else {
            val message = "tailscaled did not stop cleanly: ${result.error ?: "unknown error"}"
            failedReason = message
            lastError = message
            Log.e(TAG, message)
            LogStore.append(TAG, message, LogStore.Level.ERROR)
        }
    }

    override fun isRunning(): Boolean = ProcessManager.isAlive(id)

    override fun isHealthy(): Boolean = isRunning() && tailscaleIpv4 != null

    override fun canOpenInBrowser(): Boolean = isRunning() && tailscaleIpv4 != null

    override fun markFailed(reason: String?) {
        failedReason = reason ?: "Tailscale failed"
    }

    override fun clearFailed() {
        failedReason = null
        lastError = null
        nonRetryableFailure = false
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

    /**
     * Verifies Tailscale without calling 100.x.y.z from Android's HttpURLConnection
     * (which cannot reach a userspace-networking tailscaled without the Android VPN app).
     * Checks `tailscale status --json` AND local http://127.0.0.1:<port>/healthz.
     */
    suspend fun verifyTailscale(): RouteCheckResult = withContext(Dispatchers.IO) {
        if (!isRunning()) {
            return@withContext RouteCheckResult(
                kind = RouteCheckKind.CONNECTION_FAILED,
                summary = "Private Access (Tailscale) is not running",
            )
        }
        val proot = executor ?: return@withContext RouteCheckResult(
            kind = RouteCheckKind.CONNECTION_FAILED,
            summary = "Tailscale runtime unavailable",
        )
        val startedNs = System.nanoTime()
        val jsonBuffer = StringBuilder()
        val process = proot.spawn(
            tag = TAG,
            shellCommand = "tailscale --socket=$SOCKET_GUEST_PATH status --json",
            workDir = "/root",
            onOutputLine = { line ->
                synchronized(jsonBuffer) {
                    if (jsonBuffer.length < MAX_STATUS_JSON_CHARS) {
                        jsonBuffer.append(line)
                        jsonBuffer.append('\n')
                    }
                }
            },
        )
        val finished = try {
            process.waitFor(STATUS_TIMEOUT_SECONDS, java.util.concurrent.TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            runCatching { process.destroyForcibly() }
            false
        }
        if (!finished) {
            runCatching { process.destroyForcibly() }
            return@withContext RouteCheckResult(
                kind = RouteCheckKind.CONNECTION_FAILED,
                summary = "Timed out reading Tailscale status",
            )
        }
        val exitCode = process.exitValue()
        val jsonText = synchronized(jsonBuffer) { jsonBuffer.toString() }
        val statusCheck = parseStatusJsonCheck(exitCode, jsonText)
        if (!statusCheck.first) {
            val elapsedMs = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(0L)
            return@withContext RouteCheckResult(
                kind = RouteCheckKind.CONNECTION_FAILED,
                summary = statusCheck.second,
                latencyMs = elapsedMs,
            )
        }

        val localCheck = RouteVerifier.verify("http://127.0.0.1:$port")
        val elapsedMs = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(0L)
        if (localCheck.isReachable) {
            RouteCheckResult(
                kind = RouteCheckKind.OK,
                summary = "Tailnet connected & local app OK (${elapsedMs} ms) — open 100.x link from another device",
                httpCode = localCheck.httpCode,
                latencyMs = elapsedMs,
                resolvedIp = tailscaleIpv4,
            )
        } else {
            RouteCheckResult(
                kind = RouteCheckKind.BAD_GATEWAY,
                summary = "Tailnet connected, local app failed: ${localCheck.summary}",
                httpCode = localCheck.httpCode,
                latencyMs = elapsedMs,
                resolvedIp = tailscaleIpv4,
            )
        }
    }

    private fun handleOutputLine(line: String) {
        val redacted = redactSecrets(line)
        if (redacted.isNotBlank() && redacted != line) {
            LogStore.append(TAG, redacted, LogStore.Level.DEBUG)
        }
        if (isNetlinkPermissionDenied(line) && !nonRetryableFailure) {
            nonRetryableFailure = true
            val msg = "Android SELinux blocked stock tailscaled netlink access (netlinkrib: permission denied). Use Cloudflare Link or Instant Web Link instead."
            failedReason = msg
            lastError = msg
            LogStore.append(TAG, msg, LogStore.Level.ERROR)
            return
        }
        if (tailscaleIpv4 == null) {
            val url = parseLoginUrl(line, preferences?.tailscaleLoginServer.orEmpty())
            if (url != null && url != loginUrl) {
                loginUrl = url
                Log.i(TAG, "Tailscale login URL ready (tap Sign in to Tailscale)")
                LogStore.append(TAG, "Tailscale login URL ready (tap Sign in to Tailscale)", LogStore.Level.INFO)
            }
        }
        val ip = parseTailscaleIpv4(line)
        if (ip != null && ip != tailscaleIpv4) {
            tailscaleIpv4 = ip
            loginUrl = null
            Log.i(TAG, "Tailscale connected: $ip")
            LogStore.append(TAG, "Tailscale connected: $ip", LogStore.Level.INFO)
        }
        val dns = parseMagicDnsHost(line)
        if (dns != null && dns != magicDnsHost) {
            magicDnsHost = dns
        }
    }

    companion object {
        const val MODULE_ID = "tailscale"
        const val STARTUP_GRACE_MS = 180_000L

        private const val TAG = "tailscale"
        private const val TAILSCALE_BIN_REL_PATH = "usr/bin/tailscale"
        private const val TAILSCALED_BIN_REL_PATH = "usr/sbin/tailscaled"
        private const val TAILSCALE_MARKER_REL_PATH = "root/.tailscale/.pocketdroid_installed"
        private const val AUTH_KEY_REL_PATH = "root/.tailscale/authkey"
        private const val AUTH_KEY_GUEST_PATH = "/root/.tailscale/authkey"
        private const val STATE_GUEST_PATH = "/root/.tailscale/tailscaled.state"
        private const val SOCKET_REL_PATH = "tmp/tailscaled.sock"
        private const val SOCKET_GUEST_PATH = "/tmp/tailscaled.sock"
        private const val MAX_STATUS_JSON_CHARS = 64 * 1024
        private const val STATUS_TIMEOUT_SECONDS = 10L

        private val LOGIN_URL_REGEX = Regex(
            """https://(?:login\.tailscale\.com/[^\s"'<>]+|[^\s"'<>]+/register/[^\s"'<>]+)""",
            RegexOption.IGNORE_CASE,
        )
        private val IPV4_CANDIDATE_REGEX = Regex("""TAILSCALE_IP=(100\.\d{1,3}\.\d{1,3}\.\d{1,3})\b""")
        private val MAGIC_DNS_REGEX = Regex("""MAGIC_DNS=([A-Za-z0-9._-]+)""")
        private val AUTH_KEY_INLINE_REGEX = Regex("""(--auth-?key[=\s]+)\S+""", RegexOption.IGNORE_CASE)
        private val TSKEY_REGEX = Regex("""tskey-[A-Za-z0-9_-]+""")
        private val SHELL_META_REGEX = Regex("""['"`$;|&\n\r\\<>()]""")

        internal val INSTALL_COMMAND: String =
            "apk add --no-cache ca-certificates tailscale || (" +
                "grep -q '/community' /etc/apk/repositories || " +
                "echo 'https://dl-cdn.alpinelinux.org/alpine/v3.23/community' >> /etc/apk/repositories; " +
                "apk update && apk add --no-cache ca-certificates tailscale" +
                ") && mkdir -p /root/.tailscale && tailscale version && tailscaled --version"

        internal fun buildStartCommand(
            loginServer: String = "",
            useAuthKeyFile: Boolean = false,
        ): String {
            val trimmedServer = loginServer.trim()
            val loginServerFlag = if (trimmedServer.isNotEmpty()) {
                require(validateLoginServer(trimmedServer) == null) { "Invalid Tailscale login server URL" }
                " --login-server=${singleQuote(trimmedServer)}"
            } else {
                ""
            }
            val authKeyFlag = if (useAuthKeyFile) {
                " --auth-key=file:$AUTH_KEY_GUEST_PATH"
            } else {
                ""
            }
            val staleCleanup = if (useAuthKeyFile) {
                "chmod 600 $AUTH_KEY_GUEST_PATH 2>/dev/null || true"
            } else {
                "rm -f $AUTH_KEY_GUEST_PATH"
            }
            return buildString {
                append("mkdir -p /root/.tailscale /tmp; rm -f $SOCKET_GUEST_PATH; ")
                append("$staleCleanup; ")
                append("DAEMON_PID=''; UP_PID=''; ")
                append("cleanup() { rm -f $AUTH_KEY_GUEST_PATH; ")
                append("[ -n \"\$UP_PID\" ] && kill \"\$UP_PID\" 2>/dev/null || true; ")
                append("[ -n \"\$DAEMON_PID\" ] && kill \"\$DAEMON_PID\" 2>/dev/null || true; ")
                append("[ -n \"\$DAEMON_PID\" ] && wait \"\$DAEMON_PID\" 2>/dev/null || true; ")
                append("rm -f $SOCKET_GUEST_PATH; }; ")
                append("trap cleanup INT TERM EXIT; ")
                append("tailscaled --tun=userspace-networking --no-logs-no-support --port=0 ")
                append("--state=$STATE_GUEST_PATH --socket=$SOCKET_GUEST_PATH & ")
                append("DAEMON_PID=\$!; ")
                append("i=0; while [ ! -S $SOCKET_GUEST_PATH ] && [ \"\$i\" -lt 30 ]; do sleep 0.5; i=\$((i+1)); done; ")
                append("if [ ! -S $SOCKET_GUEST_PATH ]; then echo 'tailscaled socket did not appear' >&2; exit 1; fi; ")
                append("(tailscale --socket=$SOCKET_GUEST_PATH up$loginServerFlag$authKeyFlag; ")
                append("rm -f $AUTH_KEY_GUEST_PATH; ")
                append("TS_IP=\$(tailscale --socket=$SOCKET_GUEST_PATH ip -4 2>/dev/null | head -n 1); ")
                append("[ -n \"\$TS_IP\" ] && echo \"TAILSCALE_IP=\$TS_IP\"; ")
                append("DNS=\$(tailscale --socket=$SOCKET_GUEST_PATH status --json 2>/dev/null | ")
                append("sed -n 's/.*\"DNSName\"[[:space:]]*:[[:space:]]*\"\\([^\"]*\\)\".*/\\1/p' | head -n 1 | sed 's/\\.\$//'); ")
                append("[ -n \"\$DNS\" ] && echo \"MAGIC_DNS=\$DNS\") & ")
                append("UP_PID=\$!; ")
                append("wait \"\$DAEMON_PID\"")
            }
        }

        internal fun singleQuote(value: String): String = "'${value.replace("'", "'\\''")}'"

        private const val DEFAULT_LOGIN_HOST = "login.tailscale.com"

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

        internal fun parseLoginUrl(line: String, configuredLoginServer: String = ""): String? {
            val expectedHost = configuredLoginServer.trim()
                .takeIf { it.isNotEmpty() }
                ?.let { runCatching { URI(it).host?.lowercase() }.getOrNull() }
                ?.takeIf { it.isNotBlank() }
                ?: DEFAULT_LOGIN_HOST
            for (match in LOGIN_URL_REGEX.findAll(line)) {
                val candidate = match.value
                val candidateHost = runCatching { URI(candidate).host?.lowercase() }.getOrNull()
                if (candidateHost != null && candidateHost == expectedHost) {
                    return candidate
                }
            }
            return null
        }

        internal fun parseTailscaleIpv4(line: String): String? {
            for (match in IPV4_CANDIDATE_REGEX.findAll(line)) {
                val candidate = match.groupValues[1]
                if (isTailscaleCgnatIpv4(candidate)) return candidate
            }
            return null
        }

        internal fun isTailscaleCgnatIpv4(ip: String): Boolean {
            val parts = ip.split('.')
            if (parts.size != 4) return false
            val nums = parts.map { it.toIntOrNull() ?: return false }
            if (nums.any { it !in 0..255 }) return false
            // Tailscale CGNAT range is 100.64.0.0/10 (second octet 64..127).
            return nums[0] == 100 && nums[1] in 64..127
        }

        internal fun parseMagicDnsHost(line: String): String? {
            val raw = MAGIC_DNS_REGEX.find(line)?.groupValues?.get(1)?.trim()?.trimEnd('.')
            return raw?.takeIf { it.isNotEmpty() }
        }

        internal fun parseStatusJsonCheck(exitCode: Int, jsonText: String): Pair<Boolean, String> {
            if (exitCode != 0 || jsonText.isBlank()) {
                return false to "Tailscale status unavailable (exit $exitCode)"
            }
            return try {
                val root = Json.parseToJsonElement(jsonText).jsonObject
                val backendState = root["BackendState"]?.jsonPrimitive?.content.orEmpty()
                val selfObj = root["Self"]?.jsonObject
                val online = selfObj?.get("Online")?.jsonPrimitive?.content?.toBooleanStrictOrNull() ?: false
                val relay = selfObj?.get("Relay")?.jsonPrimitive?.content.orEmpty()
                when {
                    backendState == "Running" && (online || relay.isNotBlank()) -> {
                        val detail = if (relay.isNotBlank()) "relay: $relay" else "online"
                        true to "Running ($detail)"
                    }
                    backendState == "NeedsLogin" -> false to "Tailscale needs sign-in"
                    backendState.isNotBlank() -> false to "Tailscale state: $backendState"
                    else -> false to "Unable to read Tailscale BackendState"
                }
            } catch (e: Exception) {
                false to "Invalid Tailscale status JSON (${e::class.java.simpleName})"
            }
        }

        internal fun isNetlinkPermissionDenied(line: String): Boolean {
            return line.contains("netlinkrib: permission denied", ignoreCase = true) ||
                line.contains("netmon.New: route ip+net: netlinkrib", ignoreCase = true)
        }

        internal fun redactSecrets(line: String): String {
            return line
                .replace(AUTH_KEY_INLINE_REGEX, "$1[REDACTED]")
                .replace(TSKEY_REGEX, "[REDACTED]")
        }

        internal fun validateLoginServer(raw: String): String? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null
            if (trimmed.any { it.isWhitespace() } || SHELL_META_REGEX.containsMatchIn(trimmed)) {
                return "Login server must be a valid URL without spaces or shell characters."
            }
            val uri = runCatching { URI(trimmed) }.getOrNull()
                ?: return "Login server must be a valid URL."
            val scheme = uri.scheme?.lowercase()
            val host = uri.host?.lowercase()
            if (host.isNullOrBlank()) {
                return "Login server must include a valid hostname."
            }
            return when (scheme) {
                "https" -> null
                "http" -> if (host == "localhost" || host == "127.0.0.1") {
                    null
                } else {
                    "Login server must use https:// (http:// is allowed only for localhost/127.0.0.1)."
                }
                else -> "Login server must start with https://."
            }
        }

        internal fun validateTargetPort(raw: String): String? {
            val trimmed = raw.trim()
            val value = trimmed.toIntOrNull() ?: return "Enter a port between 1 and 65535."
            return if (value in 1..65535) null else "Enter a port between 1 and 65535."
        }
    }
}
