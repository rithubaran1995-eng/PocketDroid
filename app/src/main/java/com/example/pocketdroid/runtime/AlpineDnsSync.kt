package com.example.pocketdroid.runtime

import android.content.Context
import android.net.ConnectivityManager
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress

/**
 * Syncs Android's active IPv4 DNS servers into Alpine's `/etc/resolv.conf`
 * while capping the total nameserver count to 3 (musl libc limit).
 */
object AlpineDnsSync {
    const val MAX_NAMESERVERS = 3
    const val MAX_DEVICE_DNS = 2
    const val RESOLV_OPTIONS_LINE = "options timeout:2 attempts:2"
    val FALLBACK_DNS_SERVERS: List<String> = listOf("8.8.8.8", "1.1.1.1")

    private val lock = Any()

    /**
     * Updates `<rootfsDir>/etc/resolv.conf` atomically when content changes.
     * Returns `true` if the file was updated, `false` if rootfs is missing or already in sync.
     */
    fun sync(
        context: Context,
        rootfsDir: File = RuntimePaths(context).rootfsDir,
    ): Boolean {
        if (!rootfsDir.isDirectory) return false
        val deviceDns = readActiveIpv4Dns(context)
        val content = buildResolvConf(deviceDns)
        return writeIfChanged(File(rootfsDir, "etc/resolv.conf"), content)
    }

    internal fun readActiveIpv4Dns(context: Context): List<String> {
        return try {
            val cm = context.getSystemService(ConnectivityManager::class.java) ?: return emptyList()
            val network = cm.activeNetwork ?: return emptyList()
            val dnsServers = cm.getLinkProperties(network)?.dnsServers ?: return emptyList()
            filterUsableIpv4Dns(dnsServers)
        } catch (_: Exception) {
            emptyList()
        }
    }

    internal fun filterUsableIpv4Dns(addresses: List<InetAddress>): List<String> {
        return addresses
            .asSequence()
            .filterIsInstance<Inet4Address>()
            .filter { addr ->
                !addr.isLoopbackAddress &&
                    !addr.isLinkLocalAddress &&
                    !addr.isAnyLocalAddress &&
                    !addr.isMulticastAddress
            }
            .mapNotNull { it.hostAddress?.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .toList()
    }

    internal fun buildResolvConf(deviceIpv4Dns: List<String>): String {
        val chosen = mutableListOf<String>()
        for (raw in deviceIpv4Dns) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || !isUsableIpv4String(trimmed)) continue
            if (trimmed !in chosen) {
                chosen.add(trimmed)
                if (chosen.size >= MAX_DEVICE_DNS) break
            }
        }
        for (fallback in FALLBACK_DNS_SERVERS) {
            if (chosen.size >= MAX_NAMESERVERS) break
            if (fallback !in chosen) {
                chosen.add(fallback)
            }
        }
        return buildString {
            append(RESOLV_OPTIONS_LINE)
            append('\n')
            chosen.take(MAX_NAMESERVERS).forEach { server ->
                append("nameserver ")
                append(server)
                append('\n')
            }
        }
    }

    private fun isUsableIpv4String(ip: String): Boolean {
        val parts = ip.split('.')
        if (parts.size != 4) return false
        val octets = parts.map { part ->
            if (part.isEmpty() || part.length > 3 || !part.all { it.isDigit() }) return false
            part.toIntOrNull()?.takeIf { it in 0..255 } ?: return false
        }
        if (octets[0] == 127) return false // loopback
        if (octets[0] == 169 && octets[1] == 254) return false // link-local
        if (octets[0] == 0) return false
        if (octets[0] in 224..255) return false // multicast/reserved
        return true
    }

    internal fun writeIfChanged(resolvFile: File, desiredContent: String): Boolean {
        synchronized(lock) {
            val current = runCatching {
                if (resolvFile.isFile) resolvFile.readText(Charsets.UTF_8) else null
            }.getOrNull()
            if (current == desiredContent) return false

            val parent = resolvFile.parentFile ?: return false
            if (!parent.exists() && !parent.mkdirs()) return false

            val tempFile = File(parent, ".resolv.conf.tmp.${System.nanoTime()}")
            return try {
                tempFile.writeText(desiredContent, Charsets.UTF_8)
                if (!tempFile.renameTo(resolvFile)) {
                    resolvFile.writeText(desiredContent, Charsets.UTF_8)
                }
                true
            } catch (_: Exception) {
                false
            } finally {
                if (tempFile.exists()) {
                    tempFile.delete()
                }
            }
        }
    }
}
