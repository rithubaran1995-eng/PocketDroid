package com.example.pocketdroid

import com.example.pocketdroid.network.RouteCheckKind
import com.example.pocketdroid.network.RouteVerifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.net.UnknownServiceException
import javax.net.ssl.SSLHandshakeException

class RouteVerifierTest {

    @Test
    fun normalizeBaseUrlAndHealthzBuilder() {
        assertEquals("https://n8n.example.com", RouteVerifier.normalizeBaseUrl("  https://n8n.example.com/// "))
        assertEquals("http://127.0.0.1:5678", RouteVerifier.normalizeBaseUrl("http://127.0.0.1:5678/"))
        assertEquals("https://n8n.example.com/healthz", RouteVerifier.buildHealthzUrl("https://n8n.example.com/"))

        assertNull(RouteVerifier.normalizeBaseUrl("ftp://example.com"))
        assertNull(RouteVerifier.normalizeBaseUrl("not a url"))
        assertNull(RouteVerifier.normalizeBaseUrl(""))
    }

    @Test
    fun classifyHttpResponsesHandlesOkBadGatewayAndFallback() {
        val ok = RouteVerifier.classifyHttpResponse(200, """{"status":"ok"}""", 184L)
        assertEquals(RouteCheckKind.OK, ok.kind)
        assertTrue(ok.isReachable)
        assertEquals("Reachable • HTTP 200 OK (184 ms)", ok.summary)

        val okRoot = RouteVerifier.classifyHttpResponse(200, "<html></html>", 92L, isFallbackRoot = true)
        assertEquals(RouteCheckKind.OK, okRoot.kind)
        assertEquals("Reachable • HTTP 200 on / (92 ms)", okRoot.summary)

        val badGw = RouteVerifier.classifyHttpResponse(502, "Bad Gateway", 300L)
        assertEquals(RouteCheckKind.BAD_GATEWAY, badGw.kind)
        assertFalse(badGw.isReachable)
        assertTrue(badGw.summary.contains("502"))

        val unavail = RouteVerifier.classifyHttpResponse(503, "", 310L)
        assertEquals(RouteCheckKind.BAD_GATEWAY, unavail.kind)
        assertTrue(unavail.summary.contains("503"))
    }

    @Test
    fun classifyExceptionsHandlesDnsTlsCleartextAndTimeouts() {
        val dns = RouteVerifier.classifyException(UnknownHostException("bad.example"), 25L)
        assertEquals(RouteCheckKind.DNS_NOT_FOUND, dns.kind)
        assertTrue(dns.summary.contains("DNS not found"))

        val tls = RouteVerifier.classifyException(SSLHandshakeException("cert invalid"), 80L)
        assertEquals(RouteCheckKind.TLS_ERROR, tls.kind)
        assertTrue(tls.summary.contains("TLS"))

        val cleartextIo = RouteVerifier.classifyException(
            IOException("Cleartext HTTP traffic to example.com not permitted"),
            10L,
        )
        assertEquals(RouteCheckKind.CLEARTEXT_BLOCKED, cleartextIo.kind)
        assertTrue(cleartextIo.summary.contains("HTTPS required"))

        val cleartextSvc = RouteVerifier.classifyException(
            UnknownServiceException("CLEARTEXT communication not permitted"),
            12L,
        )
        assertEquals(RouteCheckKind.CLEARTEXT_BLOCKED, cleartextSvc.kind)

        val timeout = RouteVerifier.classifyException(SocketTimeoutException("timed out"), 5000L)
        assertEquals(RouteCheckKind.CONNECTION_FAILED, timeout.kind)
        assertTrue(timeout.summary.contains("CGNAT"))

        val refused = RouteVerifier.classifyException(ConnectException("ECONNREFUSED"), 15L)
        assertEquals(RouteCheckKind.CONNECTION_FAILED, refused.kind)
    }

    @Test
    fun validateRedirectTargetBlocksDowngradesSchemesAndInternalSsrf() {
        val publicResolver: (String) -> Array<java.net.InetAddress> = { host ->
            when (host) {
                "public.example.com" -> arrayOf(java.net.InetAddress.getByAddress(byteArrayOf(93.toByte(), 184.toByte(), 216.toByte(), 34)))
                "internal.example.com" -> arrayOf(java.net.InetAddress.getByAddress(byteArrayOf(10, 0, 0, 5)))
                "lan.example.com" -> arrayOf(java.net.InetAddress.getByAddress(byteArrayOf(192.toByte(), 168.toByte(), 1, 10)))
                "meta.example.com" -> arrayOf(java.net.InetAddress.getByAddress(byteArrayOf(169.toByte(), 254.toByte(), 169.toByte(), 254.toByte())))
                "cgnat.example.com" -> arrayOf(java.net.InetAddress.getByAddress(byteArrayOf(100, 64, 0, 5)))
                else -> arrayOf(java.net.InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
            }
        }

        // Valid same-host and public HTTPS redirects succeed.
        RouteVerifier.validateRedirectTarget(
            initialUrl = "https://public.example.com/healthz",
            currentUrl = "https://public.example.com/healthz",
            resolvedTarget = "https://public.example.com/login",
            addressResolver = publicResolver,
        )
        // Same loopback host redirects stay allowed when user probed localhost directly.
        RouteVerifier.validateRedirectTarget(
            initialUrl = "http://127.0.0.1:5678/healthz",
            currentUrl = "http://127.0.0.1:5678/healthz",
            resolvedTarget = "http://127.0.0.1:5678/",
            addressResolver = publicResolver,
        )

        val blockedCases = listOf(
            "http://public.example.com/downgrade",
            "file:///etc/passwd",
            "ftp://public.example.com/x",
            "https://localhost/admin",
            "https://127.0.0.1:5678/healthz",
            "https://internal.example.com/",
            "https://lan.example.com/",
            "https://meta.example.com/latest/meta-data",
            "https://cgnat.example.com/",
        )
        for (target in blockedCases) {
            val err = runCatching {
                RouteVerifier.validateRedirectTarget(
                    initialUrl = "https://public.example.com/healthz",
                    currentUrl = "https://public.example.com/healthz",
                    resolvedTarget = target,
                    addressResolver = publicResolver,
                )
            }.exceptionOrNull()
            assertTrue("Expected redirect blocked for $target", err is IOException)
        }
    }
}
