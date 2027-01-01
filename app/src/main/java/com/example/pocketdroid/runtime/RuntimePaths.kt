package com.example.pocketdroid.runtime

import android.content.Context
import java.io.File

class RuntimePaths(context: Context) {

    data class BinaryStatus(
        val name: String,
        val file: File,
        val exists: Boolean,
        val requireExecutable: Boolean,
        val canExecute: Boolean,
    ) {
        val isReady: Boolean
            get() = exists && (!requireExecutable || canExecute)
    }

    data class NativeCheckResult(
        val allReady: Boolean,
        val checks: List<BinaryStatus>,
        val summary: String,
    )

    private val appContext = context.applicationContext

    val nativeLibDir: File = File(appContext.applicationInfo.nativeLibraryDir)
    val prootBinary: File = File(nativeLibDir, LIB_PROOT)
    val prootLoader: File = File(nativeLibDir, LIB_PROOT_LOADER)
    val tallocLibrary: File = File(nativeLibDir, LIB_TALLOC)
    val shmemLibrary: File = File(nativeLibDir, LIB_ANDROID_SHMEM)

    val rootfsDir: File = File(appContext.filesDir, ROOTFS_DIR_NAME)
    val prootTmpDir: File = File(appContext.filesDir, PROOT_TMP_DIR_NAME)
    val prootShmDir: File = File(appContext.filesDir, PROOT_SHM_DIR_NAME)
    val downloadsDir: File = File(appContext.cacheDir, DOWNLOADS_DIR_NAME)
    val markerFile: File = File(rootfsDir, ROOTFS_MARKER_NAME)

    fun ensureBaseDirs() {
        rootfsDir.mkdirs()
        prootTmpDir.mkdirs()
        prootShmDir.mkdirs()
        prootShmDir.setReadable(true, true)
        prootShmDir.setWritable(true, true)
        prootShmDir.setExecutable(true, true)
        downloadsDir.mkdirs()
        if (isRootfsInstalled()) {
            XdgLayout.ensureDirs(rootfsDir)
        }
    }

    /**
     * Clears leftover files inside the private /dev/shm bind directory strictly when
     * no supervised modules are active (call AFTER orphan reaping and BEFORE starting modules).
     */
    fun clearProotShmIfIdle(hasRunningModules: Boolean): Int {
        if (hasRunningModules || !prootShmDir.isDirectory) return 0
        var removed = 0
        prootShmDir.listFiles()?.forEach { child ->
            if (runCatching { child.deleteRecursively() }.getOrDefault(false)) {
                removed += 1
            }
        }
        return removed
    }

    fun isRootfsInstalled(): Boolean = markerFile.isFile

    fun installedAlpineVersion(): String? {
        return if (markerFile.isFile) {
            markerFile.readText().trim().ifEmpty { null }
        } else {
            null
        }
    }

    fun checkNativeBinaries(): NativeCheckResult {
        val checks = listOf(
            checkFile(LIB_PROOT, prootBinary, requireExecutable = true),
            checkFile(LIB_PROOT_LOADER, prootLoader, requireExecutable = true),
            checkFile(LIB_TALLOC, tallocLibrary, requireExecutable = false),
            checkFile(LIB_ANDROID_SHMEM, shmemLibrary, requireExecutable = false),
        )
        val allReady = checks.all { it.isReady }
        val summary = if (allReady) {
            "Native binaries ready in ${nativeLibDir.absolutePath}"
        } else {
            val missing = checks.filterNot { it.isReady }.joinToString(", ") { status ->
                when {
                    !status.exists -> "${status.name} (missing)"
                    status.requireExecutable && !status.canExecute -> "${status.name} (not executable)"
                    else -> "${status.name} (not ready)"
                }
            }
            "Missing/invalid in ${nativeLibDir.absolutePath}: $missing"
        }
        return NativeCheckResult(allReady = allReady, checks = checks, summary = summary)
    }

    private fun checkFile(name: String, file: File, requireExecutable: Boolean): BinaryStatus {
        val exists = file.isFile
        val canExecute = exists && file.canExecute()
        return BinaryStatus(
            name = name,
            file = file,
            exists = exists,
            requireExecutable = requireExecutable,
            canExecute = canExecute,
        )
    }

    companion object {
        const val LIB_PROOT = "libproot.so"
        const val LIB_PROOT_LOADER = "libproot-loader.so"
        const val LIB_TALLOC = "libtalloc.so"
        const val LIB_ANDROID_SHMEM = "libandroid-shmem.so"

        private const val ROOTFS_DIR_NAME = "alpine-rootfs"
        private const val PROOT_TMP_DIR_NAME = "proot-tmp"
        private const val PROOT_SHM_DIR_NAME = "proot-shm"
        private const val DOWNLOADS_DIR_NAME = "downloads"
        private const val ROOTFS_MARKER_NAME = ".pocketdroid_rootfs"
    }
}
