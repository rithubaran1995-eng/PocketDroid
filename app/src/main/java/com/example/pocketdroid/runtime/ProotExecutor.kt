package com.example.pocketdroid.runtime

import android.content.Context
import android.util.Log
import com.example.pocketdroid.LogStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.concurrent.thread

class ProotExecutor(
    context: Context,
    private val paths: RuntimePaths = RuntimePaths(context),
) {

    fun ensureReadyOrThrow() {
        val check = paths.checkNativeBinaries()
        if (!check.allReady) {
            throw IOException(check.summary)
        }
        if (!paths.isRootfsInstalled()) {
            throw IOException("Alpine rootfs is not installed yet")
        }
        paths.ensureBaseDirs()
    }

    suspend fun execBlocking(
        tag: String,
        shellCommand: String,
        workDir: String = DEFAULT_WORK_DIR,
        extraEnv: Map<String, String> = emptyMap(),
    ): Int = withContext(Dispatchers.IO) {
        ensureReadyOrThrow()
        val process = createProcessBuilder(shellCommand, workDir, extraEnv).start()
        process.inputStream.bufferedReader().useLines { lines ->
            lines.forEach { line ->
                Log.d(tag, line)
                LogStore.append(tag, line, LogStore.Level.INFO)
            }
        }
        process.waitFor()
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
        thread(name = "ProotLog-$tag", isDaemon = true) {
            try {
                process.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { line ->
                        Log.d(tag, line)
                        LogStore.append(tag, line, LogStore.Level.INFO)
                        onOutputLine?.invoke(line)
                    }
                }
            } catch (e: IOException) {
                LogStore.append(tag, "Log stream closed: ${e.message}", LogStore.Level.DEBUG)
            }
        }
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

        internal fun buildInteractiveCommand(
            prootPath: String,
            rootfsPath: String,
            workDir: String = DEFAULT_WORK_DIR,
            extraEnv: Map<String, String> = emptyMap(),
        ): List<String> = buildList {
            addAll(buildBaseArgs(prootPath, rootfsPath, workDir, extraEnv))
            add("/bin/sh")
        }

        internal fun buildCommand(
            prootPath: String,
            rootfsPath: String,
            shellCommand: String,
            workDir: String = DEFAULT_WORK_DIR,
            extraEnv: Map<String, String> = emptyMap(),
        ): List<String> = buildList {
            addAll(buildBaseArgs(prootPath, rootfsPath, workDir, extraEnv))
            add("/bin/sh")
            add("-c")
            add(shellCommand)
        }

        private fun buildBaseArgs(
            prootPath: String,
            rootfsPath: String,
            workDir: String,
            extraEnv: Map<String, String>,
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
            add("$rootfsPath/tmp:/dev/shm")
            add("-w")
            add(workDir)
            add("/usr/bin/env")
            add("-i")
            add("HOME=/root")
            add("TERM=xterm-256color")
            add("LANG=C.UTF-8")
            add("PATH=$DEFAULT_PATH")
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
    }
}
