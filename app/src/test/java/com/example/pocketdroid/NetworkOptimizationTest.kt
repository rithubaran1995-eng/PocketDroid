package com.example.pocketdroid

import com.example.pocketdroid.runtime.AlpineDnsSync
import com.example.pocketdroid.runtime.FastDownloader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress

class NetworkOptimizationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun alpineDnsSyncFiltersIpv4DeduplicatesAndCapsAtThreeNameservers() {
        val rawAddresses = listOf(
            InetAddress.getByName("2001:4860:4860::8888"), // IPv6 -> skip
            InetAddress.getByName("127.0.0.1"),            // loopback -> skip
            InetAddress.getByName("169.254.1.1"),          // link-local -> skip
            InetAddress.getByName("192.168.1.1"),          // keep #1
            InetAddress.getByName("192.168.1.1"),          // duplicate -> skip
            InetAddress.getByName("8.8.8.8"),              // keep #2 (also in fallbacks -> dedupe)
            InetAddress.getByName("9.9.9.9"),              // exceeds max 2 device DNS -> skip
        )

        val filtered = AlpineDnsSync.filterUsableIpv4Dns(rawAddresses)
        assertEquals(listOf("192.168.1.1", "8.8.8.8", "9.9.9.9"), filtered)

        val resolv = AlpineDnsSync.buildResolvConf(filtered)
        assertEquals(
            "options timeout:2 attempts:2\nnameserver 192.168.1.1\nnameserver 8.8.8.8\nnameserver 1.1.1.1\n",
            resolv,
        )
        assertEquals(3, resolv.lines().count { it.startsWith("nameserver ") })

        // Empty device DNS falls back cleanly to 8.8.8.8 and 1.1.1.1.
        val fallback = AlpineDnsSync.buildResolvConf(emptyList())
        assertEquals(
            "options timeout:2 attempts:2\nnameserver 8.8.8.8\nnameserver 1.1.1.1\n",
            fallback,
        )

        // Write-only-when-changed behavior
        val resolvFile = File(tempFolder.newFolder("etc"), "resolv.conf")
        assertTrue(AlpineDnsSync.writeIfChanged(resolvFile, fallback))
        assertFalse(AlpineDnsSync.writeIfChanged(resolvFile, fallback))
        assertTrue(AlpineDnsSync.writeIfChanged(resolvFile, resolv))
    }

    @Test
    fun fastDownloaderRangeMathAndFallbackDecisionAreExact() {
        assertFalse(FastDownloader.shouldUseParallelDownload(acceptRanges = false, contentLengthBytes = 100_000_000L))
        assertFalse(FastDownloader.shouldUseParallelDownload(acceptRanges = true, contentLengthBytes = 4L * 1024L * 1024L - 1L))
        assertTrue(FastDownloader.shouldUseParallelDownload(acceptRanges = true, contentLengthBytes = 4L * 1024L * 1024L))

        val ranges = FastDownloader.calculateChunkRanges(totalBytes = 10L, parallelism = 4)
        assertEquals(4, ranges.size)
        assertEquals(0L, ranges.first().start)
        assertEquals(9L, ranges.last().endInclusive)
        // Verify zero gaps, zero overlaps, exact sum
        var expectedStart = 0L
        var sum = 0L
        for (r in ranges) {
            assertEquals(expectedStart, r.start)
            assertTrue(r.length > 0L)
            expectedStart = r.endInclusive + 1L
            sum += r.length
        }
        assertEquals(10L, sum)

        // Tiny file produces fewer chunks than requested parallelism
        val tiny = FastDownloader.calculateChunkRanges(totalBytes = 2L, parallelism = 4)
        assertEquals(2, tiny.size)
        assertEquals(0L..0L, tiny[0].start..tiny[0].endInclusive)
        assertEquals(1L..1L, tiny[1].start..tiny[1].endInclusive)
    }

    @Test
    fun alpineDnsSyncEnsuresLocalhostHostsEntriesWhilePreservingCustomLines() {
        assertEquals(AlpineDnsSync.DEFAULT_HOSTS_CONTENT, AlpineDnsSync.ensureLocalhostEntries(null))
        assertEquals(AlpineDnsSync.DEFAULT_HOSTS_CONTENT, AlpineDnsSync.ensureLocalhostEntries("   "))

        val customComplete = "127.0.0.1 localhost\n::1 localhost\n10.0.0.5 mynas.local\n"
        assertEquals(customComplete, AlpineDnsSync.ensureLocalhostEntries(customComplete))

        val partial = "10.0.0.5 mynas.local\n127.0.0.1 localhost"
        val updated = AlpineDnsSync.ensureLocalhostEntries(partial)
        assertTrue(updated.contains("10.0.0.5 mynas.local"))
        assertTrue(updated.contains("127.0.0.1 localhost"))
        assertTrue(updated.contains("::1 localhost"))

        val rootfsDir = tempFolder.newFolder("rootfs-hosts")
        assertTrue(AlpineDnsSync.syncHosts(rootfsDir))
        assertFalse(AlpineDnsSync.syncHosts(rootfsDir))
        assertEquals(AlpineDnsSync.DEFAULT_HOSTS_CONTENT, File(rootfsDir, "etc/hosts").readText(Charsets.UTF_8))
    }
}
