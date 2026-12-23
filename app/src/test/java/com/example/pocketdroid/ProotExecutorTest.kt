package com.example.pocketdroid

import com.example.pocketdroid.runtime.ProotExecutor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProotExecutorTest {

    @Test
    fun buildCommandIncludesRequiredFlagsMountsAndExtraEnv() {
        val cmd = ProotExecutor.buildCommand(
            prootPath = "/data/app/lib/arm64/libproot.so",
            rootfsPath = "/data/user/0/com.example.pocketdroid/files/alpine-rootfs",
            shellCommand = "uname -a",
            workDir = "/root",
            extraEnv = mapOf("FOO" to "bar"),
        )

        assertEquals("/data/app/lib/arm64/libproot.so", cmd.first())
        assertTrue(cmd.contains("--link2symlink"))
        assertTrue(cmd.contains("-0"))
        assertTrue(cmd.contains("/data/user/0/com.example.pocketdroid/files/alpine-rootfs/tmp:/dev/shm"))
        assertTrue(cmd.contains("FOO=bar"))
        assertEquals(listOf("/bin/sh", "-c", "uname -a"), cmd.takeLast(3))
    }

    @Test
    fun buildEnvironmentSetsProotVariables() {
        val env = ProotExecutor.buildEnvironment(
            nativeLibDir = "/native/lib",
            prootTmpDir = "/files/proot-tmp",
            prootLoaderPath = "/native/lib/libproot-loader.so",
        )

        assertEquals("/native/lib", env["LD_LIBRARY_PATH"])
        assertEquals("/files/proot-tmp", env["PROOT_TMP_DIR"])
        assertEquals("/native/lib/libproot-loader.so", env["PROOT_LOADER"])
    }
}
