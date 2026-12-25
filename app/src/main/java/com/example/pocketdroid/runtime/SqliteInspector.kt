package com.example.pocketdroid.runtime

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID

data class SqliteTableInfo(
    val name: String,
    val rowCount: Long,
)

data class SqliteTableData(
    val tableName: String,
    val columns: List<String>,
    val rows: List<List<String>>,
    val truncated: Boolean,
)

data class SqliteSnapshot(
    val snapshotDir: File,
    val databaseFile: File,
    val displayName: String,
    val tables: List<SqliteTableInfo>,
)

/**
 * Snapshot-based read-only SQLite inspector using Android's built-in SQLiteDatabase.
 * Always copies the target DB (and optional -wal/-shm sidecars) into a private cache snapshot
 * so inspecting a live n8n database never blocks or modifies it.
 */
object SqliteInspector {

    const val DEFAULT_ROW_LIMIT = 50
    private const val MAX_CELL_CHARS = 200
    private const val IO_BUFFER_SIZE = 32 * 1024

    fun isSqliteFileName(name: String): Boolean {
        val lower = name.lowercase()
        return lower.endsWith(".sqlite") ||
            lower.endsWith(".sqlite3") ||
            lower.endsWith(".db")
    }

    fun openSnapshot(
        sourceFile: File,
        cacheBaseDir: File,
        displayName: String = sourceFile.name,
    ): SqliteSnapshot {
        if (!sourceFile.isFile) {
            throw IOException("Database file not found: ${sourceFile.name}")
        }
        val inspectRoot = File(cacheBaseDir, "sqlite-inspect")
        inspectRoot.mkdirs()
        val snapshotDir = File(inspectRoot, UUID.randomUUID().toString())
        if (!snapshotDir.mkdirs()) {
            throw IOException("Unable to create temporary inspection directory")
        }

        try {
            val destDb = File(snapshotDir, sourceFile.name)
            copyFile(sourceFile, destDb)
            for (suffix in listOf("-wal", "-shm")) {
                val sidecar = File(sourceFile.parentFile, "${sourceFile.name}$suffix")
                if (sidecar.isFile) {
                    copyFile(sidecar, File(snapshotDir, "${sourceFile.name}$suffix"))
                }
            }

            val tables = SQLiteDatabase.openDatabase(
                destDb.absolutePath,
                null,
                SQLiteDatabase.OPEN_READONLY,
            ).use { db ->
                queryTables(db)
            }

            return SqliteSnapshot(
                snapshotDir = snapshotDir,
                databaseFile = destDb,
                displayName = displayName,
                tables = tables,
            )
        } catch (e: Exception) {
            snapshotDir.deleteRecursively()
            throw e
        }
    }

    fun readTableRows(
        snapshot: SqliteSnapshot,
        tableName: String,
        limit: Int = DEFAULT_ROW_LIMIT,
    ): SqliteTableData {
        val safeLimit = limit.coerceIn(1, 200)
        val escaped = escapeIdentifier(tableName)
        return SQLiteDatabase.openDatabase(
            snapshot.databaseFile.absolutePath,
            null,
            SQLiteDatabase.OPEN_READONLY,
        ).use { db ->
            // Fetch limit + 1 to detect whether more rows exist.
            db.rawQuery("SELECT * FROM $escaped LIMIT ${safeLimit + 1}", null).use { cursor ->
                val columns = cursor.columnNames.toList()
                val rows = mutableListOf<List<String>>()
                var truncated = false
                while (cursor.moveToNext()) {
                    if (rows.size >= safeLimit) {
                        truncated = true
                        break
                    }
                    rows.add(
                        List(columns.size) { colIndex ->
                            formatCursorValue(cursor, colIndex)
                        }
                    )
                }
                SqliteTableData(
                    tableName = tableName,
                    columns = columns,
                    rows = rows,
                    truncated = truncated,
                )
            }
        }
    }

    fun closeSnapshot(snapshot: SqliteSnapshot?) {
        if (snapshot == null) return
        runCatching { snapshot.snapshotDir.deleteRecursively() }
    }

    private fun queryTables(db: SQLiteDatabase): List<SqliteTableInfo> {
        val names = mutableListOf<String>()
        db.rawQuery(
            "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' ORDER BY name ASC",
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                names.add(cursor.getString(0))
            }
        }
        return names.map { name ->
            val count = try {
                db.rawQuery("SELECT COUNT(*) FROM ${escapeIdentifier(name)}", null).use { cursor ->
                    if (cursor.moveToFirst()) cursor.getLong(0) else 0L
                }
            } catch (_: Exception) {
                -1L
            }
            SqliteTableInfo(name = name, rowCount = count)
        }
    }

    private fun formatCursorValue(cursor: Cursor, colIndex: Int): String {
        return when (cursor.getType(colIndex)) {
            Cursor.FIELD_TYPE_NULL -> "NULL"
            Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(colIndex).toString()
            Cursor.FIELD_TYPE_FLOAT -> cursor.getDouble(colIndex).toString()
            Cursor.FIELD_TYPE_BLOB -> "<BLOB ${cursor.getBlob(colIndex).size} bytes>"
            else -> {
                val raw = cursor.getString(colIndex) ?: ""
                if (raw.length > MAX_CELL_CHARS) "${raw.take(MAX_CELL_CHARS)}…" else raw
            }
        }
    }

    private fun escapeIdentifier(identifier: String): String {
        return "\"${identifier.replace("\"", "\"\"")}\""
    }

    private fun copyFile(src: File, dst: File) {
        FileInputStream(src).use { input ->
            FileOutputStream(dst).use { output ->
                input.copyTo(output, bufferSize = IO_BUFFER_SIZE)
            }
        }
    }
}
