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

data class PersistedPidMeta(
    val moduleId: String,
    val pid: Int,
    val startTimeTicks: Long,
    val cmdlineSignature: String,
)

object ProcessManager {

    private const val TAG = "ProcessManager"
    const val DEFAULT_GRACE_PERIOD_MS = 30_000L
    const val DEFAULT_CMDLINE_SIGNATURE = "proot"
    private const val STAT_STARTTIME_INDEX_AFTER_COMM = 19 // field 22 (1-based) after field 2 `(comm)`

    private class TrackedProcess(
        val process: Process,
        val rootPid: Int?,
        val portFreeCheck: (() -> Boolean)?,
        val knownPids: MutableSet<Int> = ConcurrentHashMap.newKeySet(),
    )

    private val processes = ConcurrentHashMap<String, TrackedProcess>()

    @Volatile
    private var pidDir: File? = null

    fun configurePidDir(dir: File) {
        dir.mkdirs()
        pidDir = dir
    }

    fun register(
        id: String,
        process: Process,
        portFreeCheck: (() -> Boolean)? = null,
        cmdlineSignature: String = DEFAULT_CMDLINE_SIGNATURE,
    ) {
        val rootPid = extractPid(process)
        val newEntry = TrackedProcess(process, rootPid, portFreeCheck)
        val previous = processes.put(id, newEntry)
        if (previous != null && previous.process !== process && isEntryAlive(previous)) {
            terminateEntry(id, previous, DEFAULT_GRACE_PERIOD_MS)
        }
        if (rootPid != null && rootPid > 0) {
            persistPidMeta(id, rootPid, cmdlineSignature)
        }
    }

    fun hasRunningProcesses(): Boolean {
        return processes.keys.any { isAlive(it) }
    }

    /**
     * Reaps orphaned module process trees left behind after an Android OOM / Phantom Process
     * kill + START_STICKY restart. Verifies BOTH `/proc/<pid>/stat` start-time ticks AND
     * `/proc/<pid>/cmdline` signature, and skips any PID currently tracked in [processes].
     */
    fun reapOrphanedPids(
        gracePeriodMs: Long = 5_000L,
        dirOverride: File? = null,
    ): List<Int> {
        val dir = dirOverride ?: pidDir ?: return emptyList()
        if (!dir.isDirectory) return emptyList()
        val files = dir.listFiles()?.filter { it.isFile && it.name.endsWith(".pid") } ?: return emptyList()
        val activePids = processes.values.mapNotNull { it.rootPid }.toSet()
        val reaped = mutableListOf<Int>()

        for (file in files) {
            val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
            val meta = raw?.let { parsePidMeta(it) }
            if (meta == null) {
                runCatching { file.delete() }
                continue
            }
            // Self-reap guard: never reap a PID actively tracked inside this JVM process.
            if (meta.pid in activePids) continue

            val statText = runCatching { File("/proc/${meta.pid}/stat").readText(Charsets.UTF_8) }.getOrNull()
            val cmdlineRaw = runCatching { File("/proc/${meta.pid}/cmdline").readText(Charsets.UTF_8) }.getOrNull()
            if (statText == null || cmdlineRaw == null) {
                runCatching { file.delete() }
                continue
            }
            val currentStartTime = parseProcStartTimeTicks(statText)
            val normalizedCmdline = normalizeCmdline(cmdlineRaw)
            if (!matchesRunningProcess(meta, currentStartTime, normalizedCmdline)) {
                LogStore.append(
                    TAG,
                    "Ignoring stale PID file for ${meta.moduleId} (PID ${meta.pid} recycled or mismatched)",
                    LogStore.Level.DEBUG,
                )
                runCatching { file.delete() }
                continue
            }

            LogStore.append(
                TAG,
                "Reaping orphaned process tree for ${meta.moduleId} (PID ${meta.pid})",
                LogStore.Level.WARN,
            )
            val terminator = ProcessTreeTerminator(
                listDescendants = ::findDescendants,
                isPidAlive = ::isLinuxPidAlive,
                sendSignal = { pid, sig -> android.os.Process.sendSignal(pid, sig) },
                destroyRoot = { runCatching { android.os.Process.sendSignal(meta.pid, ProcessTreeTerminator.SIGTERM) } },
                destroyRootForcibly = { runCatching { android.os.Process.sendSignal(meta.pid, ProcessTreeTerminator.SIGKILL) } },
                isRootAlive = { isLinuxPidAlive(meta.pid) },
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
                rootPid = meta.pid,
                gracePeriodMs = gracePeriodMs,
            )
            if (result.stopped) {
                reaped.add(meta.pid)
                runCatching { file.delete() }
            }
        }
        return reaped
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
        val entry = processes[id] ?: run {
            deletePidMeta(id)
            return StopResult(stopped = true)
        }
        val result = terminateEntry(id, entry, gracePeriodMs)
        if (result.stopped) {
            processes.remove(id, entry)
            deletePidMeta(id)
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

    internal fun encodePidMeta(meta: PersistedPidMeta): String {
        return "${meta.moduleId}\n${meta.pid}\n${meta.startTimeTicks}\n${meta.cmdlineSignature}\n"
    }

    internal fun parsePidMeta(raw: String): PersistedPidMeta? {
        val lines = raw.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (lines.size < 4) return null
        val moduleId = lines[0]
        val pid = lines[1].toIntOrNull()?.takeIf { it > 0 } ?: return null
        val startTicks = lines[2].toLongOrNull()?.takeIf { it >= 0L } ?: return null
        val signature = lines[3].ifBlank { DEFAULT_CMDLINE_SIGNATURE }
        return PersistedPidMeta(
            moduleId = moduleId,
            pid = pid,
            startTimeTicks = startTicks,
            cmdlineSignature = signature,
        )
    }

    /**
     * Extracts field 22 (`starttime` ticks) from `/proc/<pid>/stat`, safely handling
     * `comm` names that contain spaces or nested parentheses, e.g. `12345 (libproot (1)) S ...`.
     */
    internal fun parseProcStartTimeTicks(statText: String): Long? {
        val closeParen = statText.lastIndexOf(')')
        if (closeParen < 0 || closeParen + 1 >= statText.length) return null
        val fieldsAfterComm = statText.substring(closeParen + 1)
            .trim()
            .split(WHITESPACE_REGEX)
        return fieldsAfterComm.getOrNull(STAT_STARTTIME_INDEX_AFTER_COMM)?.toLongOrNull()
    }

    internal fun normalizeCmdline(cmdlineRaw: String): String {
        return cmdlineRaw.replace('\u0000', ' ').trim()
    }

    internal fun matchesRunningProcess(
        meta: PersistedPidMeta,
        currentStartTimeTicks: Long?,
        normalizedCmdline: String,
    ): Boolean {
        if (currentStartTimeTicks == null || currentStartTimeTicks != meta.startTimeTicks) {
            return false
        }
        return normalizedCmdline.contains(meta.cmdlineSignature, ignoreCase = true)
    }

    private fun persistPidMeta(moduleId: String, pid: Int, cmdlineSignature: String) {
        val dir = pidDir ?: return
        runCatching {
            if (!dir.exists()) dir.mkdirs()
            val statText = File("/proc/$pid/stat").readText(Charsets.UTF_8)
            val startTicks = parseProcStartTimeTicks(statText) ?: return
            val target = File(dir, "$moduleId.pid")
            val temp = File(dir, ".$moduleId.pid.tmp")
            temp.writeText(
                encodePidMeta(PersistedPidMeta(moduleId, pid, startTicks, cmdlineSignature)),
                Charsets.UTF_8,
            )
            if (!temp.renameTo(target)) {
                target.writeText(temp.readText(Charsets.UTF_8), Charsets.UTF_8)
                temp.delete()
            }
        }
    }

    private fun deletePidMeta(moduleId: String) {
        val dir = pidDir ?: return
        runCatching {
            val file = File(dir, "$moduleId.pid")
            if (file.exists()) file.delete()
        }
    }

    private val PID_REGEX = Regex("pid=(\\d+)")
    private val WHITESPACE_REGEX = Regex("\\s+")
}
