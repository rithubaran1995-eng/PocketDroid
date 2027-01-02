package com.example.pocketdroid

import com.example.pocketdroid.data.InstallQueueEngine
import com.example.pocketdroid.data.ModuleInfo
import com.example.pocketdroid.data.ModulesRepository
import com.example.pocketdroid.ui.components.BadgeTone
import com.example.pocketdroid.ui.model.EverydayPresentation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

class InstallQueueTest {

    @Test
    fun fifoSerializationRunsStrictlyOneAtATimeInEnqueueOrder() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val activeCount = AtomicInteger(0)
            val maxConcurrent = AtomicInteger(0)
            val startedOrder = Collections.synchronizedList(mutableListOf<String>())
            val doneSignal = CompletableDeferred<Unit>()

            val engine = InstallQueueEngine(
                scope = scope,
                isInstalled = { false },
                executeInstall = { id ->
                    val current = activeCount.incrementAndGet()
                    maxConcurrent.accumulateAndGet(current, ::maxOf)
                    startedOrder.add(id)
                    delay(40)
                    activeCount.decrementAndGet()
                    if (startedOrder.size == 3) {
                        doneSignal.complete(Unit)
                    }
                    Result.success(Unit)
                },
            )

            assertTrue(engine.enqueue("searxng"))
            assertTrue(engine.enqueue("ssh_tunnel"))
            assertTrue(engine.enqueue("cloudflared"))

            withTimeout(5_000) { doneSignal.await() }
            withTimeout(5_000) { engine.activeInstallModuleId.first { it == null } }

            assertEquals(listOf("searxng", "ssh_tunnel", "cloudflared"), startedOrder)
            assertEquals(1, maxConcurrent.get())
            assertTrue(engine.queuedModuleIds.value.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun duplicateGuardIgnoresActiveQueuedAndInstalledModules() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val gate = CompletableDeferred<Unit>()
            val started = CompletableDeferred<Unit>()
            val runCount = AtomicInteger(0)
            val installedSet = mutableSetOf("already_done")

            val engine = InstallQueueEngine(
                scope = scope,
                isInstalled = { it in installedSet },
                executeInstall = { id ->
                    runCount.incrementAndGet()
                    started.complete(Unit)
                    gate.await()
                    installedSet.add(id)
                    Result.success(Unit)
                },
            )

            assertFalse(engine.enqueue("already_done"))
            assertTrue(engine.enqueue("searxng"))
            withTimeout(5_000) { started.await() }

            // Duplicate while active
            assertFalse(engine.enqueue("searxng"))
            assertTrue(engine.enqueue("tailscale"))
            // Duplicate while queued
            assertFalse(engine.enqueue("tailscale"))
            assertEquals(listOf("tailscale"), engine.queuedModuleIds.value)

            gate.complete(Unit)
            withTimeout(5_000) {
                engine.activeInstallModuleId.first { it == null && engine.queuedModuleIds.value.isEmpty() }
            }
            // Wait until second install actually runs
            withTimeout(5_000) {
                while (runCount.get() < 2) delay(10)
            }
            assertEquals(2, runCount.get())
            assertFalse(engine.enqueue("searxng"))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun cancellationSkipsQueuedModuleAndDoesNotStopActiveModule() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val firstStarted = CompletableDeferred<Unit>()
            val releaseFirst = CompletableDeferred<Unit>()
            val executed = Collections.synchronizedList(mutableListOf<String>())
            val allDone = CompletableDeferred<Unit>()

            val engine = InstallQueueEngine(
                scope = scope,
                isInstalled = { false },
                executeInstall = { id ->
                    executed.add(id)
                    if (id == "first") {
                        firstStarted.complete(Unit)
                        releaseFirst.await()
                    } else if (id == "third") {
                        allDone.complete(Unit)
                    }
                    Result.success(Unit)
                },
            )

            assertTrue(engine.enqueue("first"))
            withTimeout(5_000) { firstStarted.await() }
            assertTrue(engine.enqueue("second"))
            assertTrue(engine.enqueue("third"))

            assertFalse(engine.cancelQueued("first"))
            assertTrue(engine.cancelQueued("second"))
            assertEquals(listOf("third"), engine.queuedModuleIds.value)

            releaseFirst.complete(Unit)
            withTimeout(5_000) { allDone.await() }
            withTimeout(5_000) { engine.activeInstallModuleId.first { it == null } }

            assertEquals(listOf("first", "third"), executed)
            assertTrue(engine.queuedModuleIds.value.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun errorIsolationAdvancesQueueWhenEarlierModuleFailsOrThrows() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val executed = Collections.synchronizedList(mutableListOf<String>())
            val results = Collections.synchronizedList(mutableListOf<Pair<String, Boolean>>())
            val allDone = CompletableDeferred<Unit>()

            val engine = InstallQueueEngine(
                scope = scope,
                isInstalled = { false },
                executeInstall = { id ->
                    executed.add(id)
                    when (id) {
                        "boom" -> throw IllegalStateException("apk lock failed")
                        "fail_result" -> Result.failure(IllegalStateException("download error"))
                        else -> {
                            allDone.complete(Unit)
                            Result.success(Unit)
                        }
                    }
                },
            )
            val resultJob = scope.launch {
                engine.results.collect { (id, res) ->
                    results.add(id to res.isSuccess)
                }
            }
            // Ensure collector is subscribed before enqueuing
            delay(20)

            assertTrue(engine.enqueue("boom"))
            assertTrue(engine.enqueue("fail_result"))
            assertTrue(engine.enqueue("healthy"))

            withTimeout(5_000) { allDone.await() }
            withTimeout(5_000) {
                while (results.size < 3) delay(10)
            }
            resultJob.cancel()

            assertEquals(listOf("boom", "fail_result", "healthy"), executed)
            assertEquals(
                listOf("boom" to false, "fail_result" to false, "healthy" to true),
                results,
            )
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun describeModuleShowsQueuedBadgeAndNeverFlashesNeedsAttention() {
        val queuedFailed = ModuleInfo(
            id = CloudflareTunnelModule.MODULE_ID,
            displayName = "Cloudflare Tunnel",
            port = 5678,
            enabled = false,
            status = ModuleStatus.FAILED,
            isInstalled = false,
            isQueued = true,
            queuePosition = 1,
        )
        val everyday = EverydayPresentation.describeModule(queuedFailed, developerMode = false)
        assertEquals("Queued #1", everyday.statusLabel)
        assertEquals(BadgeTone.TERTIARY, everyday.badgeTone)
        assertEquals("Waiting in install queue…", everyday.detailLabel)

        val dev = EverydayPresentation.describeModule(queuedFailed, developerMode = true)
        assertEquals("Queued #1", dev.statusLabel)
        assertEquals("Port 5678 • Waiting in install queue…", dev.detailLabel)

        val sorted = ModulesRepository.sortModules(
            listOf(
                ModuleInfo("a", "A", 5678, false, ModuleStatus.NOT_INSTALLED, isInstalled = false),
                queuedFailed,
                ModuleInfo("b", "B", 5678, false, ModuleStatus.RUNNING, isInstalled = true),
            ),
        )
        assertEquals(listOf("b", CloudflareTunnelModule.MODULE_ID, "a"), sorted.map { it.id })
        assertNull(sorted[0].queuePosition)
    }

    @Test
    fun installAndAwaitSharesQueueWithEnqueuedInstallAndCancelsCleanly() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val gate = CompletableDeferred<Unit>()
            val startedFirst = CompletableDeferred<Unit>()
            val runCount = AtomicInteger(0)

            val engine = InstallQueueEngine(
                scope = scope,
                isInstalled = { false },
                executeInstall = { id ->
                    runCount.incrementAndGet()
                    if (id == "n8n") {
                        startedFirst.complete(Unit)
                        gate.await()
                    }
                    Result.success(Unit)
                },
            )

            assertTrue(engine.enqueue("n8n"))
            withTimeout(5_000) { startedFirst.await() }

            val awaitJob = scope.launch {
                val res = engine.installAndAwait("n8n")
                assertTrue(res.isSuccess)
            }
            val queuedAwait = scope.launch {
                val res = engine.installAndAwait("searxng")
                assertTrue(res.isFailure)
            }
            withTimeout(5_000) {
                engine.queuedModuleIds.first { "searxng" in it }
            }
            assertTrue(engine.cancelQueued("searxng"))
            gate.complete(Unit)

            withTimeout(5_000) {
                awaitJob.join()
                queuedAwait.join()
            }
            assertEquals(1, runCount.get())
        } finally {
            scope.cancel()
        }
    }
}
