package com.example.pocketdroid.data

import android.content.Context
import android.content.Intent
import android.os.PowerManager
import androidx.core.content.ContextCompat
import com.example.pocketdroid.SupervisorService
import kotlinx.coroutines.flow.StateFlow

class SupervisorRepository(
    context: Context,
) {
    private val appContext = context.applicationContext

    val isRunning: StateFlow<Boolean> = SupervisorService.isRunning
    val isStopping: StateFlow<Boolean> = SupervisorService.isStopping

    fun startSupervisor() {
        val intent = Intent(appContext, SupervisorService::class.java)
        ContextCompat.startForegroundService(appContext, intent)
    }

    fun stopSupervisor() {
        if (SupervisorService.isRunning.value) {
            val intent = Intent(appContext, SupervisorService::class.java).apply {
                action = SupervisorService.ACTION_STOP_SERVER
            }
            appContext.startService(intent)
        } else {
            appContext.stopService(Intent(appContext, SupervisorService::class.java))
        }
    }

    fun reloadConfig(toggledModuleId: String? = null) {
        if (!SupervisorService.isRunning.value) return
        val intent = Intent(appContext, SupervisorService::class.java).apply {
            action = SupervisorService.ACTION_RELOAD_CONFIG
            if (toggledModuleId != null) {
                putExtra(SupervisorService.EXTRA_MODULE_ID, toggledModuleId)
            }
        }
        appContext.startService(intent)
    }

    fun startModule(moduleId: String) {
        val intent = Intent(appContext, SupervisorService::class.java).apply {
            action = SupervisorService.ACTION_START_MODULE
            putExtra(SupervisorService.EXTRA_MODULE_ID, moduleId)
        }
        ContextCompat.startForegroundService(appContext, intent)
    }

    fun restartModule(moduleId: String) {
        val intent = Intent(appContext, SupervisorService::class.java).apply {
            action = SupervisorService.ACTION_RESTART_MODULE
            putExtra(SupervisorService.EXTRA_MODULE_ID, moduleId)
        }
        ContextCompat.startForegroundService(appContext, intent)
    }

    fun stopModule(moduleId: String) {
        if (!SupervisorService.isRunning.value) return
        val intent = Intent(appContext, SupervisorService::class.java).apply {
            action = SupervisorService.ACTION_STOP_MODULE
            putExtra(SupervisorService.EXTRA_MODULE_ID, moduleId)
        }
        appContext.startService(intent)
    }

    fun isIgnoringBatteryOptimizations(): Boolean {
        val powerManager = appContext.getSystemService(PowerManager::class.java)
        return powerManager.isIgnoringBatteryOptimizations(appContext.packageName)
    }
}
