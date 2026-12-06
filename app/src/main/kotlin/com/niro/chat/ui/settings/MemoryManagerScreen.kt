package com.niro.chat.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import com.niro.chat.R
import com.niro.chat.agent.AgentFile
import com.niro.chat.agent.AgentNote
import com.niro.chat.agent.AgentNotesDocument
import com.niro.chat.agent.AgentNotesStore
import com.niro.chat.agent.NoteChange
import com.niro.chat.agent.NoteChangeStatus
import com.niro.chat.ui.components.NiroDivider
import com.niro.chat.ui.components.NiroIconButton
import com.niro.chat.ui.components.NiroPrimaryButton
import com.niro.chat.ui.components.NiroRow
import com.niro.chat.ui.components.NiroTextButton
import com.niro.chat.ui.components.NiroTextField
import com.niro.chat.ui.theme.NiroSpacing
import com.niro.chat.ui.theme.niroLiveRegion
import kotlinx.coroutines.launch

/**
 * Memory Manager: MEMORY.md and USER.md as lists of notes the user can add to, edit, pin or delete.
 *
 * Editing here changes the *next* session's prompt, not the running one: [com.niro.chat.agent.PromptSession]
 * froze what the model was told when it was opened, and the row at the top of the screen says so
 * rather than leaving the user to wonder why the model "forgot" a note they just added.
 */
@Composable
fun MemoryManagerScreen(
    store: AgentNotesStore,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var file by remember { mutableStateOf(AgentFile.MEMORY) }
    var document by remember { mutableStateOf(store.readDocument(AgentFile.MEMORY)) }
    var draft by remember { mutableStateOf("") }
    var pinned by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<NoteSelection?>(null) }
    val visibleDocument = document
    val notes = visibleDocument?.notes.orEmpty()
    val edit = editing
    val editIsStale = edit != null && edit.document !== visibleDocument

    fun resetDraft() {
        draft = ""
        pinned = false
        editing = null
    }

    fun reload(target: AgentFile = file) {
        file = target
        document = store.readDocument(target)
        resetDraft()
    }

    fun accept(result: NoteChange, successMessage: Int? = null): Boolean {
        if (result.status == NoteChangeStatus.APPLIED || result.status == NoteChangeStatus.STALE) {
            result.document?.let { document = it }
        } else if (result.status == NoteChangeStatus.FULL) {
            document = result.document
        }
        val message = when (result.status) {
            NoteChangeStatus.APPLIED -> successMessage
            NoteChangeStatus.STALE -> R.string.niro_memory_notes_changed
            NoteChangeStatus.FULL -> R.string.niro_memory_notes_full
            NoteChangeStatus.INVALID, NoteChangeStatus.FAILED -> R.string.niro_memory_write_failed
        }
        if (message != null) scope.launch { snackbar.showSnackbar(context.getString(message)) }
        return result.status == NoteChangeStatus.APPLIED
    }

    SettingsPageScaffold(
        title = stringResource(R.string.niro_settings_memory),
        onBack = onBack,
        snackbar = snackbar,
        testTag = "settings.memory",
    ) {
        SettingsGroup(stringResource(R.string.niro_memory_doc_header), selectableGroup = true) {
            AgentFile.entries.forEachIndexed { index, entry ->
                if (index > 0) NiroDivider()
                NiroRow(
                    title = stringResource(
                        when (entry) {
                            AgentFile.MEMORY -> R.string.niro_memory_file_memory_title
                            AgentFile.USER -> R.string.niro_memory_file_user_title
                        },
                    ),
                    supporting = stringResource(
                        when (entry) {
                            AgentFile.MEMORY -> R.string.niro_memory_file_memory_desc
                            AgentFile.USER -> R.string.niro_memory_file_user_desc
                        },
                    ),
                    badge = store.read(entry).size.toString(),
                    toggleState = file == entry,
                    toggleRole = Role.RadioButton,
                    trailing = { RadioButton(selected = file == entry, onClick = null) },
                    onClick = { reload(entry) },
                )
            }
        }

        val currentFileLabel = stringResource(
            when (file) {
                AgentFile.MEMORY -> R.string.niro_memory_file_memory_title
                AgentFile.USER -> R.string.niro_memory_file_user_title
            },
        )
        SettingsGroup(stringResource(R.string.niro_memory_list_header, currentFileLabel, notes.size, AgentNotesStore.MAX_NOTES)) {
            if (visibleDocument == null || notes.isEmpty()) {
                Text(
                    text = stringResource(
                        if (visibleDocument == null) R.string.niro_memory_read_failed else R.string.niro_memory_empty,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(NiroSpacing.lg),
                )
            } else {
                notes.forEachIndexed { index, note ->
                    if (index > 0) NiroDivider()
                    NoteRow(
                        note = note,
                        onEdit = {
                            editing = NoteSelection(visibleDocument, index)
                            draft = note.text
                            pinned = note.pinned
                        },
                        onPin = {
                            val result = store.toggleNotePin(visibleDocument, index)
                            val selection = editing
                            if (accept(result) && selection != null && selection.document === visibleDocument) {
                                val updated = checkNotNull(result.document)
                                editing = selection.copy(document = updated)
                                if (selection.index == index) pinned = updated.notes[index].pinned
                            }
                        },
                        onDelete = {
                            val result = store.deleteNote(visibleDocument, index)
                            val selection = editing
                            if (accept(result, R.string.niro_memory_note_deleted) && selection != null && selection.document === visibleDocument) {
                                if (selection.index == index) {
                                    resetDraft()
                                } else {
                                    editing = NoteSelection(
                                        document = checkNotNull(result.document),
                                        index = if (selection.index > index) selection.index - 1 else selection.index,
                                    )
                                }
                            }
                        },
                    )
                }
            }
        }

        SettingsGroup(
            when {
                edit == null -> stringResource(R.string.niro_memory_add_header)
                editIsStale -> stringResource(R.string.niro_memory_edit_stale_header)
                else -> stringResource(R.string.niro_memory_edit_header, edit.index + 1)
            },
        ) {
            Column(modifier = Modifier.padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.md)) {
                if (editIsStale) {
                    Text(
                        text = stringResource(R.string.niro_memory_edit_stale_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.niroLiveRegion(),
                    )
                    Spacer(Modifier.height(NiroSpacing.sm))
                }
                NiroTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    label = stringResource(R.string.niro_memory_note_label),
                    supportingText = stringResource(R.string.niro_memory_note_hint, draft.length, AgentNotesStore.MAX_NOTE_CHARS),
                    isError = draft.length > AgentNotesStore.MAX_NOTE_CHARS,
                    singleLine = false,
                    maxLines = 4,
                )
            }
            NiroDivider()
            NiroRow(
                title = stringResource(R.string.niro_memory_pin_title),
                supporting = stringResource(R.string.niro_memory_pin_desc),
                toggleState = pinned,
                onClick = { pinned = !pinned },
            )
            NiroDivider()
            Column(modifier = Modifier.padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.md)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(NiroSpacing.md),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    NiroPrimaryButton(
                        text = stringResource(
                            if (edit == null) R.string.niro_memory_add_button else R.string.niro_memory_save_changes,
                        ),
                        enabled = visibleDocument != null && !editIsStale && draft.isNotBlank() &&
                            draft.length <= AgentNotesStore.MAX_NOTE_CHARS,
                        onClick = {
                            val result = if (edit == null) {
                                store.addNote(file, draft, pinned)
                            } else {
                                store.updateNote(edit.document, edit.index, draft, pinned)
                            }
                            if (accept(result, R.string.niro_saved)) resetDraft()
                        },
                    )
                    NiroTextButton(
                        text = stringResource(R.string.niro_cancel),
                        enabled = edit != null || draft.isNotEmpty() || pinned,
                        onClick = { reload() },
                    )
                }
                Text(
                    text = stringResource(R.string.niro_memory_next_session_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = NiroSpacing.sm),
                )
            }
        }
    }
}

private data class NoteSelection(val document: AgentNotesDocument, val index: Int)

@Composable
private fun NoteRow(
    note: AgentNote,
    onEdit: () -> Unit,
    onPin: () -> Unit,
    onDelete: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = note.text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(if (note.pinned) R.string.niro_memory_pinned else R.string.niro_memory_not_pinned),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        NiroIconButton(
            icon = Icons.Filled.Edit,
            contentDescription = stringResource(R.string.niro_memory_edit_desc),
            onClick = onEdit,
        )
        NiroIconButton(
            icon = Icons.Filled.PushPin,
            contentDescription = stringResource(
                if (note.pinned) R.string.niro_memory_unpin_desc_action else R.string.niro_memory_pin_desc_action,
            ),
            onClick = onPin,
        )
        NiroIconButton(
            icon = Icons.Filled.Delete,
            contentDescription = stringResource(R.string.niro_memory_delete_desc),
            onClick = onDelete,
        )
    }
}
