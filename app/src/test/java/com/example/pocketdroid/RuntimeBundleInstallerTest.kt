package com.example.pocketdroid

import com.example.pocketdroid.runtime.RuntimeBundleInstaller
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class RuntimeBundleInstallerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun parseAndValidateManifestAcceptsValidPayloadAndNormalizesHash() {
        val upperSha = "A1".repeat(32)
        val raw = """
            {
              "formatVersion": 1,
              "alpineVersion": "3.23.8",
              "nodeVersion": "v24.24.0",
              "n8nVersion": "2.50.16",
              "arch": "arm64-v8a",
              "archiveName": "pocketdroid-runtime-alpine-3.23.8-n8n-2.50.16-arm64.tar.gz",
              "archiveSizeBytes": 204800000,
              "sha256": "$upperSha",
              "createdAtIso": "2026-12-25T06:00:00Z",
              "extraFutureField": true
            }
        """.trimIndent()

        val manifest = RuntimeBundleInstaller.parseAndValidateManifest(raw)
        assertEquals(1, manifest.formatVersion)
        assertEquals("3.23.8", manifest.alpineVersion)
        assertEquals("v24.24.0", manifest.nodeVersion)
        assertEquals("2.50.16", manifest.n8nVersion)
        assertEquals("arm64-v8a", manifest.arch)
        assertEquals("pocketdroid-runtime-alpine-3.23.8-n8n-2.50.16-arm64.tar.gz", manifest.archiveName)
        assertEquals(204_800_000L, manifest.archiveSizeBytes)
        assertEquals(upperSha.lowercase(), manifest.sha256)
    }

    @Test
    fun parseAndValidateManifestRejectsMalformedHashArchAndPathTraversal() {
        val validSha = "b".repeat(64)

        assertTrue(runCatching { RuntimeBundleInstaller.parseAndValidateManifest("{not-json") }.isFailure)

        val badSha = """
            {"formatVersion":1,"alpineVersion":"3.23.8","n8nVersion":"2.50.16","arch":"arm64-v8a","archiveName":"rt.tar.gz","archiveSizeBytes":100,"sha256":"short"}
        """.trimIndent()
        assertTrue(runCatching { RuntimeBundleInstaller.parseAndValidateManifest(badSha) }.isFailure)

        val badArch = """
            {"formatVersion":1,"alpineVersion":"3.23.8","n8nVersion":"2.50.16","arch":"x86_64","archiveName":"rt.tar.gz","archiveSizeBytes":100,"sha256":"$validSha"}
        """.trimIndent()
        assertTrue(runCatching { RuntimeBundleInstaller.parseAndValidateManifest(badArch) }.isFailure)

        val traversalName = """
            {"formatVersion":1,"alpineVersion":"3.23.8","n8nVersion":"2.50.16","arch":"arm64-v8a","archiveName":"../evil.tar.gz","archiveSizeBytes":100,"sha256":"$validSha"}
        """.trimIndent()
        assertTrue(runCatching { RuntimeBundleInstaller.parseAndValidateManifest(traversalName) }.isFailure)

        val zeroSize = """
            {"formatVersion":1,"alpineVersion":"3.23.8","n8nVersion":"2.50.16","arch":"arm64-v8a","archiveName":"rt.tar.gz","archiveSizeBytes":0,"sha256":"$validSha"}
        """.trimIndent()
        assertTrue(runCatching { RuntimeBundleInstaller.parseAndValidateManifest(zeroSize) }.isFailure)
    }

    @Test
    fun hasSufficientFreeSpaceEnforcesMinimumThreshold() {
        val min = RuntimeBundleInstaller.MIN_REQUIRED_FREE_BYTES
        assertEquals(2_500L * 1024L * 1024L, min)
        assertFalse(RuntimeBundleInstaller.hasSufficientFreeSpace(min - 1L))
        assertTrue(RuntimeBundleInstaller.hasSufficientFreeSpace(min))
        assertTrue(RuntimeBundleInstaller.hasSufficientFreeSpace(min + 1024L))
    }

    @Test
    fun redirectHelpersHandleStandardCodesRelativePathsAndRejectHttpDowngrade() {
        listOf(301, 302, 303, 307, 308).forEach { code ->
            assertTrue("Expected $code to be treated as redirect", RuntimeBundleInstaller.isRedirectStatus(code))
        }
        listOf(200, 206, 400, 404, 500).forEach { code ->
            assertFalse("Expected $code not to be treated as redirect", RuntimeBundleInstaller.isRedirectStatus(code))
        }

        val resolvedAbs = RuntimeBundleInstaller.resolveRedirectUrl(
            currentUrl = "https://github.com/org/repo/releases/download/tag/file.tar.gz",
            location = "https://release-assets.githubusercontent.com/abc/file.tar.gz?sig=1",
        )
        assertEquals("https://release-assets.githubusercontent.com/abc/file.tar.gz?sig=1", resolvedAbs)

        val resolvedRel = RuntimeBundleInstaller.resolveRedirectUrl(
            currentUrl = "https://github.com/org/repo/releases/download/tag/manifest.json",
            location = "other/manifest.json",
        )
        assertEquals("https://github.com/org/repo/releases/download/tag/other/manifest.json", resolvedRel)

        val downgrade = runCatching {
            RuntimeBundleInstaller.resolveRedirectUrl(
                currentUrl = "https://github.com/a",
                location = "http://insecure.example.com/file.tar.gz",
            )
        }
        assertTrue(downgrade.isFailure)
        assertTrue(downgrade.exceptionOrNull() is IOException)
    }

    @Test
    fun promoteStagingRootfsPromotesReplacesIncompleteAndPreservesInstalled() {
        val base = tempFolder.newFolder("files")
        val liveDir = File(base, "alpine-rootfs")
        val stagingDir = File(base, "alpine-rootfs-staging")
        val backupDir = File(base, "alpine-rootfs-prev-bak")

        // 1. Fresh install: staging promoted directly to liveDir.
        stagingDir.mkdirs()
        File(stagingDir, ".pocketdroid_rootfs").writeText("3.23.8")
        File(stagingDir, "root/.n8n").mkdirs()
        File(stagingDir, "root/.n8n/.pocketdroid_installed").writeText("installed")

        val freshPromoted = RuntimeBundleInstaller.promoteStagingRootfs(
            stagingDir = stagingDir,
            liveDir = liveDir,
            backupDir = backupDir,
            forceReinstall = false,
        )
        assertTrue(freshPromoted)
        assertTrue(liveDir.isDirectory)
        assertFalse(stagingDir.exists())
        assertTrue(RuntimeBundleInstaller.isAlreadyInstalledWithN8n(liveDir))

        // 2. Existing complete install: preserved untouched when forceReinstall = false.
        val sentinel = File(liveDir, "root/.n8n/user-keep.txt").apply { writeText("keep") }
        stagingDir.mkdirs()
        File(stagingDir, "should-not-replace.txt").writeText("new")

        val preservedPromoted = RuntimeBundleInstaller.promoteStagingRootfs(
            stagingDir = stagingDir,
            liveDir = liveDir,
            backupDir = backupDir,
            forceReinstall = false,
        )
        assertFalse(preservedPromoted)
        assertTrue(sentinel.isFile)
        assertEquals("keep", sentinel.readText())
        assertFalse(File(liveDir, "should-not-replace.txt").exists())
        assertFalse(stagingDir.exists())

        // 3. Incomplete existing directory: replaced cleanly and backup removed.
        File(liveDir, "root/.n8n/.pocketdroid_installed").delete()
        stagingDir.mkdirs()
        File(stagingDir, ".pocketdroid_rootfs").writeText("3.23.8")
        File(stagingDir, "root/.n8n").mkdirs()
        File(stagingDir, "root/.n8n/.pocketdroid_installed").writeText("installed")
        File(stagingDir, "fresh-marker.txt").writeText("ok")

        val replaced = RuntimeBundleInstaller.promoteStagingRootfs(
            stagingDir = stagingDir,
            liveDir = liveDir,
            backupDir = backupDir,
            forceReinstall = false,
        )
        assertTrue(replaced)
        assertTrue(File(liveDir, "fresh-marker.txt").isFile)
        assertFalse(backupDir.exists())
        assertFalse(stagingDir.exists())

        // 4. Missing staging dir fails without touching liveDir.
        val missingFailure = runCatching {
            RuntimeBundleInstaller.promoteStagingRootfs(
                stagingDir = stagingDir,
                liveDir = liveDir,
                backupDir = backupDir,
                forceReinstall = true,
            )
        }
        assertTrue(missingFailure.isFailure)
        assertTrue(File(liveDir, "fresh-marker.txt").isFile)
    }

    @Test
    fun defaultUrlsMatchExpectedPrereleaseTagAndConstants() {
        assertEquals("runtime-alpine-3.23.8-n8n-2.50.16", RuntimeBundleInstaller.DEFAULT_TAG)
        assertEquals(
            "https://github.com/rithubaran1995-eng/PocketDroid/releases/download/runtime-alpine-3.23.8-n8n-2.50.16/bundle-manifest.json",
            RuntimeBundleInstaller.DEFAULT_MANIFEST_URL,
        )
        assertEquals(
            "673d64472cc95129bacbfc897db1dc564743fe9a689a543d6508b0ee893e172b",
            RuntimeBundleInstaller.DEFAULT_BUNDLE_SHA256,
        )
    }

    @Test
    fun pinnedSha256EnforcementRejectsTamperedRemoteManifest() {
        val validManifest = RuntimeBundleInstaller.parseAndValidateManifest(
            """
            {
              "formatVersion": 1,
              "alpineVersion": "3.23.8",
              "nodeVersion": "v24.24.0",
              "n8nVersion": "2.50.16",
              "arch": "arm64-v8a",
              "archiveName": "pocketdroid-runtime-alpine-3.23.8-n8n-2.50.16-arm64.tar.gz",
              "archiveSizeBytes": 304762679,
              "sha256": "${RuntimeBundleInstaller.DEFAULT_BUNDLE_SHA256}"
            }
            """.trimIndent()
        )
        val pinnedDefault = RuntimeBundleInstaller.resolvePinnedSha256(
            normalizedBaseUrl = RuntimeBundleInstaller.DEFAULT_RELEASE_BASE_URL,
        )
        assertEquals(RuntimeBundleInstaller.DEFAULT_BUNDLE_SHA256, pinnedDefault)
        RuntimeBundleInstaller.verifyManifestAgainstPin(validManifest, pinnedDefault)

        // Tampered manifest with a different SHA-256 is rejected before archive download.
        val tamperedManifest = validManifest.copy(sha256 = "f".repeat(64))
        val err = runCatching {
            RuntimeBundleInstaller.verifyManifestAgainstPin(tamperedManifest, pinnedDefault)
        }.exceptionOrNull()
        assertTrue(err is com.example.pocketdroid.runtime.BundleFallbackException)
        assertTrue(err?.message?.contains("does not match pinned digest") == true)

        // Custom URL uses override when provided and returns null when unpinned.
        assertEquals(
            "a".repeat(64),
            RuntimeBundleInstaller.resolvePinnedSha256("https://example.com/custom/", "A".repeat(64)),
        )
        assertEquals(
            null,
            RuntimeBundleInstaller.resolvePinnedSha256("https://example.com/custom/"),
        )
    }
}
