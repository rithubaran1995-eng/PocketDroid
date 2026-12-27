package com.example.pocketdroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TailscaleModuleTest {

    @Test
    fun buildStartCommandIncludesUserspaceHardeningFlagsAndCleanup() {
        val defaultCmd = TailscaleModule.buildStartCommand(
            loginServer = "",
            useAuthKeyFile = false,
        )
        assertTrue(defaultCmd.contains("--tun=userspace-networking"))
        assertTrue(defaultCmd.contains("--no-logs-no-support"))
        assertTrue(defaultCmd.contains("--port=0"))
        assertTrue(defaultCmd.contains("--state=/root/.tailscale/tailscaled.state"))
        assertTrue(defaultCmd.contains("--socket=/tmp/tailscaled.sock"))
        assertTrue(defaultCmd.contains("rm -f /root/.tailscale/authkey"))
        assertFalse(defaultCmd.contains("--login-server="))
        assertFalse(defaultCmd.contains("--auth-key="))

        // Verify cleanup() waits for $DAEMON_PID before removing /tmp/tailscaled.sock so proot stays alive.
        val cleanupStart = defaultCmd.indexOf("cleanup() {")
        val cleanupEnd = defaultCmd.indexOf("}; ", startIndex = cleanupStart)
        val cleanupBody = defaultCmd.substring(cleanupStart, cleanupEnd)
        val killIdx = cleanupBody.indexOf("kill \"\$DAEMON_PID\"")
        val waitIdx = cleanupBody.indexOf("wait \"\$DAEMON_PID\"")
        val rmSockIdx = cleanupBody.indexOf("rm -f /tmp/tailscaled.sock")
        assertTrue(killIdx >= 0 && waitIdx > killIdx && rmSockIdx > waitIdx)

        val headscaleCmd = TailscaleModule.buildStartCommand(
            loginServer = "https://hs.example.com",
            useAuthKeyFile = true,
        )
        assertTrue(headscaleCmd.contains("--login-server='https://hs.example.com'"))
        assertTrue(headscaleCmd.contains("--auth-key=file:/root/.tailscale/authkey"))
    }

    @Test
    fun validateLoginServerRejectsShellMetacharacters() {
        assertNull(TailscaleModule.validateLoginServer(""))
        assertNull(TailscaleModule.validateLoginServer("https://headscale.example.com"))
        assertNull(TailscaleModule.validateLoginServer("http://localhost:8080"))
        assertNull(TailscaleModule.validateLoginServer("http://127.0.0.1:8080"))

        assertNotNull(TailscaleModule.validateLoginServer("http://192.168.1.5:8080"))
        assertNotNull(TailscaleModule.validateLoginServer("http://headscale.example.com"))
        assertNotNull(TailscaleModule.validateLoginServer("https://hs.example.com;id"))
        assertNotNull(TailscaleModule.validateLoginServer("https://hs.example.com\$(whoami)"))
        assertNotNull(TailscaleModule.validateLoginServer("https://hs.example.com`id`"))
        assertNotNull(TailscaleModule.validateLoginServer("https://hs.example.com'foo"))
        assertNotNull(TailscaleModule.validateLoginServer("ftp://hs.example.com"))
    }

    @Test
    fun parseLoginUrlMatchesTailscaleAndHeadscaleUrls() {
        assertEquals(
            "https://login.tailscale.com/a/123456abcdef",
            TailscaleModule.parseLoginUrl("To authenticate, visit:\n  https://login.tailscale.com/a/123456abcdef"),
        )
        assertEquals(
            "https://hs.example.com/register/abc123def",
            TailscaleModule.parseLoginUrl(
                line = "Open https://hs.example.com/register/abc123def in browser",
                configuredLoginServer = "https://hs.example.com",
            ),
        )
        // Reject /register/ links on unexpected hosts to prevent phishing.
        assertNull(
            TailscaleModule.parseLoginUrl("Open https://evil.example.net/register/abc123def in browser")
        )
        assertNull(
            TailscaleModule.parseLoginUrl(
                line = "Open https://evil.example.net/register/abc123def in browser",
                configuredLoginServer = "https://hs.example.com",
            )
        )
        assertNull(TailscaleModule.parseLoginUrl("No link here"))
    }

    @Test
    fun parseTailscaleIpv4EnforcesMarkerAndCgnatRange() {
        assertEquals("100.64.0.1", TailscaleModule.parseTailscaleIpv4("TAILSCALE_IP=100.64.0.1"))
        assertEquals("100.127.255.254", TailscaleModule.parseTailscaleIpv4("TAILSCALE_IP=100.127.255.254"))
        // Raw log lines with cellular CGNAT IPs (e.g., Jio/Airtel rmnet_data0) must never match.
        assertNull(TailscaleModule.parseTailscaleIpv4("interfaces: rmnet_data0 100.82.10.5"))
        assertNull(TailscaleModule.parseTailscaleIpv4("ip: 100.127.255.254"))
        assertNull(TailscaleModule.parseTailscaleIpv4("TAILSCALE_IP=100.63.1.1"))
        assertNull(TailscaleModule.parseTailscaleIpv4("TAILSCALE_IP=100.128.0.1"))
        assertNull(TailscaleModule.parseTailscaleIpv4("TAILSCALE_IP=192.168.1.10"))
    }

    @Test
    fun parseMagicDnsHostAndStatusJsonWorkCleanly() {
        assertEquals(
            "phone.tail1234.ts.net",
            TailscaleModule.parseMagicDnsHost("MAGIC_DNS=phone.tail1234.ts.net."),
        )

        val runningJson = """{"BackendState":"Running","Self":{"Online":true,"Relay":"blr"}}"""
        val (ok, detail) = TailscaleModule.parseStatusJsonCheck(0, runningJson)
        assertTrue(ok)
        assertTrue(detail.contains("blr"))

        val needsLoginJson = """{"BackendState":"NeedsLogin","Self":{"Online":false,"Relay":""}}"""
        val (loginOk, loginDetail) = TailscaleModule.parseStatusJsonCheck(0, needsLoginJson)
        assertFalse(loginOk)
        assertTrue(loginDetail.contains("sign-in"))
    }

    @Test
    fun redactSecretsMasksAuthKeys() {
        val line = "tailscale up --auth-key=tskey-auth-SECRET123 --login-server=https://hs.example.com"
        val redacted = TailscaleModule.redactSecrets(line)
        assertFalse(redacted.contains("SECRET123"))
        assertTrue(redacted.contains("[REDACTED]"))
    }

    @Test
    fun isNetlinkPermissionDeniedDetectsNonRetryableAndroidRestriction() {
        assertTrue(TailscaleModule.isNetlinkPermissionDenied("netlinkrib: permission denied"))
        assertTrue(TailscaleModule.isNetlinkPermissionDenied("netmon.New: route ip+net: netlinkrib: permission denied"))
        assertFalse(TailscaleModule.isNetlinkPermissionDenied("BackendState: Running"))
    }
}
