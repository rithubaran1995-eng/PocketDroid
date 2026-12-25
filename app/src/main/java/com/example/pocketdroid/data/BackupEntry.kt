package com.example.pocketdroid.data

enum class BackupLocation {
    INTERNAL,
    PHONE_FOLDER,
}

data class BackupEntry(
    val id: String,
    val fileName: String,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val location: BackupLocation,
    val alpinePath: String? = null,
    val documentUri: String? = null,
)
