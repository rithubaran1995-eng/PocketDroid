package com.example.pocketdroid

import android.content.Context
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

object ModuleRegistry {
    private val moduleList = CopyOnWriteArrayList<Module>(
        listOf(
            N8nModule(),
            SshTunnelModule(),
            CloudflareTunnelModule(),
            TailscaleModule(),
            SearxngModule(),
        )
    )

    private val enabledMap = ConcurrentHashMap<String, Boolean>().apply {
        moduleList.forEach { put(it.id, it.defaultEnabled) }
    }

    @Volatile
    private var preferences: AppPreferences? = null

    @Volatile
    private var appContext: Context? = null

    val modules: List<Module>
        get() = moduleList.toList()

    fun init(context: Context) {
        val resolvedContext = context.applicationContext
        appContext = resolvedContext
        val prefs = AppPreferences(resolvedContext)
        preferences = prefs
        for (module in moduleList) {
            module.init(resolvedContext)
            enabledMap[module.id] = prefs.isModuleEnabled(module.id, default = module.defaultEnabled)
        }
    }

    fun register(module: Module, defaultEnabled: Boolean = true) {
        if (moduleList.any { it.id == module.id }) return
        appContext?.let { module.init(it) }
        moduleList.add(module)
        val enabled = preferences?.isModuleEnabled(module.id, defaultEnabled) ?: defaultEnabled
        enabledMap[module.id] = enabled
    }

    fun findById(moduleId: String): Module? = moduleList.firstOrNull { it.id == moduleId }

    fun isEnabled(moduleId: String): Boolean = enabledMap[moduleId] ?: false

    fun setEnabled(moduleId: String, enabled: Boolean) {
        if (moduleList.any { it.id == moduleId }) {
            enabledMap[moduleId] = enabled
            preferences?.setModuleEnabled(moduleId, enabled)
        }
    }

    fun getEnabledModules(): List<Module> = moduleList.filter { isEnabled(it.id) }
}
