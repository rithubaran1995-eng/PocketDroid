package com.example.pocketdroid

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object LogStore {

    enum class Level {
        DEBUG,
        INFO,
        WARN,
        ERROR,
    }

    data class LogEntry(
        val timestampMs: Long,
        val tag: String,
        val level: Level,
        val message: String,
    )

    const val MAX_ENTRIES = 1000

    @Volatile
    private var fileLogger: RotatingFileLogger? = null

    private val lock = Any()
    private val buffer = ArrayDeque<LogEntry>(MAX_ENTRIES)
    private val _entries = MutableStateFlow<List<LogEntry>>(emptyList())
    val entries: StateFlow<List<LogEntry>> = _entries.asStateFlow()

    fun attachFileLogger(logger: RotatingFileLogger) {
        fileLogger = logger
    }

    fun setFileLoggingMemoryOnly(memoryOnly: Boolean) {
        fileLogger?.setMemoryOnlyMode(memoryOnly)
    }

    fun flushFileLogger() {
        fileLogger?.flush()
    }

    fun append(
        tag: String,
        message: String,
        level: Level = Level.INFO,
        timestampMs: Long = System.currentTimeMillis(),
    ) {
        val snapshot = synchronized(lock) {
            if (buffer.size >= MAX_ENTRIES) {
                buffer.removeFirst()
            }
            buffer.addLast(LogEntry(timestampMs, tag, level, message))
            buffer.toList()
        }
        _entries.value = snapshot
        fileLogger?.enqueue(timestampMs, tag, level, message)
    }

    fun clear() {
        synchronized(lock) {
            buffer.clear()
        }
        _entries.value = emptyList()
    }

    fun exportText(filterTag: String? = null, maxLines: Int? = null): String {
        val current = _entries.value
        val filtered = if (filterTag == null) {
            current
        } else {
            current.filter { it.tag.equals(filterTag, ignoreCase = true) }
        }
        val slice = if (maxLines != null && filtered.size > maxLines) {
            filtered.takeLast(maxLines)
        } else {
            filtered
        }
        val formatter = SimpleDateFormat("HH:mm:ss", Locale.US)
        return slice.joinToString("\n") { entry ->
            val time = formatter.format(Date(entry.timestampMs))
            "$time [${entry.level.name.first()}/${entry.tag}] ${entry.message}"
        }
    }
}
