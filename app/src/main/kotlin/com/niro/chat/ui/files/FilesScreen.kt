package com.niro.chat.ui.files

import android.app.Activity
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.History
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.niro.chat.R
import com.niro.chat.data.artifact.ArtifactSandbox
import com.niro.chat.data.files.FileVersionStore
import com.niro.chat.data.saf.SafMountHealth
import com.niro.chat.data.saf.SafWorkspace
import com.niro.chat.data.saf.failureOrNull
import com.niro.chat.data.saf.message
import com.niro.chat.ui.components.NiroDivider
import com.niro.chat.ui.components.NiroEmptyState
import com.niro.chat.ui.components.NiroErrorBanner
import com.niro.chat.ui.components.NiroGroupCard
import com.niro.chat.ui.components.NiroGroupHeader
import com.niro.chat.ui.components.NiroIconButton
import com.niro.chat.ui.components.NiroLoading
import com.niro.chat.ui.components.NiroPrimaryButton
import com.niro.chat.ui.components.NiroRow
import com.niro.chat.ui.components.NiroSegmentedSelector
import com.niro.chat.ui.components.NiroTextButton
import com.niro.chat.ui.components.formatFileSize
import com.niro.chat.ui.components.localizedRelativeTime
import com.niro.chat.ui.shell.LocalNiroHasNavigationRail
import com.niro.chat.ui.theme.NiroSpacing
import com.niro.chat.viewmodel.FilesEntry
import com.niro.chat.viewmodel.FilesSource
import com.niro.chat.viewmodel.FilesUiState
import com.niro.chat.viewmodel.FilesViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Files explorer: the tool sandbox and the SAF workspace mount in one browser, with the snapshot
 * history of the file being previewed.
 *
 * Mount and unmount need an Activity result, so they live here and call into [SafWorkspace]; the view
 * model only sees the [com.niro.chat.data.saf.WorkspaceBrowser] side, which is why its logic is
 * testable on the JVM.
 */
@Composable
fun FilesScreen(
    sandbox: ArtifactSandbox,
    safWorkspace: SafWorkspace,
    versionStore: FileVersionStore?,
    onBack: () -> Unit,
    showBackButton: Boolean = !LocalNiroHasNavigationRail.current,
    embeddedInPanel: Boolean = false,
) {
    val viewModel: FilesViewModel = viewModel(
        factory = viewModelFactory { initializer { FilesViewModel(sandbox, safWorkspace, versionStore) } },
    )
    val state by viewModel.state.collectAsState()

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(viewModel) { viewModel.refreshMount() }
    val treePicker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val data = result.data ?: return@rememberLauncherForActivityResult
        val uri = data.data ?: return@rememberLauncherForActivityResult
        scope.launch {
            val adopted = withContext(Dispatchers.IO) { safWorkspace.adopt(uri, data.flags) }
            if (adopted.valueOrNull != null) {
                if (viewModel.state.value.source == FilesSource.WORKSPACE) {
                    viewModel.refreshMount()
                } else {
                    viewModel.selectSource(FilesSource.WORKSPACE)
                }
            } else {
                viewModel.note(adopted.failureOrNull?.message() ?: context.getString(R.string.niro_files_connect_error))
            }
        }
    }

    FilesContent(
        state = state,
        onBack = onBack,
        showBackButton = showBackButton,
        embeddedInPanel = embeddedInPanel,
        actions = FilesActions(
            selectSource = viewModel::selectSource,
            open = viewModel::open,
            navigateUp = viewModel::navigateUp,
            reload = viewModel::reload,
            closePreview = viewModel::closePreview,
            snapshot = viewModel::snapshotCurrent,
            revert = viewModel::revert,
            chooseWorkspace = { treePicker.launch(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)) },
            disconnectWorkspace = {
                scope.launch {
                    withContext(Dispatchers.IO) { safWorkspace.release() }
                    viewModel.refreshMount()
                }
            },
            messageShown = viewModel::clearMessage,
            retry = viewModel::retry,
        ),
    )
}

class FilesActions(
    val selectSource: (FilesSource) -> Unit = {},
    val open: (FilesEntry) -> Unit = {},
    val navigateUp: () -> Unit = {},
    val reload: () -> Unit = {},
    val closePreview: () -> Unit = {},
    val snapshot: () -> Unit = {},
    val revert: (String) -> Unit = {},
    val chooseWorkspace: () -> Unit = {},
    val disconnectWorkspace: () -> Unit = {},
    val messageShown: () -> Unit = {},
    val retry: () -> Unit = {},
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FilesContent(
    state: FilesUiState,
    onBack: () -> Unit,
    actions: FilesActions = FilesActions(),
    showBackButton: Boolean = !LocalNiroHasNavigationRail.current,
    embeddedInPanel: Boolean = false,
) {
    val snackbar = remember { SnackbarHostState() }
    val message = state.messageRes?.let { stringResource(it) } ?: state.message
    val error = state.errorRes?.let { stringResource(it) } ?: state.error
    LaunchedEffect(message) {
        if (message != null) {
            snackbar.showSnackbar(message)
            actions.messageShown()
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize().testTag("files"),
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
        contentWindowInsets = if (embeddedInPanel) WindowInsets(0, 0, 0, 0) else WindowInsets.safeDrawing.union(WindowInsets.ime),
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding),
        ) {
            Column(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .then(if (embeddedInPanel) Modifier.fillMaxWidth() else Modifier.widthIn(max = NiroSpacing.contentMaxWidth))
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(top = if (showBackButton) NiroSpacing.none else NiroSpacing.md, bottom = NiroSpacing.xl),
            ) {
                if (showBackButton) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.sm),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        NiroIconButton(
                            icon = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.niro_back),
                            onClick = onBack,
                            container = true,
                        )
                    }
                }
                Text(
                    text = stringResource(R.string.niro_files_title),
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = NiroSpacing.lg),
                )
                Text(
                    text = stringResource(R.string.niro_files_intro),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.sm),
                )

                SourceSelector(state, actions)
                if (state.source == FilesSource.WORKSPACE) WorkspaceMount(state, actions)

                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.sm),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(NiroSpacing.xs),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = state.pathText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(end = NiroSpacing.sm),
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        NiroTextButton(text = stringResource(R.string.niro_files_up), onClick = actions.navigateUp, enabled = state.canGoUp)
                        NiroTextButton(text = stringResource(R.string.niro_files_refresh), onClick = actions.reload)
                    }
                }

                if (error != null) {
                    NiroErrorBanner(
                        message = error,
                        modifier = Modifier.padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.xs),
                        onRetry = actions.retry.takeIf { state.canRetry },
                    )
                }

                when {
                    state.loading -> NiroLoading(label = stringResource(R.string.niro_files_operation_loading), modifier = Modifier.padding(NiroSpacing.lg))
                    state.entries.isEmpty() && error == null -> NiroEmptyState(
                        title = stringResource(R.string.niro_files_empty_title),
                        description = stringResource(R.string.niro_files_empty_desc),
                        icon = Icons.Filled.FolderOpen,
                        modifier = Modifier.padding(top = NiroSpacing.lg),
                    )
                    else -> Column(
                        modifier = Modifier
                            .padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.xs)
                            .testTag("files.entries"),
                    ) {
                        NiroGroupCard {
                            val folderLabel = stringResource(R.string.niro_files_folder)
                            state.entries.forEachIndexed { index, entry ->
                                if (index > 0) NiroDivider()
                                NiroRow(
                                    title = entry.name,
                                    supporting = if (entry.isDirectory) folderLabel else formatFileSize(entry.sizeBytes),
                                    leadingIcon = if (entry.isDirectory) Icons.Filled.Folder else Icons.Filled.Description,
                                    onClick = { actions.open(entry) },
                                    trailingChevron = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                )
                            }
                        }
                    }
                }

                if (state.preview != null) {
                    PreviewCard(state = state, actions = actions)
                }
            }
        }
    }
}

@Composable
private fun SourceSelector(state: FilesUiState, actions: FilesActions) {
    val sandboxLabel = stringResource(R.string.niro_files_source_sandbox)
    val workspaceLabel = stringResource(R.string.niro_files_source_workspace)
    NiroSegmentedSelector(
        options = FilesSource.entries,
        selected = state.source,
        label = { source ->
            when (source) {
                FilesSource.SANDBOX -> sandboxLabel
                FilesSource.WORKSPACE -> workspaceLabel
            }
        },
        onSelect = actions.selectSource,
        modifier = Modifier.padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.xs),
        itemTestTag = { source -> "files.source." + source.label.lowercase() },
    )
}

@Composable
private fun WorkspaceMount(state: FilesUiState, actions: FilesActions) {
    val mounted = state.workspaceHealth == SafMountHealth.MOUNTED
    Column(modifier = Modifier.padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.xs)) {
        NiroGroupCard {
            when (state.workspaceHealth) {
                SafMountHealth.MOUNTED -> {
                    NiroRow(
                        title = state.workspaceLabel ?: stringResource(R.string.niro_files_workspace_folder),
                        supporting = stringResource(
                            if (state.workspaceWritable) R.string.niro_files_workspace_connected else R.string.niro_files_workspace_read_only,
                        ),
                        leadingIcon = Icons.Filled.Folder,
                        trailing = { NiroTextButton(text = stringResource(R.string.niro_files_workspace_disconnect), onClick = actions.disconnectWorkspace) },
                    )
                }
                SafMountHealth.PERMISSION_REVOKED -> {
                    NiroRow(
                        title = stringResource(R.string.niro_files_workspace_revoked),
                        supporting = stringResource(R.string.niro_files_workspace_revoked_desc),
                        leadingIcon = Icons.Filled.Folder,
                    )
                }
                SafMountHealth.NOT_MOUNTED -> {
                    NiroRow(
                        title = stringResource(R.string.niro_files_workspace_none),
                        supporting = stringResource(R.string.niro_files_workspace_none_desc),
                        leadingIcon = Icons.Filled.Folder,
                    )
                }
            }
            Column(modifier = Modifier.padding(NiroSpacing.lg)) {
                NiroPrimaryButton(
                    text = if (mounted) {
                        stringResource(R.string.niro_files_workspace_choose_other)
                    } else {
                        stringResource(R.string.niro_files_workspace_choose)
                    },
                    onClick = actions.chooseWorkspace,
                    modifier = Modifier.testTag("files.mount.choose"),
                )
            }
        }
    }
}

@Composable
private fun PreviewCard(state: FilesUiState, actions: FilesActions) {
    val preview = state.preview ?: return
    Column(modifier = Modifier.padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.sm)) {
        NiroGroupCard {
            NiroRow(
                title = preview.name,
                supporting = formatFileSize(preview.sizeBytes) + " · " + preview.relativePath,
                leadingIcon = Icons.Filled.Description,
                trailing = { NiroTextButton(text = stringResource(R.string.niro_files_close), onClick = actions.closePreview) },
            )
            Column(
                modifier = Modifier
                    .padding(NiroSpacing.lg)
                    .testTag("files.preview"),
                verticalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
            ) {
                if (preview.binary || preview.text == null) {
                    Text(
                        text = stringResource(R.string.niro_files_not_text),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    val shown = preview.text.take(PREVIEW_CHAR_LIMIT)
                    Text(
                        text = shown,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    if (preview.text.length > PREVIEW_CHAR_LIMIT) {
                        Text(
                            text = stringResource(
                                R.string.niro_files_preview_truncated,
                                PREVIEW_CHAR_LIMIT,
                                formatFileSize(preview.sizeBytes),
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            NiroDivider()
            NiroGroupHeader(text = stringResource(R.string.niro_files_snapshot_history))
            if (!state.versionsBound) {
                Text(
                    text = stringResource(R.string.niro_files_snapshot_unavailable),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.sm),
                )
            } else {
                Text(
                    text = stringResource(
                        if (state.canRevert) R.string.niro_files_snapshot_note else R.string.niro_files_snapshot_read_only_note,
                        FileVersionStore.HISTORY_LIMIT,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = NiroSpacing.lg),
                )
                if (state.versions.isEmpty()) {
                    Text(
                        text = stringResource(R.string.niro_files_snapshot_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.sm),
                    )
                } else {
                    Column(modifier = Modifier.testTag("files.versions")) {
                        state.versions.forEachIndexed { index, version ->
                            if (index > 0) NiroDivider()
                            NiroRow(
                                title = stringResource(R.string.niro_files_version_item, state.versions.size - index),
                                supporting = localizedRelativeTime(version.createdAtEpochMs) +
                                    " · " + formatFileSize(version.sizeBytes),
                                leadingIcon = Icons.Filled.History,
                                trailing = {
                                    NiroTextButton(
                                        text = stringResource(R.string.niro_files_revert),
                                        enabled = state.canRevert && !state.loading,
                                        onClick = { actions.revert(version.id) },
                                    )
                                },
                            )
                        }
                    }
                }
                NiroPrimaryButton(
                    text = stringResource(R.string.niro_files_save_version),
                    onClick = actions.snapshot,
                    enabled = !state.loading,
                    modifier = Modifier.padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.sm),
                )
            }
        }
    }
}

/** A preview is a look, not a reader: beyond this the card says so instead of rendering a wall. */
private const val PREVIEW_CHAR_LIMIT = 20_000
