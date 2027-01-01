package com.example.pocketdroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class N8nModuleTest {

    @Test
    fun buildStartEnvironmentSetsExpectedDefaultsAndClampsHeap() {
        val env = N8nModule.buildStartEnvironment(port = 5678, maxOldSpaceMb = 1024)
        assertEquals("5678", env["N8N_PORT"])
        assertEquals("127.0.0.1", env["N8N_LISTEN_ADDRESS"])
        assertFalse(env.containsKey("N8N_HOST"))
        assertEquals("/pocketdroid/data/n8n", env["N8N_USER_FOLDER"])
        assertEquals("/Workflows", env["N8N_RESTRICT_FILE_ACCESS_TO"])
        assertEquals("filesystem", env["N8N_DEFAULT_BINARY_DATA_MODE"])
        assertEquals("/pocketdroid/data/n8n/binaryData", env["N8N_BINARY_DATA_STORAGE_PATH"])
        assertEquals("64", env["N8N_PAYLOAD_SIZE_MAX"])
        assertEquals("4", env["N8N_CONCURRENCY_PRODUCTION_LIMIT"])
        assertTrue(N8nModule.START_COMMAND.contains("/Workflows"))
        assertTrue(N8nModule.START_COMMAND.contains("/pocketdroid/data/n8n/binaryData"))
        assertTrue(N8nModule.START_COMMAND.contains("/pocketdroid/cache/v8-compile-cache"))
        assertTrue(N8nModule.START_COMMAND.contains("chmod 600 /pocketdroid/data/n8n/.n8n/config"))
        assertEquals("false", env["N8N_SECURE_COOKIE"])
        assertEquals("true", env["N8N_SKIP_AUTH_ON_OAUTH_CALLBACK"])
        assertEquals(
            "--max-old-space-size=1024 --dns-result-order=ipv4first --no-network-family-autoselection",
            env["NODE_OPTIONS"],
        )
        assertEquals("/pocketdroid/cache/v8-compile-cache", env["NODE_COMPILE_CACHE"])
        assertEquals("4", env["DB_SQLITE_POOL_SIZE"])
        assertEquals("false", env["DB_SQLITE_VACUUM_ON_STARTUP"])
        assertEquals("false", env["N8N_PYTHON_ENABLED"])
        assertEquals("mcp", env["N8N_DISABLED_MODULES"])
        assertEquals("false", env["N8N_VERIFIED_PACKAGES_ENABLED"])
        assertEquals("false", env["N8N_TEMPLATES_ENABLED"])
        assertEquals("false", env["N8N_DIAGNOSTICS_ENABLED"])
        assertEquals("false", env["N8N_METRICS"])
        assertEquals("true", env["EXECUTIONS_DATA_PRUNE"])
        assertEquals("24", env["EXECUTIONS_DATA_MAX_AGE"])
        assertEquals("200", env["EXECUTIONS_DATA_PRUNE_MAX_COUNT"])
        assertEquals("none", env["EXECUTIONS_DATA_SAVE_ON_SUCCESS"])
        assertEquals("false", env["EXECUTIONS_DATA_SAVE_ON_PROGRESS"])
        assertEquals("all", env["EXECUTIONS_DATA_SAVE_ON_ERROR"])
        assertEquals("15", env["N8N_GRACEFUL_SHUTDOWN_TIMEOUT"])
        assertFalse(env.containsKey("N8N_WEBHOOK_URL"))
        assertFalse(env.containsKey("N8N_EDITOR_BASE_URL"))

        val clamped = N8nModule.buildStartEnvironment(port = 5679, maxOldSpaceMb = 64)
        assertEquals("5679", clamped["N8N_PORT"])
        assertEquals(
            "--max-old-space-size=256 --dns-result-order=ipv4first --no-network-family-autoselection",
            clamped["NODE_OPTIONS"],
        )
    }

    @Test
    fun buildStartEnvironmentRespectsLanToggleAndOptionalWebhookUrl() {
        val lanOff = N8nModule.buildStartEnvironment(
            port = 5678,
            maxOldSpaceMb = 1024,
            allowLanAccess = false,
            webhookBaseUrl = "",
        )
        assertEquals("127.0.0.1", lanOff["N8N_LISTEN_ADDRESS"])
        assertEquals("false", lanOff["N8N_SECURE_COOKIE"])
        assertFalse(lanOff.containsKey("N8N_HOST"))
        assertFalse(lanOff.containsKey("N8N_WEBHOOK_URL"))
        assertFalse(lanOff.containsKey("N8N_EDITOR_BASE_URL"))

        val lanOnWithWebhook = N8nModule.buildStartEnvironment(
            port = 5678,
            maxOldSpaceMb = 1024,
            allowLanAccess = true,
            webhookBaseUrl = "http://192.168.43.1:5678/",
        )
        assertEquals("0.0.0.0", lanOnWithWebhook["N8N_LISTEN_ADDRESS"])
        assertEquals("false", lanOnWithWebhook["N8N_SECURE_COOKIE"])
        assertEquals("http://192.168.43.1:5678/", lanOnWithWebhook["N8N_WEBHOOK_URL"])
        assertEquals("http://192.168.43.1:5678/", lanOnWithWebhook["N8N_EDITOR_BASE_URL"])

        val invalidWebhookIgnored = N8nModule.buildStartEnvironment(
            port = 5678,
            allowLanAccess = true,
            webhookBaseUrl = "not a valid url",
        )
        assertFalse(invalidWebhookIgnored.containsKey("N8N_WEBHOOK_URL"))
        assertFalse(invalidWebhookIgnored.containsKey("N8N_EDITOR_BASE_URL"))

        // Secure cookie always stays false so the built-in Open n8n button (http://127.0.0.1:5678)
        // continues working even when a remote HTTPS tunnel URL is saved with LAN access OFF.
        val lanOffWithHttps = N8nModule.buildStartEnvironment(
            port = 5678,
            allowLanAccess = false,
            webhookBaseUrl = "https://n8n.example.com/",
        )
        assertEquals("false", lanOffWithHttps["N8N_SECURE_COOKIE"])
        assertEquals("true", lanOffWithHttps["N8N_SKIP_AUTH_ON_OAUTH_CALLBACK"])
        assertEquals("127.0.0.1", lanOffWithHttps["N8N_LISTEN_ADDRESS"])

        val lanOnWithHttps = N8nModule.buildStartEnvironment(
            port = 5678,
            allowLanAccess = true,
            webhookBaseUrl = "https://n8n.example.com/",
        )
        assertEquals("false", lanOnWithHttps["N8N_SECURE_COOKIE"])

        val lanOffWithHttp = N8nModule.buildStartEnvironment(
            port = 5678,
            allowLanAccess = false,
            webhookBaseUrl = "http://100.77.32.119:5678/",
        )
        assertEquals("false", lanOffWithHttp["N8N_SECURE_COOKIE"])
    }

    @Test
    fun httpHealthHelpersValidateUrlAndStatusCodes() {
        assertEquals("http://127.0.0.1:5678/healthz", N8nModule.healthCheckUrl(5678))
        assertTrue(N8nModule.isHealthyStatusCode(200))
        assertTrue(N8nModule.isHealthyStatusCode(204))
        assertFalse(N8nModule.isHealthyStatusCode(302))
        assertFalse(N8nModule.isHealthyStatusCode(404))
        assertFalse(N8nModule.isHealthyStatusCode(500))
        assertEquals(5_000, N8nModule.HEALTH_CHECK_TIMEOUT_MS)
        assertEquals(600_000L, N8nModule.STARTUP_GRACE_MS)
        assertEquals(10_000L, N8nModule.HEALTH_CACHE_TTL_MS)
        assertEquals(2, N8nModule.FAILURES_TO_LEAVE_RUNNING)
        assertEquals(60_000L, N8nModule.OPEN_BUTTON_GRACE_MS)
        assertEquals("2.50.16", N8nModule.N8N_VERSION)
        assertEquals(
            "npm install -g n8n@2.50.16 --omit=dev --prefer-offline --no-audit --no-fund --maxsockets=8 --loglevel=http --fetch-retries=5 --fetch-retry-mintimeout=3000 --fetch-retry-maxtimeout=20000 && npm cache clean --force",
            N8nModule.INSTALL_N8N_COMMAND,
        )
        assertTrue(N8nModule.INSTALL_N8N_COMMAND.contains("--omit=dev"))
        assertTrue(N8nModule.INSTALL_N8N_COMMAND.contains("--maxsockets=8"))
        assertEquals(15_000L, N8nModule.INSTALL_HEARTBEAT_INTERVAL_MS)
    }

    @Test
    fun rankAlpineMirrorsPicksFastestRespondingAndKeepsFallbacks() {
        val ranked = N8nModule.rankAlpineMirrors(
            probeResults = listOf(
                "https://dl-cdn.alpinelinux.org/alpine/v3.23" to 320L,
                "https://ap.edge.kernel.org/alpine/v3.23" to null,
                "https://mirror.jingk.ai/alpine/v3.23" to 85L,
                "https://ftp.halifax.rwth-aachen.de/alpine/v3.23" to 190L,
            ),
        )
        assertEquals("https://mirror.jingk.ai/alpine/v3.23", ranked.first())
        assertEquals("https://ftp.halifax.rwth-aachen.de/alpine/v3.23", ranked[1])
        assertEquals("https://dl-cdn.alpinelinux.org/alpine/v3.23", ranked[2])
        assertEquals("https://ap.edge.kernel.org/alpine/v3.23", ranked[3])

        val allFailed = N8nModule.rankAlpineMirrors(
            probeResults = N8nModule.ALPINE_MIRROR_CANDIDATES.map { it to null },
        )
        assertEquals(N8nModule.ALPINE_MIRROR_CANDIDATES, allFailed)
    }

    @Test
    fun buildInstallNodeCommandSkipsWhenInstalledAndUsesFetchWithFallbackMirror() {
        val script = N8nModule.buildInstallNodeCommand(
            primaryMirrorBase = "https://mirror.jingk.ai/alpine/v3.23",
            fallbackMirrorBase = "https://ftp.halifax.rwth-aachen.de/alpine/v3.23",
        )
        assertTrue(script.contains("command -v node >/dev/null 2>&1 && command -v npm >/dev/null 2>&1"))
        assertTrue(script.contains("[ -s /etc/resolv.conf ] || printf 'options timeout:3 attempts:2\\nnameserver 8.8.8.8\\nnameserver 1.1.1.1\\nnameserver 8.8.4.4\\n' > /etc/resolv.conf"))
        assertTrue(script.contains("https://mirror.jingk.ai/alpine/v3.23/main"))
        assertTrue(script.contains("apk fetch --recursive -o /tmp/apk-dl nodejs npm"))
        assertTrue(script.contains("apk add --no-cache /tmp/apk-dl/*.apk"))
        assertTrue(script.contains("https://ftp.halifax.rwth-aachen.de/alpine/v3.23/main"))
        assertTrue(script.contains("https://ftp.halifax.rwth-aachen.de/alpine/v3.23/community"))
        assertTrue(script.contains("rm -rf /tmp/apk-dl"))
        assertTrue(script.contains("status=\$?"))
        assertTrue(script.contains("exit \$status"))
    }

    @Test
    fun uninitializedModuleReportsNotInstalledAndHandlesFailedState() {
        val module = N8nModule()
        assertFalse(module.isInstalled())
        assertEquals(ModuleStatus.NOT_INSTALLED, module.status())
        assertEquals(600_000L, module.startupGraceMs)

        module.markFailed("crash loop")
        assertEquals(ModuleStatus.FAILED, module.status())

        module.clearFailed()
        assertEquals(ModuleStatus.NOT_INSTALLED, module.status())
    }

    @Test
    fun healthTrackerCachesResultWithinTenSecondTtl() {
        var nowMs = 0L
        var probeCalls = 0
        var nextProbeResult = true
        val tracker = HealthCheckTracker(
            cacheTtlMs = 10_000L,
            failuresBeforeUnhealthy = 2,
            recentHealthyGraceMs = 60_000L,
            clockMs = { nowMs },
        )

        // First call executes probe.
        assertTrue(tracker.evaluate { probeCalls++; nextProbeResult })
        assertEquals(1, probeCalls)

        // Calls within 10s return cached value without invoking probe again.
        nowMs = 3_000L
        nextProbeResult = false
        assertTrue(tracker.evaluate { probeCalls++; nextProbeResult })
        nowMs = 9_999L
        assertTrue(tracker.evaluate { probeCalls++; nextProbeResult })
        assertEquals(1, probeCalls)

        // At 10s cache expires and probe runs again.
        nowMs = 10_000L
        assertTrue(tracker.evaluate { probeCalls++; nextProbeResult }) // 1st failure debounced
        assertEquals(2, probeCalls)
    }

    @Test
    fun healthTrackerRequiresTwoConsecutiveFailuresToLeaveRunningAndTracksRecentSuccess() {
        var nowMs = 0L
        val tracker = HealthCheckTracker(
            cacheTtlMs = 10_000L,
            failuresBeforeUnhealthy = 2,
            recentHealthyGraceMs = 60_000L,
            clockMs = { nowMs },
        )

        // Before first success, failure is immediately false.
        assertFalse(tracker.evaluate { false })
        assertFalse(tracker.isRecentlyHealthy())

        // Healthy response marks Running and records last success at t = 10s.
        nowMs = 10_000L
        assertTrue(tracker.evaluate { true })
        assertTrue(tracker.isRecentlyHealthy())

        // 1st failure after healthy keeps debounced state true (still Running).
        nowMs = 20_000L
        assertTrue(tracker.evaluate { false })
        assertTrue(tracker.isRecentlyHealthy())

        // Recovery resets failure count so a subsequent single failure still stays Running.
        nowMs = 30_000L
        assertTrue(tracker.evaluate { true })
        nowMs = 40_000L
        assertTrue(tracker.evaluate { false })

        // 2nd consecutive failure flips Running -> Starting.
        nowMs = 50_000L
        assertFalse(tracker.evaluate { false })
        // Still within 60s of last success (t = 30s -> 50s is 20s ago), so Open n8n stays enabled.
        assertTrue(tracker.isRecentlyHealthy())

        // Past 60s since last success (t = 30s + 60s = 90s), Open n8n turns off.
        nowMs = 90_000L
        assertFalse(tracker.isRecentlyHealthy())

        // Reset clears all cached and recent health state.
        tracker.reset()
        assertFalse(tracker.isRecentlyHealthy(nowMs = 30_000L))
    }

    @Test
    fun healthCheckNeverReportsHealthyWhenLaunchedProcessIsDead() {
        var probeCalled = false
        assertFalse(
            N8nModule.shouldReportHealthy(launchedProcessAlive = false) {
                probeCalled = true
                true
            }
        )
        assertFalse(probeCalled)

        assertTrue(
            N8nModule.shouldReportHealthy(launchedProcessAlive = true) {
                probeCalled = true
                true
            }
        )
        assertTrue(probeCalled)
    }

    @Test
    fun isPortInUseDetectsListeningSocketAndClearedPort() {
        java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { server ->
            val port = server.localPort
            assertTrue(N8nModule.isPortInUse(host = "127.0.0.1", port = port, timeoutMs = 500))
        }
        val closedPort = java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use {
            it.localPort
        }
        assertFalse(N8nModule.isPortInUse(host = "127.0.0.1", port = closedPort, timeoutMs = 500))
    }

    @Test
    fun isFatalStartErrorDetectsMissingRuntimeAndIgnoresTransientErrors() {
        assertTrue(
            N8nModule.isFatalStartError(
                "Missing/invalid in /data/app/.../lib/arm64: libproot.so (missing), libproot-loader.so (missing)"
            )
        )
        assertTrue(N8nModule.isFatalStartError("Alpine rootfs is not installed yet"))
        assertFalse(N8nModule.isFatalStartError("Temporary IO failure"))
        assertFalse(N8nModule.isFatalStartError("Connection reset"))
    }

    @Test
    fun buildStartEnvironmentSetsTimezoneAndFallsBackToUtc() {
        val kolkata = N8nModule.buildStartEnvironment(
            port = 5678,
            timeZoneId = "Asia/Kolkata",
        )
        assertEquals("Asia/Kolkata", kolkata["GENERIC_TIMEZONE"])
        assertEquals("Asia/Kolkata", kolkata["TZ"])

        val blank = N8nModule.buildStartEnvironment(
            port = 5678,
            timeZoneId = "",
        )
        assertEquals("UTC", blank["GENERIC_TIMEZONE"])
        assertEquals("UTC", blank["TZ"])

        val whitespace = N8nModule.buildStartEnvironment(
            port = 5678,
            timeZoneId = "   ",
        )
        assertEquals("UTC", whitespace["GENERIC_TIMEZONE"])
        assertEquals("UTC", whitespace["TZ"])
    }

    @Test
    fun buildStartEnvironmentClampsConcurrencyLimit() {
        assertEquals(
            "1",
            N8nModule.buildStartEnvironment(port = 5678, concurrencyLimit = 0)["N8N_CONCURRENCY_PRODUCTION_LIMIT"],
        )
        assertEquals(
            "6",
            N8nModule.buildStartEnvironment(port = 5678, concurrencyLimit = 6)["N8N_CONCURRENCY_PRODUCTION_LIMIT"],
        )
        assertEquals(
            "10",
            N8nModule.buildStartEnvironment(port = 5678, concurrencyLimit = 25)["N8N_CONCURRENCY_PRODUCTION_LIMIT"],
        )
    }

    @Test
    fun autoRamTunerFeedsResolvedValuesIntoStartEnvironment() {
        val autoHeap = com.example.pocketdroid.data.DeviceRamTuner.resolveNodeHeapMb(
            configuredValue = AppPreferences.AUTO_VALUE,
            totalRamMb = 8192L,
        )
        val autoConcurrency = com.example.pocketdroid.data.DeviceRamTuner.resolveConcurrency(
            configuredValue = AppPreferences.AUTO_VALUE,
            totalRamMb = 8192L,
        )
        val autoEnv = N8nModule.buildStartEnvironment(
            port = 5678,
            maxOldSpaceMb = autoHeap,
            concurrencyLimit = autoConcurrency,
        )
        assertEquals(
            "--max-old-space-size=2048 --dns-result-order=ipv4first --no-network-family-autoselection",
            autoEnv["NODE_OPTIONS"],
        )
        assertEquals("4", autoEnv["N8N_CONCURRENCY_PRODUCTION_LIMIT"])

        val manualHeap = com.example.pocketdroid.data.DeviceRamTuner.resolveNodeHeapMb(1024, 8192L)
        val manualConcurrency = com.example.pocketdroid.data.DeviceRamTuner.resolveConcurrency(6, 8192L)
        val manualEnv = N8nModule.buildStartEnvironment(
            port = 5678,
            maxOldSpaceMb = manualHeap,
            concurrencyLimit = manualConcurrency,
        )
        assertEquals(
            "--max-old-space-size=1024 --dns-result-order=ipv4first --no-network-family-autoselection",
            manualEnv["NODE_OPTIONS"],
        )
        assertEquals("6", manualEnv["N8N_CONCURRENCY_PRODUCTION_LIMIT"])
    }

    @Test
    fun buildStartEnvironmentSetsExecutionTimeoutAndPrunesBinaryData() {
        val defaults = N8nModule.buildStartEnvironment(port = 5678)
        assertEquals("1800", defaults["EXECUTIONS_TIMEOUT"])
        assertEquals("3600", defaults["EXECUTIONS_TIMEOUT_MAX"])

        val custom = N8nModule.buildStartEnvironment(port = 5678, executionTimeoutSec = 600)
        assertEquals("600", custom["EXECUTIONS_TIMEOUT"])
        assertEquals("1200", custom["EXECUTIONS_TIMEOUT_MAX"])

        val disabled = N8nModule.buildStartEnvironment(port = 5678, executionTimeoutSec = 0)
        assertFalse(disabled.containsKey("EXECUTIONS_TIMEOUT"))
        assertFalse(disabled.containsKey("EXECUTIONS_TIMEOUT_MAX"))

        val clampedNegative = N8nModule.buildStartEnvironment(port = 5678, executionTimeoutSec = -120)
        assertFalse(clampedNegative.containsKey("EXECUTIONS_TIMEOUT"))
        assertFalse(clampedNegative.containsKey("EXECUTIONS_TIMEOUT_MAX"))

        val hugeNoOverflow = N8nModule.buildStartEnvironment(port = 5678, executionTimeoutSec = Int.MAX_VALUE)
        assertEquals(Int.MAX_VALUE.toString(), hugeNoOverflow["EXECUTIONS_TIMEOUT"])
        assertEquals((Int.MAX_VALUE.toLong() * 2L).toString(), hugeNoOverflow["EXECUTIONS_TIMEOUT_MAX"])

        assertTrue(
            N8nModule.START_COMMAND.contains(
                "(find ${N8nModule.BINARY_DATA_DIR} -type f -mmin +1440 -delete 2>/dev/null || true)",
            ),
        )
    }

    @Test
    fun workflowImportExportCommandsValidateFileNameAndTargetWorkflowsDir() {
        assertEquals("weather_v1.json", N8nModule.sanitizeWorkflowExportFileName("weather_v1.json"))
        assertEquals(null, N8nModule.sanitizeWorkflowExportFileName("../escape.json"))
        assertEquals(null, N8nModule.sanitizeWorkflowExportFileName(".hidden.json"))
        assertEquals(null, N8nModule.sanitizeWorkflowExportFileName("sub/flow.json"))
        assertEquals(null, N8nModule.sanitizeWorkflowExportFileName("notes.txt"))

        val exportCmd = N8nModule.buildExportWorkflowsCommand("all-flows.json")
        assertTrue(exportCmd.contains("n8n export:workflow --all --output=/Workflows/all-flows.json"))

        val importCmd = N8nModule.buildImportWorkflowsCommand("all-flows.json")
        assertTrue(importCmd.contains("n8n import:workflow --input=/Workflows/all-flows.json"))
    }

    @Test
    fun isFatalStartErrorTreatsPortBindConflictsAsNonRetryable() {
        assertTrue(N8nModule.isFatalStartError("listen EADDRINUSE: address already in use 0.0.0.0:5678"))
        assertTrue(N8nModule.isFatalStartError("java.net.BindException: Address already in use"))
        assertTrue(N8nModule.isFatalStartError("Alpine rootfs is not installed"))
        assertFalse(N8nModule.isFatalStartError("transient timeout"))
    }
}
