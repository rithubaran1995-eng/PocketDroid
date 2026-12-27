package com.example.pocketdroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudflareTunnelModuleTest {

    @Test
    fun parseQuickTunnelUrlExtractsTryCloudflareLink() {
        val logLine = "2026-12-23T12:40:00Z INF |  https://amber-brook-42.trycloudflare.com  |"
        assertEquals(
            "https://amber-brook-42.trycloudflare.com",
            CloudflareTunnelModule.parseQuickTunnelUrl(logLine),
        )
        assertEquals(
            "https://my-test-123.trycloudflare.com",
            CloudflareTunnelModule.parseQuickTunnelUrl("https://MY-TEST-123.TRYCLOUDFLARE.COM"),
        )
        assertNull(CloudflareTunnelModule.parseQuickTunnelUrl("INF Starting tunnel"))
        assertNull(CloudflareTunnelModule.parseQuickTunnelUrl("https://example.com"))
    }

    @Test
    fun isConnectionRegisteredLineDetectsRegisteredMessage() {
        assertTrue(
            CloudflareTunnelModule.isConnectionRegisteredLine(
                "2026-12-23T12:40:05Z INF Registered tunnel connection connIndex=0 connection=abc"
            )
        )
        assertTrue(
            CloudflareTunnelModule.isConnectionRegisteredLine("registered tunnel connection")
        )
        assertFalse(
            CloudflareTunnelModule.isConnectionRegisteredLine("INF Requesting new quick Tunnel")
        )
    }

    @Test
    fun buildCommandsUseExpectedFlagsAndNeverEmbedToken() {
        assertEquals("2026.12.2", CloudflareTunnelModule.PINNED_VERSION)
        assertEquals(
            "4dcab96c353485a9b7f3919c2762f2875560553469460c821a696b6f16e2d947",
            CloudflareTunnelModule.PINNED_SHA256,
        )
        assertTrue(
            CloudflareTunnelModule.DOWNLOAD_URL.contains("/releases/download/${CloudflareTunnelModule.PINNED_VERSION}/cloudflared-linux-arm64")
        )
        assertFalse(CloudflareTunnelModule.DOWNLOAD_URL.contains("/releases/latest/"))

        val installCmd = CloudflareTunnelModule.buildInstallCommand()
        assertTrue(installCmd.contains(CloudflareTunnelModule.DOWNLOAD_URL))
        assertTrue(installCmd.contains("${CloudflareTunnelModule.PINNED_SHA256}  /usr/local/bin/cloudflared.tmp"))
        assertTrue(installCmd.contains("sha256sum -c -"))
        val shaIdx = installCmd.indexOf("sha256sum -c -")
        val chmodIdx = installCmd.indexOf("chmod +x /usr/local/bin/cloudflared.tmp")
        val mvIdx = installCmd.indexOf("mv /usr/local/bin/cloudflared.tmp /usr/local/bin/cloudflared")
        assertTrue(shaIdx >= 0 && chmodIdx > shaIdx && mvIdx > chmodIdx)
        assertTrue(installCmd.contains("--version"))

        val quickCmd = CloudflareTunnelModule.buildStartCommand(targetPort = 5678, useTokenFile = false)
        assertEquals(
            "exec /usr/local/bin/cloudflared tunnel --no-autoupdate --protocol http2 --url http://127.0.0.1:5678",
            quickCmd,
        )

        val clampedQuick = CloudflareTunnelModule.buildStartCommand(targetPort = 99999, useTokenFile = false)
        assertTrue(clampedQuick.endsWith("http://127.0.0.1:65535"))

        val namedCmd = CloudflareTunnelModule.buildStartCommand(targetPort = 5678, useTokenFile = true)
        assertTrue(namedCmd.contains("--protocol http2"))
        assertTrue(namedCmd.contains("chmod 600 /root/.cloudflared/token"))
        assertTrue(namedCmd.contains("--token-file /root/.cloudflared/token"))
        assertFalse(namedCmd.contains("--token "))
    }

    @Test
    fun validateTokenAndPortEnforceSafeValues() {
        assertNull(CloudflareTunnelModule.validateToken(""))
        assertNull(CloudflareTunnelModule.validateToken("   "))
        assertNull(CloudflareTunnelModule.validateToken("eyJhIjoiYWJjIn0="))
        assertNotNull(CloudflareTunnelModule.validateToken("token with space"))
        assertNotNull(CloudflareTunnelModule.validateToken("token\nnewline"))

        assertNull(CloudflareTunnelModule.validateTargetPort("5678"))
        assertNull(CloudflareTunnelModule.validateTargetPort("1"))
        assertNull(CloudflareTunnelModule.validateTargetPort("65535"))
        assertNotNull(CloudflareTunnelModule.validateTargetPort("0"))
        assertNotNull(CloudflareTunnelModule.validateTargetPort("70000"))
        assertNotNull(CloudflareTunnelModule.validateTargetPort("abc"))
    }

    @Test
    fun uninitializedModuleDefaultsToOptionalAndNotInstalled() {
        val module = CloudflareTunnelModule()
        assertEquals("cloudflared", module.id)
        assertEquals("Cloudflare Tunnel", module.displayName)
        assertEquals(5678, module.port)
        assertFalse(module.defaultEnabled)
        assertFalse(module.isInstalled())
        assertFalse(module.canOpenInBrowser())
        assertNull(module.publicUrl)
        assertEquals(ModuleStatus.NOT_INSTALLED, module.status())

        module.markFailed("download error")
        assertEquals(ModuleStatus.FAILED, module.status())
        assertEquals("download error", module.statusDetail)

        module.clearFailed()
        assertEquals(ModuleStatus.NOT_INSTALLED, module.status())
    }
}
