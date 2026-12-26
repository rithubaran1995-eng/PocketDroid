package com.example.pocketdroid

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

object LogStore {

    private val entryIdGenerator = AtomicLong(1L)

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
        val id: Long = entryIdGenerator.getAndIncrement(),
    )

    const val MAX_ENTRIES = 1000

    private val TSKEY_REGEX = Regex("""tskey-[A-Za-z0-9_-]+""")
    private val TOKEN_QUERY_REGEX = Regex("""(token=)[^&\s"']+""", RegexOption.IGNORE_CASE)
    private val BEARER_REGEX = Regex("""(Authorization:\s*Bearer\s+)\S+""", RegexOption.IGNORE_CASE)
    private val AUTH_KEY_FLAG_REGEX = Regex("""(--auth-?key[=\s]+)\S+""", RegexOption.IGNORE_CASE)
    private val TOKEN_FLAG_REGEX = Regex("""(--token[=\s]+)\S+""", RegexOption.IGNORE_CASE)
    private val ENCRYPTION_KEY_JSON_REGEX = Regex("""("encryptionKey"\s*:\s*)"[^"]*"""")
    private val JWT_TOKEN_REGEX = Regex("""eyJ[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}\.?[A-Za-z0-9_-]*""")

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

    fun redactSensitiveText(message: String): String {
        if (message.isEmpty()) return message
        return message
            .replace(TSKEY_REGEX, "[REDACTED]")
            .replace(TOKEN_QUERY_REGEX, "$1[REDACTED]")
            .replace(BEARER_REGEX, "$1[REDACTED]")
            .replace(AUTH_KEY_FLAG_REGEX, "$1[REDACTED]")
            .replace(TOKEN_FLAG_REGEX, "$1[REDACTED]")
            .replace(ENCRYPTION_KEY_JSON_REGEX, "$1\"[REDACTED]\"")
            .replace(JWT_TOKEN_REGEX, "[REDACTED]")
    }

    fun append(
        tag: String,
        message: String,
        level: Level = Level.INFO,
        timestampMs: Long = System.currentTimeMillis(),
    ) {
        val safeMessage = redactSensitiveText(message)
        val snapshot = synchronized(lock) {
            if (buffer.size >= MAX_ENTRIES) {
                buffer.removeFirst()
            }
            buffer.addLast(LogEntry(timestampMs, tag, level, safeMessage))
            buffer.toList()
        }
        _entries.value = snapshot
        fileLogger?.enqueue(timestampMs, tag, level, safeMessage)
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
