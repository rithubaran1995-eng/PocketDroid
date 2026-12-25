package com.example.pocketdroid

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

class RotatingFileLogger(
    private val logDir: File,
    private val baseFileName: String = DEFAULT_BASE_FILE_NAME,
    private val maxBytesPerFile: Long = DEFAULT_MAX_BYTES_PER_FILE,
    private val maxFiles: Int = DEFAULT_MAX_FILES,
    private val flushIntervalMs: Long = DEFAULT_FLUSH_INTERVAL_MS,
    @Volatile var memoryOnly: Boolean = false,
) {
    private val lock = Any()
    private val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
    private val pendingLines = ArrayDeque<String>()
    private var flushScheduled = false

    private val scheduler: ScheduledExecutorService by lazy {
        Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "PocketDroid-FileLogger").apply { isDaemon = true }
        }
    }

    val activeFile: File
        get() = File(logDir, baseFileName)

    val pendingLineCount: Int
        get() = synchronized(lock) { pendingLines.size }

    fun setMemoryOnlyMode(enabled: Boolean) {
        memoryOnly = enabled
        if (enabled) {
            synchronized(lock) {
                pendingLines.clear()
                flushScheduled = false
            }
        }
    }

    fun enqueue(timestampMs: Long, tag: String, level: LogStore.Level, message: String) {
        if (memoryOnly) return
        val line = formatLine(timestampMs, tag, level, message)
        val shouldScheduleFlush: Boolean
        synchronized(lock) {
            if (memoryOnly) return
            pendingLines.addLast(line)
            if (pendingLines.size > MAX_PENDING_LINES) {
                pendingLines.removeFirst()
            }
            shouldScheduleFlush = !flushScheduled
            if (shouldScheduleFlush && level != LogStore.Level.ERROR) {
                flushScheduled = true
            }
        }
        if (level == LogStore.Level.ERROR) {
            scheduler.execute { flush() }
        } else if (shouldScheduleFlush) {
            scheduler.schedule(
                {
                    synchronized(lock) { flushScheduled = false }
                    flush()
                },
                flushIntervalMs,
                TimeUnit.MILLISECONDS,
            )
        }
    }

    fun append(timestampMs: Long, tag: String, level: LogStore.Level, message: String) {
        if (memoryOnly) return
        writeBytesLocked(formatLine(timestampMs, tag, level, message).toByteArray(Charsets.UTF_8))
    }

    fun flush() {
        val batch: String
        synchronized(lock) {
            if (memoryOnly) {
                pendingLines.clear()
                return
            }
            if (pendingLines.isEmpty()) return
            val sb = StringBuilder(pendingLines.size * 64)
            while (pendingLines.isNotEmpty()) {
                sb.append(pendingLines.removeFirst())
            }
            batch = sb.toString()
        }
        writeBytesLocked(batch.toByteArray(Charsets.UTF_8))
    }

    fun listLogFiles(): List<File> = synchronized(lock) {
        buildList {
            if (activeFile.isFile) add(activeFile)
            for (index in 1 until maxFiles) {
                val rotated = rotatedFile(index)
                if (rotated.isFile) add(rotated)
            }
        }
    }

    private fun formatLine(
        timestampMs: Long,
        tag: String,
        level: LogStore.Level,
        message: String,
    ): String = synchronized(lock) {
        "${formatter.format(Date(timestampMs))} [${level.name.first()}/$tag] $message\n"
    }

    private fun writeBytesLocked(bytes: ByteArray) {
        if (bytes.isEmpty()) return
        synchronized(lock) {
            try {
                if (!logDir.exists() && !logDir.mkdirs()) return
                val current = activeFile
                if (current.exists() && current.length() + bytes.size > maxBytesPerFile) {
                    rotateFilesLocked()
                }
                FileOutputStream(current, true).use { out ->
                    out.write(bytes)
                }
            } catch (_: IOException) {
                // Best-effort file logging; never crash app or service on I/O failure.
            }
        }
    }

    private fun rotateFilesLocked() {
        val keepCount = maxFiles.coerceAtLeast(1)
        if (keepCount == 1) {
            activeFile.delete()
            return
        }

        val oldest = rotatedFile(keepCount - 1)
        if (oldest.exists()) oldest.delete()

        for (index in (keepCount - 2) downTo 1) {
            val src = rotatedFile(index)
            val dst = rotatedFile(index + 1)
            if (src.exists()) {
                if (dst.exists()) dst.delete()
                src.renameTo(dst)
            }
        }

        val firstBackup = rotatedFile(1)
        if (firstBackup.exists()) firstBackup.delete()
        if (activeFile.exists()) {
            activeFile.renameTo(firstBackup)
        }
    }

    private fun rotatedFile(index: Int): File = File(logDir, "$baseFileName.$index")

    companion object {
        const val DEFAULT_BASE_FILE_NAME = "pocketdroid.log"
        const val DEFAULT_MAX_BYTES_PER_FILE = 1_048_576L // 1 MiB
        const val DEFAULT_MAX_FILES = 3
        const val DEFAULT_FLUSH_INTERVAL_MS = 5_000L
        private const val MAX_PENDING_LINES = 500
    }
}
