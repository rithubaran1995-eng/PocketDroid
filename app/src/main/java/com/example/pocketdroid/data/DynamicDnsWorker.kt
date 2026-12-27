package com.example.pocketdroid.data

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.pocketdroid.AppPreferences
import com.example.pocketdroid.LogStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

enum class DdnsProvider(val label: String) {
    OFF("Off"),
    DUCKDNS("DuckDNS"),
    CLOUDFLARE("Cloudflare");

    companion object {
        fun fromStorageValue(raw: String?): DdnsProvider {
            return entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: OFF
        }
    }
}

data class DdnsUpdateResult(
    val updated: Boolean,
    val skippedUnchanged: Boolean,
    val ip: String?,
    val statusMessage: String,
    val isError: Boolean,
)

object DynamicDnsUpdater {
    private const val TAG = "DynamicDNS"
    private const val TIMEOUT_MS = 5_000
    internal const val MAX_HTTP_BODY_BYTES = 64 * 1024
    private val IP_CHECK_URLS = listOf(
        "https://api.ipify.org",
        "https://ifconfig.me/ip",
    )

    suspend fun runOnce(
        context: Context,
        force: Boolean = false,
    ): DdnsUpdateResult = withContext(Dispatchers.IO) {
        val prefs = AppPreferences(context.applicationContext)
        val provider = prefs.ddnsProvider
        if (provider == DdnsProvider.OFF) {
            return@withContext DdnsUpdateResult(
                updated = false,
                skippedUnchanged = false,
                ip = null,
                statusMessage = "Dynamic DNS is off",
                isError = false,
            )
        }

        val currentIp = fetchPublicIpv4()
            ?: return@withContext recordResult(
                prefs = prefs,
                ip = null,
                updated = false,
                skipped = false,
                statusMessage = "Could not detect public IPv4 address",
                isError = true,
            )

        if (!force && shouldSkipUpdate(currentIp, prefs.ddnsLastPublicIp)) {
            val msg = "IP unchanged ($currentIp) — skipped update"
            prefs.ddnsLastUpdateAtMs = System.currentTimeMillis()
            prefs.ddnsLastUpdateStatus = msg
            return@withContext DdnsUpdateResult(
                updated = false,
                skippedUnchanged = true,
                ip = currentIp,
                statusMessage = msg,
                isError = false,
            )
        }

        val result = when (provider) {
            DdnsProvider.DUCKDNS -> updateDuckDns(
                domain = prefs.ddnsDuckDnsDomain,
                token = prefs.ddnsDuckDnsToken,
                ip = currentIp,
            )
            DdnsProvider.CLOUDFLARE -> updateCloudflare(
                zoneId = prefs.ddnsCloudflareZoneId,
                recordName = prefs.ddnsCloudflareRecordName,
                token = prefs.ddnsCloudflareToken,
                ip = currentIp,
            )
            DdnsProvider.OFF -> DdnsUpdateResult(false, false, currentIp, "Dynamic DNS is off", false)
        }
        recordResult(
            prefs = prefs,
            ip = if (!result.isError) currentIp else null,
            updated = result.updated,
            skipped = result.skippedUnchanged,
            statusMessage = result.statusMessage,
            isError = result.isError,
        )
    }

    private fun recordResult(
        prefs: AppPreferences,
        ip: String?,
        updated: Boolean,
        skipped: Boolean,
        statusMessage: String,
        isError: Boolean,
    ): DdnsUpdateResult {
        if (ip != null && !isError) {
            prefs.ddnsLastPublicIp = ip
        }
        prefs.ddnsLastUpdateAtMs = System.currentTimeMillis()
        prefs.ddnsLastUpdateStatus = statusMessage
        LogStore.append(
            TAG,
            statusMessage,
            if (isError) LogStore.Level.WARN else LogStore.Level.INFO,
        )
        return DdnsUpdateResult(
            updated = updated,
            skippedUnchanged = skipped,
            ip = ip ?: prefs.ddnsLastPublicIp.ifBlank { null },
            statusMessage = statusMessage,
            isError = isError,
        )
    }

    private fun fetchPublicIpv4(): String? {
        for (endpoint in IP_CHECK_URLS) {
            val response = runCatching { httpRequest(endpoint, "GET") }.getOrNull() ?: continue
            val candidate = response.body.trim()
            if (response.code in 200..299 && isValidIpv4(candidate)) {
                return candidate
            }
        }
        return null
    }

    private fun updateDuckDns(
        domain: String,
        token: String,
        ip: String,
    ): DdnsUpdateResult {
        val cleanDomain = normalizeDuckDnsDomain(domain)
        if (cleanDomain.isEmpty() || token.isBlank()) {
            return DdnsUpdateResult(false, false, ip, "Enter DuckDNS domain and token first", true)
        }
        val url = buildDuckDnsUpdateUrl(cleanDomain, token.trim(), ip)
        return try {
            val response = httpRequest(url, "GET")
            if (response.code in 200..299 && parseDuckDnsResponse(response.body)) {
                DdnsUpdateResult(true, false, ip, "DuckDNS updated $cleanDomain → $ip", false)
            } else {
                // Never log the raw DuckDNS URL because it carries the secret token.
                DdnsUpdateResult(false, false, ip, "DuckDNS rejected update (HTTP ${response.code})", true)
            }
        } catch (e: Exception) {
            DdnsUpdateResult(false, false, ip, "DuckDNS update failed (${e::class.java.simpleName})", true)
        }
    }

    private fun updateCloudflare(
        zoneId: String,
        recordName: String,
        token: String,
        ip: String,
    ): DdnsUpdateResult {
        val cleanZone = zoneId.trim()
        val cleanRecord = recordName.trim()
        val cleanToken = token.trim()
        if (cleanZone.isEmpty() || cleanRecord.isEmpty() || cleanToken.isEmpty()) {
            return DdnsUpdateResult(
                false,
                false,
                ip,
                "Enter Cloudflare zone ID, record name, and API token first",
                true,
            )
        }
        val encodedName = URLEncoder.encode(cleanRecord, "UTF-8")
        val listUrl = "https://api.cloudflare.com/client/v4/zones/$cleanZone/dns_records?type=A&name=$encodedName"
        val headers = mapOf("Authorization" to "Bearer $cleanToken")

        return try {
            val listResp = httpRequest(listUrl, "GET", headers = headers)
            if (listResp.code !in 200..299 || !parseCloudflareSuccess(listResp.body)) {
                return DdnsUpdateResult(
                    false,
                    false,
                    ip,
                    "Cloudflare lookup failed (HTTP ${listResp.code})",
                    true,
                )
            }
            val recordId = parseCloudflareListRecordId(listResp.body)
                ?: return DdnsUpdateResult(
                    false,
                    false,
                    ip,
                    "No A record found — create it in Cloudflare first",
                    true,
                )

            val updateUrl = "https://api.cloudflare.com/client/v4/zones/$cleanZone/dns_records/$recordId"
            val payload = buildCloudflareRecordPayload(cleanRecord, ip)
            val putResp = httpRequest(
                url = updateUrl,
                method = "PUT",
                headers = headers + ("Content-Type" to "application/json"),
                jsonBody = payload,
            )
            if (putResp.code in 200..299 && parseCloudflareSuccess(putResp.body)) {
                DdnsUpdateResult(true, false, ip, "Cloudflare updated $cleanRecord → $ip", false)
            } else {
                DdnsUpdateResult(false, false, ip, "Cloudflare update failed (HTTP ${putResp.code})", true)
            }
        } catch (e: Exception) {
            DdnsUpdateResult(false, false, ip, "Cloudflare error (${e::class.java.simpleName})", true)
        }
    }

    private data class HttpResp(val code: Int, val body: String)

    private fun httpRequest(
        url: String,
        method: String,
        headers: Map<String, String> = emptyMap(),
        jsonBody: String? = null,
    ): HttpResp {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            instanceFollowRedirects = true
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
            if (jsonBody != null) {
                doOutput = true
                outputStream.use { out -> out.write(jsonBody.toByteArray(Charsets.UTF_8)) }
            }
        }
        return try {
            val code = conn.responseCode
            val stream = if (code in 200..399) conn.inputStream else conn.errorStream
            val body = stream?.use { readLimitedUtf8(it, MAX_HTTP_BODY_BYTES) }.orEmpty()
            HttpResp(code, body)
        } finally {
            conn.disconnect()
        }
    }

    internal fun readLimitedUtf8(input: InputStream, maxBytes: Int = MAX_HTTP_BODY_BYTES): String {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            total += read
            if (total > maxBytes) {
                throw IOException("HTTP response exceeded maximum allowed size ($maxBytes bytes)")
            }
            out.write(buffer, 0, read)
        }
        return out.toString(Charsets.UTF_8.name())
    }

    internal fun isValidIpv4(raw: String): Boolean {
        val parts = raw.trim().split('.')
        if (parts.size != 4) return false
        return parts.all { part ->
            part.isNotEmpty() && part.length <= 3 && part.all { it.isDigit() } &&
                (part.toIntOrNull() in 0..255)
        }
    }

    internal fun shouldSkipUpdate(currentIp: String, lastIp: String): Boolean {
        val cur = currentIp.trim()
        val prev = lastIp.trim()
        return cur.isNotEmpty() && cur == prev
    }

    internal fun normalizeDuckDnsDomain(raw: String): String {
        return raw.trim()
            .lowercase()
            .removePrefix("https://")
            .removePrefix("http://")
            .substringBefore('/')
            .removeSuffix(".duckdns.org")
            .trim('.')
    }

    internal fun buildDuckDnsUpdateUrl(domain: String, token: String, ip: String): String {
        val cleanDomain = normalizeDuckDnsDomain(domain)
        val encodedDomain = URLEncoder.encode(cleanDomain, "UTF-8")
        val encodedToken = URLEncoder.encode(token.trim(), "UTF-8")
        val encodedIp = URLEncoder.encode(ip.trim(), "UTF-8")
        return "https://www.duckdns.org/update?domains=$encodedDomain&token=$encodedToken&ip=$encodedIp"
    }

    internal fun parseDuckDnsResponse(body: String): Boolean {
        return body.trim().equals("OK", ignoreCase = true)
    }

    /**
     * Builds the Cloudflare DNS PUT payload using JsonObject (no @Serializable DTOs, R8-safe).
     * Defaults proxied = false (DNS-only A record).
     */
    internal fun buildCloudflareRecordPayload(recordName: String, ip: String): String {
        return buildJsonObject {
            put("type", "A")
            put("name", recordName.trim())
            put("content", ip.trim())
            put("ttl", 120)
            put("proxied", false)
        }.toString()
    }

    internal fun parseCloudflareSuccess(jsonText: String): Boolean {
        return try {
            val root = Json.parseToJsonElement(jsonText).jsonObject
            root["success"]?.jsonPrimitive?.booleanOrNull == true
        } catch (_: Exception) {
            false
        }
    }

    internal fun parseCloudflareListRecordId(jsonText: String): String? {
        return try {
            val root = Json.parseToJsonElement(jsonText).jsonObject
            val result = root["result"]?.jsonArray ?: return null
            val first = result.firstOrNull()?.jsonObject ?: return null
            first["id"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }
}

class DynamicDnsWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val result = DynamicDnsUpdater.runOnce(applicationContext, force = false)
        return if (result.isError && runAttemptCount < MAX_RETRIES) {
            Result.retry()
        } else {
            Result.success()
        }
    }

    companion object {
        private const val MAX_RETRIES = 2
    }
}

object DynamicDnsScheduler {
    const val UNIQUE_WORK_NAME = "pocketdroid_ddns"

    fun sync(context: Context, provider: DdnsProvider) {
        val workManager = WorkManager.getInstance(context.applicationContext)
        if (provider == DdnsProvider.OFF) {
            workManager.cancelUniqueWork(UNIQUE_WORK_NAME)
            return
        }
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val request = PeriodicWorkRequestBuilder<DynamicDnsWorker>(1L, TimeUnit.HOURS)
            .setConstraints(constraints)
            .build()
        workManager.enqueueUniquePeriodicWork(
            UNIQUE_WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request,
        )
    }
}
