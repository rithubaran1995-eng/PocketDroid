package com.example.pocketdroid.runtime

import android.system.Os
import java.io.File
import java.nio.file.Files

object XdgLayout {

    const val WORKFLOWS_GUEST_DIR = "/Workflows"
    const val LOGS_GUEST_DIR = "/Logs"
    const val CONFIGS_GUEST_DIR = "/Configs"

    const val POCKETDROID_GUEST_DIR = "/pocketdroid"
    const val XDG_DATA_HOME = "/pocketdroid/data"
    const val XDG_CONFIG_HOME = "/pocketdroid/config"
    const val XDG_STATE_HOME = "/pocketdroid/state"
    const val XDG_CACHE_HOME = "/pocketdroid/cache"

    const val N8N_DATA_GUEST_DIR = "$XDG_DATA_HOME/n8n"
    const val N8N_BINARY_DATA_GUEST_DIR = "$N8N_DATA_GUEST_DIR/binaryData"
    const val N8N_V8_CACHE_GUEST_DIR = "$XDG_CACHE_HOME/v8-compile-cache"
    const val NPM_CACHE_GUEST_DIR = "$XDG_CACHE_HOME/npm"
    const val PIP_CACHE_GUEST_DIR = "$XDG_CACHE_HOME/pip"
    const val TAILSCALE_DATA_GUEST_DIR = "$XDG_DATA_HOME/tailscale"
    const val CLOUDFLARED_CONFIG_GUEST_DIR = "$XDG_CONFIG_HOME/cloudflared"
    const val SEARXNG_CONFIG_GUEST_DIR = "$XDG_CONFIG_HOME/searxng"
    const val SSH_CONFIG_GUEST_DIR = "$XDG_CONFIG_HOME/ssh"

    data class LegacyMapping(
        val legacyGuestPath: String,
        val targetGuestPath: String,
        val relativeSymlinkTarget: String,
    )

    /**
     * Relative symlink targets ensure symlinks resolve identically both inside PRoot and
     * via `File.canonicalFile` on the Android host without escaping `rootfsDir`.
     */
    val LEGACY_MAPPINGS: List<LegacyMapping> = listOf(
        LegacyMapping("/root/.n8n", N8N_DATA_GUEST_DIR, "../pocketdroid/data/n8n"),
        LegacyMapping("/root/.n8n-files", WORKFLOWS_GUEST_DIR, "../Workflows"),
        LegacyMapping("/root/.tailscale", TAILSCALE_DATA_GUEST_DIR, "../pocketdroid/data/tailscale"),
        LegacyMapping("/root/.cloudflared", CLOUDFLARED_CONFIG_GUEST_DIR, "../pocketdroid/config/cloudflared"),
        LegacyMapping("/root/.searxng", SEARXNG_CONFIG_GUEST_DIR, "../pocketdroid/config/searxng"),
        LegacyMapping("/root/.ssh", SSH_CONFIG_GUEST_DIR, "../pocketdroid/config/ssh"),
        LegacyMapping("/root/.cache", XDG_CACHE_HOME, "../pocketdroid/cache"),
    )

    private val BASE_GUEST_DIRS: List<String> = listOf(
        WORKFLOWS_GUEST_DIR,
        LOGS_GUEST_DIR,
        CONFIGS_GUEST_DIR,
        XDG_DATA_HOME,
        XDG_CONFIG_HOME,
        XDG_STATE_HOME,
        XDG_CACHE_HOME,
        N8N_DATA_GUEST_DIR,
        N8N_BINARY_DATA_GUEST_DIR,
        N8N_V8_CACHE_GUEST_DIR,
        NPM_CACHE_GUEST_DIR,
        PIP_CACHE_GUEST_DIR,
        TAILSCALE_DATA_GUEST_DIR,
        CLOUDFLARED_CONFIG_GUEST_DIR,
        SEARXNG_CONFIG_GUEST_DIR,
        SSH_CONFIG_GUEST_DIR,
    )

    data class MigrationReport(
        val migrated: List<String> = emptyList(),
        val linked: List<String> = emptyList(),
        val skippedAlreadyLinked: List<String> = emptyList(),
        val warnings: List<String> = emptyList(),
    )

    fun buildProotXdgEnv(): Map<String, String> = mapOf(
        "XDG_DATA_HOME" to XDG_DATA_HOME,
        "XDG_CONFIG_HOME" to XDG_CONFIG_HOME,
        "XDG_STATE_HOME" to XDG_STATE_HOME,
        "XDG_CACHE_HOME" to XDG_CACHE_HOME,
        "npm_config_cache" to NPM_CACHE_GUEST_DIR,
        "PIP_CACHE_DIR" to PIP_CACHE_GUEST_DIR,
    )

    fun guestToHost(rootfsDir: File, guestPath: String): File {
        val rel = guestPath.trim().removePrefix("/")
        return File(rootfsDir, rel)
    }

    fun ensureDirs(rootfsDir: File) {
        if (!rootfsDir.isDirectory) return
        File(rootfsDir, "root").mkdirs()
        for (guestDir in BASE_GUEST_DIRS) {
            val hostDir = guestToHost(rootfsDir, guestDir)
            if (!Files.isSymbolicLink(hostDir.toPath())) {
                hostDir.mkdirs()
            }
        }
    }

    /**
     * Idempotently ensures the XDG + top-level workspace directories exist and migrates
     * legacy `/root/.*` directories into them with relative backward-compatible symlinks.
     *
     * Never merges or overwrites non-empty conflicting directories, and never follows
     * escaping or cyclic symlinks.
     */
    fun ensureAndMigrate(
        rootfsDir: File,
        createSymlink: (linkFile: File, relativeTarget: String) -> Boolean = ::createRelativeSymlink,
    ): MigrationReport {
        if (!rootfsDir.isDirectory) return MigrationReport()
        val rootCanonical = rootfsDir.canonicalFile
        val rootPrefix = if (rootCanonical.path.endsWith(File.separator)) {
            rootCanonical.path
        } else {
            "${rootCanonical.path}${File.separator}"
        }

        File(rootfsDir, "root").mkdirs()

        val migrated = mutableListOf<String>()
        val linked = mutableListOf<String>()
        val skipped = mutableListOf<String>()
        val warnings = mutableListOf<String>()

        for (mapping in LEGACY_MAPPINGS) {
            val legacyHost = guestToHost(rootfsDir, mapping.legacyGuestPath)
            val targetHost = guestToHost(rootfsDir, mapping.targetGuestPath)

            // Guard against symlink cycles or escapes on existing legacy entry.
            if (Files.isSymbolicLink(legacyHost.toPath())) {
                val safeTarget = runCatching {
                    val resolved = legacyHost.canonicalFile.path
                    resolved == rootCanonical.path || resolved.startsWith(rootPrefix)
                }.getOrDefault(false)
                if (safeTarget) {
                    skipped.add(mapping.legacyGuestPath)
                } else {
                    warnings.add("Existing symlink ${mapping.legacyGuestPath} escapes rootfs or is cyclic; leaving untouched.")
                }
                continue
            }

            if (!legacyHost.exists()) {
                targetHost.mkdirs()
                if (createSymlink(legacyHost, mapping.relativeSymlinkTarget)) {
                    linked.add(mapping.legacyGuestPath)
                } else {
                    warnings.add("Unable to create compatibility symlink ${mapping.legacyGuestPath} -> ${mapping.relativeSymlinkTarget}")
                }
                continue
            }

            if (!legacyHost.isDirectory) {
                warnings.add("Legacy path ${mapping.legacyGuestPath} is not a directory; leaving untouched.")
                continue
            }

            // Treat a directory containing only empty placeholder subdirs (e.g., from ensureDirs) as empty.
            if (targetHost.exists() && hasAnyFileOrSymlink(targetHost)) {
                warnings.add("Both ${mapping.legacyGuestPath} and ${mapping.targetGuestPath} contain files; skipping automatic move to protect data.")
                continue
            }

            if (targetHost.exists() && !deleteEmptyTree(targetHost)) {
                warnings.add("Failed to clear empty placeholder ${mapping.targetGuestPath}; skipping move for ${mapping.legacyGuestPath}.")
                continue
            }
            targetHost.parentFile?.mkdirs()

            if (!legacyHost.renameTo(targetHost)) {
                targetHost.mkdirs()
                warnings.add("Failed to move ${mapping.legacyGuestPath} to ${mapping.targetGuestPath}; keeping legacy path in place.")
                continue
            }

            if (createSymlink(legacyHost, mapping.relativeSymlinkTarget)) {
                migrated.add(mapping.legacyGuestPath)
                linked.add(mapping.legacyGuestPath)
            } else {
                // Roll back cleanly if compatibility symlink creation fails so legacy callers never break.
                val rolledBack = targetHost.renameTo(legacyHost)
                warnings.add(
                    if (rolledBack) {
                        "Symlink creation failed for ${mapping.legacyGuestPath}; rolled back move cleanly."
                    } else {
                        migrated.add(mapping.legacyGuestPath)
                        "Symlink creation failed for ${mapping.legacyGuestPath} and rollback failed; data is at ${mapping.targetGuestPath}."
                    },
                )
            }
        }

        // Now ensure all canonical workspace and leaf cache/data subdirectories exist.
        ensureDirs(rootfsDir)

        return MigrationReport(
            migrated = migrated,
            linked = linked,
            skippedAlreadyLinked = skipped,
            warnings = warnings,
        )
    }

    /**
     * Resolves the canonical XDG host directory when present and non-empty (containing at least
     * one real file or symlink), otherwise falls back to the legacy `/root/.*` directory so
     * existing installs continue working even before migration completes.
     */
    fun resolveExistingDir(
        rootfsDir: File,
        xdgGuestPath: String,
        legacyGuestPath: String,
    ): File {
        val xdg = guestToHost(rootfsDir, xdgGuestPath)
        val legacy = guestToHost(rootfsDir, legacyGuestPath)
        return when {
            xdg.isDirectory && hasAnyFileOrSymlink(xdg) -> xdg
            legacy.isDirectory -> legacy
            else -> xdg
        }
    }

    internal fun hasAnyFileOrSymlink(dir: File): Boolean {
        if (!dir.exists()) return false
        if (Files.isSymbolicLink(dir.toPath()) || !dir.isDirectory) return true
        val children = dir.listFiles() ?: return true
        for (child in children) {
            if (Files.isSymbolicLink(child.toPath()) || !child.isDirectory) return true
            if (hasAnyFileOrSymlink(child)) return true
        }
        return false
    }

    private fun deleteEmptyTree(dir: File): Boolean {
        if (!dir.exists()) return true
        if (Files.isSymbolicLink(dir.toPath()) || !dir.isDirectory) return false
        val children = dir.listFiles() ?: return false
        for (child in children) {
            if (!deleteEmptyTree(child)) return false
        }
        return dir.delete()
    }

    fun isSymlinkTargetSafe(rootfsDir: File, linkFile: File): Boolean {
        return runCatching {
            val rootCanonical = rootfsDir.canonicalFile
            val rootPrefix = if (rootCanonical.path.endsWith(File.separator)) {
                rootCanonical.path
            } else {
                "${rootCanonical.path}${File.separator}"
            }
            val resolved = linkFile.canonicalFile.path
            resolved == rootCanonical.path || resolved.startsWith(rootPrefix)
        }.getOrDefault(false)
    }

    private fun createRelativeSymlink(linkFile: File, relativeTarget: String): Boolean {
        linkFile.parentFile?.mkdirs()
        return try {
            Os.symlink(relativeTarget, linkFile.absolutePath)
            true
        } catch (_: Throwable) {
            runCatching {
                Files.createSymbolicLink(linkFile.toPath(), File(relativeTarget).toPath())
                true
            }.getOrDefault(false)
        }
    }
}
