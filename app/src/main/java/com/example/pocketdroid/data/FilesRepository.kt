package com.example.pocketdroid.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.example.pocketdroid.runtime.RootfsEntry
import com.example.pocketdroid.runtime.RootfsFileManager
import com.example.pocketdroid.runtime.RuntimePaths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

class FilesRepository(
    context: Context,
    private val paths: RuntimePaths = RuntimePaths(context),
    private val fileManager: RootfsFileManager = RootfsFileManager(paths.rootfsDir),
) {
    private val contentResolver = context.applicationContext.contentResolver

    fun isRootfsReady(): Boolean = paths.isRootfsInstalled()

    fun parentPath(alpinePath: String): String = fileManager.parentAlpinePath(alpinePath)

    suspend fun listDirectory(
        alpinePath: String,
        showHidden: Boolean,
    ): Result<List<RootfsEntry>> = withContext(Dispatchers.IO) {
        fileManager.listDirectory(alpinePath, showHidden)
    }

    suspend fun createDirectory(
        parentAlpinePath: String,
        name: String,
    ): Result<String> = withContext(Dispatchers.IO) {
        fileManager.createDirectory(parentAlpinePath, name)
    }

    suspend fun createFile(
        parentAlpinePath: String,
        name: String,
    ): Result<String> = withContext(Dispatchers.IO) {
        fileManager.createFile(parentAlpinePath, name)
    }

    suspend fun rename(
        alpinePath: String,
        newName: String,
    ): Result<String> = withContext(Dispatchers.IO) {
        fileManager.rename(alpinePath, newName)
    }

    suspend fun delete(alpinePath: String): Result<Unit> = withContext(Dispatchers.IO) {
        fileManager.delete(alpinePath)
    }

    suspend fun readTextFile(alpinePath: String): Result<String> = withContext(Dispatchers.IO) {
        fileManager.readTextFile(alpinePath)
    }

    suspend fun writeTextFile(
        alpinePath: String,
        content: String,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        fileManager.writeTextFile(alpinePath, content)
    }

    suspend fun importFromUri(
        parentAlpinePath: String,
        uri: Uri,
    ): Result<String> = withContext(Dispatchers.IO) {
        val displayName = resolveDisplayName(uri) ?: "imported_file"
        val stream = contentResolver.openInputStream(uri)
            ?: return@withContext Result.failure(IOException("Unable to open selected file"))
        stream.use { input ->
            fileManager.importFromStream(parentAlpinePath, displayName, input)
        }
    }

    suspend fun exportToUri(
        alpinePath: String,
        uri: Uri,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val stream = contentResolver.openOutputStream(uri)
            ?: return@withContext Result.failure(IOException("Unable to open destination file"))
        stream.use { output ->
            fileManager.exportToStream(alpinePath, output)
        }
    }

    private fun resolveDisplayName(uri: Uri): String? {
        return try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx) else null
                } else {
                    null
                }
            }
        } catch (_: Exception) {
            null
        } ?: uri.lastPathSegment?.substringAfterLast('/')
    }
}
