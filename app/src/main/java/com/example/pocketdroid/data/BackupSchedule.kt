package com.example.pocketdroid.data

enum class BackupSchedule(val label: String) {
    OFF("Off"),
    DAILY("Daily"),
    WEEKLY("Weekly"),
    ;

    companion object {
        fun fromStorageValue(raw: String?): BackupSchedule {
            return entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: OFF
        }
    }
}
