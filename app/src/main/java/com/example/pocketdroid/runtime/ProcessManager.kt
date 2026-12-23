package com.example.pocketdroid.runtime

import android.util.Log
import com.example.pocketdroid.LogStore
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class StopResult(
    val stopped: Boolean,
    val remainingPids: List<Int> = emptyList(),
    val forcedKillPids: List<Int> = emptyList(),
    val portFree: Boolean = true,
    val error: String? = null,
)

internal class ProcessTreeTerminator(
    private val listDescendants: (rootPid: Int) -> List<Int>,
    private val isPidAlive: (pid: Int) -> Boolean,
    private val sendSignal: (pid: Int, signal: Int) -> Unit,
    private val destroyRoot: () -> Unit,
    private val destroyRootForcibly: () -> Unit,
    private val isRootAlive: () -> Boolean,
    private val sleepMs: (Long) -> Unit,
    private val clockMs: () -> Long,
    private val pollIntervalMs: Long = DEFAULT_POLL_INTERVAL_MS,
    private val forceKillWaitMs: Long = DEFAULT_FORCE_KILL_WAIT_MS,
) {

    fun stopTree(
        rootPid: Int?,
        knownPids: Set<Int> = emptySet(),
        gracePeriodMs: Long = ProcessManager.DEFAULT_GRACE_PERIOD_MS,
        portFreeCheck: (() -> Boolean)? = null,
    ): StopResult {
        val trackedDescendants = linkedSetOf<Int>()
        trackedDescendants.addAll(knownPids.filter { it > 0 && it != rootPid })
        if (rootPid != null && rootPid > 0) {
            trackedDescendants.addAll(listDescendants(rootPid))
        }

        // Send SIGTERM to descendants first (e.g. n8n main node process and task-runner)
        // while keeping the proot parent alive so child shutdown syscalls complete cleanly.
        var rootTermSent = false
        val aliveDescendantsAtStart = trackedDescendants.filter { isPidAlive(it) }
        if (aliveDescendantsAtStart.isNotEmpty()) {
            for (pid in aliveDescendantsAtStart) {
                runCatching { sendSignal(pid, SIGTERM) }
            }
        } else if (isRootAlive()) {
            rootTermSent = true
            runCatching { destroyRoot() }
            if (rootPid != null && rootPid > 0) {
                runCatching { sendSignal(rootPid, SIGTERM) }
            }
        }

        val deadlineMs = clockMs() + gracePeriodMs.coerceAtLeast(0L)
        while (true) {
            if (rootPid != null && rootPid > 0) {
                trackedDescendants.addAll(listDescendants(rootPid))
            }
            val aliveDescendants = trackedDescendants.filter { isPidAlive(it) }
            val rootAlive = isRootAlive() || (rootPid != null && rootPid > 0 && isPidAlive(rootPid))

            if (aliveDescendants.isEmpty() && !rootAlive) {
                break
            }
            if (aliveDescendants.isEmpty() && !rootTermSent) {
                // Descendants exited cleanly; now ask the proot wrapper to exit.
                rootTermSent = true
                runCatching { destroyRoot() }
                if (rootPid != null && rootPid > 0) {
                    runCatching { sendSignal(rootPid, SIGTERM) }
                }
            }
            if (clockMs() >= deadlineMs) {
                break
            }
            val sleepDuration = minOf(pollIntervalMs, (deadlineMs - clockMs()).coerceAtLeast(0L))
            if (sleepDuration > 0L) {
                sleepMs(sleepDuration)
            }
        }

        // Refresh tree one last time before escalating to SIGKILL.
        if (rootPid != null && rootPid > 0) {
            trackedDescendants.addAll(listDescendants(rootPid))
        }

        val forcedKillPids = mutableListOf<Int>()
        for (pid in trackedDescendants) {
            if (isPidAlive(pid)) {
                forcedKillPids.add(pid)
                runCatching { sendSignal(pid, SIGKILL) }
            }
        }
        val rootStillAlive = isRootAlive() || (rootPid != null && rootPid > 0 && isPidAlive(rootPid))
        if (rootStillAlive) {
            if (rootPid != null && rootPid > 0 && rootPid !in forcedKillPids) {
                forcedKillPids.add(rootPid)
            }
            if (rootPid != null && rootPid > 0) {
                runCatching { sendSignal(rootPid, SIGKILL) }
            }
            runCatching { destroyRootForcibly() }
        }

        if (forcedKillPids.isNotEmpty()) {
            val killDeadlineMs = clockMs() + forceKillWaitMs.coerceAtLeast(0L)
            while (clockMs() < killDeadlineMs) {
                val anyAlive = trackedDescendants.any { isPidAlive(it) } ||
                    isRootAlive() ||
                    (rootPid != null && rootPid > 0 && isPidAlive(rootPid))
                if (!anyAlive) break
                sleepMs(minOf(pollIntervalMs, (killDeadlineMs - clockMs()).coerceAtLeast(0L)))
            }
        }

        val remainingPids = buildList {
            for (pid in trackedDescendants) {
                if (isPidAlive(pid)) add(pid)
            }
            if (rootPid != null && rootPid > 0 && isPidAlive(rootPid) && rootPid !in this) {
                add(rootPid)
            } else if (isRootAlive() && rootPid != null && rootPid > 0 && rootPid !in this) {
                add(rootPid)
            }
        }

        val portFree = portFreeCheck?.invoke() ?: true
        val rootAliveFinal = isRootAlive()
        val stopped = remainingPids.isEmpty() && !rootAliveFinal && portFree

        val error = when {
            remainingPids.isNotEmpty() && !portFree ->
                "Process tree still alive (PIDs ${remainingPids.joinToString(", ")}) and port still in use"
            remainingPids.isNotEmpty() ->
                "Process tree still alive (PIDs ${remainingPids.joinToString(", ")})"
            rootAliveFinal ->
                "Root process is still alive after shutdown"
            !portFree ->
                "Process exited but port is still in use"
            else -> null
        }

        return StopResult(
            stopped = stopped,
            remainingPids = remainingPids,
            forcedKillPids = forcedKillPids,
            portFree = portFree,
            error = error,
        )
    }

    companion object {
        const val SIGTERM = 15
        const val SIGKILL = 9
        const val DEFAULT_POLL_INTERVAL_MS = 250L
        const val DEFAULT_FORCE_KILL_WAIT_MS = 3_000L
    }
}

object ProcessManager {

    private const val TAG = "ProcessManager"
    const val DEFAULT_GRACE_PERIOD_MS = 30_000L

    private class TrackedProcess(
        val process: Process,
        val rootPid: Int?,
        val portFreeCheck: (() -> Boolean)?,
        val knownPids: MutableSet<Int> = ConcurrentHashMap.newKeySet(),
    )

    private val processes = ConcurrentHashMap<String, TrackedProcess>()

    fun register(
        id: String,
        process: Process,
        portFreeCheck: (() -> Boolean)? = null,
    ) {
        val rootPid = extractPid(process)
        val newEntry = TrackedProcess(process, rootPid, portFreeCheck)
        val previous = processes.put(id, newEntry)
        if (previous != null && previous.process !== process && isEntryAlive(previous)) {
            terminateEntry(id, previous, DEFAULT_GRACE_PERIOD_MS)
        }
    }

    fun isAlive(id: String): Boolean {
        val entry = processes[id] ?: return false
        return if (isEntryAlive(entry)) {
            true
        } else {
            processes.remove(id, entry)
            false
        }
    }

    fun stop(id: String, gracePeriodMs: Long = DEFAULT_GRACE_PERIOD_MS): StopResult {
        val entry = processes[id] ?: return StopResult(stopped = true)
        val result = terminateEntry(id, entry, gracePeriodMs)
        if (result.stopped) {
            processes.remove(id, entry)
        }
        return result
    }

    fun stopAll(gracePeriodMs: Long = DEFAULT_GRACE_PERIOD_MS): Map<String, StopResult> {
        val ids = processes.keys.toList()
        return ids.associateWith { id -> stop(id, gracePeriodMs) }
    }

    private fun isEntryAlive(entry: TrackedProcess): Boolean {
        if (entry.process.isAlive) return true
        val rootPid = entry.rootPid
        if (rootPid != null && rootPid > 0) {
            val descendants = findDescendants(rootPid)
            entry.knownPids.addAll(descendants)
            if (isLinuxPidAlive(rootPid) || descendants.any { isLinuxPidAlive(it) }) {
                return true
            }
        }
        return entry.knownPids.any { isLinuxPidAlive(it) }
    }

    private fun terminateEntry(
        id: String,
        entry: TrackedProcess,
        gracePeriodMs: Long,
    ): StopResult {
        val terminator = ProcessTreeTerminator(
            listDescendants = { rootPid ->
                findDescendants(rootPid).also { entry.knownPids.addAll(it) }
            },
            isPidAlive = ::isLinuxPidAlive,
            sendSignal = { pid, sig -> android.os.Process.sendSignal(pid, sig) },
            destroyRoot = { entry.process.destroy() },
            destroyRootForcibly = {
                entry.process.destroyForcibly()
                runCatching { entry.process.waitFor(1_000L, TimeUnit.MILLISECONDS) }
            },
            isRootAlive = { entry.process.isAlive },
            sleepMs = { ms ->
                try {
                    Thread.sleep(ms)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            },
            clockMs = { System.nanoTime() / 1_000_000L },
        )

        val result = terminator.stopTree(
            rootPid = entry.rootPid,
            knownPids = entry.knownPids,
            gracePeriodMs = gracePeriodMs,
            portFreeCheck = entry.portFreeCheck,
        )

        if (result.forcedKillPids.isNotEmpty()) {
            val msg = "Module $id required SIGKILL for PID(s): ${result.forcedKillPids.joinToString(", ")}"
            Log.w(TAG, msg)
            LogStore.append(TAG, msg, LogStore.Level.WARN)
        }
        if (!result.stopped) {
            val msg = "Module $id failed to stop cleanly: ${result.error}"
            Log.e(TAG, msg)
            LogStore.append(TAG, msg, LogStore.Level.ERROR)
        }
        return result
    }

    internal fun extractPid(process: Process): Int? {
        runCatching {
            val field = process.javaClass.getDeclaredField("pid")
            field.isAccessible = true
            val value = field.get(process)
            if (value is Int && value > 0) return value
            if (value is Long && value > 0L) return value.toInt()
        }
        runCatching {
            val method = process.javaClass.getMethod("pid")
            val value = method.invoke(process)
            if (value is Long && value > 0L) return value.toInt()
            if (value is Int && value > 0) return value
        }
        val match = PID_REGEX.find(process.toString())
        return match?.groupValues?.getOrNull(1)?.toIntOrNull()?.takeIf { it > 0 }
    }

    /**
     * Parses `/proc/<pid>/status` content for `PPid:` and returns it, or null if absent.
     */
    internal fun parseParentPid(statusText: String): Int? {
        for (line in statusText.lineSequence()) {
            if (line.startsWith("PPid:")) {
                return line.substringAfter("PPid:").trim().toIntOrNull()
            }
        }
        return null
    }

    /**
     * Returns true if `/proc/<pid>/status` indicates a live (non-zombie) process.
     */
    internal fun isAliveFromStatus(statusText: String): Boolean {
        for (line in statusText.lineSequence()) {
            if (line.startsWith("State:")) {
                val state = line.substringAfter("State:").trim()
                return !state.startsWith("Z") && !state.startsWith("X")
            }
        }
        return true
    }

    /**
     * BFS over a parent -> children map returning descendants in breadth-first order
     * (direct children first, e.g. `node` main before `task-runner`).
     */
    internal fun collectDescendants(
        rootPid: Int,
        parentToPidMap: Map<Int, Int>,
    ): List<Int> {
        val childrenByParent = mutableMapOf<Int, MutableList<Int>>()
        for ((pid, ppid) in parentToPidMap) {
            childrenByParent.getOrPut(ppid) { mutableListOf() }.add(pid)
        }
        val result = mutableListOf<Int>()
        val visited = mutableSetOf(rootPid)
        val queue = ArrayDeque<Int>()
        queue.add(rootPid)
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            val children = childrenByParent[current] ?: continue
            for (child in children) {
                if (visited.add(child)) {
                    result.add(child)
                    queue.add(child)
                }
            }
        }
        return result
    }

    private fun findDescendants(rootPid: Int): List<Int> {
        val procDir = File("/proc")
        val entries = procDir.listFiles() ?: return emptyList()
        val parentMap = mutableMapOf<Int, Int>()
        for (entry in entries) {
            val pid = entry.name.toIntOrNull() ?: continue
            val statusFile = File(entry, "status")
            val text = runCatching { statusFile.readText() }.getOrNull() ?: continue
            if (!isAliveFromStatus(text)) continue
            val ppid = parseParentPid(text) ?: continue
            parentMap[pid] = ppid
        }
        return collectDescendants(rootPid, parentMap)
    }

    private fun isLinuxPidAlive(pid: Int): Boolean {
        val statusFile = File("/proc/$pid/status")
        if (!statusFile.exists()) return false
        val text = runCatching { statusFile.readText() }.getOrNull() ?: return false
        return isAliveFromStatus(text)
    }

    private val PID_REGEX = Regex("pid=(\\d+)")
}
