package com.example.pocketdroid

import org.junit.After
import org.junit.Assert.assertEquals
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
}
