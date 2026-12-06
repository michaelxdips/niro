package com.niro.chat.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.niro.chat.data.projects.ProjectReferenceFile
import com.niro.chat.data.projects.ProjectReferenceStore
import com.niro.chat.data.projects.ProjectRepository
import com.niro.chat.data.projects.ReferenceImport
import com.niro.data.database.ConversationEntity
import com.niro.data.database.ProjectEntity
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The project editor's in-progress values. [id] null means "new project". */
data class ProjectDraft(
    val id: String? = null,
    val name: String = "",
    val systemInstructions: String = "",
) {
    val editing: Boolean get() = id != null
    val isValid: Boolean get() = name.isNotBlank()
}

data class ProjectsUiState(
    val loading: Boolean = true,
    val projects: List<ProjectEntity> = emptyList(),
    val selectedProjectId: String? = null,
    val chats: List<ConversationEntity> = emptyList(),
    val referenceFiles: List<ProjectReferenceFile> = emptyList(),
    val draft: ProjectDraft? = null,
    val message: String? = null,
) {
    val selectedProject: ProjectEntity? get() = projects.firstOrNull { it.id == selectedProjectId }
}

/**
 * Projects CRUD plus the two lists the screen shows: the chats filed under the selected project and
 * the reference files stored for it.
 *
 * Selection is derived, not assumed: when the projects flow no longer contains the selected id (the
 * project was deleted on another screen, or the list is still loading) the first remaining project
 * becomes selected, so the detail pane can never show a project that does not exist.
 */
class ProjectsViewModel(
    private val repository: ProjectRepository,
    private val references: ProjectReferenceStore,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {

    private val _state = MutableStateFlow(ProjectsUiState())
    val state: StateFlow<ProjectsUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch(io) {
            repository.projects().collect { projects -> applyProjects(projects) }
        }
        viewModelScope.launch(io) {
            _state.map { it.selectedProjectId }.distinctUntilChanged().collectLatest { projectId ->
                if (projectId == null) {
                    _state.update { it.copy(chats = emptyList(), referenceFiles = emptyList()) }
                    return@collectLatest
                }
                _state.update { it.copy(referenceFiles = references.list(projectId)) }
                repository.conversationsInProject(projectId).collect { chats ->
                    _state.update { it.copy(chats = chats) }
                }
            }
        }
    }

    fun select(projectId: String) = _state.update { it.copy(selectedProjectId = projectId, draft = null) }

    fun startCreate() = _state.update { it.copy(draft = ProjectDraft(), message = null) }

    fun startEdit(projectId: String) {
        val project = _state.value.projects.firstOrNull { it.id == projectId } ?: return
        _state.update {
            it.copy(
                draft = ProjectDraft(
                    id = project.id,
                    name = project.name,
                    systemInstructions = project.systemInstructions,
                ),
                message = null,
            )
        }
    }

    fun dismissDraft() = _state.update { it.copy(draft = null) }

    fun updateDraft(transform: (ProjectDraft) -> ProjectDraft) {
        _state.update { it.copy(draft = it.draft?.let(transform)) }
    }

    fun clearMessage() = _state.update { it.copy(message = null) }

    /** Lets the screen report a failure it observed itself, such as an unreadable picked file. */
    fun note(message: String) = _state.update { it.copy(message = message) }

    fun saveDraft() {
        val draft = _state.value.draft ?: return
        val name = draft.name.trim()
        when {
            name.isEmpty() -> return _state.update { it.copy(message = "A project needs a name") }
            name.length > MAX_NAME_LENGTH -> return _state.update {
                it.copy(message = "A project name is at most $MAX_NAME_LENGTH characters")
            }
            draft.systemInstructions.length > MAX_INSTRUCTIONS_LENGTH -> return _state.update {
                it.copy(message = "Instructions are at most $MAX_INSTRUCTIONS_LENGTH characters")
            }
        }
        viewModelScope.launch(io) {
            val now = System.currentTimeMillis()
            if (draft.id == null) {
                val created = repository.createProject(name, draft.systemInstructions.trim(), now)
                _state.update { it.copy(draft = null, selectedProjectId = created.id, message = "Saved $name") }
            } else {
                repository.renameProject(draft.id, name, now)
                repository.setSystemInstructions(draft.id, draft.systemInstructions.trim(), now)
                _state.update { it.copy(draft = null, message = "Saved $name") }
            }
        }
    }

    /** Deletes the row, detaches every chat in one transaction, then removes the reference folder. */
    fun deleteProject(projectId: String) {
        viewModelScope.launch(io) {
            repository.deleteProject(projectId)
            references.deleteAll(projectId)
            _state.update { state ->
                state.copy(
                    selectedProjectId = state.selectedProjectId.takeIf { it != projectId },
                    draft = state.draft?.takeIf { it.id != projectId },
                    message = "Project deleted",
                )
            }
        }
    }

    fun assignConversation(conversationId: String, projectId: String?) {
        viewModelScope.launch(io) { repository.assignConversation(conversationId, projectId) }
    }

    /** Bytes come from the picker read; the store enforces the size cap and the name rules. */
    fun importReference(displayName: String, bytes: ByteArray) {
        val projectId = _state.value.selectedProjectId
        if (projectId == null) {
            _state.update { it.copy(message = "Select a project first") }
            return
        }
        viewModelScope.launch(io) {
            when (val result = references.import(projectId, displayName, bytes)) {
                is ReferenceImport.Saved -> _state.update {
                    it.copy(referenceFiles = references.list(projectId), message = "Added ${result.name}")
                }
                is ReferenceImport.Rejected -> _state.update { it.copy(message = result.reason) }
            }
        }
    }

    fun removeReference(name: String) {
        val projectId = _state.value.selectedProjectId ?: return
        viewModelScope.launch(io) {
            val removed = references.remove(projectId, name)
            _state.update {
                it.copy(
                    referenceFiles = references.list(projectId),
                    message = if (removed) "Removed $name" else "$name could not be removed",
                )
            }
        }
    }

    private fun applyProjects(projects: List<ProjectEntity>) {
        _state.update { current ->
            val selected = current.selectedProjectId?.takeIf { id -> projects.any { it.id == id } }
                ?: projects.firstOrNull()?.id
            current.copy(
                loading = false,
                projects = projects,
                selectedProjectId = selected,
                referenceFiles = selected?.let { references.list(it) } ?: emptyList(),
            )
        }
    }

    companion object {
        const val MAX_NAME_LENGTH = 80
        const val MAX_INSTRUCTIONS_LENGTH = 8_000
    }
}
