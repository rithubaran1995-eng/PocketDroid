package com.example.pocketdroid

import android.app.Application
import java.io.File

class PocketDroidApp : Application() {
    lateinit var container: PocketDroidContainer
        private set

    override fun onCreate() {
        super.onCreate()
        val prefs = AppPreferences(this)
        LogStore.attachFileLogger(
            RotatingFileLogger(
                logDir = File(filesDir, "logs"),
                baseFileName = RotatingFileLogger.DEFAULT_BASE_FILE_NAME,
                maxBytesPerFile = RotatingFileLogger.DEFAULT_MAX_BYTES_PER_FILE,
                maxFiles = RotatingFileLogger.DEFAULT_MAX_FILES,
                memoryOnly = prefs.logsInMemoryOnly,
            )
        )
        com.example.pocketdroid.runtime.ProcessManager.configurePidDir(File(filesDir, "pids"))
        ModuleRegistry.init(this)
        container = PocketDroidContainer(this)
    }
}
