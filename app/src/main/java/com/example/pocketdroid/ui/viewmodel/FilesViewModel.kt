package com.example.pocketdroid.ui.viewmodel

import android.net.Uri
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.pocketdroid.N8nModule
import com.example.pocketdroid.data.BackupEntry
import com.example.pocketdroid.data.BackupPreview
import com.example.pocketdroid.data.FilesRepository
import com.example.pocketdroid.data.RuntimeRepository
import com.example.pocketdroid.data.SettingsRepository
import com.example.pocketdroid.runtime.LargeOrBinaryFileException
import com.example.pocketdroid.runtime.RootfsEntry
import com.example.pocketdroid.runtime.RootfsFileManager
import com.example.pocketdroid.runtime.SqliteInspector
import com.example.pocketdroid.runtime.SqliteSnapshot
import com.example.pocketdroid.runtime.SqliteTableData
import com.example.pocketdroid.ui.model.EverydayPresentation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class CreateItemKind {
    FOLDER,
    FILE,
}

data class TextEditorState(
    val alpinePath: String,
    val fileName: String,
    val originalContent: String,
    val draftContent: String,
    val isSaving: Boolean = false,
) {
    val isDirty: Boolean
        get() = draftContent != originalContent
}

data class FileInfoPromptState(
    val entry: RootfsEntry,
    val reason: String,
)

data class SqliteInspectorState(
    val snapshot: SqliteSnapshot? = null,
    val fileName: String = "",
    val isLoading: Boolean = true,
    val selectedTableData: SqliteTableData? = null,
    val errorMessage: String? = null,
)

data class FilesUiState(
    val isLoading: Boolean = true,
    val isRootfsReady: Boolean = true,
    val developerMode: Boolean = false,
    val currentPath: String = EverydayPresentation.WORKFLOW_FILES_PATH,
    val entries: List<RootfsEntry> = emptyList(),
    val searchQuery: String = "",
    val showHidden: Boolean = false,
    val errorMessage: String? = null,
    val userMessage: String? = null,
    val editorState: TextEditorState? = null,
    val infoPrompt: FileInfoPromptState? = null,
    val propertiesTarget: RootfsEntry? = null,
    val createDialogKind: CreateItemKind? = null,
    val createNameDraft: String = "",
    val renameTarget: RootfsEntry? = null,
    val renameDraft: String = "",
    val deleteTarget: RootfsEntry? = null,
    val deleteConfirmDraft: String = "",
    val copyTextEvent: String? = null,
    val openInShellEvent: String? = null,
    val exportPathPending: String? = null,
    val launchExportEvent: String? = null,
    val exportZipPathPending: String? = null,
    val launchZipExportEvent: String? = null,
    val sqlitePromptTarget: RootfsEntry? = null,
    val sqliteInspector: SqliteInspectorState? = null,
    val backupEntries: List<BackupEntry> = emptyList(),
    val backupFolderUri: String? = null,
    val backupFolderLabel: String? = null,
    val isBackupFolderLinked: Boolean = false,
    val backupFolderPermissionRevoked: Boolean = false,
    val isBackingUp: Boolean = false,
    val isRestoring: Boolean = false,
    val isRunningWorkflowAction: Boolean = false,
    val isN8nInstalled: Boolean = true,
    val pendingRestore: BackupPreview? = null,
    val deleteBackupTarget: BackupEntry? = null,
) {
    val isCriticalDeleteTarget: Boolean
        get() = deleteTarget?.alpinePath?.let(RootfsFileManager::isCriticalDeletePath) == true

    val isBackupsView: Boolean
        get() = currentPath == EverydayPresentation.BACKUPS_VIRTUAL_PATH

    val isWorkflowsView: Boolean
        get() = FilesRepository.isWorkflowsDirectory(currentPath)

    val canRunWorkflowActions: Boolean
        get() = isRootfsReady && isN8nInstalled && !isRunningWorkflowAction && !isBackingUp && !isRestoring

    val filteredEntries: List<RootfsEntry>
        get() = EverydayPresentation.filterEntriesByName(entries, searchQuery)

    val filteredBackupEntries: List<BackupEntry>
        get() {
            val q = searchQuery.trim()
            if (q.isEmpty()) return backupEntries
            return backupEntries.filter { it.fileName.contains(q, ignoreCase = true) }
        }
}

class FilesViewModel(
    private val filesRepository: FilesRepository,
    private val settingsRepository: SettingsRepository,
    private val runtimeRepository: RuntimeRepository? = null,
) : ViewModel() {

    private val initialDevMode = settingsRepository.settings.value.developerMode
    private val _uiState = MutableStateFlow(
        FilesUiState(
            developerMode = initialDevMode,
            showHidden = false,
            currentPath = EverydayPresentation.WORKFLOW_FILES_PATH,
        )
    )
    val uiState: StateFlow<FilesUiState> = _uiState.asStateFlow()

    init {
        var lastBackupFolderUri = settingsRepository.settings.value.backupFolderUri
        viewModelScope.launch {
            settingsRepository.settings.collect { settings ->
                val folderChanged = lastBackupFolderUri != settings.backupFolderUri
                lastBackupFolderUri = settings.backupFolderUri
                val hasPerm = withContext(Dispatchers.IO) {
                    settingsRepository.hasBackupFolderPermission(settings.backupFolderUri)
                }
                val revoked = !settings.backupFolderUri.isNullOrBlank() && !hasPerm
                _uiState.update { current ->
                    current.copy(
                        developerMode = settings.developerMode,
                        backupFolderUri = settings.backupFolderUri,
                        backupFolderLabel = settings.backupFolderLabel,
                        isBackupFolderLinked = !settings.backupFolderUri.isNullOrBlank() && hasPerm,
                        backupFolderPermissionRevoked = revoked,
                    )
                }
                if (folderChanged && _uiState.value.isBackupsView) {
                    refresh()
                }
            }
        }
        loadDirectory(EverydayPresentation.WORKFLOW_FILES_PATH, fallbackToMyFolder = true)
    }

    fun refresh() {
        loadDirectory(_uiState.value.currentPath)
    }

    fun refreshIfNotReady() {
        if (!_uiState.value.isRootfsReady) {
            loadDirectory(EverydayPresentation.WORKFLOW_FILES_PATH, fallbackToMyFolder = true)
        }
    }

    fun loadDirectory(alpinePath: String, fallbackToMyFolder: Boolean = false) {
        viewModelScope.launch {
            if (alpinePath == EverydayPresentation.BACKUPS_VIRTUAL_PATH) {
                val settings = settingsRepository.settings.value
                val uriRaw = settings.backupFolderUri
                val hasPerm = withContext(Dispatchers.IO) {
                    settingsRepository.hasBackupFolderPermission(uriRaw)
                }
                val revoked = !uriRaw.isNullOrBlank() && !hasPerm
                _uiState.update {
                    it.copy(
                        isLoading = true,
                        currentPath = EverydayPresentation.BACKUPS_VIRTUAL_PATH,
                        backupFolderUri = uriRaw,
                        backupFolderLabel = settings.backupFolderLabel,
                        isBackupFolderLinked = !uriRaw.isNullOrBlank() && hasPerm,
                        backupFolderPermissionRevoked = revoked,
                        errorMessage = null,
                    )
                }
                val backupsResult = if (!uriRaw.isNullOrBlank() && hasPerm) {
                    filesRepository.listBackups(uriRaw)
                } else {
                    Result.success(emptyList())
                }
                _uiState.update { state ->
                    backupsResult.fold(
                        onSuccess = { backups ->
                            state.copy(
                                isLoading = false,
                                currentPath = EverydayPresentation.BACKUPS_VIRTUAL_PATH,
                                backupEntries = backups,
                                entries = emptyList(),
                                searchQuery = if (state.currentPath != alpinePath) "" else state.searchQuery,
                                errorMessage = null,
                            )
                        },
                        onFailure = { err ->
                            state.copy(
                                isLoading = false,
                                currentPath = EverydayPresentation.BACKUPS_VIRTUAL_PATH,
                                backupEntries = emptyList(),
                                entries = emptyList(),
                                backupFolderPermissionRevoked = err is SecurityException,
                                isBackupFolderLinked = if (err is SecurityException) false else state.isBackupFolderLinked,
                                errorMessage = err.message ?: "Unable to read backup folder",
                            )
                        },
                    )
                }
                return@launch
            }
            val ready = filesRepository.isRootfsReady()
            val n8nInstalled = filesRepository.isN8nInstalled()
            if (!ready) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        isRootfsReady = false,
                        isN8nInstalled = false,
                        entries = emptyList(),
                        errorMessage = null,
                    )
                }
                return@launch
            }
            _uiState.update {
                it.copy(
                    isLoading = true,
                    isRootfsReady = true,
                    isN8nInstalled = n8nInstalled,
                    errorMessage = null,
                )
            }
            val result = filesRepository.listDirectory(alpinePath, _uiState.value.showHidden)
            if (result.isFailure && fallbackToMyFolder && alpinePath != EverydayPresentation.MY_FOLDER_PATH) {
                val fallback = filesRepository.listDirectory(
                    EverydayPresentation.MY_FOLDER_PATH,
                    _uiState.value.showHidden,
                )
                _uiState.update { state ->
                    fallback.fold(
                        onSuccess = { list ->
                            state.copy(
                                isLoading = false,
                                currentPath = EverydayPresentation.MY_FOLDER_PATH,
                                entries = list,
                                searchQuery = "",
                                errorMessage = null,
                            )
                        },
                        onFailure = { err ->
                            state.copy(
                                isLoading = false,
                                errorMessage = err.message ?: "Unable to open folder",
                            )
                        },
                    )
                }
                return@launch
            }
            _uiState.update { state ->
                result.fold(
                    onSuccess = { list ->
                        state.copy(
                            isLoading = false,
                            currentPath = alpinePath,
                            entries = list,
                            searchQuery = if (state.currentPath != alpinePath) "" else state.searchQuery,
                            errorMessage = null,
                        )
                    },
                    onFailure = { err ->
                        state.copy(
                            isLoading = false,
                            errorMessage = err.message ?: "Unable to list $alpinePath",
                        )
                    },
                )
            }
        }
    }

    fun onSearchQueryChanged(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun onShowProperties(entry: RootfsEntry) {
        _uiState.update { it.copy(propertiesTarget = entry) }
    }

    fun onDismissProperties() {
        _uiState.update { it.copy(propertiesTarget = null) }
    }

    fun onNavigateUp() {
        val parent = filesRepository.parentPath(_uiState.value.currentPath)
        loadDirectory(parent)
    }

    fun onToggleShowHidden() {
        val next = !_uiState.value.showHidden
        _uiState.update { it.copy(showHidden = next) }
        loadDirectory(_uiState.value.currentPath)
    }

    fun onEntryClicked(entry: RootfsEntry) {
        when {
            entry.isDirectory -> loadDirectory(entry.alpinePath)
            entry.isSymlink -> {
                _uiState.update {
                    it.copy(
                        infoPrompt = FileInfoPromptState(
                            entry = entry,
                            reason = "Symlink pointing to ${entry.symlinkTarget ?: "(unknown)"}",
                        ),
                    )
                }
            }
            SqliteInspector.isSqliteFileName(entry.name) -> {
                _uiState.update { it.copy(sqlitePromptTarget = entry) }
            }
            else -> onEditFile(entry)
        }
    }

    fun onDismissSqlitePrompt() {
        _uiState.update { it.copy(sqlitePromptTarget = null) }
    }

    fun onOpenSqliteInspector(entry: RootfsEntry) {
        closeActiveSnapshot()
        _uiState.update {
            it.copy(
                sqlitePromptTarget = null,
                sqliteInspector = SqliteInspectorState(
                    fileName = entry.name,
                    isLoading = true,
                ),
            )
        }
        viewModelScope.launch {
            val result = filesRepository.openSqliteSnapshot(entry.alpinePath)
            _uiState.update { state ->
                result.fold(
                    onSuccess = { snapshot ->
                        state.copy(
                            sqliteInspector = SqliteInspectorState(
                                snapshot = snapshot,
                                fileName = entry.name,
                                isLoading = false,
                            ),
                        )
                    },
                    onFailure = { err ->
                        state.copy(
                            sqliteInspector = SqliteInspectorState(
                                fileName = entry.name,
                                isLoading = false,
                                errorMessage = err.message ?: "Unable to open database",
                            ),
                        )
                    },
                )
            }
        }
    }

    fun onSelectSqliteTable(tableName: String) {
        val inspector = _uiState.value.sqliteInspector ?: return
        val snapshot = inspector.snapshot ?: return
        _uiState.update {
            it.copy(sqliteInspector = inspector.copy(isLoading = true, errorMessage = null))
        }
        viewModelScope.launch {
            val result = filesRepository.readSqliteTableRows(snapshot, tableName)
            _uiState.update { state ->
                val current = state.sqliteInspector ?: return@update state
                result.fold(
                    onSuccess = { data ->
                        state.copy(
                            sqliteInspector = current.copy(
                                isLoading = false,
                                selectedTableData = data,
                                errorMessage = null,
                            ),
                        )
                    },
                    onFailure = { err ->
                        state.copy(
                            sqliteInspector = current.copy(
                                isLoading = false,
                                errorMessage = err.message ?: "Unable to read table $tableName",
                            ),
                        )
                    },
                )
            }
        }
    }

    fun onSqliteBackToTables() {
        _uiState.update { state ->
            val current = state.sqliteInspector ?: return@update state
            state.copy(
                sqliteInspector = current.copy(
                    selectedTableData = null,
                    errorMessage = null,
                ),
            )
        }
    }

    fun onDismissSqliteInspector() {
        closeActiveSnapshot()
        _uiState.update { it.copy(sqliteInspector = null) }
    }

    private fun closeActiveSnapshot() {
        val snapshot = _uiState.value.sqliteInspector?.snapshot
        if (snapshot != null) {
            filesRepository.closeSqliteSnapshot(snapshot)
        }
    }

    override fun onCleared() {
        closeActiveSnapshot()
    }

    fun onEditFile(entry: RootfsEntry) {
        if (entry.isDirectory) return
        viewModelScope.launch {
            val result = filesRepository.readTextFile(entry.alpinePath)
            _uiState.update { state ->
                result.fold(
                    onSuccess = { text ->
                        state.copy(
                            editorState = TextEditorState(
                                alpinePath = entry.alpinePath,
                                fileName = entry.name,
                                originalContent = text,
                                draftContent = text,
                            ),
                        )
                    },
                    onFailure = { err ->
                        if (err is LargeOrBinaryFileException) {
                            state.copy(
                                infoPrompt = FileInfoPromptState(
                                    entry = entry,
                                    reason = err.message ?: "Cannot open file as text.",
                                ),
                            )
                        } else {
                            state.copy(errorMessage = err.message ?: "Failed to read ${entry.name}")
                        }
                    },
                )
            }
        }
    }

    fun onEditorDraftChanged(text: String) {
        _uiState.update { state ->
            state.copy(editorState = state.editorState?.copy(draftContent = text))
        }
    }

    fun onSaveEditor() {
        val editor = _uiState.value.editorState ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(editorState = editor.copy(isSaving = true)) }
            val result = filesRepository.writeTextFile(editor.alpinePath, editor.draftContent)
            _uiState.update { state ->
                result.fold(
                    onSuccess = {
                        state.copy(
                            editorState = null,
                            userMessage = "Saved ${editor.fileName}",
                        )
                    },
                    onFailure = { err ->
                        state.copy(
                            editorState = editor.copy(isSaving = false),
                            errorMessage = err.message ?: "Failed to save ${editor.fileName}",
                        )
                    },
                )
            }
            if (result.isSuccess) refresh()
        }
    }

    fun onDismissEditor() {
        _uiState.update { it.copy(editorState = null) }
    }

    fun onDismissInfoPrompt() {
        _uiState.update { it.copy(infoPrompt = null) }
    }

    fun onOpenCreateDialog(kind: CreateItemKind) {
        _uiState.update {
            it.copy(
                createDialogKind = kind,
                createNameDraft = "",
            )
        }
    }

    fun onCreateNameDraftChanged(text: String) {
        _uiState.update { it.copy(createNameDraft = text) }
    }

    fun onConfirmCreate() {
        val state = _uiState.value
        val kind = state.createDialogKind ?: return
        val name = state.createNameDraft.trim()
        if (name.isEmpty()) return
        viewModelScope.launch {
            val result = when (kind) {
                CreateItemKind.FOLDER -> filesRepository.createDirectory(state.currentPath, name)
                CreateItemKind.FILE -> filesRepository.createFile(state.currentPath, name)
            }
            _uiState.update { current ->
                result.fold(
                    onSuccess = {
                        current.copy(
                            createDialogKind = null,
                            createNameDraft = "",
                            userMessage = if (kind == CreateItemKind.FOLDER) {
                                "Created folder $name"
                            } else {
                                "Created file $name"
                            },
                        )
                    },
                    onFailure = { err ->
                        current.copy(
                            createDialogKind = null,
                            errorMessage = err.message ?: "Create failed",
                        )
                    },
                )
            }
            if (result.isSuccess) refresh()
        }
    }

    fun onDismissCreateDialog() {
        _uiState.update { it.copy(createDialogKind = null, createNameDraft = "") }
    }

    fun onOpenRenameDialog(entry: RootfsEntry) {
        _uiState.update {
            it.copy(
                renameTarget = entry,
                renameDraft = entry.name,
            )
        }
    }

    fun onRenameDraftChanged(text: String) {
        _uiState.update { it.copy(renameDraft = text) }
    }

    fun onConfirmRename() {
        val state = _uiState.value
        val target = state.renameTarget ?: return
        val newName = state.renameDraft.trim()
        if (newName.isEmpty() || newName == target.name) {
            _uiState.update { it.copy(renameTarget = null) }
            return
        }
        viewModelScope.launch {
            val result = filesRepository.rename(target.alpinePath, newName)
            _uiState.update { current ->
                result.fold(
                    onSuccess = {
                        current.copy(
                            renameTarget = null,
                            userMessage = "Renamed to $newName",
                        )
                    },
                    onFailure = { err ->
                        current.copy(
                            renameTarget = null,
                            errorMessage = err.message ?: "Rename failed",
                        )
                    },
                )
            }
            if (result.isSuccess) refresh()
        }
    }

    fun onDismissRenameDialog() {
        _uiState.update { it.copy(renameTarget = null, renameDraft = "") }
    }

    fun onRequestDelete(entry: RootfsEntry) {
        _uiState.update { it.copy(deleteTarget = entry, deleteConfirmDraft = "") }
    }

    fun onDeleteConfirmDraftChanged(text: String) {
        _uiState.update { it.copy(deleteConfirmDraft = text) }
    }

    fun onConfirmDelete() {
        val state = _uiState.value
        val target = state.deleteTarget ?: return
        if (state.isCriticalDeleteTarget && state.deleteConfirmDraft != "delete") return
        viewModelScope.launch {
            val result = filesRepository.delete(target.alpinePath)
            _uiState.update { current ->
                result.fold(
                    onSuccess = {
                        current.copy(
                            deleteTarget = null,
                            deleteConfirmDraft = "",
                            userMessage = "Deleted ${target.name}",
                        )
                    },
                    onFailure = { err ->
                        current.copy(
                            deleteTarget = null,
                            deleteConfirmDraft = "",
                            errorMessage = err.message ?: "Delete failed",
                        )
                    },
                )
            }
            if (result.isSuccess) refresh()
        }
    }

    fun onDismissDeleteDialog() {
        _uiState.update { it.copy(deleteTarget = null, deleteConfirmDraft = "") }
    }

    fun onImportFromUri(uri: Uri) {
        val dir = _uiState.value.currentPath
        viewModelScope.launch {
            val result = filesRepository.importFromUri(dir, uri)
            _uiState.update { current ->
                result.fold(
                    onSuccess = { createdPath ->
                        val name = createdPath.substringAfterLast('/')
                        current.copy(userMessage = "Imported $name")
                    },
                    onFailure = { err ->
                        current.copy(errorMessage = err.message ?: "Import failed")
                    },
                )
            }
            if (result.isSuccess) refresh()
        }
    }

    fun onRequestExport(entry: RootfsEntry) {
        if (entry.isDirectory) return
        _uiState.update {
            it.copy(
                infoPrompt = null,
                exportPathPending = entry.alpinePath,
                launchExportEvent = entry.name,
            )
        }
    }

    fun onExportLaunchConsumed() {
        _uiState.update { it.copy(launchExportEvent = null) }
    }

    fun onExportToUri(uri: Uri?) {
        val path = _uiState.value.exportPathPending
        _uiState.update { it.copy(exportPathPending = null) }
        if (uri == null || path == null) return
        viewModelScope.launch {
            val result = filesRepository.exportToUri(path, uri)
            _uiState.update { current ->
                result.fold(
                    onSuccess = { current.copy(userMessage = "Exported ${path.substringAfterLast('/')}") },
                    onFailure = { err -> current.copy(errorMessage = err.message ?: "Export failed") },
                )
            }
        }
    }

    fun onRequestExportZip(alpinePath: String) {
        val normalized = alpinePath.trimEnd('/').ifEmpty { "/" }
        val baseName = if (normalized == "/") "alpine-root" else normalized.substringAfterLast('/')
        _uiState.update {
            it.copy(
                exportZipPathPending = normalized,
                launchZipExportEvent = "$baseName.zip",
            )
        }
    }

    fun onZipExportLaunchConsumed() {
        _uiState.update { it.copy(launchZipExportEvent = null) }
    }

    fun onExportZipToUri(uri: Uri?) {
        val path = _uiState.value.exportZipPathPending
        _uiState.update { it.copy(exportZipPathPending = null) }
        if (uri == null || path == null) return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }
            val result = filesRepository.exportFolderAsZipToUri(path, uri)
            _uiState.update { current ->
                result.fold(
                    onSuccess = { count ->
                        current.copy(
                            isLoading = false,
                            userMessage = "Exported $count file(s) as ZIP",
                        )
                    },
                    onFailure = { err ->
                        current.copy(
                            isLoading = false,
                            errorMessage = err.message ?: "ZIP export failed",
                        )
                    },
                )
            }
        }
    }

    fun onCopyPath(alpinePath: String) {
        _uiState.update { it.copy(copyTextEvent = alpinePath) }
    }

    fun onBackupFolderSelected(uri: Uri, displayLabel: String) {
        viewModelScope.launch {
            settingsRepository.setBackupFolder(uri.toString(), displayLabel)
            _uiState.update {
                it.copy(userMessage = "Backup folder linked: $displayLabel")
            }
            if (_uiState.value.isBackupsView) {
                refresh()
            }
        }
    }

    fun onCreateBackupNow() {
        val repo = runtimeRepository ?: return
        if (_uiState.value.isBackingUp || _uiState.value.isRestoring) return
        val folderUri = _uiState.value.backupFolderUri
        if (folderUri.isNullOrBlank() || !_uiState.value.isBackupFolderLinked) {
            _uiState.update {
                it.copy(errorMessage = "Choose a phone backup folder first.")
            }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isBackingUp = true, errorMessage = null) }
            val result = repo.exportAppDataBackupToTree(
                treeUri = folderUri.toUri(),
                pruneMaxKeep = null,
            )
            _uiState.update { current ->
                result.fold(
                    onSuccess = { summary ->
                        current.copy(
                            isBackingUp = false,
                            userMessage = "Saved ${summary.fileName} to phone folder",
                        )
                    },
                    onFailure = { err ->
                        current.copy(
                            isBackingUp = false,
                            errorMessage = err.message ?: "Backup failed",
                        )
                    },
                )
            }
            if (result.isSuccess && _uiState.value.isBackupsView) {
                refresh()
            }
        }
    }

    fun onInspectBackupEntry(entry: BackupEntry) {
        val repo = runtimeRepository ?: return
        if (_uiState.value.isBackingUp || _uiState.value.isRestoring) return
        viewModelScope.launch {
            _uiState.update { it.copy(isRestoring = true, errorMessage = null) }
            val result = repo.inspectBackupFromUri(entry.documentUri.toUri())
            _uiState.update { current ->
                result.fold(
                    onSuccess = { preview ->
                        current.copy(
                            isRestoring = false,
                            pendingRestore = preview,
                        )
                    },
                    onFailure = { err ->
                        current.copy(
                            isRestoring = false,
                            errorMessage = err.message ?: "Unable to read backup archive",
                        )
                    },
                )
            }
        }
    }

    fun onImportBackupFromPhoneUri(uri: Uri) {
        val repo = runtimeRepository ?: return
        if (_uiState.value.isBackingUp || _uiState.value.isRestoring) return
        viewModelScope.launch {
            _uiState.update { it.copy(isRestoring = true, errorMessage = null) }
            val result = repo.inspectBackupFromUri(uri)
            _uiState.update { current ->
                result.fold(
                    onSuccess = { preview ->
                        current.copy(isRestoring = false, pendingRestore = preview)
                    },
                    onFailure = { err ->
                        current.copy(
                            isRestoring = false,
                            errorMessage = err.message ?: "Unable to read selected backup",
                        )
                    },
                )
            }
        }
    }

    fun onCancelBackupRestore() {
        runtimeRepository?.clearPendingImport()
        _uiState.update { it.copy(pendingRestore = null) }
    }

    fun onConfirmBackupRestore() {
        val repo = runtimeRepository ?: return
        val preview = _uiState.value.pendingRestore ?: return
        if (!preview.hasN8nData) {
            _uiState.update {
                it.copy(
                    pendingRestore = null,
                    errorMessage = "This backup does not contain valid n8n app data.",
                )
            }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isRestoring = true, pendingRestore = null, errorMessage = null) }
            val result = repo.applyPendingImport()
            _uiState.update { current ->
                result.fold(
                    onSuccess = { summary ->
                        val scope = if (summary.restoredWorkflowFiles) {
                            "n8n data + workflow files"
                        } else {
                            "n8n data"
                        }
                        current.copy(
                            isRestoring = false,
                            userMessage = "Restored $scope (settings unchanged)",
                        )
                    },
                    onFailure = { err ->
                        current.copy(
                            isRestoring = false,
                            errorMessage = err.message ?: "Restore failed",
                        )
                    },
                )
            }
            if (result.isSuccess) refresh()
        }
    }

    fun onExportAllWorkflows() {
        val state = _uiState.value
        if (state.isRunningWorkflowAction || state.isBackingUp || state.isRestoring) return
        if (!filesRepository.isRootfsReady()) {
            _uiState.update { it.copy(errorMessage = "Set up your server on Home before exporting workflows.") }
            return
        }
        if (!filesRepository.isN8nInstalled()) {
            _uiState.update {
                it.copy(
                    isN8nInstalled = false,
                    errorMessage = "Install n8n before exporting workflows.",
                )
            }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isRunningWorkflowAction = true, isN8nInstalled = true, errorMessage = null) }
            val result = filesRepository.exportAllWorkflows()
            _uiState.update { current ->
                result.fold(
                    onSuccess = { savedName ->
                        current.copy(
                            isRunningWorkflowAction = false,
                            userMessage = "Exported all workflows to $savedName",
                        )
                    },
                    onFailure = { err ->
                        current.copy(
                            isRunningWorkflowAction = false,
                            errorMessage = err.message ?: "Workflow export failed",
                        )
                    },
                )
            }
            if (result.isSuccess) refresh()
        }
    }

    fun onImportWorkflowFile(entry: RootfsEntry) {
        val state = _uiState.value
        if (state.isRunningWorkflowAction || state.isBackingUp || state.isRestoring) return
        if (!filesRepository.isRootfsReady()) {
            _uiState.update { it.copy(errorMessage = "Set up your server on Home before importing workflows.") }
            return
        }
        if (!filesRepository.isN8nInstalled()) {
            _uiState.update {
                it.copy(
                    isN8nInstalled = false,
                    errorMessage = "Install n8n before importing workflows.",
                )
            }
            return
        }
        val safeName = N8nModule.sanitizeWorkflowExportFileName(entry.name)
        if (safeName == null) {
            _uiState.update { it.copy(errorMessage = "Invalid workflow JSON filename: ${entry.name}") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isRunningWorkflowAction = true, isN8nInstalled = true, errorMessage = null) }
            val result = filesRepository.importWorkflowFromFile(safeName)
            _uiState.update { current ->
                result.fold(
                    onSuccess = { importedName ->
                        current.copy(
                            isRunningWorkflowAction = false,
                            userMessage = "Imported workflows from $importedName",
                        )
                    },
                    onFailure = { err ->
                        current.copy(
                            isRunningWorkflowAction = false,
                            errorMessage = err.message ?: "Workflow import failed",
                        )
                    },
                )
            }
        }
    }

    fun onRequestDeleteBackup(entry: BackupEntry) {
        _uiState.update { it.copy(deleteBackupTarget = entry) }
    }

    fun onDismissDeleteBackup() {
        _uiState.update { it.copy(deleteBackupTarget = null) }
    }

    fun onConfirmDeleteBackup() {
        val target = _uiState.value.deleteBackupTarget ?: return
        viewModelScope.launch {
            val result = filesRepository.deleteBackupEntry(target)
            _uiState.update { current ->
                result.fold(
                    onSuccess = {
                        current.copy(
                            deleteBackupTarget = null,
                            userMessage = "Deleted ${target.fileName}",
                        )
                    },
                    onFailure = { err ->
                        current.copy(
                            deleteBackupTarget = null,
                            errorMessage = err.message ?: "Delete failed",
                        )
                    },
                )
            }
            if (result.isSuccess) refresh()
        }
    }

    fun onCopyEventConsumed() {
        _uiState.update { it.copy(copyTextEvent = null) }
    }

    fun onOpenCurrentInShell() {
        _uiState.update { it.copy(openInShellEvent = it.currentPath) }
    }

    fun onOpenInShellConsumed() {
        _uiState.update { it.copy(openInShellEvent = null) }
    }

    fun onMessageConsumed() {
        _uiState.update { it.copy(userMessage = null) }
    }

    fun onErrorDismissed() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    companion object {
        val QUICK_JUMP_PATHS: List<String> = RootfsFileManager.QUICK_JUMP_PATHS
    }
}
