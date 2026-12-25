package com.example.pocketdroid.data

import com.example.pocketdroid.runtime.ProotExecutor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.BufferedWriter
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

enum class CliLineKind {
    COMMAND,
    OUTPUT,
    SYSTEM,
    ERROR,
    PROMPT,
}

data class CliLine(
    val id: Long,
    val text: String,
    val kind: CliLineKind,
)

data class CliSessionState(
    val isConnected: Boolean = false,
    val isConnecting: Boolean = false,
    val isCommandRunning: Boolean = false,
    val currentWorkingDir: String = CliRepository.DEFAULT_WORKING_DIR,
    val lastExitCode: Int? = null,
    val lastDurationMs: Long? = null,
    val lines: List<CliLine> = emptyList(),
    val lastError: String? = null,
)

sealed interface CliParsedEvent {
    data class OutputLine(val text: String) : CliParsedEvent
    data class CommandDone(
        val exitCode: Int,
        val workingDir: String? = null,
    ) : CliParsedEvent
}

class CliStreamParser(
    private val sentinelPrefix: String = CliRepository.SENTINEL_PREFIX,
) {
    private val pending = StringBuilder()
    private var bufferedEmptyLine = false

    fun feed(chunk: String): List<CliParsedEvent> {
        val events = mutableListOf<CliParsedEvent>()
        pending.append(chunk)

        while (true) {
            val newlineIndex = pending.indexOf('\n')
            if (newlineIndex == -1) break

            var line = pending.substring(0, newlineIndex)
            pending.delete(0, newlineIndex + 1)
            if (line.endsWith('\r')) {
                line = line.dropLast(1)
            }

            val done = parseSentinelLine(line)
            if (done != null) {
                bufferedEmptyLine = false
                events.add(done)
            } else {
                if (bufferedEmptyLine) {
                    events.add(CliParsedEvent.OutputLine(""))
                    bufferedEmptyLine = false
                }
                if (line.isEmpty()) {
                    bufferedEmptyLine = true
                } else {
                    events.add(CliParsedEvent.OutputLine(line))
                }
            }
        }
        return events
    }

    fun flush(): List<CliParsedEvent> {
        val events = mutableListOf<CliParsedEvent>()
        if (bufferedEmptyLine) {
            events.add(CliParsedEvent.OutputLine(""))
            bufferedEmptyLine = false
        }
        if (pending.isNotEmpty()) {
            var remaining = pending.toString()
            pending.setLength(0)
            if (remaining.endsWith('\r')) {
                remaining = remaining.dropLast(1)
            }
            val done = parseSentinelLine(remaining)
            if (done != null) {
                events.add(done)
            } else {
                events.add(CliParsedEvent.OutputLine(remaining))
            }
        }
        return events
    }

    private fun parseSentinelLine(line: String): CliParsedEvent.CommandDone? {
        if (!line.startsWith(sentinelPrefix)) return null
        val payload = line.removePrefix(sentinelPrefix)
        val tabIndex = payload.indexOf('\t')
        return if (tabIndex >= 0) {
            val code = payload.substring(0, tabIndex).trim().toIntOrNull() ?: return null
            val cwd = payload.substring(tabIndex + 1).trim().takeIf { it.startsWith('/') }
            CliParsedEvent.CommandDone(exitCode = code, workingDir = cwd)
        } else {
            val code = payload.trim().toIntOrNull() ?: return null
            CliParsedEvent.CommandDone(exitCode = code, workingDir = null)
        }
    }
}

class CliRepository(
    private val executor: ProotExecutor,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val lock = Any()
    private val lineBuffer = ArrayDeque<CliLine>(MAX_LINES)
    private var nextLineId = 1L
    private var process: Process? = null
    private var stdinWriter: BufferedWriter? = null

    @Volatile
    private var commandStartedAtMs: Long? = null

    private val _state = MutableStateFlow(CliSessionState())
    val state: StateFlow<CliSessionState> = _state.asStateFlow()

    suspend fun connect(): Result<Unit> = withContext(Dispatchers.IO) {
        synchronized(lock) {
            if (process?.isAlive == true) {
                return@withContext Result.success(Unit)
            }
        }

        _state.update { it.copy(isConnecting = true, isCommandRunning = false, lastError = null) }
        return@withContext try {
            val cwd = _state.value.currentWorkingDir.ifBlank { DEFAULT_WORKING_DIR }
            val newProcess = executor.spawnInteractiveShell(workDir = cwd)
            val writer = BufferedWriter(OutputStreamWriter(newProcess.outputStream))
            synchronized(lock) {
                process = newProcess
                stdinWriter = writer
            }

            appendLine("Connected to Alpine shell (/bin/sh as root)", CliLineKind.SYSTEM)
            appendLine(formatPrompt(cwd), CliLineKind.PROMPT)
            _state.update {
                it.copy(
                    isConnected = true,
                    isConnecting = false,
                    isCommandRunning = false,
                    currentWorkingDir = cwd,
                    lastError = null,
                )
            }

            thread(name = "PocketDroid-CLI-Reader", isDaemon = true) {
                readLoop(newProcess)
            }
            Result.success(Unit)
        } catch (e: Exception) {
            val message = e.message ?: "Failed to start Alpine shell"
            appendLine(message, CliLineKind.ERROR)
            _state.update {
                it.copy(
                    isConnected = false,
                    isConnecting = false,
                    isCommandRunning = false,
                    lastError = message,
                )
            }
            Result.failure(e)
        }
    }

    suspend fun restart(): Result<Unit> {
        disconnect()
        return connect()
    }

    suspend fun disconnect() = withContext(Dispatchers.IO) {
        val oldProcess: Process?
        val oldWriter: BufferedWriter?
        synchronized(lock) {
            oldProcess = process
            oldWriter = stdinWriter
            process = null
            stdinWriter = null
        }
        commandStartedAtMs = null

        runCatching { oldWriter?.close() }
        if (oldProcess != null && oldProcess.isAlive) {
            oldProcess.destroy()
            val exited = runCatching { oldProcess.waitFor(2, TimeUnit.SECONDS) }.getOrDefault(false)
            if (!exited && oldProcess.isAlive) {
                oldProcess.destroyForcibly()
            }
            appendLine("Shell disconnected", CliLineKind.SYSTEM)
        }
        _state.update {
            it.copy(
                isConnected = false,
                isConnecting = false,
                isCommandRunning = false,
            )
        }
    }

    suspend fun setWorkingDirectory(alpinePath: String): Result<Unit> {
        val target = alpinePath.trim().ifEmpty { "/" }
        val safePath = if (target.startsWith('/')) target else "/$target"
        val alive = synchronized(lock) { process?.isAlive == true }
        return if (!alive) {
            _state.update { it.copy(currentWorkingDir = safePath) }
            connect()
        } else {
            sendCommand("cd ${shellSingleQuote(safePath)}")
        }
    }

    suspend fun sendCommand(rawCommand: String): Result<Unit> = withContext(Dispatchers.IO) {
        val command = rawCommand.trim()
        if (command.isEmpty()) return@withContext Result.success(Unit)

        if (_state.value.isCommandRunning) {
            return@withContext Result.failure(IllegalStateException("A command is already running"))
        }

        val alive = synchronized(lock) { process?.isAlive == true }
        if (!alive) {
            val connectResult = connect()
            if (connectResult.isFailure) return@withContext connectResult
        }

        val cwd = _state.value.currentWorkingDir
        appendLine("${formatPrompt(cwd)}$command", CliLineKind.COMMAND)
        commandStartedAtMs = clockMs()
        _state.update { it.copy(isCommandRunning = true, lastError = null) }
        val wrapped = wrapCommandWithSentinel(command)
        return@withContext try {
            synchronized(lock) {
                val writer = stdinWriter ?: throw IOException("Shell is not connected")
                writer.write(wrapped)
                writer.newLine()
                writer.flush()
            }
            Result.success(Unit)
        } catch (e: Exception) {
            commandStartedAtMs = null
            val message = e.message ?: "Failed to send command"
            appendLine(message, CliLineKind.ERROR)
            _state.update {
                it.copy(
                    isConnected = false,
                    isCommandRunning = false,
                    lastError = message,
                )
            }
            Result.failure(e)
        }
    }

    fun clearOutput() {
        synchronized(lock) {
            lineBuffer.clear()
        }
        _state.update { it.copy(lines = emptyList()) }
    }

    fun clearError() {
        _state.update { it.copy(lastError = null) }
    }

    private fun readLoop(targetProcess: Process) {
        val parser = CliStreamParser()
        try {
            val reader = InputStreamReader(targetProcess.inputStream)
            val buffer = CharArray(READ_BUFFER_SIZE)
            while (true) {
                val read = reader.read(buffer)
                if (read == -1) break
                val chunk = String(buffer, 0, read)
                handleParsedEvents(parser.feed(chunk))
            }
            handleParsedEvents(parser.flush())
        } catch (_: IOException) {
            // Stream closed on disconnect or restart.
        } finally {
            val exitCode = runCatching { targetProcess.waitFor() }.getOrNull()
            val isCurrent = synchronized(lock) {
                if (process === targetProcess) {
                    process = null
                    stdinWriter = null
                    true
                } else {
                    false
                }
            }
            if (isCurrent) {
                commandStartedAtMs = null
                val suffix = if (exitCode != null) " (exit $exitCode)" else ""
                appendLine("Shell exited$suffix", CliLineKind.SYSTEM)
                _state.update {
                    it.copy(
                        isConnected = false,
                        isConnecting = false,
                        isCommandRunning = false,
                    )
                }
            }
        }
    }

    private fun handleParsedEvents(events: List<CliParsedEvent>) {
        for (event in events) {
            when (event) {
                is CliParsedEvent.OutputLine -> {
                    appendLine(event.text, CliLineKind.OUTPUT)
                }
                is CliParsedEvent.CommandDone -> {
                    val startedAt = commandStartedAtMs
                    commandStartedAtMs = null
                    val durationMs = if (startedAt != null) (clockMs() - startedAt).coerceAtLeast(0L) else null
                    val nextCwd = event.workingDir ?: _state.value.currentWorkingDir
                    val statusText = formatCompletionLine(event.exitCode, durationMs)
                    val statusKind = if (event.exitCode == 0) CliLineKind.SYSTEM else CliLineKind.ERROR
                    appendLine(statusText, statusKind)
                    appendLine(formatPrompt(nextCwd), CliLineKind.PROMPT)
                    _state.update {
                        it.copy(
                            isCommandRunning = false,
                            currentWorkingDir = nextCwd,
                            lastExitCode = event.exitCode,
                            lastDurationMs = durationMs,
                        )
                    }
                }
            }
        }
    }

    private fun appendLine(text: String, kind: CliLineKind) {
        val snapshot = synchronized(lock) {
            if (lineBuffer.size >= MAX_LINES) {
                lineBuffer.removeFirst()
            }
            lineBuffer.addLast(CliLine(id = nextLineId++, text = text, kind = kind))
            lineBuffer.toList()
        }
        _state.update { it.copy(lines = snapshot) }
    }

    companion object {
        const val MAX_LINES = 500
        const val DEFAULT_WORKING_DIR = "/root"
        const val SENTINEL_PREFIX = "__PD_DONE__:"
        private const val READ_BUFFER_SIZE = 4096

        fun formatPrompt(cwd: String): String {
            val display = if (cwd == DEFAULT_WORKING_DIR) "~" else cwd
            return "root@alpine:$display# "
        }

        fun formatCompletionLine(exitCode: Int, durationMs: Long?): String {
            return if (durationMs != null) {
                "[exit $exitCode • ${durationMs}ms]"
            } else {
                "[exit $exitCode]"
            }
        }

        internal fun shellSingleQuote(value: String): String {
            return "'" + value.replace("'", "'\\''") + "'"
        }

        internal fun wrapCommandWithSentinel(command: String): String {
            // Use a newline separator so trailing comments (#), semicolons, or & don't swallow/break the sentinel.
            return "${command.trimEnd()}\nprintf '\\n${SENTINEL_PREFIX}%s\\t%s\\n' \"\$?\" \"\$(pwd)\""
        }
    }
}
