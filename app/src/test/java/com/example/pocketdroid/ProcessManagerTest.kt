package com.example.pocketdroid

import com.example.pocketdroid.runtime.PersistedPidMeta
import com.example.pocketdroid.runtime.ProcessManager
import com.example.pocketdroid.runtime.ProcessTreeTerminator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProcessManagerTest {

    @Test
    fun parseParentPidAndAliveStatusHandleLiveZombieAndDeadStates() {
        val sleeping = """
            Name:   node
            State:  S (sleeping)
            PPid:   28121
            VmRSS:  276076 kB
        """.trimIndent()
        assertEquals(28121, ProcessManager.parseParentPid(sleeping))
        assertTrue(ProcessManager.isAliveFromStatus(sleeping))

        val zombie = """
            Name:   node
            State:  Z (zombie)
            PPid:   28121
        """.trimIndent()
        assertEquals(28121, ProcessManager.parseParentPid(zombie))
        assertFalse(ProcessManager.isAliveFromStatus(zombie))

        val dead = """
            Name:   node
            State:  X (dead)
            PPid:   28121
        """.trimIndent()
        assertFalse(ProcessManager.isAliveFromStatus(dead))
        assertNull(ProcessManager.parseParentPid("Name:\tnode\n"))
    }

    @Test
    fun collectDescendantsReturnsBreadthFirstTreeWithoutCycles() {
        val parentMap = mapOf(
            // proot (100) -> n8n main (200) -> task-runner (300)
            200 to 100,
            300 to 200,
            // unrelated CLI shell (400 -> 500)
            400 to 1,
            500 to 400,
        )
        assertEquals(listOf(200, 300), ProcessManager.collectDescendants(100, parentMap))
        assertEquals(emptyList<Int>(), ProcessManager.collectDescendants(999, parentMap))
    }

    @Test
    fun stopTreeSignalsDescendantsFirstThenRootGracefully() {
        val alive = mutableSetOf(100, 200, 300)
        val events = mutableListOf<String>()
        var nowMs = 0L

        val terminator = ProcessTreeTerminator(
            listDescendants = { root -> if (root == 100) listOf(200, 300).filter { it in alive } else emptyList() },
            isPidAlive = { it in alive },
            sendSignal = { pid, sig ->
                events.add("sig:$pid:$sig")
                if (sig == ProcessTreeTerminator.SIGTERM) {
                    if (pid == 200) {
                        // Main node exits and cleans up its child task-runner on SIGTERM.
                        alive.remove(200)
                        alive.remove(300)
                    } else if (pid == 100) {
                        alive.remove(100)
                    }
                }
            },
            destroyRoot = {
                events.add("destroyRoot")
                alive.remove(100)
            },
            destroyRootForcibly = { events.add("destroyRootForcibly") },
            isRootAlive = { 100 in alive },
            sleepMs = { nowMs += it },
            clockMs = { nowMs },
        )

        val result = terminator.stopTree(rootPid = 100, gracePeriodMs = 30_000L, portFreeCheck = { true })

        assertTrue(result.stopped)
        assertTrue(result.remainingPids.isEmpty())
        assertTrue(result.forcedKillPids.isEmpty())
        assertTrue(result.portFree)
        assertNull(result.error)
        // Descendants must be signaled before root destroy/SIGTERM.
        assertEquals(listOf("sig:200:15", "sig:300:15", "destroyRoot", "sig:100:15"), events)
    }

    @Test
    fun stopTreeEscalatesToSigkillOnlyForStubbornProcessesAfterGracePeriod() {
        val alive = mutableSetOf(100, 200, 300)
        val forced = mutableListOf<Int>()
        var nowMs = 0L

        val terminator = ProcessTreeTerminator(
            listDescendants = { root -> if (root == 100) listOf(200, 300).filter { it in alive } else emptyList() },
            isPidAlive = { it in alive },
            sendSignal = { pid, sig ->
                if (sig == ProcessTreeTerminator.SIGTERM && pid == 300) {
                    // task-runner exits gracefully; 200 ignores SIGTERM.
                    alive.remove(300)
                } else if (sig == ProcessTreeTerminator.SIGKILL) {
                    forced.add(pid)
                    alive.remove(pid)
                }
            },
            destroyRoot = { },
            destroyRootForcibly = { alive.remove(100) },
            isRootAlive = { 100 in alive },
            sleepMs = { nowMs += it },
            clockMs = { nowMs },
            pollIntervalMs = 5_000L,
            forceKillWaitMs = 1_000L,
        )

        val result = terminator.stopTree(rootPid = 100, gracePeriodMs = 30_000L, portFreeCheck = { true })

        assertTrue(result.stopped)
        assertEquals(listOf(200, 100), result.forcedKillPids)
        assertEquals(listOf(200, 100), forced)
        assertTrue(nowMs >= 30_000L)
    }

    @Test
    fun stopTreeReportsNotStoppedWhenPortRemainsBusy() {
        val alive = mutableSetOf(100)
        var nowMs = 0L
        val terminator = ProcessTreeTerminator(
            listDescendants = { emptyList() },
            isPidAlive = { it in alive },
            sendSignal = { pid, _ -> alive.remove(pid) },
            destroyRoot = { alive.remove(100) },
            destroyRootForcibly = { },
            isRootAlive = { 100 in alive },
            sleepMs = { nowMs += it },
            clockMs = { nowMs },
        )

        val result = terminator.stopTree(rootPid = 100, gracePeriodMs = 5_000L, portFreeCheck = { false })

        assertFalse(result.stopped)
        assertFalse(result.portFree)
        assertTrue(result.remainingPids.isEmpty())
        assertTrue(result.error!!.contains("port is still in use"))
    }

    @Test
    fun stopTreeReportsRemainingPidsIfSigkillDoesNotClearProcess() {
        val alive = mutableSetOf(100, 200)
        var nowMs = 0L
        val terminator = ProcessTreeTerminator(
            listDescendants = { if (it == 100) listOf(200) else emptyList() },
            isPidAlive = { it in alive },
            sendSignal = { _, _ -> /* stubborn unkillable mock */ },
            destroyRoot = { },
            destroyRootForcibly = { },
            isRootAlive = { 100 in alive },
            sleepMs = { nowMs += it },
            clockMs = { nowMs },
            pollIntervalMs = 5_000L,
            forceKillWaitMs = 1_000L,
        )

        val result = terminator.stopTree(rootPid = 100, gracePeriodMs = 10_000L, portFreeCheck = { true })

        assertFalse(result.stopped)
        assertEquals(listOf(200, 100), result.remainingPids)
        assertTrue(result.error!!.contains("still alive"))
    }

    @Test
    fun pidMetaRoundTripAndProcStatStartTimeHandleNestedParens() {
        val meta = PersistedPidMeta(
            moduleId = "n8n",
            pid = 12345,
            startTimeTicks = 987654321L,
            cmdlineSignature = "n8n",
        )
        val encoded = ProcessManager.encodePidMeta(meta)
        assertEquals(meta, ProcessManager.parsePidMeta(encoded))
        assertNull(ProcessManager.parsePidMeta("broken\ncontent\n"))

        // Build a synthetic /proc/<pid>/stat line whose comm contains spaces and parentheses.
        // After ") ", field 3 (state) is index 0, so field 22 (starttime) is index 19.
        val fieldsAfterComm = (0..18).map { if (it == 0) "S" else it.toString() } + listOf("987654321", "0")
        val statLine = "12345 (libproot (1)) ${fieldsAfterComm.joinToString(" ")}"
        assertEquals(987654321L, ProcessManager.parseProcStartTimeTicks(statLine))

        val cmdline = ProcessManager.normalizeCmdline("/data/lib/libproot.so\u0000/bin/sh\u0000-c\u0000exec n8n start\u0000")
        assertTrue(ProcessManager.matchesRunningProcess(meta, 987654321L, cmdline))
        // Recycled PID (different startTimeTicks) or wrong cmdline must NOT match.
        assertFalse(ProcessManager.matchesRunningProcess(meta, 111111L, cmdline))
        assertFalse(ProcessManager.matchesRunningProcess(meta, 987654321L, "/system/bin/app_process"))
    }
}
