package com.niro.chat.ui.projects

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.niro.chat.R
import com.niro.chat.data.projects.ProjectReferenceStore
import com.niro.chat.data.projects.ProjectRepository
import com.niro.chat.data.saf.readAtMost
import com.niro.chat.ui.components.NiroConfirmDialog
import com.niro.chat.ui.components.NiroDivider
import com.niro.chat.ui.components.NiroEmptyState
import com.niro.chat.ui.components.NiroGroupCard
import com.niro.chat.ui.components.NiroGroupHeader
import com.niro.chat.ui.components.NiroIconButton
import com.niro.chat.ui.components.NiroLoading
import com.niro.chat.ui.components.NiroPrimaryButton
import com.niro.chat.ui.components.NiroRow
import com.niro.chat.ui.components.NiroTextButton
import com.niro.chat.ui.components.NiroTextField
import com.niro.chat.ui.components.formatFileSize
import com.niro.chat.ui.components.localizedRelativeTime
import com.niro.chat.ui.shell.LocalNiroHasNavigationRail
import com.niro.chat.ui.theme.NiroSpacing
import com.niro.chat.viewmodel.ProjectDraft
import com.niro.chat.viewmodel.ProjectsUiState
import com.niro.chat.viewmodel.ProjectsViewModel
import com.niro.data.database.ProjectEntity

/** One bundle of callbacks, so the body composable holds no view model reference. */
class ProjectsActions(
    val select: (String) -> Unit = {},
    val startCreate: () -> Unit = {},
    val startEdit: (String) -> Unit = {},
    val dismissDraft: () -> Unit = {},
    val changeDraft: ((ProjectDraft) -> ProjectDraft) -> Unit = {},
    val saveDraft: () -> Unit = {},
    val deleteProject: (String) -> Unit = {},
    val importReference: (String, ByteArray) -> Unit = { _, _ -> },
    val removeReference: (String) -> Unit = {},
    val reportMessage: (String) -> Unit = {},
    val messageShown: () -> Unit = {},
)

/**
 * Projects: create, rename, edit the standing instructions, attach reference files, and open the
 * chats filed under a project.
 *
 * [repository] and [references] are parameters rather than container lookups so the integration
 * point is explicit: the composition root passes `RoomProjectRepository(container.database.projectDao())`
 * and a store over `container.artifactSandbox`.
 */
@Composable
fun ProjectsScreen(
    repository: ProjectRepository,
    references: ProjectReferenceStore,
    onBack: () -> Unit,
    onOpenConversation: (String) -> Unit,
) {
    val viewModel: ProjectsViewModel = viewModel(
        factory = viewModelFactory { initializer { ProjectsViewModel(repository, references) } },
    )
    val state by viewModel.state.collectAsState()
    ProjectsContent(
        state = state,
        onBack = onBack,
        onOpenConversation = onOpenConversation,
        actions = ProjectsActions(
            select = viewModel::select,
            startCreate = viewModel::startCreate,
            startEdit = viewModel::startEdit,
            dismissDraft = viewModel::dismissDraft,
            changeDraft = viewModel::updateDraft,
            saveDraft = viewModel::saveDraft,
            deleteProject = viewModel::deleteProject,
            importReference = viewModel::importReference,
            removeReference = viewModel::removeReference,
            reportMessage = viewModel::note,
            messageShown = viewModel::clearMessage,
        ),
    )
}

@Composable
fun ProjectsContent(
    state: ProjectsUiState,
    onBack: () -> Unit,
    onOpenConversation: (String) -> Unit,
    actions: ProjectsActions = ProjectsActions(),
) {
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    var pendingDelete by remember { mutableStateOf<ProjectEntity?>(null) }

    LaunchedEffect(state.message) {
        val message = state.message
        if (message != null) {
            snackbar.showSnackbar(message)
            actions.messageShown()
        }
    }

    // Picked documents are copied into the project folder immediately: the grant belongs to this
    // session only, so keeping the URI instead of the bytes would leave a reference that dies later.
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        val resolver = context.contentResolver
        uris.forEach { uri ->
            val name = documentName(resolver, uri)
            val bytes = runCatching {
                resolver.openInputStream(uri)?.use { readAtMost(it, ProjectReferenceStore.MAX_BYTES) }
            }.getOrNull()
            if (bytes == null) {
                actions.reportMessage(
                    context.getString(
                        R.string.niro_projects_read_error,
                        name,
                        ProjectReferenceStore.MAX_BYTES / (1024 * 1024),
                    ),
                )
            } else {
                actions.importReference(name, bytes)
            }
        }
    }

    pendingDelete?.let { project ->
        NiroConfirmDialog(
            title = stringResource(R.string.niro_projects_delete_title, project.name),
            text = stringResource(R.string.niro_projects_delete_body, state.chats.size),
            confirmLabel = stringResource(R.string.niro_chat_delete),
            onConfirm = {
                actions.deleteProject(project.id)
                pendingDelete = null
            },
            onDismiss = { pendingDelete = null },
        )
    }

    val showBack = !LocalNiroHasNavigationRail.current
    Scaffold(
        modifier = Modifier.fillMaxSize().testTag("projects"),
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
        contentWindowInsets = WindowInsets.safeDrawing.union(WindowInsets.ime),
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
            Column(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .widthIn(max = NiroSpacing.contentMaxWidth)
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = NiroSpacing.xl),
            ) {
                if (showBack) {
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
                    text = stringResource(R.string.niro_pillar_projects),
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(
                        start = NiroSpacing.lg,
                        end = NiroSpacing.lg,
                        top = if (showBack) NiroSpacing.none else NiroSpacing.lg,
                    ),
                )
                Text(
                    text = stringResource(R.string.niro_projects_intro),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.sm),
                )

                if (state.loading) {
                    NiroLoading(label = stringResource(R.string.niro_projects_loading), modifier = Modifier.padding(NiroSpacing.lg))
                } else {
                    ProjectDraftEditor(state.draft, actions)
                    if (state.draft == null) {
                        NiroPrimaryButton(
                            text = stringResource(R.string.niro_projects_new),
                            onClick = actions.startCreate,
                            leadingIcon = Icons.Filled.Add,
                            modifier = Modifier
                                .padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.sm)
                                .testTag("projects.new"),
                        )
                    }

                    if (state.projects.isEmpty()) {
                        NiroEmptyState(
                            title = stringResource(R.string.niro_projects_empty_title),
                            description = stringResource(R.string.niro_projects_empty_desc),
                            icon = Icons.Filled.Folder,
                            modifier = Modifier.padding(top = NiroSpacing.lg),
                        )
                    } else {
                        state.projects.forEach { project ->
                            ProjectBlock(
                                project = project,
                                selected = project.id == state.selectedProjectId,
                                state = state,
                                actions = actions,
                                onOpenConversation = onOpenConversation,
                                onDelete = { pendingDelete = project },
                                onAddReference = { picker.launch(REFERENCE_MIME_TYPES) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProjectBlock(
    project: ProjectEntity,
    selected: Boolean,
    state: ProjectsUiState,
    actions: ProjectsActions,
    onOpenConversation: (String) -> Unit,
    onDelete: () -> Unit,
    onAddReference: () -> Unit,
) {
    Column(modifier = Modifier.padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.xs)) {
        NiroGroupCard {
            NiroRow(
                title = project.name,
                supporting = project.systemInstructions.lineSequence().firstOrNull { it.isNotBlank() }
                    ?: stringResource(R.string.niro_projects_no_instructions),
                leadingIcon = Icons.Filled.Folder,
                badge = if (selected) stringResource(R.string.niro_projects_selected) else null,
                onClick = { actions.select(project.id) },
                showDivider = false,
            )
            if (!selected) return@NiroGroupCard
            NiroDivider()
            Column(
                modifier = Modifier.padding(vertical = NiroSpacing.sm).testTag("projects.detail"),
                verticalArrangement = Arrangement.spacedBy(NiroSpacing.xs),
            ) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = NiroSpacing.lg),
                    horizontalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(NiroSpacing.xs),
                ) {
                    NiroTextButton(
                        text = stringResource(R.string.niro_common_edit),
                        onClick = { actions.startEdit(project.id) },
                        leadingIcon = Icons.Filled.Edit,
                    )
                    NiroTextButton(
                        text = stringResource(R.string.niro_chat_delete),
                        onClick = onDelete,
                        contentColor = MaterialTheme.colorScheme.error,
                    )
                }

                NiroGroupHeader(text = stringResource(R.string.niro_projects_references))
                if (state.referenceFiles.isEmpty()) {
                    Text(
                        text = stringResource(R.string.niro_projects_references_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = NiroSpacing.lg),
                    )
                } else {
                    state.referenceFiles.forEach { file ->
                        NiroRow(
                            title = file.name,
                            supporting = formatFileSize(file.sizeBytes),
                            leadingIcon = Icons.Filled.Description,
                            trailing = {
                                NiroTextButton(
                                    text = stringResource(R.string.niro_remove),
                                    onClick = { actions.removeReference(file.name) },
                                )
                            },
                        )
                    }
                }
                NiroPrimaryButton(
                    text = stringResource(R.string.niro_projects_references_add),
                    onClick = onAddReference,
                    leadingIcon = Icons.Filled.Add,
                    modifier = Modifier
                        .padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.sm)
                        .testTag("projects.references.add"),
                )

                NiroDivider()
                NiroGroupHeader(text = stringResource(R.string.niro_projects_chats))
                if (state.chats.isEmpty()) {
                    Text(
                        text = stringResource(R.string.niro_projects_chats_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.xs),
                    )
                } else {
                    state.chats.forEach { chat ->
                        NiroRow(
                            title = chat.title?.takeIf { it.isNotBlank() } ?: stringResource(R.string.niro_projects_untitled_chat),
                            supporting = stringResource(
                                R.string.niro_projects_updated,
                                localizedRelativeTime(chat.updatedAtEpochMs),
                            ),
                            onClick = { onOpenConversation(chat.id) },
                            trailingChevron = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProjectDraftEditor(draft: ProjectDraft?, actions: ProjectsActions) {
    if (draft == null) return
    Column(modifier = Modifier.padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.sm)) {
        NiroGroupCard {
            Column(
                modifier = Modifier.padding(NiroSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(NiroSpacing.md),
            ) {
                Text(
                    text = stringResource(if (draft.editing) R.string.niro_projects_edit else R.string.niro_projects_new),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                NiroTextField(
                    value = draft.name,
                    onValueChange = { value -> actions.changeDraft { it.copy(name = value) } },
                    label = stringResource(R.string.niro_projects_name_label),
                    placeholder = stringResource(R.string.niro_projects_name_placeholder),
                    supportingText = if (draft.name.isBlank()) stringResource(R.string.niro_projects_name_required) else null,
                    modifier = Modifier.testTag("projects.draft.name"),
                )
                NiroTextField(
                    value = draft.systemInstructions,
                    onValueChange = { value -> actions.changeDraft { it.copy(systemInstructions = value) } },
                    label = stringResource(R.string.niro_projects_instructions_label),
                    placeholder = stringResource(R.string.niro_projects_instructions_placeholder),
                    singleLine = false,
                    minLines = 3,
                    maxLines = 8,
                    modifier = Modifier.testTag("projects.draft.instructions"),
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(NiroSpacing.xs),
                ) {
                    NiroPrimaryButton(
                        text = stringResource(R.string.niro_save),
                        onClick = actions.saveDraft,
                        enabled = draft.isValid,
                        modifier = Modifier.testTag("projects.draft.save"),
                    )
                    NiroTextButton(text = stringResource(R.string.niro_cancel), onClick = actions.dismissDraft)
                }
            }
        }
    }
}

/** The picker's display name, never the URI: a name is what the project list can show. */
private fun documentName(resolver: ContentResolver, uri: Uri): String {
    val fromProvider = runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull()
    return fromProvider?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment ?: "reference"
}

private val REFERENCE_MIME_TYPES = arrayOf(
    "text/*",
    "application/json",
    "application/pdf",
    "application/octet-stream",
)
