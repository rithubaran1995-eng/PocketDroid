package com.example.pocketdroid

import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetSocketAddress

class SearxngModuleTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun uninitializedModuleDefaultsToOptionalLoopbackService() {
        val module = SearxngModule()
        assertEquals("searxng", module.id)
        assertEquals("SearXNG Search", module.displayName)
        assertFalse(module.defaultEnabled)
        assertEquals(8888, module.port)
        assertEquals(120_000L, module.startupGraceMs)
        assertTrue(module.dependsOn.isEmpty())
        assertEquals("~120–200 MB RAM", module.typicalMemoryLabel)
        assertEquals("Low CPU", module.typicalCpuLabel)
        assertFalse(module.isInstalled())
        assertFalse(module.canOpenInBrowser())
        assertNull(module.publicUrl)
        assertEquals(ModuleStatus.NOT_INSTALLED, module.status())

        module.markFailed("install error")
        assertEquals(ModuleStatus.FAILED, module.status())
        assertEquals("install error", module.statusDetail)

        module.clearFailed()
        assertEquals(ModuleStatus.NOT_INSTALLED, module.status())
    }

    @Test
    fun buildInstallCommandPinsCommitUsesSystemSitePackagesVenvAndIncludesGpp() {
        val cmd = SearxngModule.buildInstallCommand()
        assertTrue(cmd.contains("apk add --no-cache python3 py3-pip py3-lxml py3-babel py3-yaml git gcc g++ musl-dev python3-dev libxml2-dev libxslt-dev libffi-dev openssl-dev"))
        assertTrue(cmd.contains("git init /usr/local/searxng/src"))
        assertTrue(cmd.contains("git -C /usr/local/searxng/src remote add origin https://github.com/searxng/searxng.git"))
        assertTrue(cmd.contains("git -C /usr/local/searxng/src fetch --depth 1 origin ${SearxngModule.PINNED_COMMIT}"))
        assertTrue(cmd.contains("git -C /usr/local/searxng/src checkout FETCH_HEAD"))
        assertTrue(SearxngModule.PINNED_COMMIT.matches(Regex("^[0-9a-f]{40}$")))
        assertTrue(cmd.contains("python3 -m venv --system-site-packages /usr/local/searxng/venv"))
        assertTrue(cmd.contains("pip install --no-cache-dir -U pip setuptools wheel msgspec typing-extensions pybind11"))
        assertTrue(cmd.contains("pip install --no-cache-dir --use-pep517 --no-build-isolation -e /usr/local/searxng/src"))
        assertTrue(cmd.contains("rm -rf /root/.cache/pip"))
    }

    @Test
    fun buildSettingsYamlGeneratesRandomHexKeyAndLoopbackJsonConfig() {
        val key1 = SearxngModule.generateSecretKey()
        val key2 = SearxngModule.generateSecretKey()
        assertTrue(key1.matches(Regex("^[0-9a-f]{64}$")))
        assertTrue(key2.matches(Regex("^[0-9a-f]{64}$")))
        assertNotEquals(key1, key2)

        val yaml = SearxngModule.buildSettingsYaml(key1)
        assertTrue(yaml.contains("use_default_settings: true"))
        assertTrue(yaml.contains("secret_key: \"$key1\""))
        assertTrue(yaml.contains("bind_address: \"127.0.0.1\""))
        assertTrue(yaml.contains("port: 8888"))
        assertTrue(yaml.contains("limiter: false"))
        assertTrue(yaml.contains("public_instance: false"))
        assertTrue(yaml.contains("- html"))
        assertTrue(yaml.contains("- json"))

        // ensureSettingsFile creates settings.yml once and preserves it across subsequent calls.
        val rootfs = tempFolder.newFolder("rootfs")
        val first = SearxngModule.ensureSettingsFile(rootfs)
        assertTrue(first.isFile)
        val firstContent = first.readText()
        assertTrue(firstContent.contains("bind_address: \"127.0.0.1\""))
        val second = SearxngModule.ensureSettingsFile(rootfs)
        assertEquals(firstContent, second.readText())
        assertEquals(File(rootfs, "root/.searxng/settings.yml").absolutePath, second.absolutePath)
    }

    @Test
    fun buildStartCommandExportsSettingsPathAndRunsWebapp() {
        val cmd = SearxngModule.buildStartCommand()
        assertEquals(
            "export SEARXNG_SETTINGS_PATH=/root/.searxng/settings.yml && exec /usr/local/searxng/venv/bin/python -m searx.webapp",
            cmd,
        )
    }

    @Test
    fun checkSearxngHealthSupportsHealthzAndRootFallback() {
        var healthzCode = 200
        var rootCode = 200
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/healthz") { ex ->
            val body = if (healthzCode == 200) "OK".toByteArray() else ByteArray(0)
            ex.sendResponseHeaders(healthzCode, if (body.isEmpty()) -1 else body.size.toLong())
            if (body.isNotEmpty()) ex.responseBody.use { it.write(body) }
            ex.close()
        }
        server.createContext("/") { ex ->
            val body = if (rootCode == 200) "<html>SearXNG</html>".toByteArray() else ByteArray(0)
            ex.sendResponseHeaders(rootCode, if (body.isEmpty()) -1 else body.size.toLong())
            if (body.isNotEmpty()) ex.responseBody.use { it.write(body) }
            ex.close()
        }
        server.start()
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            assertTrue(SearxngModule.checkSearxngHealth(baseUrl).healthy)

            healthzCode = 404
            rootCode = 200
            assertTrue(SearxngModule.checkSearxngHealth(baseUrl).healthy)

            healthzCode = 500
            assertFalse(SearxngModule.checkSearxngHealth(baseUrl).healthy)

            healthzCode = 404
            rootCode = 503
            assertFalse(SearxngModule.checkSearxngHealth(baseUrl).healthy)
        } finally {
            server.stop(0)
        }
    }
}
