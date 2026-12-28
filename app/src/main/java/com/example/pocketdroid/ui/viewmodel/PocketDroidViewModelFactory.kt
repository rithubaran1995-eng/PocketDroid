package com.example.pocketdroid.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.example.pocketdroid.PocketDroidContainer

class PocketDroidViewModelFactory(
    private val container: PocketDroidContainer,
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        return when {
            modelClass.isAssignableFrom(DashboardViewModel::class.java) -> DashboardViewModel(
                runtimeRepository = container.runtimeRepository,
                supervisorRepository = container.supervisorRepository,
                modulesRepository = container.modulesRepository,
                systemMonitor = container.systemMonitor,
                localNetworkAddressMonitor = container.localNetworkAddressMonitor,
                settingsRepository = container.settingsRepository,
            ) as T
            modelClass.isAssignableFrom(ModulesViewModel::class.java) -> ModulesViewModel(
                modulesRepository = container.modulesRepository,
                supervisorRepository = container.supervisorRepository,
                settingsRepository = container.settingsRepository,
            ) as T
            modelClass.isAssignableFrom(LogsViewModel::class.java) -> LogsViewModel(
                logsRepository = container.logsRepository,
            ) as T
            modelClass.isAssignableFrom(SettingsViewModel::class.java) -> SettingsViewModel(
                settingsRepository = container.settingsRepository,
                supervisorRepository = container.supervisorRepository,
                runtimeRepository = container.runtimeRepository,
                modulesRepository = container.modulesRepository,
            ) as T
            modelClass.isAssignableFrom(CliViewModel::class.java) -> CliViewModel(
                cliRepository = container.cliRepository,
            ) as T
            modelClass.isAssignableFrom(FilesViewModel::class.java) -> FilesViewModel(
                filesRepository = container.filesRepository,
                settingsRepository = container.settingsRepository,
                runtimeRepository = container.runtimeRepository,
            ) as T
            else -> throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
        }
    }
}
