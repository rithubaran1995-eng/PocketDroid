package com.example.pocketdroid

import com.example.pocketdroid.data.CliParsedEvent
import com.example.pocketdroid.data.CliRepository
import com.example.pocketdroid.data.CliStreamParser
import com.example.pocketdroid.runtime.ProotExecutor
import com.example.pocketdroid.ui.viewmodel.CliViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CliTest {

    @Test
    fun buildInteractiveCommandStartsShWithoutDashC() {
        val cmd = ProotExecutor.buildInteractiveCommand(
            prootPath = "/native/libproot.so",
            rootfsPath = "/files/alpine-rootfs",
        )
        assertEquals("/native/libproot.so", cmd.first())
        assertEquals("/bin/sh", cmd.last())
        assertFalse(cmd.contains("-c"))
        assertTrue(cmd.contains("--link2symlink"))
    }

    @Test
    fun appendHistoryDeduplicatesConsecutiveAndCapsSize() {
        var history = emptyList<String>()
        history = CliViewModel.appendHistory(history, "ls -la")
        history = CliViewModel.appendHistory(history, "ls -la")
        assertEquals(listOf("ls -la"), history)

        for (i in 0 until CliViewModel.MAX_HISTORY + 10) {
            history = CliViewModel.appendHistory(history, "cmd-$i")
        }
        assertEquals(CliViewModel.MAX_HISTORY, history.size)
        assertEquals("cmd-10", history.first())
        assertEquals("cmd-${CliViewModel.MAX_HISTORY + 9}", history.last())
    }

    @Test
    fun wrapCommandWithSentinelUsesNewlineAndExitCode() {
        val wrapped = CliRepository.wrapCommandWithSentinel("echo hi # comment  ")
        assertEquals("echo hi # comment\nprintf '\\n__PD_DONE__:%s\\t%s\\n' \"\$?\" \"\$(pwd)\"", wrapped)
    }

    @Test
    fun streamParserHandlesExitCodeAndWorkingDirectory() {
        val parser = CliStreamParser()
        val events = parser.feed("changed\n\n__PD_DONE__:0\t/etc/apk\n") + parser.flush()
        assertEquals(
            listOf(
                CliParsedEvent.OutputLine("changed"),
                CliParsedEvent.CommandDone(exitCode = 0, workingDir = "/etc/apk"),
            ),
            events,
        )
    }

    @Test
    fun promptDurationAndQuotingHelpersFormatCleanly() {
        assertEquals("root@alpine:~# ", CliRepository.formatPrompt("/root"))
        assertEquals("root@alpine:/etc# ", CliRepository.formatPrompt("/etc"))
        assertEquals("[exit 0 • 140ms]", CliRepository.formatCompletionLine(0, 140L))
        assertEquals("[exit 127]", CliRepository.formatCompletionLine(127, null))
        assertEquals("'/root/it'\\''s ok'", CliRepository.shellSingleQuote("/root/it's ok"))
    }

    @Test
    fun streamParserHandlesZeroExitCodeAndSuppressesSentinelLine() {
        val parser = CliStreamParser()
        val events = parser.feed("hello world\n\n__PD_DONE__:0\n") + parser.flush()
        assertEquals(
            listOf(
                CliParsedEvent.OutputLine("hello world"),
                CliParsedEvent.CommandDone(0),
            ),
            events,
        )
    }

    @Test
    fun streamParserHandlesNonZeroExitCodeAndPreservesRealBlankLines() {
        val parser = CliStreamParser()
        val events = parser.feed("line1\n\nline2\n__PD_DONE__:127\n") + parser.flush()
        assertEquals(
            listOf(
                CliParsedEvent.OutputLine("line1"),
                CliParsedEvent.OutputLine(""),
                CliParsedEvent.OutputLine("line2"),
                CliParsedEvent.CommandDone(127),
            ),
            events,
        )
    }

    @Test
    fun streamParserHandlesSentinelSplitAcrossChunks() {
        val parser = CliStreamParser()
        val part1 = parser.feed("out1\n__PD_DO")
        val part2 = parser.feed("NE__:42")
        val part3 = parser.feed("\r\n")
        val flushed = parser.flush()

        assertEquals(listOf(CliParsedEvent.OutputLine("out1")), part1)
        assertTrue(part2.isEmpty())
        assertEquals(listOf(CliParsedEvent.CommandDone(42)), part3)
        assertTrue(flushed.isEmpty())
    }

    @Test
    fun streamParserHandlesSentinelWithoutTrailingNewlineOnFlush() {
        val parser = CliStreamParser()
        val feedEvents = parser.feed("partial")
        assertTrue(feedEvents.isEmpty())
        val midEvents = parser.feed("\n__PD_DONE__:2")
        assertEquals(listOf(CliParsedEvent.OutputLine("partial")), midEvents)
        assertEquals(listOf(CliParsedEvent.CommandDone(2)), parser.flush())
    }
}
