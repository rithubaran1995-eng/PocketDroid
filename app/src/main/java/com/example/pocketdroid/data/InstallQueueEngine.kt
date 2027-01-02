package com.example.pocketdroid.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Pure Kotlin single-consumer FIFO install queue.
 *
 * Ensures at most one module installation executes at a time so Alpine's `apk` database lock
 * is never contended by back-to-back taps in the Apps tab or Guided Setup.
 */
internal class InstallQueueEngine(
    private val scope: CoroutineScope,
    private val isInstalled: (String) -> Boolean,
    private val isKnownModule: (String) -> Boolean = { true },
    private val executeInstall: suspend (String) -> Result<Unit>,
    private val onQueueChanged: suspend () -> Unit = {},
) {
    private val mutex = Mutex()
    private val pendingOrder = ArrayDeque<String>()
    private val waiters = mutableMapOf<String, MutableList<CompletableDeferred<Result<Unit>>>>()
    private val wakeChannel = Channel<Unit>(Channel.CONFLATED)

    @Volatile
    private var workerJob: Job? = null

    private val _activeInstallModuleId = MutableStateFlow<String?>(null)
    val activeInstallModuleId: StateFlow<String?> = _activeInstallModuleId.asStateFlow()

    private val _queuedModuleIds = MutableStateFlow<List<String>>(emptyList())
    val queuedModuleIds: StateFlow<List<String>> = _queuedModuleIds.asStateFlow()

    private val _results = MutableSharedFlow<Pair<String, Result<Unit>>>(extraBufferCapacity = 16)
    val results: SharedFlow<Pair<String, Result<Unit>>> = _results.asSharedFlow()

    /**
     * Enqueues [moduleId] for sequential installation.
     *
     * Returns `true` if newly added to the queue, or `false` if ignored because the module is
     * unknown, already installed, currently installing, or already waiting in the queue.
     */
    suspend fun enqueue(moduleId: String): Boolean {
        val added = mutex.withLock {
            if (!isKnownModule(moduleId) || isInstalled(moduleId)) {
                return@withLock false
            }
            if (_activeInstallModuleId.value == moduleId || moduleId in pendingOrder) {
                return@withLock false
            }
            pendingOrder.addLast(moduleId)
            _queuedModuleIds.value = pendingOrder.toList()
            ensureWorkerLocked()
            true
        }
        if (added) {
            onQueueChanged()
            wakeChannel.trySend(Unit)
        }
        return added
    }

    /**
     * Enqueues [moduleId] (or attaches to its existing active/queued entry) and suspends until
     * that module's installation completes. Used by Guided Setup so it shares the same FIFO queue.
     */
    suspend fun installAndAwait(moduleId: String): Result<Unit> {
        if (!isKnownModule(moduleId)) {
            return Result.failure(IllegalArgumentException("Unknown module: $moduleId"))
        }
        if (isInstalled(moduleId)) {
            return Result.success(Unit)
        }
        val deferred = CompletableDeferred<Result<Unit>>()
        val addedToQueue = mutex.withLock {
            val active = _activeInstallModuleId.value == moduleId
            val alreadyQueued = moduleId in pendingOrder
            waiters.getOrPut(moduleId) { mutableListOf() }.add(deferred)
            if (!active && !alreadyQueued) {
                pendingOrder.addLast(moduleId)
                _queuedModuleIds.value = pendingOrder.toList()
                ensureWorkerLocked()
                true
            } else {
                false
            }
        }
        if (addedToQueue) {
            onQueueChanged()
            wakeChannel.trySend(Unit)
        }
        return deferred.await()
    }

    /**
     * Removes [moduleId] from the waiting queue if it has not started installing yet.
     *
     * Returns `true` if removed, or `false` if it was not queued (including when already active).
     */
    suspend fun cancelQueued(moduleId: String): Boolean {
        val cancelledWaiters = mutex.withLock {
            if (_activeInstallModuleId.value == moduleId) {
                return@withLock null
            }
            val removed = pendingOrder.remove(moduleId)
            if (!removed) {
                return@withLock null
            }
            _queuedModuleIds.value = pendingOrder.toList()
            waiters.remove(moduleId) ?: emptyList()
        } ?: return false

        val cancelResult = Result.failure<Unit>(CancellationException("Cancelled queued install for $moduleId"))
        cancelledWaiters.forEach { it.complete(cancelResult) }
        onQueueChanged()
        return true
    }

    private fun ensureWorkerLocked() {
        if (workerJob?.isActive == true) return
        workerJob = scope.launch {
            while (true) {
                val nextId = mutex.withLock {
                    val head = pendingOrder.removeFirstOrNull()
                    if (head != null) {
                        _queuedModuleIds.value = pendingOrder.toList()
                        _activeInstallModuleId.value = head
                    }
                    head
                }
                if (nextId == null) {
                    wakeChannel.receive()
                    continue
                }

                onQueueChanged()
                val result = try {
                    executeInstall(nextId)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Result.failure(e)
                }

                val completedWaiters = mutex.withLock {
                    _activeInstallModuleId.value = null
                    waiters.remove(nextId) ?: emptyList()
                }
                _results.tryEmit(nextId to result)
                completedWaiters.forEach { it.complete(result) }
                onQueueChanged()
            }
        }
    }
}
