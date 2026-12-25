package com.example.pocketdroid.data

import android.content.Context
import androidx.core.net.toUri

data class BackupEntry(
    val id: String,
    val documentUri: String,
    val fileName: String,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
)

object BackupFolderPermissions {
    fun hasReadWritePermission(context: Context, uriString: String?): Boolean {
        if (uriString.isNullOrBlank()) return false
        return try {
            val target = uriString.toUri()
            context.applicationContext.contentResolver.persistedUriPermissions.any { perm ->
                perm.uri == target && perm.isReadPermission && perm.isWritePermission
            }
        } catch (_: Exception) {
            false
        }
    }
}
