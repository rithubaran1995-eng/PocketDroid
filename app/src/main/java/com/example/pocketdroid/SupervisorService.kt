package com.example.pocketdroid

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap

class SupervisorService : Service() {

    private data class ModuleWatchState(
        var attempts: Int = 0,
        var nextRestartAtMs: Long = 0L,
        var startRequestedAtMs: Long = 0L,
        var waitingForRestart: Boolean = false,
        var healthyOnce: Boolean = false,
        var unhealthySinceMs: Long = 0L,
        var crashLoopFailed: Boolean = false,
    )

    private lateinit var preferences: AppPreferences
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var watchdogThread: HandlerThread? = null
    private var watchdogHandler: Handler? = null
    private var isStarted: Boolean = false
    private val watchStates = mutableMapOf<String, ModuleWatchState>()
    private val startedModuleIds = ConcurrentHashMap.newKeySet<String>()
    private val manuallyStartedIds = ConcurrentHashMap.newKeySet<String>()
    private val manuallyStoppedIds = ConcurrentHashMap.newKeySet<String>()

    private val powerReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!isStarted || !preferences.onlyWhileCharging) return
            when (intent.action) {
                Intent.ACTION_POWER_CONNECTED -> {
                    logInfo("Power connected; starting enabled modules")
                    watchdogHandler?.post {
                        watchStates.values.forEach { state ->
                            if (!state.crashLoopFailed) {
                                state.attempts = 0
                                state.nextRestartAtMs = 0L
                                state.waitingForRestart = false
                            }
                        }
                        startEnabledModules()
                    }
                }
                Intent.ACTION_POWER_DISCONNECTED -> {
                    logInfo("Power disconnected; pausing modules (charging-only mode)")
                    watchdogHandler?.post {
                        stopStartedModules()
                    }
                }
            }
        }
    }

    private val checkRunnable = object : Runnable {
        override fun run() {
            reconcileModules()
            watchdogHandler?.postDelayed(this, CHECK_INTERVAL_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        preferences = AppPreferences(this)
        ModuleRegistry.init(this)
        com.example.pocketdroid.runtime.ProcessManager.configurePidDir(java.io.File(filesDir, "pids"))
        createNotificationChannels()

        val powerManager = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG).apply {
            setReferenceCounted(false)
        }

        val wifiManager = applicationContext.getSystemService(WIFI_SERVICE) as WifiManager
        wifiLock = wifiManager.createWifiLock(
            WifiManager.WIFI_MODE_FULL_LOW_LATENCY,
            WIFI_LOCK_TAG
        ).apply {
            setReferenceCounted(false)
        }

        val thread = HandlerThread("SupervisorWatchdog").also { it.start() }
        watchdogThread = thread
        watchdogHandler = Handler(thread.looper)

        val powerFilter = IntentFilter().apply {
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
        }
        ContextCompat.registerReceiver(
            this,
            powerReceiver,
            powerFilter,
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Check ACTION_STOP_SERVER before startForegroundWithType() so we never flash a notification
        // on a cold/duplicate stop intent, and flip _isStopping synchronously to prevent double-taps.
        if (intent?.action == ACTION_STOP_SERVER) {
            if (!isStarted) {
                _isStopping.value = false
                _isRunning.value = false
                stopSelf()
                return START_NOT_STICKY
            }
            if (!_isStopping.value) {
                _isStopping.value = true
                watchdogHandler?.removeCallbacks(checkRunnable)
                val handler = watchdogHandler
                if (handler != null) {
                    handler.post { handleStopServer() }
                } else {
                    handleStopServer()
                }
            }
            return START_NOT_STICKY
        }

        if (_isStopping.value) {
            logInfo("Ignoring ${intent?.action ?: "start"} while SupervisorService is stopping")
            return START_NOT_STICKY
        }

        startForegroundWithType()

        if (!isStarted) {
            isStarted = true
            _isRunning.value = true
            _isStopping.value = false
            acquireLocks()
            watchdogHandler?.post {
                if (_isStopping.value) return@post
                // Reap any orphaned PID trees FIRST, then clean idle proot-shm strictly before starting modules.
                val reaped = com.example.pocketdroid.runtime.ProcessManager.reapOrphanedPids()
                if (reaped.isNotEmpty()) {
                    logWarn("Reaped orphaned PID tree(s) on startup: ${reaped.joinToString(", ")}")
                }
                val hasRunning = com.example.pocketdroid.runtime.ProcessManager.hasRunningProcesses()
                com.example.pocketdroid.runtime.RuntimePaths(this).clearProotShmIfIdle(hasRunning)

                val action = intent?.action
                if (action == ACTION_RESTART_MODULE || action == ACTION_START_MODULE) {
                    handleAction(intent)
                } else if (canRunModules()) {
                    startEnabledModules()
                } else {
                    logInfo("Supervisor waiting for charger (onlyWhileCharging is enabled)")
                }
                if (!_isStopping.value) {
                    watchdogHandler?.postDelayed(checkRunnable, CHECK_INTERVAL_MS)
                }
            }
            logInfo("SupervisorService started")
        } else {
            handleAction(intent)
        }

        return START_STICKY
    }

    private fun handleStopServer() {
        logInfo("SupervisorService stopping")
        watchdogHandler?.removeCallbacks(checkRunnable)
        stopStartedModules()
        releaseLocks()
        watchStates.clear()
        manuallyStartedIds.clear()
        manuallyStoppedIds.clear()
        _waitingReasons.value = emptyMap()
        LogStore.flushFileLogger()
        isStarted = false
        _isRunning.value = false
        _isStopping.value = false
        stopSelf()
    }

    override fun onDestroy() {
        val needsFallbackTeardown = isStarted || startedModuleIds.isNotEmpty()
        isStarted = false
        _isRunning.value = false
        _isStopping.value = false

        runCatching { unregisterReceiver(powerReceiver) }

        watchdogHandler?.removeCallbacks(checkRunnable)
        watchdogThread?.quitSafely()
        watchdogHandler = null
        watchdogThread = null

        if (needsFallbackTeardown) {
            logInfo("SupervisorService stopping (external destroy)")
            stopStartedModules()
            releaseLocks()
            watchStates.clear()
            manuallyStartedIds.clear()
            manuallyStoppedIds.clear()
            _waitingReasons.value = emptyMap()
            LogStore.flushFileLogger()
        }

        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun handleAction(intent: Intent?) {
        when (intent?.action) {
            ACTION_RELOAD_CONFIG -> {
                val toggledModuleId = intent.getStringExtra(EXTRA_MODULE_ID)
                if (toggledModuleId != null) {
                    if (ModuleRegistry.isEnabled(toggledModuleId)) {
                        manuallyStoppedIds.remove(toggledModuleId)
                    } else {
                        manuallyStartedIds.remove(toggledModuleId)
                        manuallyStoppedIds.remove(toggledModuleId)
                    }
                }
                logInfo(
                    if (toggledModuleId != null) {
                        "Reloading supervisor config for $toggledModuleId"
                    } else {
                        "Reloading supervisor config"
                    }
                )
                watchdogHandler?.post { reconcileModules(onlyModuleId = toggledModuleId) }
            }
            ACTION_START_MODULE -> {
                val moduleId = intent.getStringExtra(EXTRA_MODULE_ID) ?: return
                watchdogHandler?.post {
                    val module = ModuleRegistry.findById(moduleId) ?: return@post
                    manuallyStoppedIds.remove(moduleId)
                    manuallyStartedIds.add(moduleId)
                    manualRestartOrStart(module, forceStopFirst = false)
                    if (!module.isFailureFatal()) {
                        startCompanionModules(moduleId)
                    }
                }
            }
            ACTION_RESTART_MODULE -> {
                val moduleId = intent.getStringExtra(EXTRA_MODULE_ID) ?: return
                watchdogHandler?.post {
                    val module = ModuleRegistry.findById(moduleId) ?: return@post
                    manuallyStoppedIds.remove(moduleId)
                    manuallyStartedIds.add(moduleId)
                    manualRestartOrStart(module, forceStopFirst = true)
                    if (!module.isFailureFatal()) {
                        startCompanionModules(moduleId)
                    }
                }
            }
            ACTION_STOP_MODULE -> {
                val moduleId = intent.getStringExtra(EXTRA_MODULE_ID) ?: return
                watchdogHandler?.post {
                    val module = ModuleRegistry.findById(moduleId) ?: return@post
                    manuallyStartedIds.remove(moduleId)
                    manuallyStoppedIds.add(moduleId)
                    stopSingleModule(module)
                    stopCompanionModules(moduleId)
                }
            }
            else -> logDebug("SupervisorService already running")
        }
    }

    private fun manualRestartOrStart(module: Module, forceStopFirst: Boolean) {
        logInfo("Manual ${if (forceStopFirst) "restart" else "start"} requested for module ${module.id}; resetting failure counter")
        if (forceStopFirst) {
            runCatching { module.stop() }
        }
        module.clearFailed()
        watchStates[module.id] = ModuleWatchState()
        dismissCrashLoopNotification(module.id)
        startSingleModule(module)
    }

    private fun canRunModules(): Boolean {
        return !preferences.onlyWhileCharging || BootReceiver.isDeviceCharging(this)
    }

    private fun startCompanionModules(parentId: String) {
        val companionIds = resolveCompanionModuleIds(
            parentId = parentId,
            modules = ModuleRegistry.modules,
            installedCheck = Module::isInstalled,
            enabledCheck = { ModuleRegistry.isEnabled(it.id) },
        )
        for (companionId in companionIds) {
            val companion = ModuleRegistry.findById(companionId) ?: continue
            manuallyStoppedIds.remove(companionId)
            manuallyStartedIds.add(companionId)
            if (!companion.isRunning()) {
                logInfo("Starting companion module $companionId (attached to $parentId)")
                manualRestartOrStart(companion, forceStopFirst = false)
            }
        }
    }

    private fun stopCompanionModules(parentId: String) {
        val companions = ModuleRegistry.modules.filter {
            it.id != parentId && it.attachedToModuleId == parentId
        }
        for (companion in companions) {
            manuallyStartedIds.remove(companion.id)
            manuallyStoppedIds.add(companion.id)
            if (companion.isRunning() || companion.id in startedModuleIds) {
                logInfo("Stopping companion module ${companion.id} (attached to $parentId)")
                stopSingleModule(companion)
            }
        }
    }

    private fun startEnabledModules() {
        for (module in ModuleRegistry.getEnabledModules()) {
            if (module.id in manuallyStoppedIds) continue
            val state = watchStates[module.id]
            if (state?.crashLoopFailed == true) continue
            startSingleModule(module)
            if (!module.isFailureFatal()) {
                val companionIds = resolveCompanionModuleIds(
                    parentId = module.id,
                    modules = ModuleRegistry.modules,
                    installedCheck = Module::isInstalled,
                    enabledCheck = { ModuleRegistry.isEnabled(it.id) },
                )
                for (companionId in companionIds) {
                    if (companionId in manuallyStoppedIds) continue
                    val companionState = watchStates[companionId]
                    if (companionState?.crashLoopFailed == true) continue
                    val companion = ModuleRegistry.findById(companionId) ?: continue
                    manuallyStartedIds.add(companionId)
                    if (!companion.isRunning()) {
                        logInfo("Starting companion module $companionId (attached to ${module.id})")
                        startSingleModule(companion)
                    }
                }
            }
        }
    }

    private fun startSingleModule(module: Module) {
        if (!module.isInstalled()) {
            logWarn("Skipping module ${module.id}: not installed")
            return
        }
        val missingDeps = unresolvedDependencies(module, ModuleRegistry::findById)
        if (missingDeps.isNotEmpty()) {
            val detail = waitingDetailFor(missingDeps) ?: "Waiting for prerequisite…"
            val prev = _waitingReasons.value[module.id]
            if (prev != detail) {
                logInfo("Module ${module.id} deferred: $detail")
                updateWaitingReason(module.id, detail)
            }
            return
        }
        updateWaitingReason(module.id, null)
        val now = SystemClock.elapsedRealtime()
        val state = watchStates.getOrPut(module.id) { ModuleWatchState() }
        try {
            logInfo("Starting module ${module.id}")
            module.clearFailed()
            module.start()
            if (module.isFailureFatal()) {
                state.crashLoopFailed = true
                state.waitingForRestart = false
                state.healthyOnce = false
                state.unhealthySinceMs = 0L
                startedModuleIds.remove(module.id)
                val msg = "Module ${module.displayName} failed to start (fatal error); auto-restart stopped."
                logError(msg)
                postCrashLoopNotification(module, msg)
                return
            }
            startedModuleIds.add(module.id)
            state.startRequestedAtMs = now
            state.waitingForRestart = false
            state.healthyOnce = false
            state.unhealthySinceMs = 0L
        } catch (e: Exception) {
            logError("Failed to start module ${module.id}: ${e.message}", e)
            recordFailure(module, state, now, "start threw ${e.message ?: e::class.java.simpleName}")
        }
    }

    private fun stopSingleModule(module: Module) {
        try {
            logInfo("Stopping module ${module.id}")
            module.stop()
        } catch (e: Exception) {
            logError("Failed to stop module ${module.id}: ${e.message}", e)
        } finally {
            if (!module.isRunning()) {
                startedModuleIds.remove(module.id)
            }
            watchStates.remove(module.id)
            updateWaitingReason(module.id, null)
        }
    }

    private fun stopStartedModules() {
        val idsToStop = startedModuleIds.toList()
        for (moduleId in idsToStop) {
            val module = ModuleRegistry.findById(moduleId)
            if (module != null) {
                stopSingleModule(module)
            } else {
                startedModuleIds.remove(moduleId)
                watchStates.remove(moduleId)
            }
        }
    }

    private fun reconcileModules(onlyModuleId: String? = null) {
        if (!canRunModules()) {
            if (startedModuleIds.isNotEmpty()) {
                logInfo("Not charging; stopping active modules")
                stopStartedModules()
            }
            return
        }

        // Stop any previously started modules that are now disabled (unless started manually).
        val enabledIds = ModuleRegistry.getEnabledModules().map { it.id }.toSet()
        for (startedId in startedModuleIds.toList()) {
            if (!shouldReconcileModule(startedId, onlyModuleId)) continue
            if (startedId !in enabledIds && startedId !in manuallyStartedIds) {
                ModuleRegistry.findById(startedId)?.let { stopSingleModule(it) }
            }
        }

        val now = SystemClock.elapsedRealtime()
        val managedModules = ModuleRegistry.modules.filter {
            shouldReconcileModule(it.id, onlyModuleId) &&
                (it.id in enabledIds || it.id in manuallyStartedIds) &&
                it.id !in manuallyStoppedIds
        }
        for (module in managedModules) {
            if (!module.isInstalled()) continue

            val state = watchStates.getOrPut(module.id) { ModuleWatchState(startRequestedAtMs = now) }
            if (state.crashLoopFailed) continue
            if (module.isFailureFatal()) {
                state.crashLoopFailed = true
                state.waitingForRestart = false
                state.healthyOnce = false
                state.unhealthySinceMs = 0L
                startedModuleIds.remove(module.id)
                val msg = "Module ${module.displayName} hit a fatal error; auto-restart stopped."
                logError(msg)
                postCrashLoopNotification(module, msg)
                continue
            }

            val running = try {
                module.isRunning()
            } catch (e: Exception) {
                logError("Error checking process status of module ${module.id}: ${e.message}", e)
                false
            }

            if (running) {
                startedModuleIds.add(module.id)
                state.waitingForRestart = false
                val healthy = try {
                    module.isHealthy()
                } catch (e: Exception) {
                    logError("Error checking health of module ${module.id}: ${e.message}", e)
                    false
                }

                if (healthy) {
                    if (!state.healthyOnce) {
                        logInfo("Module ${module.id} passed health check and is now Running")
                    }
                    state.healthyOnce = true
                    state.unhealthySinceMs = 0L
                    state.attempts = 0
                    state.nextRestartAtMs = 0L
                    module.clearFailed()
                } else {
                    val referenceStartMs = if (state.healthyOnce) {
                        if (state.unhealthySinceMs == 0L) state.unhealthySinceMs = now
                        state.unhealthySinceMs
                    } else {
                        if (state.startRequestedAtMs == 0L) state.startRequestedAtMs = now
                        state.startRequestedAtMs
                    }
                    val elapsedMs = now - referenceStartMs
                    if (module.authUrl != null) {
                        // Pause startup-grace timeout while waiting for interactive browser sign-in.
                        state.startRequestedAtMs = now
                        if (state.healthyOnce) {
                            state.unhealthySinceMs = now
                        }
                        logDebug("Module ${module.id} awaiting interactive sign-in")
                    } else if (!isStartupGraceExpired(referenceStartMs, now, module.startupGraceMs)) {
                        logDebug(
                            "Module ${module.id} is starting/warming up (${elapsedMs / 1000}s / ${module.startupGraceMs / 1000}s grace)"
                        )
                    } else {
                        logWarn(
                            "Module ${module.id} failed health check past ${module.startupGraceMs / 1000}s grace; stopping for restart"
                        )
                        runCatching { module.stop() }
                        recordFailure(module, state, now, "health check timed out after ${module.startupGraceMs / 1000}s")
                    }
                }
                continue
            }

            // Process is not alive.
            val missingDeps = unresolvedDependencies(module, ModuleRegistry::findById)
            if (missingDeps.isNotEmpty()) {
                val detail = waitingDetailFor(missingDeps) ?: "Waiting for prerequisite…"
                val prev = _waitingReasons.value[module.id]
                if (prev != detail) {
                    logInfo("Module ${module.id} deferred: $detail")
                    updateWaitingReason(module.id, detail)
                }
                continue
            }
            if (_waitingReasons.value.containsKey(module.id)) {
                updateWaitingReason(module.id, null)
            }

            if (module.isFailureFatal()) {
                state.crashLoopFailed = true
                state.waitingForRestart = false
                state.healthyOnce = false
                state.unhealthySinceMs = 0L
                startedModuleIds.remove(module.id)
                val msg = "Module ${module.displayName} hit a fatal error after exit; auto-restart stopped."
                logError(msg)
                postCrashLoopNotification(module, msg)
                continue
            }

            val wasStarted = module.id in startedModuleIds
            if (shouldTreatStoppedAsCrash(wasStarted = wasStarted, waitingForRestart = state.waitingForRestart)) {
                recordFailure(module, state, now, "process exited unexpectedly")
                if (state.crashLoopFailed) continue
            }

            if (state.waitingForRestart && now < state.nextRestartAtMs) {
                val remainingMs = state.nextRestartAtMs - now
                logDebug("Module ${module.id} waiting ${remainingMs}ms before restart (failure ${state.attempts}/$MAX_CONSECUTIVE_FAILURES)")
                continue
            }

            if (state.waitingForRestart) {
                logWarn("Restarting module ${module.id} (after failure ${state.attempts}/$MAX_CONSECUTIVE_FAILURES)")
            }
            startSingleModule(module)
        }
    }

    private fun recordFailure(
        module: Module,
        state: ModuleWatchState,
        nowMs: Long,
        reason: String,
    ) {
        state.attempts += 1
        state.healthyOnce = false
        state.unhealthySinceMs = 0L

        if (shouldTripCrashLoop(state.attempts)) {
            state.crashLoopFailed = true
            state.waitingForRestart = false
            val msg = "Module ${module.displayName} failed $MAX_CONSECUTIVE_FAILURES times in a row ($reason). Auto-restart stopped — restart manually from Modules."
            module.markFailed(msg)
            logError(msg)
            postCrashLoopNotification(module, msg)
        } else {
            val delayMs = computeBackoffMs(state.attempts - 1)
            state.waitingForRestart = true
            state.nextRestartAtMs = nowMs + delayMs
            logWarn("Module ${module.id} start failure ${state.attempts}/$MAX_CONSECUTIVE_FAILURES ($reason); next retry in ${delayMs / 1000}s")
        }
    }

    @SuppressLint("WakelockTimeout")
    private fun acquireLocks() {
        wakeLock?.let { lock ->
            if (!lock.isHeld) {
                // Intentionally held without timeout for continuous 24/7 server supervision.
                lock.acquire()
                logDebug("Partial wake lock acquired")
            }
        }
        wifiLock?.let { lock ->
            if (!lock.isHeld) {
                lock.acquire()
                logDebug("Wi-Fi lock acquired")
            }
        }
    }

    private fun releaseLocks() {
        wakeLock?.let { lock ->
            if (lock.isHeld) {
                lock.release()
                logDebug("Partial wake lock released")
            }
        }
        wifiLock?.let { lock ->
            if (lock.isHeld) {
                lock.release()
                logDebug("Wi-Fi lock released")
            }
        }
    }

    private fun startForegroundWithType() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun createNotificationChannels() {
        val manager = getSystemService(NotificationManager::class.java)
        val serviceChannel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.supervisor_channel_name),
            NotificationManager.IMPORTANCE_LOW
        )
        val alertChannel = NotificationChannel(
            ALERT_CHANNEL_ID,
            "PocketDroid Alerts",
            NotificationManager.IMPORTANCE_DEFAULT
        )
        manager.createNotificationChannel(serviceChannel)
        manager.createNotificationChannel(alertChannel)
    }

    private fun postCrashLoopNotification(module: Module, message: String) {
        val launchIntent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this,
            module.id.hashCode(),
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(this, ALERT_CHANNEL_ID)
            .setContentTitle("${module.displayName} stopped (crash loop)")
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(crashNotificationId(module.id), notification)
    }

    private fun dismissCrashLoopNotification(moduleId: String) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.cancel(crashNotificationId(moduleId))
    }

    private fun crashNotificationId(moduleId: String): Int {
        return ALERT_NOTIFICATION_ID_BASE + (moduleId.hashCode() and 0x0FFF)
    }

    private fun buildNotification(): Notification {
        val launchIntent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.supervisor_notification_title))
            .setContentText(getString(R.string.supervisor_notification_text))
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setOngoing(true)
            .setContentIntent(pendingIntent)
            .build()
    }

    private fun logDebug(message: String) {
        val safeMessage = LogStore.redactSensitiveText(message)
        Log.d(TAG, safeMessage)
        LogStore.append(TAG, safeMessage, LogStore.Level.DEBUG)
    }

    private fun logInfo(message: String) {
        val safeMessage = LogStore.redactSensitiveText(message)
        Log.i(TAG, safeMessage)
        LogStore.append(TAG, safeMessage, LogStore.Level.INFO)
    }

    private fun logWarn(message: String) {
        val safeMessage = LogStore.redactSensitiveText(message)
        Log.w(TAG, safeMessage)
        LogStore.append(TAG, safeMessage, LogStore.Level.WARN)
    }

    private fun logError(message: String, throwable: Throwable? = null) {
        val safeMessage = LogStore.redactSensitiveText(message)
        Log.e(TAG, safeMessage, throwable)
        LogStore.append(TAG, safeMessage, LogStore.Level.ERROR)
    }

    companion object {
        const val ACTION_RELOAD_CONFIG = "com.example.pocketdroid.ACTION_RELOAD_CONFIG"
        const val ACTION_START_MODULE = "com.example.pocketdroid.ACTION_START_MODULE"
        const val ACTION_RESTART_MODULE = "com.example.pocketdroid.ACTION_RESTART_MODULE"
        const val ACTION_STOP_MODULE = "com.example.pocketdroid.ACTION_STOP_MODULE"
        const val ACTION_STOP_SERVER = "com.example.pocketdroid.ACTION_STOP_SERVER"
        const val EXTRA_MODULE_ID = "extra_module_id"

        internal const val MAX_CONSECUTIVE_FAILURES = 5

        private const val TAG = "SupervisorService"
        private const val WAKE_LOCK_TAG = "PocketDroid:SupervisorWakeLock"
        private const val WIFI_LOCK_TAG = "PocketDroid:SupervisorWifiLock"
        private const val CHANNEL_ID = "pocketdroid_supervisor"
        private const val ALERT_CHANNEL_ID = "pocketdroid_alerts"
        private const val NOTIFICATION_ID = 1001
        private const val ALERT_NOTIFICATION_ID_BASE = 2000
        private const val CHECK_INTERVAL_MS = 15_000L
        internal const val INITIAL_BACKOFF_MS = 5_000L
        internal const val MAX_BACKOFF_MS = 60_000L
        private const val MAX_BACKOFF_EXPONENT = 4

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        private val _isStopping = MutableStateFlow(false)
        val isStopping: StateFlow<Boolean> = _isStopping.asStateFlow()

        private val _waitingReasons = MutableStateFlow<Map<String, String>>(emptyMap())
        val waitingReasons: StateFlow<Map<String, String>> = _waitingReasons.asStateFlow()

        private fun updateWaitingReason(moduleId: String, reason: String?) {
            val current = _waitingReasons.value
            if (reason == null) {
                if (moduleId in current) {
                    _waitingReasons.value = current - moduleId
                }
            } else if (current[moduleId] != reason) {
                _waitingReasons.value = current + (moduleId to reason)
            }
        }

        internal fun unresolvedDependencies(
            module: Module,
            findModule: (String) -> Module?,
        ): List<Module> = module.dependsOn.mapNotNull { depId ->
            val dep = findModule(depId) ?: return@mapNotNull null
            if (dep.isHealthy()) null else dep
        }

        internal fun resolveCompanionModuleIds(
            parentId: String,
            modules: List<Module>,
            installedCheck: (Module) -> Boolean,
            enabledCheck: (Module) -> Boolean,
        ): List<String> = modules
            .filter { module ->
                module.id != parentId &&
                    module.attachedToModuleId == parentId &&
                    installedCheck(module)
            }
            .map { it.id }

        internal fun waitingDetailFor(missing: List<Module>): String? =
            if (missing.isEmpty()) null else "Waiting for ${missing.joinToString(", ") { it.displayName }}…"

        internal fun computeBackoffMs(attempts: Int): Long {
            val safeAttempts = attempts.coerceAtLeast(0).coerceAtMost(MAX_BACKOFF_EXPONENT)
            val multiplier = 1L shl safeAttempts
            return (INITIAL_BACKOFF_MS * multiplier).coerceAtMost(MAX_BACKOFF_MS)
        }

        internal fun shouldTripCrashLoop(
            consecutiveFailures: Int,
            maxFailures: Int = MAX_CONSECUTIVE_FAILURES,
        ): Boolean = consecutiveFailures >= maxFailures

        internal fun shouldReconcileModule(moduleId: String, onlyModuleId: String?): Boolean {
            return onlyModuleId == null || moduleId == onlyModuleId
        }

        internal fun shouldTreatStoppedAsCrash(
            wasStarted: Boolean,
            waitingForRestart: Boolean,
        ): Boolean = wasStarted && !waitingForRestart

        internal fun isStartupGraceExpired(
            startedAtMs: Long,
            nowMs: Long,
            graceMs: Long = Module.DEFAULT_STARTUP_GRACE_MS,
        ): Boolean = (nowMs - startedAtMs) >= graceMs
    }
}
