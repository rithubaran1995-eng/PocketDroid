package com.example.pocketdroid.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkRequest
import com.example.pocketdroid.runtime.AlpineDnsSync
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.net.NetworkInterface

enum class NetworkAddressType(
    val label: String,
    val rank: Int,
) {
    HOTSPOT("Hotspot", 0),
    WIFI_OR_HOTSPOT("Wi-Fi or hotspot", 1),
    USB_ETHERNET("USB/Ethernet", 2),
    OTHER("Other", 3),
    VPN_TUN("VPN/Tunnel", 4),
}

data class LocalNetworkAddress(
    val interfaceName: String,
    val ip: String,
    val type: NetworkAddressType,
)

class LocalNetworkAddressMonitor(
    context: Context,
) {
    private val appContext = context.applicationContext

    suspend fun readAddresses(): List<LocalNetworkAddress> = withContext(Dispatchers.IO) {
        readSystemAddresses()
    }

    fun observeChanges(): Flow<List<LocalNetworkAddress>> = callbackFlow {
        trySend(readSystemAddresses())
        val cm = appContext.getSystemService(ConnectivityManager::class.java)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                launch(Dispatchers.IO) { runCatching { AlpineDnsSync.sync(appContext) } }
                trySend(readSystemAddresses())
            }

            override fun onLost(network: Network) {
                launch(Dispatchers.IO) { runCatching { AlpineDnsSync.sync(appContext) } }
                trySend(readSystemAddresses())
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                launch(Dispatchers.IO) { runCatching { AlpineDnsSync.sync(appContext) } }
                trySend(readSystemAddresses())
            }
        }
        val registered = runCatching {
            cm.registerNetworkCallback(NetworkRequest.Builder().build(), callback)
            true
        }.getOrDefault(false)

        awaitClose {
            if (registered) {
                runCatching { cm.unregisterNetworkCallback(callback) }
            }
        }
    }.flowOn(Dispatchers.IO).distinctUntilChanged()

    private fun readSystemAddresses(): List<LocalNetworkAddress> {
        val raw = mutableListOf<Pair<String, String>>()
        val cm = appContext.getSystemService(ConnectivityManager::class.java)
        if (cm != null) {
            val activeNetwork = runCatching { cm.activeNetwork }.getOrNull()
            if (activeNetwork != null) {
                collectAddressesFromNetwork(cm, activeNetwork, raw)
            }
        }
        val interfaces = runCatching { NetworkInterface.getNetworkInterfaces() }.getOrNull()
        if (interfaces != null) {
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                val isUp = runCatching { iface.isUp }.getOrDefault(false)
                val isLoopback = runCatching { iface.isLoopback }.getOrDefault(true)
                if (!isUp || isLoopback) continue

                val name = iface.name.orEmpty()
                if (isExcludedInterface(name)) continue

                val addresses = iface.inetAddresses
                while (addresses.hasMoreElements()) {
                    val addr = addresses.nextElement()
                    if (addr !is Inet4Address || addr.isLoopbackAddress || addr.isLinkLocalAddress) continue
                    val hostAddress = addr.hostAddress ?: continue
                    raw.add(name to hostAddress)
                }
            }
        }
        return rankAndFilter(raw)
    }

    private fun collectAddressesFromNetwork(
        cm: ConnectivityManager,
        network: Network,
        out: MutableList<Pair<String, String>>,
    ) {
        val props = runCatching { cm.getLinkProperties(network) }.getOrNull() ?: return
        val ifaceName = props.interfaceName.orEmpty()
        if (ifaceName.isEmpty() || isExcludedInterface(ifaceName)) return
        for (linkAddr in props.linkAddresses) {
            val addr = linkAddr.address
            if (addr !is Inet4Address || addr.isLoopbackAddress || addr.isLinkLocalAddress) continue
            val hostAddress = addr.hostAddress ?: continue
            out.add(ifaceName to hostAddress)
        }
    }

    companion object {
        private val EXCLUDED_PREFIXES = listOf("rmnet", "ccmni", "v4-rmnet")
        private val HOTSPOT_PREFIXES = listOf("ap", "swlan", "softap")
        private val WIFI_PREFIXES = listOf("wlan")
        private val USB_ETHERNET_PREFIXES = listOf("rndis", "eth")
        private val VPN_TUN_PREFIXES = listOf("tun", "tap", "tailscale", "wg", "ppp")

        fun isExcludedInterface(interfaceName: String): Boolean {
            val lower = interfaceName.trim().lowercase()
            return EXCLUDED_PREFIXES.any { lower.startsWith(it) }
        }

        fun classifyInterface(interfaceName: String): NetworkAddressType {
            val lower = interfaceName.trim().lowercase()
            return when {
                HOTSPOT_PREFIXES.any { lower.startsWith(it) } -> NetworkAddressType.HOTSPOT
                WIFI_PREFIXES.any { lower.startsWith(it) } -> NetworkAddressType.WIFI_OR_HOTSPOT
                USB_ETHERNET_PREFIXES.any { lower.startsWith(it) } -> NetworkAddressType.USB_ETHERNET
                VPN_TUN_PREFIXES.any { lower.startsWith(it) } -> NetworkAddressType.VPN_TUN
                else -> NetworkAddressType.OTHER
            }
        }

        fun isUsableIpv4(ip: String): Boolean {
            val trimmed = ip.trim()
            val parts = trimmed.split('.')
            if (parts.size != 4) return false
            val octets = parts.map { part ->
                if (part.isEmpty() || part.length > 3 || !part.all { it.isDigit() }) return false
                part.toIntOrNull()?.takeIf { it in 0..255 } ?: return false
            }
            if (octets[0] == 127) return false // loopback
            if (octets[0] == 169 && octets[1] == 254) return false // link-local
            if (octets[0] == 0) return false
            return true
        }

        fun rankAndFilter(raw: List<Pair<String, String>>): List<LocalNetworkAddress> {
            return raw
                .asSequence()
                .filter { (name, ip) -> !isExcludedInterface(name) && isUsableIpv4(ip) }
                .map { (name, ip) ->
                    LocalNetworkAddress(
                        interfaceName = name,
                        ip = ip.trim(),
                        type = classifyInterface(name),
                    )
                }
                .distinctBy { it.ip }
                .sortedWith(
                    compareBy<LocalNetworkAddress> { it.type.rank }
                        .thenBy { it.interfaceName.lowercase() }
                        .thenBy { it.ip }
                )
                .toList()
        }

        fun buildLocalUrl(ip: String, port: Int): String {
            val trimmed = ip.trim()
            if (port !in 1..65535) return ""
            val allowedHost = isUsableIpv4(trimmed) ||
                trimmed == "127.0.0.1" ||
                trimmed.equals("localhost", ignoreCase = true)
            if (!allowedHost) return ""
            return runCatching {
                java.net.URI("http", null, trimmed, port, null, null, null).toASCIIString()
            }.getOrDefault("")
        }

        fun validateWebhookAddress(raw: String): String? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null
            if (trimmed.any { it.isWhitespace() }) {
                return "Address must not contain spaces."
            }
            if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) {
                return "Address must start with http:// or https://"
            }
            return null
        }

        fun isValidWebhookAddress(raw: String): Boolean = validateWebhookAddress(raw) == null
    }
}
