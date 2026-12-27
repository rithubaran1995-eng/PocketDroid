package com.example.pocketdroid.runtime

import android.content.Context
import android.os.StatFs
import com.example.pocketdroid.AppPreferences
import com.example.pocketdroid.LogStore
import com.example.pocketdroid.N8nModule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

@Serializable
data class RuntimeBundleManifest(
    val formatVersion: Int = 1,
    val alpineVersion: String,
    val nodeVersion: String = "",
    val n8nVersion: String,
    val arch: String = RuntimeBundleInstaller.EXPECTED_ARCH,
    val archiveName: String,
    val archiveSizeBytes: Long,
    val sha256: String,
    val createdAtIso: String = "",
)

sealed interface BundleInstallState {
    data object Idle : BundleInstallState
    data object Checking : BundleInstallState
    data class Downloading(
        val progressPercent: Int,
        val downloadedBytes: Long,
        val totalBytes: Long,
        val bytesPerSecond: Double = 0.0,
        val etaSeconds: Long? = null,
    ) : BundleInstallState
    data object Verifying : BundleInstallState
    data class Extracting(val entriesExtracted: Int) : BundleInstallState
    data object Finalizing : BundleInstallState
    data class Ready(
        val alpineVersion: String,
        val n8nVersion: String,
    ) : BundleInstallState
    data class Error(val message: String) : BundleInstallState
}

/**
 * Thrown when the pre-built runtime bundle cannot be fetched or validated and Guided Setup
 * should transparently fall back to the standard Alpine minirootfs + apk + npm installer.
 */
class BundleFallbackException(
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause)

/**
 * Thrown when the device lacks sufficient free storage before downloading or extracting.
 * Guided Setup should fail immediately rather than falling back to apk + npm.
 */
class InsufficientStorageException(
    val availableBytes: Long,
    val requiredBytes: Long,
    message: String,
) : IOException(message)

class RuntimeBundleInstaller(
    context: Context,
    private val paths: RuntimePaths = RuntimePaths(context),
    private val preferences: AppPreferences = AppPreferences(context),
    private val alpineInstaller: AlpineInstaller? = null,
    private val expectedBundleSha256: String? = null,
    private val availableBytesProvider: () -> Long = {
        val target = paths.rootfsDir.parentFile ?: paths.rootfsDir
        StatFs(target.absolutePath).availableBytes
    },
) {
    private val appContext = context.applicationContext
    private val networkGuard = InstallNetworkGuard(appContext)
    private val isInstalling = AtomicBoolean(false)
    private val _state = MutableStateFlow<BundleInstallState>(BundleInstallState.Idle)
    val state: StateFlow<BundleInstallState> = _state.asStateFlow()

    suspend fun install(
        releaseBaseUrl: String = DEFAULT_RELEASE_BASE_URL,
        forceReinstall: Boolean = false,
        expectedSha256: String? = expectedBundleSha256,
    ): Result<RuntimeBundleManifest> = withContext(Dispatchers.IO) {
        if (!isInstalling.compareAndSet(false, true)) {
            return@withContext Result.failure(
                IllegalStateException("Runtime bundle install already in progress")
            )
        }

        val normalizedBaseUrl = if (releaseBaseUrl.endsWith('/')) releaseBaseUrl else "$releaseBaseUrl/"
        val parentDir = paths.rootfsDir.parentFile ?: run {
            isInstalling.set(false)
            return@withContext Result.failure(
                IOException("App storage directory unavailable for ${paths.rootfsDir.absolutePath}")
            )
        }
        val stagingDir = File(parentDir, STAGING_DIR_NAME)
        val backupDir = File(parentDir, BACKUP_DIR_NAME)
        var archiveFile: File? = null
        var chunkDir: File? = null
        var clearChunksOnFinally = false
        var deleteArchiveOnFinally = false

        try {
            paths.ensureBaseDirs()

            if (!forceReinstall && isAlreadyInstalledWithN8n(paths.rootfsDir)) {
                val installedAlpine = paths.installedAlpineVersion() ?: AlpineInstaller.DEFAULT_ALPINE_VERSION
                val manifest = RuntimeBundleManifest(
                    alpineVersion = installedAlpine,
                    n8nVersion = N8nModule.N8N_VERSION,
                    archiveName = "already-installed.tar.gz",
                    archiveSizeBytes = 1L,
                    sha256 = "0".repeat(64),
                )
                alpineInstaller?.markReady(installedAlpine)
                _state.value = BundleInstallState.Ready(installedAlpine, N8nModule.N8N_VERSION)
                LogStore.append(
                    TAG,
                    "Alpine $installedAlpine and n8n already installed; keeping existing rootfs untouched",
                    LogStore.Level.INFO,
                )
                return@withContext Result.success(manifest)
            }

            _state.value = BundleInstallState.Checking
            val availableBytes = availableBytesProvider()
            if (!hasSufficientFreeSpace(availableBytes, MIN_REQUIRED_FREE_BYTES)) {
                val freeMb = availableBytes / (1024L * 1024L)
                val reqMb = MIN_REQUIRED_FREE_BYTES / (1024L * 1024L)
                throw InsufficientStorageException(
                    availableBytes = availableBytes,
                    requiredBytes = MIN_REQUIRED_FREE_BYTES,
                    message = "Not enough free storage ($freeMb MB available, at least $reqMb MB required). Free up space and try again.",
                )
            }

            val manifestUrl = "${normalizedBaseUrl}${MANIFEST_FILE_NAME}"
            LogStore.append(TAG, "Checking pre-built runtime bundle at $manifestUrl", LogStore.Level.INFO)
            val manifestJson = fetchTextWithRedirects(manifestUrl)
            val manifest = try {
                parseAndValidateManifest(manifestJson)
            } catch (e: Exception) {
                throw BundleFallbackException("Invalid bundle manifest: ${e.message}", e)
            }
            val pinnedSha256 = resolvePinnedSha256(
                normalizedBaseUrl = normalizedBaseUrl,
                overrideSha256 = expectedSha256,
            )
            verifyManifestAgainstPin(manifest, pinnedSha256)

            val archiveUrl = "${normalizedBaseUrl}${manifest.archiveName}"
            val shaUrl = "$archiveUrl.sha256"
            val optionalShaText = tryFetchOptionalText(shaUrl)
            if (optionalShaText != null) {
                val shaFromFile = try {
                    AlpineInstaller.parseSha256Digest(optionalShaText)
                } catch (e: Exception) {
                    throw BundleFallbackException("Invalid runtime bundle .sha256 file: ${e.message}", e)
                }
                if (!shaFromFile.equals(manifest.sha256, ignoreCase = true)) {
                    throw BundleFallbackException(
                        "Runtime bundle manifest SHA-256 disagrees with .sha256 file"
                    )
                }
            }

            val targetArchive = File(paths.downloadsDir, manifest.archiveName)
            val targetChunkDir = File(paths.downloadsDir, ".chunks-${manifest.sha256.take(12)}")
            archiveFile = targetArchive
            chunkDir = targetChunkDir

            val cachedVerified = targetArchive.isFile &&
                targetArchive.length() == manifest.archiveSizeBytes &&
                computeSha256(targetArchive).equals(manifest.sha256, ignoreCase = true)

            if (cachedVerified) {
                clearChunksOnFinally = true
                LogStore.append(
                    TAG,
                    "Reusing previously verified runtime bundle ${manifest.archiveName}",
                    LogStore.Level.INFO,
                )
            } else {
                LogStore.append(
                    TAG,
                    "Downloading runtime bundle ${manifest.archiveName} (${manifest.archiveSizeBytes / (1024L * 1024L)} MB, ${ChunkedDownloader.DEFAULT_PARALLELISM} parallel streams)",
                    LogStore.Level.INFO,
                )
                val tracker = DownloadProgressTracker()
                networkGuard.withHighSpeedLocks("RuntimeBundleInstall") {
                    ChunkedDownloader().download(
                        urlString = archiveUrl,
                        outputFile = targetArchive,
                        chunkDir = targetChunkDir,
                        fallbackTotalBytes = manifest.archiveSizeBytes,
                        maxBytes = manifest.archiveSizeBytes,
                    ) { progress ->
                        val snapshot = tracker.update(progress.downloadedBytes, progress.totalBytes)
                            ?: return@download
                        _state.value = BundleInstallState.Downloading(
                            progressPercent = snapshot.progressPercent,
                            downloadedBytes = snapshot.downloadedBytes,
                            totalBytes = snapshot.totalBytes,
                            bytesPerSecond = snapshot.bytesPerSecond,
                            etaSeconds = snapshot.etaSeconds,
                        )
                    }
                }

                _state.value = BundleInstallState.Verifying
                LogStore.append(TAG, "Verifying runtime bundle SHA-256 checksum", LogStore.Level.INFO)
                val actualSha256 = computeSha256(targetArchive)
                if (!actualSha256.equals(manifest.sha256, ignoreCase = true)) {
                    deleteArchiveOnFinally = true
                    clearChunksOnFinally = true
                    LogStore.append(
                        TAG,
                        "Runtime bundle SHA-256 mismatch (expected ${manifest.sha256}, got $actualSha256); discarding archive",
                        LogStore.Level.WARN,
                    )
                    throw BundleFallbackException(
                        "SHA-256 verification failed for ${manifest.archiveName}"
                    )
                }
                clearChunksOnFinally = true
            }

            if (stagingDir.exists()) {
                stagingDir.deleteRecursively()
            }
            if (!stagingDir.mkdirs()) {
                throw IOException("Failed to create staging directory: ${stagingDir.absolutePath}")
            }

            _state.value = BundleInstallState.Extracting(0)
            LogStore.append(
                TAG,
                "Unpacking runtime bundle into ${stagingDir.absolutePath}",
                LogStore.Level.INFO,
            )
            val extractedCount = TarGzExtractor.extract(
                archiveFile = targetArchive,
                targetDir = stagingDir,
                progressInterval = EXTRACT_PROGRESS_INTERVAL,
                maxEntries = TarGzExtractor.DEFAULT_MAX_ENTRIES,
                maxTotalBytes = TarGzExtractor.DEFAULT_MAX_TOTAL_BYTES,
                onProgress = { count ->
                    _state.value = BundleInstallState.Extracting(count)
                },
            )
            LogStore.append(TAG, "Unpacked $extractedCount runtime bundle entries", LogStore.Level.INFO)

            _state.value = BundleInstallState.Finalizing
            configureStagedRootfs(stagingDir, manifest.alpineVersion)

            val promoted = promoteStagingRootfs(
                stagingDir = stagingDir,
                liveDir = paths.rootfsDir,
                backupDir = backupDir,
                forceReinstall = forceReinstall,
                preserveIfInstalled = ::isAlreadyInstalledWithN8n,
            )
            if (!promoted) {
                val existingVersion = paths.installedAlpineVersion() ?: manifest.alpineVersion
                alpineInstaller?.markReady(existingVersion)
                _state.value = BundleInstallState.Ready(existingVersion, N8nModule.N8N_VERSION)
                return@withContext Result.success(manifest)
            }

            preferences.alpineVersion = manifest.alpineVersion
            alpineInstaller?.markReady(manifest.alpineVersion)
            deleteArchiveOnFinally = true
            _state.value = BundleInstallState.Ready(manifest.alpineVersion, manifest.n8nVersion)
            LogStore.append(
                TAG,
                "Pre-built runtime ready: Alpine ${manifest.alpineVersion} + n8n ${manifest.n8nVersion}",
                LogStore.Level.INFO,
            )
            Result.success(manifest)
        } catch (e: InsufficientStorageException) {
            LogStore.append(TAG, e.message ?: "Insufficient storage", LogStore.Level.ERROR)
            _state.value = BundleInstallState.Error(e.message ?: "Insufficient storage")
            Result.failure(e)
        } catch (e: BundleFallbackException) {
            val msg = e.message ?: "Pre-built runtime bundle unavailable"
            LogStore.append(TAG, msg, LogStore.Level.INFO)
            _state.value = BundleInstallState.Error(msg)
            Result.failure(e)
        } catch (e: Exception) {
            val msg = e.message ?: e::class.java.simpleName
            LogStore.append(TAG, "Runtime bundle install failed: $msg", LogStore.Level.ERROR)
            _state.value = BundleInstallState.Error(msg)
            Result.failure(e)
        } finally {
            if (deleteArchiveOnFinally) {
                archiveFile?.let { file ->
                    if (file.exists()) {
                        file.delete()
                    }
                }
            }
            if (clearChunksOnFinally) {
                chunkDir?.let { dir ->
                    if (dir.exists()) {
                        dir.deleteRecursively()
                    }
                }
            }
            if (stagingDir.exists()) {
                stagingDir.deleteRecursively()
            }
            isInstalling.set(false)
        }
    }

    private fun configureStagedRootfs(stagingDir: File, alpineVersion: String) {
        val dirs = listOf(
            "tmp",
            "proc",
            "sys",
            "dev",
            "dev/shm",
            "root",
            "root/.n8n",
            "root/.n8n-files",
            "root/.n8n/.cache/v8-compile-cache",
            "etc",
        )
        for (relPath in dirs) {
            File(stagingDir, relPath).mkdirs()
        }
        paths.prootTmpDir.mkdirs()

        File(stagingDir, "etc/resolv.conf").writeText(AlpineInstaller.RESOLV_CONF_CONTENT)
        File(stagingDir, "etc/hosts").writeText("127.0.0.1 localhost\n::1 localhost\n")
        File(stagingDir, ROOTFS_MARKER_NAME).writeText(alpineVersion)

        val n8nMarker = File(stagingDir, N8N_MARKER_REL_PATH)
        n8nMarker.parentFile?.mkdirs()
        n8nMarker.writeText("installed")
    }

    private fun tryFetchOptionalText(urlString: String): String? {
        return try {
            fetchTextWithRedirects(urlString)
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchTextWithRedirects(urlString: String): String {
        val connection = openGetFollowingRedirects(urlString)
        try {
            return connection.inputStream.use { readLimitedUtf8(it, MAX_TEXT_RESPONSE_BYTES) }
        } catch (e: BundleFallbackException) {
            throw e
        } catch (e: Exception) {
            throw BundleFallbackException("Failed to read $urlString: ${e.message}", e)
        } finally {
            connection.disconnect()
        }
    }

    private fun openGetFollowingRedirects(
        initialUrl: String,
        maxRedirects: Int = MAX_REDIRECTS,
    ): HttpURLConnection {
        var currentUrl = initialUrl
        var redirects = 0
        while (true) {
            val connection = try {
                (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = CONNECT_TIMEOUT_MS
                    readTimeout = READ_TIMEOUT_MS
                    instanceFollowRedirects = false
                    requestMethod = "GET"
                    setRequestProperty("Accept-Encoding", "identity")
                }
            } catch (e: Exception) {
                throw BundleFallbackException("Unable to open URL $currentUrl: ${e.message}", e)
            }

            val code = try {
                connection.responseCode
            } catch (e: Exception) {
                connection.disconnect()
                throw BundleFallbackException("Network error contacting $currentUrl: ${e.message}", e)
            }

            if (isRedirectStatus(code)) {
                val location = connection.getHeaderField("Location")
                connection.disconnect()
                if (location.isNullOrBlank()) {
                    throw BundleFallbackException("Redirect (HTTP $code) missing Location header")
                }
                if (redirects >= maxRedirects) {
                    throw BundleFallbackException("Too many redirects (>$maxRedirects) downloading runtime bundle")
                }
                currentUrl = try {
                    resolveRedirectUrl(currentUrl, location)
                } catch (e: Exception) {
                    throw BundleFallbackException("Unsafe redirect URL: ${e.message}", e)
                }
                redirects += 1
                continue
            }

            if (code == HttpURLConnection.HTTP_NOT_FOUND || code == HttpURLConnection.HTTP_GONE) {
                connection.disconnect()
                throw BundleFallbackException("Runtime bundle not available yet (HTTP $code)")
            }
            if (code !in 200..299) {
                connection.disconnect()
                throw BundleFallbackException("Runtime bundle request failed (HTTP $code)")
            }
            return connection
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
        private const val TAG = "RuntimeBundle"
        const val EXPECTED_ARCH = "arm64-v8a"
        const val MANIFEST_FILE_NAME = "bundle-manifest.json"
        const val DEFAULT_TAG =
            "runtime-alpine-${AlpineInstaller.DEFAULT_ALPINE_VERSION}-n8n-${N8nModule.N8N_VERSION}"
        const val DEFAULT_RELEASE_BASE_URL =
            "https://github.com/rithubaran1995-eng/PocketDroid/releases/download/$DEFAULT_TAG/"
        const val DEFAULT_MANIFEST_URL = "${DEFAULT_RELEASE_BASE_URL}${MANIFEST_FILE_NAME}"
        // Update this pinned SHA-256 whenever the default runtime bundle prerelease is rebuilt.
        const val DEFAULT_BUNDLE_SHA256 =
            "673d64472cc95129bacbfc897db1dc564743fe9a689a543d6508b0ee893e172b"
        const val MIN_REQUIRED_FREE_BYTES = 2_500L * 1024L * 1024L

        private const val STAGING_DIR_NAME = "alpine-rootfs-staging"
        private const val BACKUP_DIR_NAME = "alpine-rootfs-prev-bak"
        private const val ROOTFS_MARKER_NAME = ".pocketdroid_rootfs"
        private const val N8N_BIN_REL_PATH = "usr/local/bin/n8n"
        private const val N8N_MARKER_REL_PATH = "root/.n8n/.pocketdroid_installed"

        private const val CONNECT_TIMEOUT_MS = 30_000
        private const val READ_TIMEOUT_MS = 120_000
        private const val MAX_REDIRECTS = 5
        private const val DOWNLOAD_BUFFER_SIZE = 128 * 1024
        internal const val MAX_TEXT_RESPONSE_BYTES = 64 * 1024
        private const val EXTRACT_PROGRESS_INTERVAL = 250

        internal fun readLimitedUtf8(input: InputStream, maxBytes: Int = MAX_TEXT_RESPONSE_BYTES): String {
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(4096)
            var total = 0
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                total += read
                if (total > maxBytes) {
                    throw BundleFallbackException("HTTP text response exceeded maximum allowed size ($maxBytes bytes)")
                }
                out.write(buffer, 0, read)
            }
            return out.toString(Charsets.UTF_8.name())
        }

        private val SHA256_REGEX = Regex("^[0-9a-fA-F]{64}$")
        private val manifestJson = Json { ignoreUnknownKeys = true }

        internal fun parseAndValidateManifest(rawJson: String): RuntimeBundleManifest {
            val manifest = manifestJson.decodeFromString(RuntimeBundleManifest.serializer(), rawJson)
            if (manifest.formatVersion < 1) {
                throw IOException("Unsupported manifest formatVersion: ${manifest.formatVersion}")
            }
            if (manifest.alpineVersion.isBlank()) {
                throw IOException("Manifest alpineVersion is blank")
            }
            if (manifest.n8nVersion.isBlank()) {
                throw IOException("Manifest n8nVersion is blank")
            }
            if (manifest.arch != EXPECTED_ARCH) {
                throw IOException("Unsupported bundle architecture '${manifest.arch}' (expected '$EXPECTED_ARCH')")
            }
            val name = manifest.archiveName.trim()
            if (name.isEmpty() || name.contains('/') || name.contains('\\') ||
                name.contains("..") || name.contains('\u0000') || !name.endsWith(".tar.gz")
            ) {
                throw IOException("Invalid bundle archiveName: '${manifest.archiveName}'")
            }
            if (manifest.archiveSizeBytes <= 0L) {
                throw IOException("Invalid bundle archiveSizeBytes: ${manifest.archiveSizeBytes}")
            }
            if (!manifest.sha256.matches(SHA256_REGEX)) {
                throw IOException("Invalid bundle SHA-256 checksum: '${manifest.sha256}'")
            }
            return manifest.copy(
                archiveName = name,
                sha256 = manifest.sha256.lowercase(),
            )
        }

        internal fun resolvePinnedSha256(
            normalizedBaseUrl: String,
            overrideSha256: String? = null,
        ): String? {
            val cleanedOverride = overrideSha256?.trim()?.lowercase()
            if (!cleanedOverride.isNullOrEmpty()) {
                return cleanedOverride
            }
            val withSlash = if (normalizedBaseUrl.endsWith('/')) normalizedBaseUrl else "$normalizedBaseUrl/"
            return if (withSlash.equals(DEFAULT_RELEASE_BASE_URL, ignoreCase = true)) {
                DEFAULT_BUNDLE_SHA256
            } else {
                null
            }
        }

        internal fun verifyManifestAgainstPin(
            manifest: RuntimeBundleManifest,
            pinnedSha256: String?,
        ) {
            if (pinnedSha256 == null) return
            if (!pinnedSha256.matches(SHA256_REGEX)) {
                throw BundleFallbackException("Invalid pinned runtime bundle SHA-256")
            }
            if (!manifest.sha256.equals(pinnedSha256, ignoreCase = true)) {
                throw BundleFallbackException(
                    "Runtime bundle manifest SHA-256 (${manifest.sha256}) does not match pinned digest ($pinnedSha256)"
                )
            }
        }

        internal fun hasSufficientFreeSpace(
            availableBytes: Long,
            requiredBytes: Long = MIN_REQUIRED_FREE_BYTES,
        ): Boolean = availableBytes >= requiredBytes

        internal fun isRedirectStatus(statusCode: Int): Boolean {
            return statusCode == 301 || statusCode == 302 || statusCode == 303 ||
                statusCode == 307 || statusCode == 308
        }

        internal fun resolveRedirectUrl(
            currentUrl: String,
            location: String,
            requireHttps: Boolean = true,
        ): String {
            val resolved = URL(URL(currentUrl), location.trim())
            if (requireHttps && !resolved.protocol.equals("https", ignoreCase = true)) {
                throw IOException("Refusing non-HTTPS redirect target: $resolved")
            }
            return resolved.toString()
        }

        internal fun isAlreadyInstalledWithN8n(rootfsDir: File): Boolean {
            val hasRootfs = File(rootfsDir, ROOTFS_MARKER_NAME).isFile
            val hasN8n = File(rootfsDir, N8N_MARKER_REL_PATH).isFile ||
                File(rootfsDir, N8N_BIN_REL_PATH).exists()
            return hasRootfs && hasN8n
        }

        /**
         * Atomically promotes [stagingDir] to [liveDir] on the same filesystem.
         * Returns `false` if an existing complete installation was preserved.
         * Rolls back [backupDir] to [liveDir] if replacing an incomplete directory fails.
         */
        internal fun promoteStagingRootfs(
            stagingDir: File,
            liveDir: File,
            backupDir: File,
            forceReinstall: Boolean = false,
            preserveIfInstalled: (File) -> Boolean = ::isAlreadyInstalledWithN8n,
        ): Boolean {
            if (!forceReinstall && preserveIfInstalled(liveDir)) {
                if (stagingDir.exists()) {
                    stagingDir.deleteRecursively()
                }
                return false
            }

            if (!stagingDir.exists() || !stagingDir.isDirectory) {
                throw IOException("Staging directory missing: ${stagingDir.absolutePath}")
            }

            liveDir.parentFile?.mkdirs()

            if (liveDir.exists()) {
                if (backupDir.exists()) {
                    backupDir.deleteRecursively()
                }
                if (!liveDir.renameTo(backupDir)) {
                    throw IOException("Could not move existing incomplete rootfs out of the way")
                }
                if (!stagingDir.renameTo(liveDir)) {
                    // Roll back immediately so the previous directory is never lost.
                    backupDir.renameTo(liveDir)
                    throw IOException("Failed to promote staged runtime into ${liveDir.absolutePath}")
                }
                backupDir.deleteRecursively()
            } else {
                if (!stagingDir.renameTo(liveDir)) {
                    throw IOException("Failed to promote staged runtime into ${liveDir.absolutePath}")
                }
            }
            return true
        }
    }
}
