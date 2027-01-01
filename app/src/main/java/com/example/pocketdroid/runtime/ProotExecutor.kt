package com.example.pocketdroid.runtime

import android.content.Context
import android.util.Log
import com.example.pocketdroid.LogStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

class ProotExecutor(
    context: Context,
    private val paths: RuntimePaths = RuntimePaths(context),
) {
    private val appContext = context.applicationContext

    fun ensureReadyOrThrow() {
        val check = paths.checkNativeBinaries()
        if (!check.allReady) {
            throw IOException(check.summary)
        }
        if (!paths.isRootfsInstalled()) {
            throw IOException("Alpine rootfs is not installed yet")
        }
        paths.ensureBaseDirs()
        runCatching {
            val report = XdgLayout.ensureAndMigrate(paths.rootfsDir)
            report.warnings.forEach { warn ->
                LogStore.append("XdgLayout", warn, LogStore.Level.WARN)
            }
        }
        runCatching { AlpineDnsSync.sync(appContext, paths.rootfsDir) }
    }

    suspend fun execBlocking(
        tag: String,
        shellCommand: String,
        workDir: String = DEFAULT_WORK_DIR,
        extraEnv: Map<String, String> = emptyMap(),
        heartbeatIntervalMs: Long = 0L,
        heartbeatMessage: ((elapsedSec: Long) -> String)? = null,
    ): Int = withContext(Dispatchers.IO) {
        ensureReadyOrThrow()
        val process = createProcessBuilder(shellCommand, workDir, extraEnv).start()
        val startedAtNanos = System.nanoTime()
        val lastOutputAtNanos = AtomicLong(startedAtNanos)
        val done = AtomicBoolean(false)
        val heartbeatThread = if (heartbeatIntervalMs > 0L && heartbeatMessage != null) {
            val intervalNanos = heartbeatIntervalMs * 1_000_000L
            thread(name = "ProotHeartbeat-$tag", isDaemon = true) {
                while (!done.get()) {
                    try {
                        Thread.sleep(minOf(heartbeatIntervalMs, 1_000L))
                    } catch (_: InterruptedException) {
                        break
                    }
                    if (done.get()) break
                    val now = System.nanoTime()
                    if (now - lastOutputAtNanos.get() >= intervalNanos) {
                        lastOutputAtNanos.set(now)
                        val elapsedSec = ((now - startedAtNanos) / 1_000_000_000L).coerceAtLeast(1L)
                        LogStore.append(tag, heartbeatMessage(elapsedSec), LogStore.Level.INFO)
                    }
                }
            }
        } else {
            null
        }
        try {
            process.inputStream.bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    lastOutputAtNanos.set(System.nanoTime())
                    val safeLine = LogStore.redactSensitiveText(line)
                    if (tag == "AlpineTest") {
                        Log.i(tag, safeLine)
                    } else {
                        Log.d(tag, safeLine)
                    }
                    LogStore.append(tag, safeLine, LogStore.Level.INFO)
                }
            }
            process.waitFor()
        } catch (e: IOException) {
            LogStore.append(tag, "Command stream closed: ${e.message}", LogStore.Level.DEBUG)
            runCatching { process.waitFor() }.getOrDefault(-1)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            runCatching { process.destroyForcibly() }
            -1
        } finally {
            done.set(true)
            heartbeatThread?.interrupt()
        }
    }

    fun spawn(
        tag: String,
        shellCommand: String,
        workDir: String = DEFAULT_WORK_DIR,
        extraEnv: Map<String, String> = emptyMap(),
        onOutputLine: ((String) -> Unit)? = null,
    ): Process {
        ensureReadyOrThrow()
        val process = createProcessBuilder(shellCommand, workDir, extraEnv).start()
        val readerThread = thread(start = false, name = "ProotLog-$tag", isDaemon = true) {
            try {
                process.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { line ->
                        val safeLine = LogStore.redactSensitiveText(line)
                        if (tag == "AlpineTest") {
                            Log.i(tag, safeLine)
                        } else {
                            Log.d(tag, safeLine)
                        }
                        LogStore.append(tag, safeLine, LogStore.Level.INFO)
                        onOutputLine?.invoke(line)
                    }
                }
            } catch (e: IOException) {
                LogStore.append(tag, "Log stream closed: ${e.message}", LogStore.Level.DEBUG)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        readerThread.uncaughtExceptionHandler = safeUncaughtHandler(tag)
        readerThread.start()
        return process
    }

    fun spawnInteractiveShell(
        workDir: String = DEFAULT_WORK_DIR,
        extraEnv: Map<String, String> = emptyMap(),
    ): Process {
        ensureReadyOrThrow()
        val command = buildInteractiveCommand(
            prootPath = paths.prootBinary.absolutePath,
            rootfsPath = paths.rootfsDir.absolutePath,
            workDir = workDir,
            extraEnv = extraEnv,
            prootShmDir = paths.prootShmDir.absolutePath,
        )
        return ProcessBuilder(command).apply {
            redirectErrorStream(true)
            environment().apply {
                clear()
                putAll(
                    buildEnvironment(
                        nativeLibDir = paths.nativeLibDir.absolutePath,
                        prootTmpDir = paths.prootTmpDir.absolutePath,
                        prootLoaderPath = paths.prootLoader.absolutePath,
                    )
                )
            }
        }.start()
    }

    private fun createProcessBuilder(
        shellCommand: String,
        workDir: String,
        extraEnv: Map<String, String>,
    ): ProcessBuilder {
        val command = buildCommand(
            prootPath = paths.prootBinary.absolutePath,
            rootfsPath = paths.rootfsDir.absolutePath,
            shellCommand = shellCommand,
            workDir = workDir,
            extraEnv = extraEnv,
            prootShmDir = paths.prootShmDir.absolutePath,
        )
        return ProcessBuilder(command).apply {
            redirectErrorStream(true)
            environment().apply {
                clear()
                putAll(
                    buildEnvironment(
                        nativeLibDir = paths.nativeLibDir.absolutePath,
                        prootTmpDir = paths.prootTmpDir.absolutePath,
                        prootLoaderPath = paths.prootLoader.absolutePath,
                    )
                )
            }
        }
    }

    companion object {
        const val DEFAULT_WORK_DIR = "/root"
        const val DEFAULT_PATH = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"

        internal fun safeUncaughtHandler(tag: String): Thread.UncaughtExceptionHandler =
            Thread.UncaughtExceptionHandler { thread, throwable ->
                LogStore.append(
                    tag,
                    "Reader thread ${thread.name} stopped: ${throwable::class.java.simpleName}: ${throwable.message.orEmpty()}",
                    LogStore.Level.WARN,
                )
            }

        internal fun buildInteractiveCommand(
            prootPath: String,
            rootfsPath: String,
            workDir: String = DEFAULT_WORK_DIR,
            extraEnv: Map<String, String> = emptyMap(),
            prootShmDir: String = "$rootfsPath/tmp",
        ): List<String> = buildList {
            addAll(buildBaseArgs(prootPath, rootfsPath, workDir, extraEnv, prootShmDir))
            add("/bin/sh")
        }

        internal fun buildCommand(
            prootPath: String,
            rootfsPath: String,
            shellCommand: String,
            workDir: String = DEFAULT_WORK_DIR,
            extraEnv: Map<String, String> = emptyMap(),
            prootShmDir: String = "$rootfsPath/tmp",
        ): List<String> = buildList {
            addAll(buildBaseArgs(prootPath, rootfsPath, workDir, extraEnv, prootShmDir))
            add("/bin/sh")
            add("-c")
            add(shellCommand)
        }

        private fun buildBaseArgs(
            prootPath: String,
            rootfsPath: String,
            workDir: String,
            extraEnv: Map<String, String>,
            prootShmDir: String,
        ): List<String> = buildList {
            add(prootPath)
            add("--link2symlink")
            add("-0")
            add("-r")
            add(rootfsPath)
            add("-b")
            add("/dev")
            add("-b")
            add("/proc")
            add("-b")
            add("/sys")
            add("-b")
            add("$prootShmDir:/dev/shm")
            add("-w")
            add(workDir)
            add("/usr/bin/env")
            add("-i")
            add("HOME=/root")
            add("TERM=xterm-256color")
            add("LANG=C.UTF-8")
            add("PATH=$DEFAULT_PATH")
            XdgLayout.buildProotXdgEnv().forEach { (key, value) -> add("$key=$value") }
            extraEnv.forEach { (key, value) -> add("$key=$value") }
        }

        internal fun buildEnvironment(
            nativeLibDir: String,
            prootTmpDir: String,
            prootLoaderPath: String,
        ): Map<String, String> = mapOf(
            "LD_LIBRARY_PATH" to nativeLibDir,
            "PROOT_TMP_DIR" to prootTmpDir,
            "PROOT_LOADER" to prootLoaderPath,
        )

        /**
         * Strips PRoot-specific environment variables so host Android binaries never inherit
         * `LD_LIBRARY_PATH` pointing at `nativeLibDir`.
         */
        internal fun buildSanitizedHostEnvironment(baseEnv: Map<String, String>): Map<String, String> {
            return baseEnv.filterKeys { key ->
                key != "LD_LIBRARY_PATH" && key != "PROOT_TMP_DIR" && key != "PROOT_LOADER"
            }
        }
    }
}
