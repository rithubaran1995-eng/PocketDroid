package com.example.pocketdroid

import android.content.Context
import com.example.pocketdroid.data.CliRepository
import com.example.pocketdroid.data.FilesRepository
import com.example.pocketdroid.data.LogsRepository
import com.example.pocketdroid.data.ModulesRepository
import com.example.pocketdroid.data.RuntimeRepository
import com.example.pocketdroid.data.SettingsRepository
import com.example.pocketdroid.data.SupervisorRepository
import com.example.pocketdroid.data.SystemMonitor
import com.example.pocketdroid.runtime.AlpineDiagnostics
import com.example.pocketdroid.runtime.AlpineInstaller
import com.example.pocketdroid.runtime.ProotExecutor
import com.example.pocketdroid.runtime.RuntimeBundleInstaller
import com.example.pocketdroid.runtime.RuntimePaths

class PocketDroidContainer(context: Context) {
    private val appContext = context.applicationContext

    private val preferences = AppPreferences(appContext)
    private val runtimePaths = RuntimePaths(appContext)
    private val prootExecutor = ProotExecutor(appContext, runtimePaths)
    private val alpineInstaller = AlpineInstaller(appContext, runtimePaths, preferences)
    private val runtimeBundleInstaller = RuntimeBundleInstaller(
        context = appContext,
        paths = runtimePaths,
        preferences = preferences,
        alpineInstaller = alpineInstaller,
    )
    private val alpineDiagnostics = AlpineDiagnostics(appContext, prootExecutor)

    val supervisorRepository = SupervisorRepository(appContext)
    val modulesRepository = ModulesRepository(supervisorRepository, preferences)
    val settingsRepository = SettingsRepository(preferences, supervisorRepository, appContext)
    val runtimeRepository = RuntimeRepository(
        context = appContext,
        paths = runtimePaths,
        installer = alpineInstaller,
        bundleInstaller = runtimeBundleInstaller,
        diagnostics = alpineDiagnostics,
        modulesRepository = modulesRepository,
    )
    val logsRepository = LogsRepository()
    val filesRepository = FilesRepository(
        context = appContext,
        paths = runtimePaths,
        prootExecutor = prootExecutor,
    )
    val cliRepository = CliRepository(prootExecutor)
    val systemMonitor = SystemMonitor(appContext)
    val localNetworkAddressMonitor = com.example.pocketdroid.data.LocalNetworkAddressMonitor(appContext)
}
