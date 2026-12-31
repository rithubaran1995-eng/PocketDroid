package com.example.pocketdroid

import com.example.pocketdroid.ui.viewmodel.LogFilter
import com.example.pocketdroid.ui.viewmodel.LogsViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class LogStoreTest {

    @Before
    fun setUp() {
        LogStore.clear()
    }

    @After
    fun tearDown() {
        LogStore.clear()
    }

    @Test
    fun appendRespectsMaxCapacityAndEvictsOldest() {
        for (i in 0 until LogStore.MAX_ENTRIES + 25) {
            LogStore.append("Test", "msg-$i", LogStore.Level.INFO, timestampMs = i.toLong())
        }

        val entries = LogStore.entries.value
        assertEquals(LogStore.MAX_ENTRIES, entries.size)
        assertEquals("msg-25", entries.first().message)
        assertEquals("msg-${LogStore.MAX_ENTRIES + 24}", entries.last().message)
    }

    @Test
    fun exportTextFiltersByTagAndMaxLines() {
        LogStore.append("Supervisor", "s1", LogStore.Level.INFO, timestampMs = 1_000L)
        LogStore.append("Alpine", "a1", LogStore.Level.WARN, timestampMs = 2_000L)
        LogStore.append("Supervisor", "s2", LogStore.Level.ERROR, timestampMs = 3_000L)
        LogStore.append("Supervisor", "s3", LogStore.Level.DEBUG, timestampMs = 4_000L)

        val filtered = LogStore.exportText(filterTag = "supervisor", maxLines = 2)
        val lines = filtered.lines()
        assertEquals(2, lines.size)
        assertTrue(lines[0].contains("[E/Supervisor] s2"))
        assertTrue(lines[1].contains("[D/Supervisor] s3"))
    }

    @Test
    fun clearEmptiesEntries() {
        LogStore.append("Test", "hello")
        LogStore.clear()
        assertTrue(LogStore.entries.value.isEmpty())
    }

    @Test
    fun appendRedactsSensitiveSecretsAutomatically() {
        val raw = listOf(
            "tskey-auth-" + "k123456-SECRETVAL",
            "https://www.duckdns.org/update?domains=myhome&token=abc123def&ip=",
            "Authorization: Bearer super_secret_token_99",
            "--auth-key=my-auth-key-value",
            "--token=cf_tunnel_tok_42",
            "{\"encryptionKey\":\"superSecretEncryptionKey123\"}",
            "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.SflKxwRJSMeKKF2QT4fwpMeJf36POk6yJV_adQssw5c",
        ).joinToString(" | ")

        LogStore.append("SecurityTest", raw)
        val stored = LogStore.entries.value.single().message

        assertFalse(stored.contains("SECRETVAL"))
        assertFalse(stored.contains("abc123def"))
        assertFalse(stored.contains("super_secret_token_99"))
        assertFalse(stored.contains("my-auth-key-value"))
        assertFalse(stored.contains("cf_tunnel_tok_42"))
        assertFalse(stored.contains("superSecretEncryptionKey123"))
        assertFalse(stored.contains("SflKxwRJSMeKKF2QT4fwpMeJf36POk6yJV_adQssw5c"))
        assertTrue(stored.contains("[REDACTED]"))
    }

    @Test
    fun appendAssignsMonotonicUniqueIds() {
        LogStore.append("Test", "first", timestampMs = 1_000L)
        LogStore.append("Test", "second", timestampMs = 1_000L)
        val entries = LogStore.entries.value
        assertEquals(2, entries.size)
        assertTrue(entries[1].id > entries[0].id)
    }

    @Test
    fun logFilterMatchesSearxngAndOtherModuleTags() {
        assertTrue(LogsViewModel.matchesFilter("searxng", LogFilter.ALL))
        assertTrue(LogsViewModel.matchesFilter("searxng", LogFilter.SEARXNG))
        assertTrue(LogsViewModel.matchesFilter("SearXNG", LogFilter.SEARXNG))
        assertFalse(LogsViewModel.matchesFilter("n8n", LogFilter.SEARXNG))
        assertFalse(LogsViewModel.matchesFilter("SupervisorService", LogFilter.SEARXNG))
        assertTrue(LogsViewModel.matchesFilter("n8n", LogFilter.N8N))
        assertTrue(LogsViewModel.matchesFilter("AlpineInstaller", LogFilter.ALPINE))
        assertTrue(LogsViewModel.matchesFilter("SupervisorService", LogFilter.SUPERVISOR))
    }
}
