package com.example.pocketdroid.data

import com.example.pocketdroid.LogStore
import kotlinx.coroutines.flow.StateFlow

class LogsRepository {
    val entries: StateFlow<List<LogStore.LogEntry>> = LogStore.entries

    fun clear() {
        LogStore.clear()
    }
}
