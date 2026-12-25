package com.example.pocketdroid

import com.example.pocketdroid.data.DynamicDnsUpdater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DynamicDnsTest {

    @Test
    fun ipv4ValidationAndSkipWhenUnchanged() {
        assertTrue(DynamicDnsUpdater.isValidIpv4("203.0.113.42"))
        assertFalse(DynamicDnsUpdater.isValidIpv4("999.1.1.1"))
        assertFalse(DynamicDnsUpdater.isValidIpv4("not-an-ip"))

        assertTrue(DynamicDnsUpdater.shouldSkipUpdate("203.0.113.42", "203.0.113.42"))
        assertFalse(DynamicDnsUpdater.shouldSkipUpdate("203.0.113.43", "203.0.113.42"))
        assertFalse(DynamicDnsUpdater.shouldSkipUpdate("203.0.113.43", ""))
    }

    @Test
    fun duckDnsUrlBuilderAndResponseParsing() {
        assertEquals("myhome", DynamicDnsUpdater.normalizeDuckDnsDomain("https://myhome.duckdns.org/"))
        val url = DynamicDnsUpdater.buildDuckDnsUpdateUrl("myhome.duckdns.org", "tok-123", "203.0.113.42")
        assertEquals(
            "https://www.duckdns.org/update?domains=myhome&token=tok-123&ip=203.0.113.42",
            url,
        )

        assertTrue(DynamicDnsUpdater.parseDuckDnsResponse("OK"))
        assertTrue(DynamicDnsUpdater.parseDuckDnsResponse(" ok\n"))
        assertFalse(DynamicDnsUpdater.parseDuckDnsResponse("KO"))
    }

    @Test
    fun cloudflarePayloadAndResponseParsing() {
        val payload = DynamicDnsUpdater.buildCloudflareRecordPayload("n8n.example.com", "203.0.113.42")
        assertTrue(payload.contains("\"type\":\"A\""))
        assertTrue(payload.contains("\"name\":\"n8n.example.com\""))
        assertTrue(payload.contains("\"content\":\"203.0.113.42\""))
        assertTrue(payload.contains("\"proxied\":false"))

        val listJson = """{"success":true,"result":[{"id":"rec_abc123","name":"n8n.example.com"}]}"""
        assertTrue(DynamicDnsUpdater.parseCloudflareSuccess(listJson))
        assertEquals("rec_abc123", DynamicDnsUpdater.parseCloudflareListRecordId(listJson))

        val emptyJson = """{"success":true,"result":[]}"""
        assertTrue(DynamicDnsUpdater.parseCloudflareSuccess(emptyJson))
        assertNull(DynamicDnsUpdater.parseCloudflareListRecordId(emptyJson))

        val errorJson = """{"success":false,"errors":[{"code":10000,"message":"Authentication error"}]}"""
        assertFalse(DynamicDnsUpdater.parseCloudflareSuccess(errorJson))
    }
}
