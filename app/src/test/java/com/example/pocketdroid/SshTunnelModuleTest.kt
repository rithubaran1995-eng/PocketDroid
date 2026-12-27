package com.example.pocketdroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SshTunnelModuleTest {

    @Test
    fun parseTunnelUrlExtractsLocalhostRunAndPinggyLinks() {
        assertEquals(
            "https://abc123def456.lhr.life",
            SshTunnelModule.parseTunnelUrl("tunneled with tls termination, https://abc123def456.lhr.life"),
        )
        assertEquals(
            "https://a06cf78a29ac8e.app.lhr.life",
            SshTunnelModule.parseTunnelUrl(
                "a06cf78a29ac8e.app.lhr.life tunneled with tls termination, https://a06cf78a29ac8e.app.lhr.life"
            ),
        )
        assertEquals(
            "https://rnlkp-1-2-3-4.a.free.pinggy.link",
            SshTunnelModule.parseTunnelUrl("https://rnlkp-1-2-3-4.a.free.pinggy.link"),
        )
        assertEquals(
            "https://demo-tunnel.pinggy.link",
            SshTunnelModule.parseTunnelUrl("Forwarding https://DEMO-TUNNEL.PINGGY.LINK -> localhost:5678"),
        )
        assertNull(SshTunnelModule.parseTunnelUrl("OpenSSH_9.9p1, OpenSSL 3.3.2"))
        assertNull(SshTunnelModule.parseTunnelUrl("https://pinggy.io"))
        assertNull(SshTunnelModule.parseTunnelUrl("https://example.com"))
        assertNull(SshTunnelModule.parseTunnelUrl("tunnel https://12b37cf5ecc0b9.app.lhr.life removed"))
        assertTrue(
            SshTunnelModule.isTunnelRemovedLine(
                "tunnel 12b37cf5ecc0b9.app.lhr.life removed",
                "https://12b37cf5ecc0b9.app.lhr.life",
            )
        )
        assertFalse(
            SshTunnelModule.isTunnelRemovedLine(
                "tunnel other.app.lhr.life removed",
                "https://12b37cf5ecc0b9.app.lhr.life",
            )
        )
    }

    @Test
    fun buildStartCommandSupportsBothProvidersAndClampsPort() {
        val lhr = SshTunnelModule.buildStartCommand(
            provider = SshTunnelModule.PROVIDER_LOCALHOST_RUN,
            targetPort = 5678,
        )
        assertTrue(lhr.contains("nokey@localhost.run"))
        assertTrue(lhr.contains("-R 80:127.0.0.1:5678"))
        assertTrue(lhr.contains("mkdir -p /root/.ssh && chmod 700 /root/.ssh"))
        assertTrue(lhr.contains("StrictHostKeyChecking=accept-new"))
        assertTrue(lhr.contains("UserKnownHostsFile=/root/.ssh/pocketdroid_known_hosts"))
        assertFalse(lhr.contains("StrictHostKeyChecking=no"))
        assertFalse(lhr.contains("UserKnownHostsFile=/dev/null"))

        val pinggy = SshTunnelModule.buildStartCommand(
            provider = SshTunnelModule.PROVIDER_PINGGY,
            targetPort = 5678,
        )
        assertTrue(pinggy.contains("-p 443"))
        assertTrue(pinggy.contains("free.pinggy.io"))
        assertTrue(pinggy.contains("-R 0:127.0.0.1:5678"))
        assertTrue(pinggy.contains("mkdir -p /root/.ssh && chmod 700 /root/.ssh"))
        assertTrue(pinggy.contains("StrictHostKeyChecking=accept-new"))
        assertTrue(pinggy.contains("UserKnownHostsFile=/root/.ssh/pocketdroid_known_hosts"))
        assertFalse(pinggy.contains("StrictHostKeyChecking=no"))

        val clamped = SshTunnelModule.buildStartCommand(
            provider = "unknown",
            targetPort = 99999,
        )
        assertTrue(clamped.contains("free.pinggy.io"))
        assertTrue(clamped.contains("127.0.0.1:65535"))
    }

    @Test
    fun validateTargetPortRejectsInvalidValues() {
        assertNull(SshTunnelModule.validateTargetPort("5678"))
        assertNull(SshTunnelModule.validateTargetPort("1"))
        assertNull(SshTunnelModule.validateTargetPort("65535"))
        assertNotNull(SshTunnelModule.validateTargetPort("0"))
        assertNotNull(SshTunnelModule.validateTargetPort("70000"))
        assertNotNull(SshTunnelModule.validateTargetPort("port"))
    }

    @Test
    fun uninitializedModuleDefaultsToOptionalAndNotInstalled() {
        val module = SshTunnelModule()
        assertEquals("ssh_tunnel", module.id)
        assertEquals("SSH Tunnel", module.displayName)
        assertEquals(5678, module.port)
        assertFalse(module.defaultEnabled)
        assertFalse(module.isInstalled())
        assertFalse(module.canOpenInBrowser())
        assertNull(module.publicUrl)
        assertEquals(ModuleStatus.NOT_INSTALLED, module.status())

        module.markFailed("network error")
        assertEquals(ModuleStatus.FAILED, module.status())
        assertEquals("network error", module.statusDetail)

        module.clearFailed()
        assertEquals(ModuleStatus.NOT_INSTALLED, module.status())
    }
}
