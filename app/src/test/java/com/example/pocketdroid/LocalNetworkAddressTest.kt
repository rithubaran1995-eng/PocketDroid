package com.example.pocketdroid

import com.example.pocketdroid.data.LocalNetworkAddressMonitor
import com.example.pocketdroid.data.NetworkAddressType
import com.example.pocketdroid.ui.components.validateQrPayload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalNetworkAddressTest {

    @Test
    fun classifyAndExcludeInterfacesByName() {
        assertTrue(LocalNetworkAddressMonitor.isExcludedInterface("rmnet0"))
        assertTrue(LocalNetworkAddressMonitor.isExcludedInterface("RMNET_DATA1"))
        assertTrue(LocalNetworkAddressMonitor.isExcludedInterface("ccmni0"))
        assertTrue(LocalNetworkAddressMonitor.isExcludedInterface("v4-rmnet_data2"))
        assertFalse(LocalNetworkAddressMonitor.isExcludedInterface("wlan0"))
        assertFalse(LocalNetworkAddressMonitor.isExcludedInterface("ap0"))

        assertEquals(NetworkAddressType.HOTSPOT, LocalNetworkAddressMonitor.classifyInterface("ap0"))
        assertEquals(NetworkAddressType.HOTSPOT, LocalNetworkAddressMonitor.classifyInterface("swlan0"))
        assertEquals(NetworkAddressType.HOTSPOT, LocalNetworkAddressMonitor.classifyInterface("softap0"))
        assertEquals(NetworkAddressType.WIFI_OR_HOTSPOT, LocalNetworkAddressMonitor.classifyInterface("wlan0"))
        assertEquals(NetworkAddressType.USB_ETHERNET, LocalNetworkAddressMonitor.classifyInterface("rndis0"))
        assertEquals(NetworkAddressType.USB_ETHERNET, LocalNetworkAddressMonitor.classifyInterface("eth0"))
        assertEquals(NetworkAddressType.VPN_TUN, LocalNetworkAddressMonitor.classifyInterface("tun0"))
        assertEquals(NetworkAddressType.VPN_TUN, LocalNetworkAddressMonitor.classifyInterface("tap0"))
        assertEquals(NetworkAddressType.VPN_TUN, LocalNetworkAddressMonitor.classifyInterface("tailscale0"))
        assertEquals(NetworkAddressType.VPN_TUN, LocalNetworkAddressMonitor.classifyInterface("wg0"))
        assertEquals(NetworkAddressType.VPN_TUN, LocalNetworkAddressMonitor.classifyInterface("ppp0"))
    }

    @Test
    fun usableIpv4FiltersLoopbackLinkLocalIpv6AndInvalid() {
        assertTrue(LocalNetworkAddressMonitor.isUsableIpv4("192.168.43.1"))
        assertTrue(LocalNetworkAddressMonitor.isUsableIpv4("10.0.0.5"))
        assertFalse(LocalNetworkAddressMonitor.isUsableIpv4("127.0.0.1"))
        assertFalse(LocalNetworkAddressMonitor.isUsableIpv4("169.254.10.20"))
        assertFalse(LocalNetworkAddressMonitor.isUsableIpv4("0.0.0.0"))
        assertFalse(LocalNetworkAddressMonitor.isUsableIpv4("fe80::1"))
        assertFalse(LocalNetworkAddressMonitor.isUsableIpv4("192.168.1"))
        assertFalse(LocalNetworkAddressMonitor.isUsableIpv4("999.1.1.1"))
        assertFalse(LocalNetworkAddressMonitor.isUsableIpv4(""))
    }

    @Test
    fun rankAndFilterOrdersHotspotThenWifiThenUsbThenOtherThenVpnAndDropsExcluded() {
        val raw = listOf(
            "rmnet_data0" to "100.64.0.1",
            "ccmni0" to "10.20.30.40",
            "v4-rmnet0" to "10.20.30.41",
            "wlan0" to "169.254.1.2",
            "lo" to "127.0.0.1",
            "tun0" to "10.8.0.2",
            "wg0" to "10.9.0.2",
            "bridge0" to "172.17.0.1",
            "eth0" to "192.168.7.2",
            "rndis0" to "192.168.42.129",
            "wlan0" to "192.168.1.42",
            "ap0" to "192.168.43.1",
            "swlan0" to "192.168.43.1", // duplicate IP should be dropped
        )

        val ranked = LocalNetworkAddressMonitor.rankAndFilter(raw)

        assertEquals(
            listOf(
                "ap0" to "192.168.43.1",
                "wlan0" to "192.168.1.42",
                "eth0" to "192.168.7.2",
                "rndis0" to "192.168.42.129",
                "bridge0" to "172.17.0.1",
                "tun0" to "10.8.0.2",
                "wg0" to "10.9.0.2",
            ),
            ranked.map { it.interfaceName to it.ip },
        )
        assertEquals(NetworkAddressType.HOTSPOT, ranked[0].type)
        assertEquals(NetworkAddressType.WIFI_OR_HOTSPOT, ranked[1].type)
        assertEquals(NetworkAddressType.USB_ETHERNET, ranked[2].type)
        assertEquals(NetworkAddressType.OTHER, ranked[4].type)
        assertEquals(NetworkAddressType.VPN_TUN, ranked[5].type)
        assertEquals(NetworkAddressType.VPN_TUN, ranked[6].type)
    }

    @Test
    fun buildLocalUrlFormatsHttpIpPortAndRejectsInvalidInputs() {
        assertEquals("http://192.168.43.1:5678", LocalNetworkAddressMonitor.buildLocalUrl("192.168.43.1", 5678))
        assertEquals("http://10.0.0.2:5680", LocalNetworkAddressMonitor.buildLocalUrl(" 10.0.0.2 ", 5680))
        assertEquals("http://127.0.0.1:5678", LocalNetworkAddressMonitor.buildLocalUrl("127.0.0.1", 5678))
        assertEquals("", LocalNetworkAddressMonitor.buildLocalUrl("not-an-ip", 5678))
        assertEquals("", LocalNetworkAddressMonitor.buildLocalUrl("192.168.43.1", 0))
        assertEquals("", LocalNetworkAddressMonitor.buildLocalUrl("192.168.43.1", 70000))
        assertEquals("", LocalNetworkAddressMonitor.buildLocalUrl("0.0.0.0", 5678))
    }

    @Test
    fun validateQrPayloadRejectsEmptyMalformedSchemeAndZeroSize() {
        assertNull(validateQrPayload("http://192.168.43.1:5678", 320))
        assertNull(validateQrPayload("https://example.com", 320))
        assertNotNull(validateQrPayload("", 320))
        assertNotNull(validateQrPayload("   ", 320))
        assertNotNull(validateQrPayload("http://192.168.43.1:5678", 0))
        assertNotNull(validateQrPayload("ftp://192.168.43.1:5678", 320))
        assertNotNull(validateQrPayload("not a uri", 320))
        assertNotNull(validateQrPayload("http:///no-host", 320))
    }

    @Test
    fun validateWebhookAddressAllowsEmptyAndValidUrlsAndRejectsBadInput() {
        assertNull(LocalNetworkAddressMonitor.validateWebhookAddress(""))
        assertNull(LocalNetworkAddressMonitor.validateWebhookAddress("   "))
        assertNull(LocalNetworkAddressMonitor.validateWebhookAddress("http://192.168.43.1:5678/"))
        assertNull(LocalNetworkAddressMonitor.validateWebhookAddress("https://n8n.example.com"))
        assertTrue(LocalNetworkAddressMonitor.isValidWebhookAddress("http://192.168.1.42:5678"))

        assertNotNull(LocalNetworkAddressMonitor.validateWebhookAddress("192.168.43.1:5678"))
        assertNotNull(LocalNetworkAddressMonitor.validateWebhookAddress("ftp://192.168.43.1:5678"))
        assertNotNull(LocalNetworkAddressMonitor.validateWebhookAddress("http://192.168.43.1:5678 /foo"))
        assertFalse(LocalNetworkAddressMonitor.isValidWebhookAddress("http://bad url:5678"))
    }
}
