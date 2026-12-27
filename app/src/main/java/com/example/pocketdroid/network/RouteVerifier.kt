package com.example.pocketdroid.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.net.UnknownHostException
import java.net.UnknownServiceException
import javax.net.ssl.SSLException

enum class RouteCheckKind {
    OK,
    DNS_NOT_FOUND,
    BAD_GATEWAY,
    TLS_ERROR,
    CLEARTEXT_BLOCKED,
    CONNECTION_FAILED,
    HTTP_ERROR,
    INVALID_URL,
}

data class RouteCheckResult(
    val kind: RouteCheckKind,
    val summary: String,
    val httpCode: Int? = null,
    val latencyMs: Long = 0L,
    val resolvedIp: String? = null,
) {
    val isReachable: Boolean
        get() = kind == RouteCheckKind.OK
}

object RouteVerifier {
    private const val TIMEOUT_MS = 5_000
    private const val MAX_REDIRECTS = 3
    private const val MAX_BODY_BYTES = 16 * 1024

    suspend fun verify(rawBaseUrl: String): RouteCheckResult = withContext(Dispatchers.IO) {
        val baseUrl = normalizeBaseUrl(rawBaseUrl)
            ?: return@withContext RouteCheckResult(
                kind = RouteCheckKind.INVALID_URL,
                summary = "Enter a valid http:// or https:// address",
            )

        val host = runCatching { URI(baseUrl).host }.getOrNull()
        if (host.isNullOrBlank()) {
            return@withContext RouteCheckResult(
                kind = RouteCheckKind.INVALID_URL,
                summary = "Address is missing a valid hostname",
            )
        }

        val startedNs = System.nanoTime()
        val resolvedIp = try {
            val addresses = InetAddress.getAllByName(host)
            addresses.firstOrNull { it.address.size == 4 }?.hostAddress
                ?: addresses.firstOrNull()?.hostAddress
        } catch (e: Exception) {
            val elapsedMs = elapsedMillis(startedNs)
            return@withContext classifyException(e, elapsedMs)
        }

        try {
            val healthzResponse = fetchWithRedirects(buildHealthzUrl(baseUrl))
            val elapsedMs = elapsedMillis(startedNs)
            if (healthzResponse.code == HttpURLConnection.HTTP_NOT_FOUND) {
                val rootResponse = fetchWithRedirects("$baseUrl/")
                val totalMs = elapsedMillis(startedNs)
                return@withContext classifyHttpResponse(
                    code = rootResponse.code,
                    body = rootResponse.body,
                    latencyMs = totalMs,
                    isFallbackRoot = true,
                ).copy(resolvedIp = resolvedIp)
            }
            return@withContext classifyHttpResponse(
                code = healthzResponse.code,
                body = healthzResponse.body,
                latencyMs = elapsedMs,
                isFallbackRoot = false,
            ).copy(resolvedIp = resolvedIp)
        } catch (e: Exception) {
            val elapsedMs = elapsedMillis(startedNs)
            return@withContext classifyException(e, elapsedMs).copy(resolvedIp = resolvedIp)
        }
    }

    private data class RawHttpResponse(val code: Int, val body: String)

    private fun fetchWithRedirects(initialUrl: String): RawHttpResponse {
        var currentUrl = initialUrl
        repeat(MAX_REDIRECTS + 1) { attempt ->
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                requestMethod = "GET"
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                setRequestProperty("Accept", "application/json, text/plain, */*")
                setRequestProperty("User-Agent", "PocketDroid-RouteVerifier/1.0")
            }
            try {
                val code = conn.responseCode
                if (code in REDIRECT_CODES && attempt < MAX_REDIRECTS) {
                    val location = conn.getHeaderField("Location")
                    if (!location.isNullOrBlank()) {
                        val resolved = URI(currentUrl).resolve(location).toString()
                        validateRedirectTarget(
                            initialUrl = initialUrl,
                            currentUrl = currentUrl,
                            resolvedTarget = resolved,
                        )
                        currentUrl = resolved
                        return@repeat
                    }
                }
                val stream = if (code in 200..399) conn.inputStream else conn.errorStream
                val body = stream?.use { input ->
                    val buffer = ByteArray(MAX_BODY_BYTES)
                    var total = 0
                    while (total < buffer.size) {
                        val read = input.read(buffer, total, buffer.size - total)
                        if (read <= 0) break
                        total += read
                    }
                    String(buffer, 0, total, Charsets.UTF_8)
                }.orEmpty()
                return RawHttpResponse(code, body)
            } finally {
                conn.disconnect()
            }
        }
        throw IOException("Too many redirects (more than $MAX_REDIRECTS)")
    }

    private fun elapsedMillis(startedNs: Long): Long =
        ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(0L)

    internal fun normalizeBaseUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return null
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        if (uri.host.isNullOrBlank()) return null
        return trimmed.trimEnd('/')
    }

    internal fun validateRedirectTarget(
        initialUrl: String,
        currentUrl: String,
        resolvedTarget: String,
        addressResolver: (String) -> Array<InetAddress> = { InetAddress.getAllByName(it) },
    ) {
        val initialUri = runCatching { URI(initialUrl) }.getOrNull()
            ?: throw IOException("Invalid initial URL")
        val currentUri = runCatching { URI(currentUrl) }.getOrNull()
            ?: throw IOException("Invalid current URL")
        val targetUri = runCatching { URI(resolvedTarget) }.getOrNull()
            ?: throw IOException("Invalid redirect target URL")

        val targetScheme = targetUri.scheme?.lowercase()
        if (targetScheme != "http" && targetScheme != "https") {
            throw IOException("Blocked redirect to unsupported scheme: ${targetUri.scheme}")
        }
        val initialScheme = initialUri.scheme?.lowercase()
        val currentScheme = currentUri.scheme?.lowercase()
        if ((initialScheme == "https" || currentScheme == "https") && targetScheme == "http") {
            throw IOException("Blocked insecure HTTPS-to-HTTP redirect downgrade")
        }

        val targetHost = targetUri.host?.lowercase()
            ?: throw IOException("Redirect target is missing a hostname")
        val initialHost = initialUri.host?.lowercase()
        if (targetHost == initialHost) {
            return
        }
        if (targetHost == "localhost" || targetHost == "ip6-localhost") {
            throw IOException("Blocked redirect to loopback host: $targetHost")
        }
        val addresses = try {
            addressResolver(targetHost)
        } catch (e: Exception) {
            throw IOException("Blocked redirect: failed to resolve host $targetHost", e)
        }
        if (addresses.isEmpty()) {
            throw IOException("Blocked redirect: host $targetHost resolved to no addresses")
        }
        for (addr in addresses) {
            if (isInternalOrReservedAddress(addr)) {
                throw IOException("Blocked redirect to private/loopback address: ${addr.hostAddress}")
            }
        }
    }

    internal fun isInternalOrReservedAddress(addr: InetAddress): Boolean {
        val bytes = addr.address
        val isIpv4Cgnat = bytes.size == 4 &&
            (bytes[0].toInt() and 0xFF) == 100 &&
            (bytes[1].toInt() and 0xFF) in 64..127
        val isIpv6Ula = bytes.size == 16 &&
            (bytes[0].toInt() and 0xFE) == 0xFC
        return addr.isLoopbackAddress ||
            addr.isSiteLocalAddress ||
            addr.isLinkLocalAddress ||
            addr.isAnyLocalAddress ||
            addr.isMulticastAddress ||
            isIpv4Cgnat ||
            isIpv6Ula
    }

    internal fun buildHealthzUrl(baseUrl: String): String = "${baseUrl.trimEnd('/')}/healthz"

    internal fun classifyHttpResponse(
        code: Int,
        body: String?,
        latencyMs: Long,
        isFallbackRoot: Boolean = false,
    ): RouteCheckResult {
        val suffix = if (isFallbackRoot) " on /" else ""
        return when {
            code == HttpURLConnection.HTTP_OK -> {
                val healthOk = !isFallbackRoot && body?.contains("\"ok\"", ignoreCase = true) == true
                val label = if (healthOk) {
                    "Reachable • HTTP 200 OK ($latencyMs ms)"
                } else {
                    "Reachable • HTTP 200$suffix ($latencyMs ms)"
                }
                RouteCheckResult(RouteCheckKind.OK, label, httpCode = code, latencyMs = latencyMs)
            }
            code in 201..299 -> RouteCheckResult(
                RouteCheckKind.OK,
                "Reachable • HTTP $code$suffix ($latencyMs ms)",
                httpCode = code,
                latencyMs = latencyMs,
            )
            code == HttpURLConnection.HTTP_BAD_GATEWAY ||
                code == HttpURLConnection.HTTP_UNAVAILABLE -> RouteCheckResult(
                RouteCheckKind.BAD_GATEWAY,
                "Tunnel up, app not responding (HTTP $code) — check n8n",
                httpCode = code,
                latencyMs = latencyMs,
            )
            code == HttpURLConnection.HTTP_UNAUTHORIZED || code == HttpURLConnection.HTTP_FORBIDDEN ->
                RouteCheckResult(
                    RouteCheckKind.HTTP_ERROR,
                    "Reached server, access restricted (HTTP $code)",
                    httpCode = code,
                    latencyMs = latencyMs,
                )
            else -> RouteCheckResult(
                RouteCheckKind.HTTP_ERROR,
                "Unexpected response (HTTP $code$suffix, $latencyMs ms)",
                httpCode = code,
                latencyMs = latencyMs,
            )
        }
    }

    internal fun classifyException(
        error: Throwable,
        latencyMs: Long,
    ): RouteCheckResult {
        val msg = error.message.orEmpty()
        return when {
            error is UnknownHostException -> RouteCheckResult(
                RouteCheckKind.DNS_NOT_FOUND,
                "DNS not found — check your CNAME or tunnel",
                latencyMs = latencyMs,
            )
            error is SSLException -> RouteCheckResult(
                RouteCheckKind.TLS_ERROR,
                "TLS/certificate error — check HTTPS setup",
                latencyMs = latencyMs,
            )
            error is UnknownServiceException ||
                msg.contains("Cleartext HTTP traffic", ignoreCase = true) -> RouteCheckResult(
                RouteCheckKind.CLEARTEXT_BLOCKED,
                "HTTPS required — Android blocks plain http:// checks",
                latencyMs = latencyMs,
            )
            error is SocketTimeoutException || error is ConnectException -> RouteCheckResult(
                RouteCheckKind.CONNECTION_FAILED,
                "Connection timed out or refused (CGNAT or port closed)",
                latencyMs = latencyMs,
            )
            else -> RouteCheckResult(
                RouteCheckKind.CONNECTION_FAILED,
                "Check failed: ${msg.ifBlank { error::class.java.simpleName }}",
                latencyMs = latencyMs,
            )
        }
    }

    private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
}
