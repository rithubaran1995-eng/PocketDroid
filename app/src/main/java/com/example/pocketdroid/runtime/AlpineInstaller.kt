package com.example.pocketdroid.runtime

import android.content.Context
import com.example.pocketdroid.AppPreferences
import com.example.pocketdroid.LogStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

class AlpineInstaller(
    context: Context,
    private val paths: RuntimePaths = RuntimePaths(context),
    private val preferences: AppPreferences = AppPreferences(context),
) {

    sealed interface InstallState {
        data object Idle : InstallState
        data class Downloading(
            val progressPercent: Int,
            val downloadedBytes: Long,
            val totalBytes: Long,
        ) : InstallState
        data object Verifying : InstallState
        data class Extracting(val entriesExtracted: Int) : InstallState
        data object Configuring : InstallState
        data class Ready(val version: String) : InstallState
        data class Error(val message: String) : InstallState
    }

    private val isInstalling = AtomicBoolean(false)
    private val _state = MutableStateFlow<InstallState>(
        paths.installedAlpineVersion()?.let { InstallState.Ready(it) } ?: InstallState.Idle
    )
    val state: StateFlow<InstallState> = _state.asStateFlow()

    suspend fun install(
        version: String = DEFAULT_ALPINE_VERSION,
        rootfsUrl: String = DEFAULT_ROOTFS_URL,
        sha256Url: String = DEFAULT_SHA256_URL,
        forceReinstall: Boolean = false,
    ): Result<String> = withContext(Dispatchers.IO) {
        if (!isInstalling.compareAndSet(false, true)) {
            return@withContext Result.failure(IllegalStateException("Alpine install already in progress"))
        }

        val archiveFile = File(paths.downloadsDir, "alpine-minirootfs-$version-aarch64.tar.gz")
        try {
            paths.ensureBaseDirs()

            if (!forceReinstall && paths.isRootfsInstalled()) {
                val installedVersion = paths.installedAlpineVersion() ?: version
                _state.value = InstallState.Ready(installedVersion)
                if (installedVersion != version) {
                    LogStore.append(
                        TAG,
                        "Alpine $installedVersion already installed (expected $version); keeping existing rootfs untouched",
                        LogStore.Level.WARN,
                    )
                } else {
                    LogStore.append(TAG, "Alpine $installedVersion already installed", LogStore.Level.INFO)
                }
                return@withContext Result.success(installedVersion)
            }

            val expectedSha256 = if (sha256Url == DEFAULT_SHA256_URL) {
                DEFAULT_ROOTFS_SHA256
            } else {
                LogStore.append(TAG, "Fetching SHA-256 checksum for Alpine $version", LogStore.Level.INFO)
                fetchExpectedSha256(sha256Url)
            }

            LogStore.append(TAG, "Downloading $rootfsUrl", LogStore.Level.INFO)
            downloadFile(rootfsUrl, archiveFile) { downloaded, total ->
                val percent = if (total > 0L) ((downloaded * 100L) / total).toInt().coerceIn(0, 100) else -1
                _state.value = InstallState.Downloading(percent, downloaded, total)
            }

            _state.value = InstallState.Verifying
            LogStore.append(TAG, "Verifying SHA-256 checksum", LogStore.Level.INFO)
            val actualSha256 = computeSha256(archiveFile)
            if (!actualSha256.equals(expectedSha256, ignoreCase = true)) {
                throw IOException("SHA-256 mismatch: expected $expectedSha256, got $actualSha256")
            }

            if (forceReinstall && paths.rootfsDir.exists()) {
                LogStore.append(TAG, "Removing existing rootfs for reinstall", LogStore.Level.INFO)
                paths.rootfsDir.deleteRecursively()
                paths.rootfsDir.mkdirs()
            }

            _state.value = InstallState.Extracting(0)
            LogStore.append(TAG, "Extracting Alpine rootfs into ${paths.rootfsDir.absolutePath}", LogStore.Level.INFO)
            val extractedCount = TarGzExtractor.extract(
                archiveFile = archiveFile,
                targetDir = paths.rootfsDir,
                onProgress = { count -> _state.value = InstallState.Extracting(count) },
            )
            LogStore.append(TAG, "Extracted $extractedCount archive entries", LogStore.Level.INFO)

            _state.value = InstallState.Configuring
            configureRootfs(version)
            preferences.alpineVersion = version

            _state.value = InstallState.Ready(version)
            LogStore.append(TAG, "Alpine $version is ready", LogStore.Level.INFO)
            Result.success(version)
        } catch (e: Exception) {
            val message = e.message ?: e::class.java.simpleName
            LogStore.append(TAG, "Alpine install failed: $message", LogStore.Level.ERROR)
            _state.value = InstallState.Error(message)
            Result.failure(e)
        } finally {
            if (archiveFile.exists()) {
                archiveFile.delete()
            }
            isInstalling.set(false)
        }
    }

    private fun configureRootfs(version: String) {
        val dirs = listOf("tmp", "proc", "sys", "dev", "dev/shm", "root", "etc")
        for (dirName in dirs) {
            File(paths.rootfsDir, dirName).mkdirs()
        }
        paths.prootTmpDir.mkdirs()

        File(paths.rootfsDir, "etc/resolv.conf").writeText(RESOLV_CONF_CONTENT)
        File(paths.rootfsDir, "etc/hosts").writeText(
            "127.0.0.1 localhost\n::1 localhost\n"
        )
        paths.markerFile.writeText(version)
    }

    internal fun markReady(version: String) {
        preferences.alpineVersion = version
        _state.value = InstallState.Ready(version)
    }

    private fun fetchExpectedSha256(urlString: String): String {
        val connection = openConnection(urlString)
        try {
            val code = connection.responseCode
            if (code !in 200..299) {
                throw IOException("Failed to fetch SHA-256 file (HTTP $code)")
            }
            val text = connection.inputStream.bufferedReader().use { it.readText() }
            return parseSha256Digest(text)
        } finally {
            connection.disconnect()
        }
    }

    private fun downloadFile(
        urlString: String,
        outputFile: File,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
    ) {
        outputFile.parentFile?.mkdirs()
        val connection = openConnection(urlString)
        try {
            val code = connection.responseCode
            if (code !in 200..299) {
                throw IOException("Download failed (HTTP $code)")
            }
            val totalBytes = connection.contentLengthLong
            var downloadedBytes = 0L
            var lastReportedBytes = 0L
            val buffer = ByteArray(DOWNLOAD_BUFFER_SIZE)

            connection.inputStream.use { input ->
                FileOutputStream(outputFile).use { output ->
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        downloadedBytes += read
                        if (downloadedBytes - lastReportedBytes >= PROGRESS_STEP_BYTES) {
                            lastReportedBytes = downloadedBytes
                            onProgress(downloadedBytes, totalBytes)
                        }
                    }
                }
            }
            onProgress(downloadedBytes, totalBytes)
        } finally {
            connection.disconnect()
        }
    }

    private fun openConnection(urlString: String): HttpURLConnection {
        return (URL(urlString).openConnection() as HttpURLConnection).apply {
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            instanceFollowRedirects = true
            requestMethod = "GET"
        }
    }

    private fun computeSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(DOWNLOAD_BUFFER_SIZE)
        FileInputStream(file).use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read == -1) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val TAG = "AlpineInstaller"
        const val DEFAULT_ALPINE_BRANCH = "v3.23"
        const val DEFAULT_ALPINE_VERSION = "3.23.8"
        const val RESOLV_CONF_CONTENT =
            "options timeout:3 attempts:2\nnameserver 8.8.8.8\nnameserver 1.1.1.1\nnameserver 8.8.4.4\n"
        const val DEFAULT_ROOTFS_SHA256 =
            "3f1bd6811370264cc363bb991ff15ac67621b239ea6e25ff2eb22af3d0641473"
        const val DEFAULT_ROOTFS_URL =
            "https://dl-cdn.alpinelinux.org/alpine/$DEFAULT_ALPINE_BRANCH/releases/aarch64/alpine-minirootfs-$DEFAULT_ALPINE_VERSION-aarch64.tar.gz"
        const val DEFAULT_SHA256_URL = "$DEFAULT_ROOTFS_URL.sha256"

        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 60_000
        private const val DOWNLOAD_BUFFER_SIZE = 16 * 1024
        private const val PROGRESS_STEP_BYTES = 64 * 1024L

        internal fun parseSha256Digest(rawContent: String): String {
            val token = rawContent.trim().split(Regex("\\s+")).firstOrNull().orEmpty()
            if (!token.matches(Regex("^[0-9a-fA-F]{64}$"))) {
                throw IOException("Invalid SHA-256 file format: '$rawContent'")
            }
            return token.lowercase()
        }
    }
}
