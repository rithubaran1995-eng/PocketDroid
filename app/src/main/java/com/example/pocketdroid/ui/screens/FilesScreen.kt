package com.example.pocketdroid.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.automirrored.outlined.NoteAdd
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOff
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.FolderZip
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.UploadFile
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.pocketdroid.data.BackupEntry
import com.example.pocketdroid.data.BackupFormat
import com.example.pocketdroid.data.FilesRepository
import com.example.pocketdroid.runtime.CsvPreviewParser
import com.example.pocketdroid.runtime.RootfsEntry
import com.example.pocketdroid.runtime.RootfsFileManager
import com.example.pocketdroid.ui.components.BadgeTone
import com.example.pocketdroid.ui.components.EmptyStateCard
import com.example.pocketdroid.ui.components.ErrorBanner
import com.example.pocketdroid.ui.components.StatusBadge
import com.example.pocketdroid.ui.model.EverydayPresentation
import com.example.pocketdroid.ui.theme.MonospaceBodyStyle
import com.example.pocketdroid.ui.theme.PocketDroidTheme
import com.example.pocketdroid.ui.viewmodel.CreateItemKind
import com.example.pocketdroid.ui.viewmodel.FilesUiState
import com.example.pocketdroid.ui.viewmodel.FilesViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun FilesRoute(
    viewModel: FilesViewModel,
    onOpenInShell: (String) -> Unit,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            if (uiState.isBackupsView) {
                viewModel.onImportBackupFromPhoneUri(uri)
            } else {
                viewModel.onImportFromUri(uri)
            }
        }
    }

    val backupFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            runCatching { context.contentResolver.takePersistableUriPermission(uri, flags) }
            val label = uri.lastPathSegment
                ?.substringAfter(':')
                ?.ifBlank { null }
                ?: uri.toString()
            viewModel.onBackupFolderSelected(uri, label)
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        viewModel.onExportToUri(uri)
    }

    val exportZipLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri ->
        viewModel.onExportZipToUri(uri)
    }

    LaunchedEffect(uiState.launchExportEvent) {
        val suggestedName = uiState.launchExportEvent ?: return@LaunchedEffect
        exportLauncher.launch(suggestedName)
        viewModel.onExportLaunchConsumed()
    }

    LaunchedEffect(uiState.launchZipExportEvent) {
        val suggestedName = uiState.launchZipExportEvent ?: return@LaunchedEffect
        exportZipLauncher.launch(suggestedName)
        viewModel.onZipExportLaunchConsumed()
    }

    LaunchedEffect(uiState.copyTextEvent) {
        val text = uiState.copyTextEvent ?: return@LaunchedEffect
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        clipboard.setPrimaryClip(ClipData.newPlainText("File path", text))
        onShowMessage("Copied $text")
        viewModel.onCopyEventConsumed()
    }

    LaunchedEffect(uiState.openInShellEvent) {
        val path = uiState.openInShellEvent ?: return@LaunchedEffect
        onOpenInShell(path)
        viewModel.onOpenInShellConsumed()
    }

    LaunchedEffect(uiState.userMessage) {
        val msg = uiState.userMessage ?: return@LaunchedEffect
        onShowMessage(msg)
        viewModel.onMessageConsumed()
    }

    FilesContent(
        uiState = uiState,
        onNavigateTo = viewModel::loadDirectory,
        onNavigateUp = viewModel::onNavigateUp,
        onRefresh = viewModel::refresh,
        onToggleShowHidden = viewModel::onToggleShowHidden,
        onOpenInShell = viewModel::onOpenCurrentInShell,
        onSearchQueryChanged = viewModel::onSearchQueryChanged,
        onEntryClick = viewModel::onEntryClicked,
        onEditEntry = viewModel::onEditFile,
        onRenameEntry = viewModel::onOpenRenameDialog,
        onDeleteEntry = viewModel::onRequestDelete,
        onExportEntry = viewModel::onRequestExport,
        onExportZipFolder = viewModel::onRequestExportZip,
        onExportAllWorkflows = viewModel::onExportAllWorkflows,
        onImportWorkflowEntry = viewModel::onImportWorkflowFile,
        onOpenSqliteInspector = viewModel::onOpenSqliteInspector,
        onDismissSqlitePrompt = viewModel::onDismissSqlitePrompt,
        onSelectSqliteTable = viewModel::onSelectSqliteTable,
        onSqliteBackToTables = viewModel::onSqliteBackToTables,
        onDismissSqliteInspector = viewModel::onDismissSqliteInspector,
        onCreateBackupNow = viewModel::onCreateBackupNow,
        onChooseBackupFolder = { backupFolderLauncher.launch(null) },
        onInspectBackupEntry = viewModel::onInspectBackupEntry,
        onConfirmBackupRestore = viewModel::onConfirmBackupRestore,
        onCancelBackupRestore = viewModel::onCancelBackupRestore,
        onDeleteBackupEntry = viewModel::onRequestDeleteBackup,
        onConfirmDeleteBackup = viewModel::onConfirmDeleteBackup,
        onDismissDeleteBackup = viewModel::onDismissDeleteBackup,
        onCopyPath = { entry -> viewModel.onCopyPath(entry.alpinePath) },
        onShowProperties = viewModel::onShowProperties,
        onDismissProperties = viewModel::onDismissProperties,
        onNewFolder = { viewModel.onOpenCreateDialog(CreateItemKind.FOLDER) },
        onNewFile = { viewModel.onOpenCreateDialog(CreateItemKind.FILE) },
        onImportFile = { importLauncher.launch(arrayOf("*/*")) },
        onEditorDraftChanged = viewModel::onEditorDraftChanged,
        onSaveEditor = viewModel::onSaveEditor,
        onDismissEditor = viewModel::onDismissEditor,
        onDismissInfoPrompt = viewModel::onDismissInfoPrompt,
        onCreateNameDraftChanged = viewModel::onCreateNameDraftChanged,
        onConfirmCreate = viewModel::onConfirmCreate,
        onDismissCreate = viewModel::onDismissCreateDialog,
        onRenameDraftChanged = viewModel::onRenameDraftChanged,
        onConfirmRename = viewModel::onConfirmRename,
        onDismissRename = viewModel::onDismissRenameDialog,
        onConfirmDelete = viewModel::onConfirmDelete,
        onDismissDelete = viewModel::onDismissDeleteDialog,
        onDeleteConfirmDraftChanged = viewModel::onDeleteConfirmDraftChanged,
        onDismissError = viewModel::onErrorDismissed,
        modifier = modifier,
    )
}

@Composable
fun FilesContent(
    uiState: FilesUiState,
    onNavigateTo: (String) -> Unit,
    onNavigateUp: () -> Unit,
    onRefresh: () -> Unit,
    onToggleShowHidden: () -> Unit,
    onOpenInShell: () -> Unit,
    onEntryClick: (RootfsEntry) -> Unit,
    onEditEntry: (RootfsEntry) -> Unit,
    onRenameEntry: (RootfsEntry) -> Unit,
    onDeleteEntry: (RootfsEntry) -> Unit,
    onExportEntry: (RootfsEntry) -> Unit,
    onCopyPath: (RootfsEntry) -> Unit,
    onNewFolder: () -> Unit,
    onNewFile: () -> Unit,
    onImportFile: () -> Unit,
    onDismissError: () -> Unit,
    modifier: Modifier = Modifier,
    onExportZipFolder: (String) -> Unit = {},
    onExportAllWorkflows: () -> Unit = {},
    onImportWorkflowEntry: (RootfsEntry) -> Unit = {},
    onOpenSqliteInspector: (RootfsEntry) -> Unit = {},
    onDismissSqlitePrompt: () -> Unit = {},
    onSelectSqliteTable: (String) -> Unit = {},
    onSqliteBackToTables: () -> Unit = {},
    onDismissSqliteInspector: () -> Unit = {},
    onCreateBackupNow: () -> Unit = {},
    onChooseBackupFolder: () -> Unit = {},
    onInspectBackupEntry: (BackupEntry) -> Unit = {},
    onConfirmBackupRestore: () -> Unit = {},
    onCancelBackupRestore: () -> Unit = {},
    onDeleteBackupEntry: (BackupEntry) -> Unit = {},
    onConfirmDeleteBackup: () -> Unit = {},
    onDismissDeleteBackup: () -> Unit = {},
    onSearchQueryChanged: (String) -> Unit = {},
    onShowProperties: (RootfsEntry) -> Unit = {},
    onDismissProperties: () -> Unit = {},
    onEditorDraftChanged: (String) -> Unit = {},
    onSaveEditor: () -> Unit = {},
    onDismissEditor: () -> Unit = {},
    onDismissInfoPrompt: () -> Unit = {},
    onCreateNameDraftChanged: (String) -> Unit = {},
    onConfirmCreate: () -> Unit = {},
    onDismissCreate: () -> Unit = {},
    onRenameDraftChanged: (String) -> Unit = {},
    onConfirmRename: () -> Unit = {},
    onDismissRename: () -> Unit = {},
    onConfirmDelete: () -> Unit = {},
    onDismissDelete: () -> Unit = {},
    onDeleteConfirmDraftChanged: (String) -> Unit = {},
) {
    val breadcrumbs = remember(uiState.currentPath, uiState.developerMode) {
        EverydayPresentation.buildBreadcrumbs(uiState.currentPath, uiState.developerMode)
    }
    val quickAccess = remember(uiState.developerMode, uiState.showHidden) {
        EverydayPresentation.quickAccessItems(uiState.developerMode, uiState.showHidden)
    }
    val displayedEntries = remember(uiState.entries, uiState.searchQuery) {
        EverydayPresentation.filterEntriesByName(uiState.entries, uiState.searchQuery)
    }
    var overflowExpanded by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (uiState.errorMessage != null) {
            ErrorBanner(
                message = uiState.errorMessage,
                onDismiss = onDismissError,
            )
        }

        if (!uiState.isRootfsReady && !uiState.isBackupsView) {
            EmptyStateCard(
                icon = Icons.Outlined.FolderOff,
                title = "Server Files Not Ready",
                message = if (uiState.developerMode) {
                    "Set up Alpine Linux on Home first, then browse and edit files here."
                } else {
                    "Finish setting up your server on the Home screen, then your files will appear here."
                },
                modifier = Modifier.weight(1f),
            )
            return@Column
        }

        // Clickable breadcrumbs + toolbar
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            IconButton(
                onClick = onNavigateUp,
                enabled = !uiState.isBackupsView && uiState.currentPath != "/",
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
            ) {
                Icon(Icons.Outlined.ArrowUpward, contentDescription = "Parent folder")
            }
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                breadcrumbs.forEachIndexed { index, segment ->
                    val isLast = index == breadcrumbs.lastIndex
                    Text(
                        text = segment.label,
                        style = if (uiState.developerMode) {
                            MonospaceBodyStyle.copy(
                                fontWeight = if (isLast) FontWeight.SemiBold else FontWeight.Normal,
                            )
                        } else {
                            MaterialTheme.typography.titleSmall.copy(
                                fontWeight = if (isLast) FontWeight.SemiBold else FontWeight.Normal,
                            )
                        },
                        color = if (isLast) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .clickable(enabled = !isLast && !uiState.isBackupsView) { onNavigateTo(segment.alpinePath) }
                            .padding(horizontal = 4.dp, vertical = 14.dp),
                    )
                    if (!isLast) {
                        Text(
                            text = if (uiState.developerMode && segment.label == "/") "" else "›",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 2.dp),
                        )
                    }
                }
            }
            IconButton(
                onClick = onRefresh,
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
            ) {
                Icon(Icons.Outlined.Refresh, contentDescription = "Refresh folder")
            }
            if (!uiState.isBackupsView) {
                if (uiState.developerMode) {
                    IconButton(
                        onClick = onToggleShowHidden,
                        modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                    ) {
                        Icon(
                            imageVector = if (uiState.showHidden) {
                                Icons.Outlined.Visibility
                            } else {
                                Icons.Outlined.VisibilityOff
                            },
                            contentDescription = if (uiState.showHidden) "Hide system and hidden files" else "Show system and hidden files",
                        )
                    }
                    IconButton(
                        onClick = onOpenInShell,
                        modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                    ) {
                        Icon(Icons.Outlined.Terminal, contentDescription = "Open in Terminal")
                    }
                } else {
                    Box {
                        IconButton(
                            onClick = { overflowExpanded = true },
                            modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                        ) {
                            Icon(Icons.Outlined.MoreVert, contentDescription = "Folder options")
                        }
                        DropdownMenu(
                            expanded = overflowExpanded,
                            onDismissRequest = { overflowExpanded = false },
                        ) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = if (uiState.showHidden) {
                                            "Hide system & hidden files"
                                        } else {
                                            "Show system & hidden files"
                                        },
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = if (uiState.showHidden) {
                                            Icons.Outlined.VisibilityOff
                                        } else {
                                            Icons.Outlined.Visibility
                                        },
                                        contentDescription = null,
                                    )
                                },
                                onClick = {
                                    overflowExpanded = false
                                    onToggleShowHidden()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(text = "Export folder as ZIP") },
                                leadingIcon = {
                                    Icon(Icons.Outlined.FolderZip, contentDescription = null)
                                },
                                onClick = {
                                    overflowExpanded = false
                                    onExportZipFolder(uiState.currentPath)
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(text = "Open in Terminal") },
                                leadingIcon = {
                                    Icon(Icons.Outlined.Terminal, contentDescription = null)
                                },
                                onClick = {
                                    overflowExpanded = false
                                    onOpenInShell()
                                },
                            )
                        }
                    }
                }
            }
        }

        // Quick Access chips
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(quickAccess, key = { it.alpinePath }) { item ->
                FilterChip(
                    selected = uiState.currentPath == item.alpinePath,
                    onClick = { onNavigateTo(item.alpinePath) },
                    label = {
                        Text(
                            text = if (uiState.developerMode && item.alpinePath != EverydayPresentation.BACKUPS_VIRTUAL_PATH) {
                                "${item.label} (${item.alpinePath})"
                            } else {
                                item.label
                            },
                        )
                    },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                )
            }
        }

        // Search filter field
        OutlinedTextField(
            value = uiState.searchQuery,
            onValueChange = onSearchQueryChanged,
            singleLine = true,
            leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
            trailingIcon = {
                if (uiState.searchQuery.isNotEmpty()) {
                    IconButton(
                        onClick = { onSearchQueryChanged("") },
                        modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                    ) {
                        Icon(Icons.Outlined.Close, contentDescription = "Clear search")
                    }
                }
            },
            placeholder = { Text(text = "Filter files in this folder…") },
            modifier = Modifier.fillMaxWidth(),
        )

        if (uiState.isLoading || uiState.isBackingUp || uiState.isRestoring || uiState.isRunningWorkflowAction) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        if (uiState.isWorkflowsView && uiState.isRootfsReady) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (!uiState.isN8nInstalled) {
                        "Install n8n to export or import workflows"
                    } else if (uiState.isRunningWorkflowAction) {
                        "Running n8n workflow command…"
                    } else {
                        "n8n workflow JSON sync"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(
                    onClick = onExportAllWorkflows,
                    enabled = uiState.canRunWorkflowActions,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier.defaultMinSize(minHeight = 40.dp),
                ) {
                    if (uiState.isRunningWorkflowAction) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Outlined.Backup,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    Text(
                        text = if (uiState.isRunningWorkflowAction) " Working…" else " Export All Workflows",
                        maxLines = 1,
                    )
                }
            }
        }

        if (uiState.isBackupsView) {
            if (!uiState.isBackupFolderLinked) {
                OutlinedCard(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.FolderOpen,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(40.dp),
                        )
                        Text(
                            text = if (uiState.backupFolderPermissionRevoked) {
                                "Reconnect Your Backup Folder"
                            } else {
                                "Link a Phone Backup Folder"
                            },
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            text = if (uiState.backupFolderPermissionRevoked) {
                                "Permission for your previous backup folder was revoked. Re-link it so your backups stay safe even if Pocket Droid is uninstalled."
                            } else {
                                "Backups are saved directly to a folder on your phone so they survive uninstalls and can be copied anywhere. Pocket Droid settings are never altered."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        OutlinedButton(
                            onClick = onChooseBackupFolder,
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp),
                        ) {
                            Icon(Icons.Outlined.FolderOpen, contentDescription = null)
                            Text(
                                text = "Choose Phone Folder",
                                modifier = Modifier.padding(start = 8.dp),
                            )
                        }
                        TextButton(
                            onClick = onImportFile,
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                        ) {
                            Icon(Icons.Outlined.Restore, contentDescription = null)
                            Text(
                                text = "Restore from File",
                                modifier = Modifier.padding(start = 8.dp),
                            )
                        }
                    }
                }
            } else {
                OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.FolderOpen,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            text = uiState.backupFolderLabel ?: "Linked phone folder",
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = onChooseBackupFolder,
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                        ) {
                            Text(text = "Change")
                        }
                    }
                }

                val backups = uiState.filteredBackupEntries
                if (!uiState.isLoading && backups.isEmpty()) {
                    EmptyStateCard(
                        icon = Icons.Outlined.History,
                        title = if (uiState.searchQuery.isNotBlank()) "No Matching Backups" else "No Backups Yet",
                        message = if (uiState.searchQuery.isNotBlank()) {
                            "No backup archives match \"${uiState.searchQuery}\"."
                        } else {
                            "Tap Back Up Now to save your n8n workflows, credentials, database, and workflow files into this phone folder."
                        },
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    OutlinedCard(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                    ) {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(vertical = 4.dp),
                        ) {
                            items(items = backups, key = { it.id }) { backup ->
                                BackupEntryRow(
                                    entry = backup,
                                    onRestore = { onInspectBackupEntry(backup) },
                                    onDelete = { onDeleteBackupEntry(backup) },
                                )
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CompactFileActionButton(
                        text = if (uiState.isBackingUp) "Saving…" else "Back Up Now",
                        icon = Icons.Outlined.Backup,
                        onClick = onCreateBackupNow,
                        modifier = Modifier.weight(1f),
                    )
                    CompactFileActionButton(
                        text = "Restore File",
                        icon = Icons.Outlined.Restore,
                        onClick = onImportFile,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        } else {
            // Directory entries
            if (!uiState.isLoading && displayedEntries.isEmpty()) {
                EmptyStateCard(
                    icon = Icons.Outlined.Folder,
                    title = if (uiState.searchQuery.isNotBlank()) "No Matching Files" else "Empty Folder",
                    message = if (uiState.searchQuery.isNotBlank()) {
                        "No items match \"${uiState.searchQuery}\"."
                    } else {
                        "Use the buttons below to create a folder, create a file, or import from your phone."
                    },
                    modifier = Modifier.weight(1f),
                )
            } else {
                OutlinedCard(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                ) {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(vertical = 4.dp),
                    ) {
                        items(items = displayedEntries, key = { it.alpinePath }) { entry ->
                            FileEntryRow(
                                entry = entry,
                                developerMode = uiState.developerMode,
                                canImportWorkflow = FilesRepository.isWorkflowJsonEntry(uiState.currentPath, entry),
                                workflowActionsEnabled = uiState.canRunWorkflowActions,
                                onClick = { onEntryClick(entry) },
                                onEdit = { onEditEntry(entry) },
                                onRename = { onRenameEntry(entry) },
                                onDelete = { onDeleteEntry(entry) },
                                onExport = { onExportEntry(entry) },
                                onExportZip = { onExportZipFolder(entry.alpinePath) },
                                onImportWorkflow = { onImportWorkflowEntry(entry) },
                                onCopyPath = { onCopyPath(entry) },
                                onProperties = { onShowProperties(entry) },
                            )
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                    }
                }
            }

            // Bottom actions (compact padding so all 3 stay single-line on 360dp / 720px)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CompactFileActionButton(
                    text = "Folder",
                    icon = Icons.Outlined.CreateNewFolder,
                    onClick = onNewFolder,
                    modifier = Modifier.weight(1f),
                )
                CompactFileActionButton(
                    text = "File",
                    icon = Icons.AutoMirrored.Outlined.NoteAdd,
                    onClick = onNewFile,
                    modifier = Modifier.weight(1f),
                )
                CompactFileActionButton(
                    text = "Import",
                    icon = Icons.Outlined.UploadFile,
                    onClick = onImportFile,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }

    // Properties dialog
    val propertiesTarget = uiState.propertiesTarget
    if (propertiesTarget != null) {
        val dateFormat = remember { SimpleDateFormat("MMM d, yyyy HH:mm", Locale.US) }
        val typeLabel = EverydayPresentation.friendlyFileType(
            name = propertiesTarget.name,
            isDirectory = propertiesTarget.isDirectory,
            isSymlink = propertiesTarget.isSymlink,
        )
        AlertDialog(
            onDismissRequest = onDismissProperties,
            title = {
                Text(
                    text = "Properties",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PropertyRow("Name", propertiesTarget.name)
                    PropertyRow("Type", typeLabel)
                    if (!propertiesTarget.isDirectory && !propertiesTarget.isSymlink) {
                        PropertyRow("Size", RootfsFileManager.formatFileSize(propertiesTarget.sizeBytes))
                    }
                    PropertyRow("Modified", dateFormat.format(Date(propertiesTarget.lastModifiedMs)))
                    if (propertiesTarget.isSymlink && propertiesTarget.symlinkTarget != null) {
                        PropertyRow("Target", propertiesTarget.symlinkTarget)
                    }
                    Text(
                        text = "Location",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    SelectionContainer {
                        Text(
                            text = propertiesTarget.alpinePath,
                            style = MonospaceBodyStyle,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = onDismissProperties) {
                    Text(text = "Close")
                }
            },
        )
    }

    // Built-in text editor dialog (with structured Table / Raw toggle for CSV & TSV files)
    val editor = uiState.editorState
    if (editor != null) {
        val isTabular = remember(editor.fileName) { CsvPreviewParser.isTabularFileName(editor.fileName) }
        var showTableView by remember(editor.alpinePath) { mutableStateOf(isTabular) }
        val tablePreview = remember(editor.draftContent, editor.fileName, showTableView) {
            if (isTabular && showTableView) {
                CsvPreviewParser.parse(editor.draftContent, editor.fileName)
            } else {
                null
            }
        }
        AlertDialog(
            onDismissRequest = onDismissEditor,
            title = {
                Text(
                    text = editor.fileName,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (uiState.developerMode) {
                        Text(
                            text = editor.alpinePath,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (isTabular) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = showTableView,
                                onClick = { showTableView = true },
                                label = { Text(text = "Table") },
                            )
                            FilterChip(
                                selected = !showTableView,
                                onClick = { showTableView = false },
                                label = { Text(text = "Raw") },
                            )
                        }
                    }
                    if (isTabular && showTableView && tablePreview != null) {
                        if (tablePreview.headers.isEmpty()) {
                            Text(
                                text = "This file is empty.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            val hScroll = rememberScrollState()
                            val vScroll = rememberScrollState()
                            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(max = 320.dp)
                                        .verticalScroll(vScroll)
                                        .horizontalScroll(hScroll),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                        tablePreview.headers.forEach { header ->
                                            Text(
                                                text = header.ifEmpty { "—" },
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.primary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.width(120.dp),
                                            )
                                        }
                                    }
                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                    tablePreview.rows.forEach { row ->
                                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                            tablePreview.headers.indices.forEach { idx ->
                                                Text(
                                                    text = row.getOrNull(idx).orEmpty(),
                                                    style = MonospaceBodyStyle,
                                                    color = MaterialTheme.colorScheme.onSurface,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.width(120.dp),
                                                )
                                            }
                                        }
                                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                    }
                                }
                            }
                            if (tablePreview.truncated) {
                                Text(
                                    text = "Showing first ${CsvPreviewParser.MAX_PREVIEW_ROWS} rows × ${CsvPreviewParser.MAX_PREVIEW_COLUMNS} columns. Switch to Raw to edit the full file.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    } else {
                        OutlinedTextField(
                            value = editor.draftContent,
                            onValueChange = onEditorDraftChanged,
                            textStyle = MonospaceBodyStyle,
                            minLines = 6,
                            maxLines = 14,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = onSaveEditor,
                    enabled = !editor.isSaving && editor.isDirty,
                ) {
                    Text(text = if (editor.isSaving) "Saving…" else "Save")
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissEditor) {
                    Text(text = "Cancel")
                }
            },
        )
    }

    // Info / export prompt for binary, oversized, or symlink entries
    val infoPrompt = uiState.infoPrompt
    if (infoPrompt != null) {
        AlertDialog(
            onDismissRequest = onDismissInfoPrompt,
            title = { Text(text = infoPrompt.entry.name) },
            text = {
                Text(
                    text = infoPrompt.reason,
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                if (!infoPrompt.entry.isDirectory && !infoPrompt.entry.isSymlink) {
                    TextButton(onClick = { onExportEntry(infoPrompt.entry) }) {
                        Text(text = "Save to Phone")
                    }
                } else {
                    TextButton(onClick = onDismissInfoPrompt) {
                        Text(text = "OK")
                    }
                }
            },
            dismissButton = {
                if (!infoPrompt.entry.isDirectory && !infoPrompt.entry.isSymlink) {
                    TextButton(onClick = onDismissInfoPrompt) {
                        Text(text = "Close")
                    }
                }
            },
        )
    }

    // Create Folder / File dialog
    val createKind = uiState.createDialogKind
    if (createKind != null) {
        val label = if (createKind == CreateItemKind.FOLDER) "New Folder" else "New File"
        AlertDialog(
            onDismissRequest = onDismissCreate,
            title = { Text(text = label) },
            text = {
                OutlinedTextField(
                    value = uiState.createNameDraft,
                    onValueChange = onCreateNameDraftChanged,
                    label = { Text(text = "Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = onConfirmCreate,
                    enabled = uiState.createNameDraft.isNotBlank(),
                ) {
                    Text(text = "Create")
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissCreate) {
                    Text(text = "Cancel")
                }
            },
        )
    }

    // Rename dialog
    val renameTarget = uiState.renameTarget
    if (renameTarget != null) {
        AlertDialog(
            onDismissRequest = onDismissRename,
            title = { Text(text = "Rename") },
            text = {
                OutlinedTextField(
                    value = uiState.renameDraft,
                    onValueChange = onRenameDraftChanged,
                    label = { Text(text = "New name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = onConfirmRename,
                    enabled = uiState.renameDraft.isNotBlank(),
                ) {
                    Text(text = "Rename")
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissRename) {
                    Text(text = "Cancel")
                }
            },
        )
    }

    // Delete confirmation dialog
    val deleteTarget = uiState.deleteTarget
    if (deleteTarget != null) {
        val kindLabel = when {
            deleteTarget.isSymlink -> "shortcut"
            deleteTarget.isDirectory -> "folder"
            else -> "file"
        }
        val isCritical = uiState.isCriticalDeleteTarget
        val canConfirmDelete = !isCritical || uiState.deleteConfirmDraft == "delete"
        AlertDialog(
            onDismissRequest = onDismissDelete,
            title = { Text(text = if (isCritical) "Delete critical $kindLabel?" else "Delete $kindLabel?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = if (isCritical) {
                            "\"${deleteTarget.alpinePath}\" contains important server or n8n data. Deleting it can break your workflows or settings and cannot be undone."
                        } else {
                            "Are you sure you want to delete \"${deleteTarget.name}\"? This cannot be undone."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (isCritical) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (isCritical) {
                        OutlinedTextField(
                            value = uiState.deleteConfirmDraft,
                            onValueChange = onDeleteConfirmDraftChanged,
                            label = { Text(text = "Type delete to confirm") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = onConfirmDelete,
                    enabled = canConfirmDelete,
                ) {
                    Text(
                        text = "Delete",
                        color = if (canConfirmDelete) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                        },
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissDelete) {
                    Text(text = "Cancel")
                }
            },
        )
    }

    // SQLite open-mode prompt dialog
    val sqlitePrompt = uiState.sqlitePromptTarget
    if (sqlitePrompt != null) {
        AlertDialog(
            onDismissRequest = onDismissSqlitePrompt,
            icon = { Icon(Icons.Outlined.Storage, contentDescription = null) },
            title = {
                Text(
                    text = sqlitePrompt.name,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            text = {
                Text(
                    text = "Open a safe read-only snapshot of this database without modifying or locking the live file, or save a copy to your phone.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                TextButton(onClick = { onOpenSqliteInspector(sqlitePrompt) }) {
                    Text(text = "Browse tables (Read-only)")
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(
                        onClick = {
                            onDismissSqlitePrompt()
                            onExportEntry(sqlitePrompt)
                        },
                    ) {
                        Text(text = "Export")
                    }
                    TextButton(onClick = onDismissSqlitePrompt) {
                        Text(text = "Cancel")
                    }
                }
            },
        )
    }

    // Read-only SQLite inspector dialog
    val sqliteInspector = uiState.sqliteInspector
    if (sqliteInspector != null) {
        val tableData = sqliteInspector.selectedTableData
        AlertDialog(
            onDismissRequest = onDismissSqliteInspector,
            title = {
                Text(
                    text = if (tableData != null) {
                        "${tableData.tableName} (read-only)"
                    } else {
                        sqliteInspector.fileName
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            text = {
                when {
                    sqliteInspector.isLoading -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                            Text(text = "Reading snapshot…", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    sqliteInspector.errorMessage != null -> {
                        Text(
                            text = sqliteInspector.errorMessage,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    tableData != null -> {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = if (tableData.truncated) {
                                    "Showing first ${tableData.rows.size} rows (truncated)"
                                } else {
                                    "${tableData.rows.size} row(s)"
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            val horizontalScroll = rememberScrollState()
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 120.dp),
                            ) {
                                LazyColumn(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(bottom = 4.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    item(key = "header") {
                                        Row(modifier = Modifier.horizontalScroll(horizontalScroll)) {
                                            Text(
                                                text = tableData.columns.joinToString(" | "),
                                                style = MonospaceBodyStyle.copy(fontWeight = FontWeight.Bold),
                                                color = MaterialTheme.colorScheme.primary,
                                            )
                                        }
                                        HorizontalDivider()
                                    }
                                    items(tableData.rows.size) { index ->
                                        Row(modifier = Modifier.horizontalScroll(horizontalScroll)) {
                                            Text(
                                                text = tableData.rows[index].joinToString(" | "),
                                                style = MonospaceBodyStyle,
                                                color = MaterialTheme.colorScheme.onSurface,
                                            )
                                        }
                                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                    }
                                }
                            }
                        }
                    }
                    else -> {
                        val tables = sqliteInspector.snapshot?.tables.orEmpty()
                        if (tables.isEmpty()) {
                            Text(
                                text = "No user tables found in this database.",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        } else {
                            LazyColumn(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                items(tables, key = { it.name }) { table ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .defaultMinSize(minHeight = 48.dp)
                                            .clickable { onSelectSqliteTable(table.name) }
                                            .padding(horizontal = 4.dp, vertical = 8.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = table.name,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        Text(
                                            text = if (table.rowCount >= 0) "${table.rowCount} rows" else "—",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = onDismissSqliteInspector) {
                    Text(text = "Close")
                }
            },
            dismissButton = {
                if (tableData != null) {
                    TextButton(onClick = onSqliteBackToTables) {
                        Text(text = "Tables")
                    }
                }
            },
        )
    }
    // App-data-only Restore Confirmation dialog
    val pendingRestore = uiState.pendingRestore
    if (pendingRestore != null) {
        val formatLabel = when (pendingRestore.format) {
            BackupFormat.FULL_BUNDLE -> "n8n app backup"
            BackupFormat.LEGACY_N8N_ONLY -> "Legacy n8n backup (.n8n/.n8n)"
            BackupFormat.LEGACY_ROOT_CONTENTS -> "Legacy n8n backup (.n8n)"
        }
        AlertDialog(
            onDismissRequest = onCancelBackupRestore,
            title = { Text(text = "Restore n8n data?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatusBadge(label = "n8n app data only", tone = BadgeTone.PRIMARY)
                    Text(
                        text = "$formatLabel • ${pendingRestore.fileName}",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    if (pendingRestore.createdAtIso != null) {
                        Text(
                            text = "Created: ${pendingRestore.createdAtIso}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        text = buildString {
                            append("Restores workflows, credentials, and database")
                            if (pendingRestore.hasWorkflowFiles) append(" plus workflow files")
                            append(". Pocket Droid settings will not be changed.")
                        },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (pendingRestore.hasLegacySettingsIgnored) {
                        Text(
                            text = "Note: Legacy settings inside this older backup are ignored automatically.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        text = "Stop n8n before restoring app data. Your previous data is kept safely as a backup copy.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = onConfirmBackupRestore,
                    enabled = pendingRestore.hasN8nData,
                ) {
                    Text(text = "Restore")
                }
            },
            dismissButton = {
                TextButton(onClick = onCancelBackupRestore) {
                    Text(text = "Cancel")
                }
            },
        )
    }

    // Delete backup confirmation dialog
    val deleteBackup = uiState.deleteBackupTarget
    if (deleteBackup != null) {
        AlertDialog(
            onDismissRequest = onDismissDeleteBackup,
            title = { Text(text = "Delete backup?") },
            text = {
                Text(
                    text = "Delete \"${deleteBackup.fileName}\"? This cannot be undone.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                TextButton(onClick = onConfirmDeleteBackup) {
                    Text(text = "Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissDeleteBackup) {
                    Text(text = "Cancel")
                }
            },
        )
    }
}

@Composable
private fun BackupEntryRow(
    entry: BackupEntry,
    onRestore: () -> Unit,
    onDelete: () -> Unit,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val dateFormat = remember { SimpleDateFormat("MMM d", Locale.US) }
    val typeLabel = remember(entry.fileName) {
        EverydayPresentation.friendlyFileType(entry.fileName, isDirectory = false, isSymlink = false)
    }
    val subtitle = buildList {
        add(typeLabel)
        if (entry.sizeBytes > 0L) add(RootfsFileManager.formatFileSize(entry.sizeBytes))
        if (entry.lastModifiedMs > 0L) add(dateFormat.format(Date(entry.lastModifiedMs)))
    }.joinToString(" • ")

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 56.dp)
            .clickable(onClick = onRestore)
            .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            imageVector = Icons.Outlined.History,
            contentDescription = typeLabel,
            tint = MaterialTheme.colorScheme.primary,
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = entry.fileName,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Box {
            IconButton(
                onClick = { menuExpanded = true },
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
            ) {
                Icon(Icons.Outlined.MoreVert, contentDescription = "More actions for ${entry.fileName}")
            }
            DropdownMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false },
            ) {
                DropdownMenuItem(
                    text = { Text(text = "Restore n8n Data") },
                    onClick = {
                        menuExpanded = false
                        onRestore()
                    },
                )
                DropdownMenuItem(
                    text = { Text(text = "Delete", color = MaterialTheme.colorScheme.error) },
                    onClick = {
                        menuExpanded = false
                        onDelete()
                    },
                )
            }
        }
    }
}

@Composable
private fun CompactFileActionButton(
    text: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier.defaultMinSize(minHeight = 48.dp),
        shape = MaterialTheme.shapes.medium,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
    ) {
        Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(18.dp))
        androidx.compose.foundation.layout.Spacer(modifier = Modifier.width(6.dp))
        Text(text = text, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun PropertyRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun FileEntryRow(
    entry: RootfsEntry,
    developerMode: Boolean,
    canImportWorkflow: Boolean,
    workflowActionsEnabled: Boolean,
    onClick: () -> Unit,
    onEdit: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onExport: () -> Unit,
    onExportZip: () -> Unit,
    onImportWorkflow: () -> Unit,
    onCopyPath: () -> Unit,
    onProperties: () -> Unit,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val dateFormat = remember { SimpleDateFormat("MMM d", Locale.US) }
    val typeLabel = remember(entry.name, entry.isDirectory, entry.isSymlink) {
        EverydayPresentation.friendlyFileType(entry.name, entry.isDirectory, entry.isSymlink)
    }
    val icon = when {
        entry.isSymlink -> Icons.Outlined.Link
        entry.isDirectory -> Icons.Outlined.Folder
        else -> Icons.AutoMirrored.Outlined.InsertDriveFile
    }
    val subtitle = when {
        entry.isSymlink -> "$typeLabel → ${entry.symlinkTarget ?: "?"}"
        entry.isDirectory -> "$typeLabel • ${dateFormat.format(Date(entry.lastModifiedMs))}"
        else -> "$typeLabel • ${RootfsFileManager.formatFileSize(entry.sizeBytes)} • ${dateFormat.format(Date(entry.lastModifiedMs))}"
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 56.dp)
            .clickable(onClick = onClick)
            .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = typeLabel,
            tint = when {
                entry.isSymlink -> MaterialTheme.colorScheme.tertiary
                entry.isDirectory -> MaterialTheme.colorScheme.primary
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = entry.name,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Box {
            IconButton(
                onClick = { menuExpanded = true },
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
            ) {
                Icon(Icons.Outlined.MoreVert, contentDescription = "More actions for ${entry.name}")
            }
            DropdownMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false },
            ) {
                if (entry.isDirectory && !entry.isSymlink) {
                    DropdownMenuItem(
                        text = { Text(text = "Export folder as ZIP") },
                        onClick = {
                            menuExpanded = false
                            onExportZip()
                        },
                    )
                }
                if (!entry.isDirectory && !entry.isSymlink) {
                    if (canImportWorkflow) {
                        DropdownMenuItem(
                            text = { Text(text = "Import into n8n") },
                            leadingIcon = { Icon(Icons.Outlined.UploadFile, contentDescription = null) },
                            enabled = workflowActionsEnabled,
                            onClick = {
                                menuExpanded = false
                                onImportWorkflow()
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(text = "Edit") },
                        onClick = {
                            menuExpanded = false
                            onEdit()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(text = "Save to Phone") },
                        onClick = {
                            menuExpanded = false
                            onExport()
                        },
                    )
                }
                DropdownMenuItem(
                    text = { Text(text = "Rename") },
                    onClick = {
                        menuExpanded = false
                        onRename()
                    },
                )
                DropdownMenuItem(
                    text = { Text(text = "Properties") },
                    onClick = {
                        menuExpanded = false
                        onProperties()
                    },
                )
                DropdownMenuItem(
                    text = { Text(text = if (developerMode) "Copy Alpine Path" else "Copy Path") },
                    onClick = {
                        menuExpanded = false
                        onCopyPath()
                    },
                )
                DropdownMenuItem(
                    text = { Text(text = "Delete", color = MaterialTheme.colorScheme.error) },
                    onClick = {
                        menuExpanded = false
                        onDelete()
                    },
                )
            }
        }
    }
}

@Preview(showBackground = true, widthDp = 360)
@Composable
private fun FilesPreview() {
    PocketDroidTheme(dynamicColor = false) {
        FilesContent(
            uiState = FilesUiState(
                isLoading = false,
                developerMode = false,
                isRootfsReady = true,
                currentPath = EverydayPresentation.WORKFLOW_FILES_PATH,
                entries = listOf(
                    RootfsEntry("reports", "/root/.n8n-files/reports", isDirectory = true, isSymlink = false, symlinkTarget = null, sizeBytes = 0L, lastModifiedMs = 1_700_000_000_000L),
                    RootfsEntry("tech_news_log.csv", "/root/.n8n-files/tech_news_log.csv", isDirectory = false, isSymlink = false, symlinkTarget = null, sizeBytes = 172_044L, lastModifiedMs = 1_700_000_000_000L),
                    RootfsEntry("config.json", "/root/.n8n-files/config.json", isDirectory = false, isSymlink = false, symlinkTarget = null, sizeBytes = 1_024L, lastModifiedMs = 1_700_000_000_000L),
                    RootfsEntry("backup.sh", "/root/.n8n-files/backup.sh", isDirectory = false, isSymlink = false, symlinkTarget = null, sizeBytes = 2_048L, lastModifiedMs = 1_700_000_000_000L),
                ),
            ),
            onNavigateTo = {},
            onNavigateUp = {},
            onRefresh = {},
            onToggleShowHidden = {},
            onOpenInShell = {},
            onEntryClick = {},
            onEditEntry = {},
            onRenameEntry = {},
            onDeleteEntry = {},
            onExportEntry = {},
            onCopyPath = {},
            onNewFolder = {},
            onNewFile = {},
            onImportFile = {},
            onDismissError = {},
        )
    }
}

@Preview(showBackground = true, widthDp = 360)
@Composable
private fun FilesBackupsUnlinkedPreview() {
    PocketDroidTheme(dynamicColor = false) {
        FilesContent(
            uiState = FilesUiState(
                isLoading = false,
                developerMode = false,
                isRootfsReady = true,
                currentPath = EverydayPresentation.BACKUPS_VIRTUAL_PATH,
                isBackupFolderLinked = false,
                backupFolderPermissionRevoked = false,
            ),
            onNavigateTo = {},
            onNavigateUp = {},
            onRefresh = {},
            onToggleShowHidden = {},
            onOpenInShell = {},
            onEntryClick = {},
            onEditEntry = {},
            onRenameEntry = {},
            onDeleteEntry = {},
            onExportEntry = {},
            onCopyPath = {},
            onNewFolder = {},
            onNewFile = {},
            onImportFile = {},
            onDismissError = {},
        )
    }
}

@Preview(showBackground = true, widthDp = 360)
@Composable
private fun FilesBackupsLinkedPreview() {
    PocketDroidTheme(dynamicColor = false) {
        FilesContent(
            uiState = FilesUiState(
                isLoading = false,
                developerMode = false,
                isRootfsReady = true,
                currentPath = EverydayPresentation.BACKUPS_VIRTUAL_PATH,
                isBackupFolderLinked = true,
                backupFolderLabel = "Documents/PocketDroidBackups",
                backupEntries = listOf(
                    BackupEntry(
                        id = "1",
                        documentUri = "content://example/1",
                        fileName = "n8n-backup-20261225-190000.tar.gz",
                        sizeBytes = 420_000L,
                        lastModifiedMs = 1_700_000_000_000L,
                    ),
                    BackupEntry(
                        id = "2",
                        documentUri = "content://example/2",
                        fileName = "pocketdroid-backup-20261220-090000.tar.gz",
                        sizeBytes = 385_000L,
                        lastModifiedMs = 1_699_500_000_000L,
                    ),
                ),
            ),
            onNavigateTo = {},
            onNavigateUp = {},
            onRefresh = {},
            onToggleShowHidden = {},
            onOpenInShell = {},
            onEntryClick = {},
            onEditEntry = {},
            onRenameEntry = {},
            onDeleteEntry = {},
            onExportEntry = {},
            onCopyPath = {},
            onNewFolder = {},
            onNewFile = {},
            onImportFile = {},
            onDismissError = {},
        )
    }
}
