package com.example.pocketdroid.runtime

data class CsvTablePreview(
    val headers: List<String>,
    val rows: List<List<String>>,
    val truncated: Boolean,
)

object CsvPreviewParser {
    const val MAX_PREVIEW_ROWS = 200
    const val MAX_PREVIEW_COLUMNS = 50

    fun isTabularFileName(fileName: String): Boolean {
        val lower = fileName.trim().lowercase()
        return lower.endsWith(".csv") || lower.endsWith(".tsv")
    }

    fun parse(
        content: String,
        fileName: String,
        maxRows: Int = MAX_PREVIEW_ROWS,
        maxColumns: Int = MAX_PREVIEW_COLUMNS,
    ): CsvTablePreview {
        val delimiter = if (fileName.trim().lowercase().endsWith(".tsv")) '\t' else ','
        val allRows = mutableListOf<List<String>>()
        var truncated = false
        var currentRow = mutableListOf<String>()
        val field = StringBuilder()
        var inQuotes = false
        var i = 0
        val len = content.length

        fun finishRow() {
            currentRow.add(field.toString())
            field.setLength(0)
            val isTrailingBlank = currentRow.size == 1 && currentRow[0].isEmpty()
            if (!isTrailingBlank) {
                val capped = if (currentRow.size > maxColumns) {
                    truncated = true
                    currentRow.take(maxColumns)
                } else {
                    currentRow.toList()
                }
                allRows.add(capped)
            }
            currentRow = mutableListOf()
        }

        while (i < len) {
            val ch = content[i]
            when {
                inQuotes -> {
                    if (ch == '"') {
                        if (i + 1 < len && content[i + 1] == '"') {
                            field.append('"')
                            i += 1
                        } else {
                            inQuotes = false
                        }
                    } else {
                        field.append(ch)
                    }
                }
                ch == '"' && field.isEmpty() -> {
                    inQuotes = true
                }
                ch == delimiter -> {
                    currentRow.add(field.toString())
                    field.setLength(0)
                }
                ch == '\r' -> {
                    if (i + 1 < len && content[i + 1] == '\n') {
                        i += 1
                    }
                    finishRow()
                    if (allRows.size >= maxRows + 1) {
                        if (i + 1 < len) truncated = true
                        break
                    }
                }
                ch == '\n' -> {
                    finishRow()
                    if (allRows.size >= maxRows + 1) {
                        if (i + 1 < len) truncated = true
                        break
                    }
                }
                else -> field.append(ch)
            }
            i += 1
        }

        if (allRows.size < maxRows + 1 && (field.isNotEmpty() || currentRow.isNotEmpty())) {
            finishRow()
        }

        if (allRows.isEmpty()) {
            return CsvTablePreview(headers = emptyList(), rows = emptyList(), truncated = false)
        }
        val headers = allRows.first()
        val body = allRows.drop(1)
        val finalRows = if (body.size > maxRows) {
            truncated = true
            body.take(maxRows)
        } else {
            body
        }
        return CsvTablePreview(
            headers = headers,
            rows = finalRows,
            truncated = truncated,
        )
    }
}
