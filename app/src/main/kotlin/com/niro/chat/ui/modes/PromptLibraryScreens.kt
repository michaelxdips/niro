package com.niro.chat.ui.modes

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import java.util.UUID
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import com.niro.chat.R
import com.niro.chat.data.prompts.Persona
import com.niro.chat.data.prompts.PromptLibraryState
import com.niro.chat.data.prompts.PromptTemplate
import com.niro.chat.data.prompts.personaProblem
import com.niro.chat.data.prompts.promptTemplateProblem
import com.niro.chat.ui.components.NiroConfirmDialog
import com.niro.chat.ui.components.NiroDivider
import com.niro.chat.ui.components.NiroGroupCard
import com.niro.chat.ui.components.NiroPrimaryButton
import com.niro.chat.ui.components.NiroRow
import com.niro.chat.ui.components.NiroTextButton
import com.niro.chat.ui.components.NiroTextField
import com.niro.chat.ui.settings.SettingsGroup
import com.niro.chat.ui.settings.SettingsPageScaffold
import com.niro.chat.ui.theme.NiroSpacing
import kotlinx.coroutines.launch

private data class TemplateDraft(val id: String?, val name: String, val body: String) {
    companion object {
        val Saver = listSaver<TemplateDraft?, String>(
            save = { if (it == null) emptyList() else listOf(it.id.orEmpty(), it.name, it.body) },
            restore = { if (it.isEmpty()) null else TemplateDraft(it[0].ifEmpty { null }, it[1], it[2]) },
        )
    }
}

/**
 * Prompt template CRUD.
 *
 * Stateless in the data sense: the host owns [PromptLibraryState] and persistence, this screen owns
 * only the form the user is typing into. A template is inserted into the composer through the slash
 * command list, so nothing here duplicates the composer.
 */
@Composable
fun PromptTemplateLibraryScreen(
    state: PromptLibraryState,
    onSave: (id: String?, name: String, body: String, requestId: String) -> Unit,
    onDelete: (String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val snackbar = remember { SnackbarHostState() }
    var draft by rememberSaveable(stateSaver = TemplateDraft.Saver) { mutableStateOf<TemplateDraft?>(null) }
    var formError by rememberSaveable { mutableStateOf<String?>(null) }
    var requestId by rememberSaveable { mutableStateOf<String?>(null) }
    val failedMessage = stringResource(R.string.niro_prompt_save_failed)
    val result = requestId?.let { state.saves[it] }
    val saving = requestId in state.pendingSaves
    LaunchedEffect(requestId, result, saving) {
        if (requestId != null && !saving) {
            if (result == true) draft = null else formError = failedMessage
            requestId = null
        }
    }
    var pendingDelete by remember { mutableStateOf<PromptTemplate?>(null) }
    val scope = rememberCoroutineScope()
    val deletedMsg = stringResource(R.string.niro_chat_delete)

    SettingsPageScaffold(
        title = stringResource(R.string.niro_settings_prompt_templates),
        onBack = onBack,
        snackbar = snackbar,
        testTag = "settings.promptTemplates",
    ) {
        Column(modifier = modifier.padding(horizontal = NiroSpacing.lg)) {
            Text(
                text = stringResource(R.string.niro_prompts_templates_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(NiroSpacing.md))
            val activeDraft = draft
            if (activeDraft != null) {
                TemplateForm(
                    draft = activeDraft,
                    error = formError,
                    saving = requestId != null,
                    onChange = { updated -> if (requestId == null) { draft = updated; formError = null } },
                    onCancel = { draft = null; formError = null },
                    onDelete = activeDraft.id?.let { id ->
                        { pendingDelete = state.templates.firstOrNull { it.id == id } }
                    },
                    onSave = {
                        val problem = promptTemplateProblem(activeDraft.name, activeDraft.body)
                        if (problem != null) {
                            formError = problem
                        } else {
                            if (requestId == null) {
                                val submit = UUID.randomUUID().toString()
                                requestId = submit
                                formError = null
                                onSave(activeDraft.id, activeDraft.name, activeDraft.body, submit)
                            }
                        }
                    },
                )
            } else {
                NiroGroupCard {
                    NiroRow(
                        title = stringResource(R.string.niro_prompts_new_template),
                        supporting = stringResource(R.string.niro_prompts_new_template_desc),
                        leadingIcon = Icons.Filled.Add,
                        onClick = {
                            draft = TemplateDraft(id = null, name = "", body = "")
                            formError = null
                        },
                    )
                }
            }
        }
        if (draft == null) {
            Spacer(Modifier.height(NiroSpacing.sm))
            SettingsGroup(header = stringResource(R.string.niro_prompts_saved_templates)) {
                if (state.templates.isEmpty()) {
                    Text(
                        text = stringResource(R.string.niro_prompts_empty_templates),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.md),
                    )
                } else {
                    state.templates.forEachIndexed { index, template ->
                        if (index > 0) NiroDivider()
                        NiroRow(
                            title = template.name,
                            supporting = template.body.lineSequence().firstOrNull().orEmpty(),
                            onClick = {
                                draft = TemplateDraft(template.id, template.name, template.body)
                                formError = null
                            },
                        )
                    }
                }
            }
        }
    }

    pendingDelete?.let { template ->
        NiroConfirmDialog(
            title = stringResource(R.string.niro_prompts_delete_template_title),
            text = stringResource(R.string.niro_prompts_delete_template_body, template.name),
            confirmLabel = stringResource(R.string.niro_chat_delete),
            onConfirm = {
                if (draft?.id == template.id) {
                    draft = null
                    formError = null
                }
                onDelete(template.id)
                pendingDelete = null
                scope.launch { snackbar.showSnackbar("$deletedMsg: ${template.name}") }
            },
            onDismiss = { pendingDelete = null },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TemplateForm(
    draft: TemplateDraft,
    error: String?,
    saving: Boolean,
    onChange: (TemplateDraft) -> Unit,
    onCancel: () -> Unit,
    onDelete: (() -> Unit)?,
    onSave: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().testTag("settings.promptTemplates.form")) {
        NiroTextField(
            value = draft.name,
            onValueChange = { onChange(draft.copy(name = it)) },
            label = stringResource(R.string.niro_projects_name_label),
            placeholder = stringResource(R.string.niro_prompts_template_placeholder),
            isError = error != null,
        )
        Spacer(Modifier.height(NiroSpacing.md))
        NiroTextField(
            value = draft.body,
            onValueChange = { onChange(draft.copy(body = it)) },
            label = stringResource(R.string.niro_prompts_body_label),
            placeholder = stringResource(R.string.niro_prompts_body_placeholder),
            singleLine = false,
            minLines = 4,
            maxLines = 10,
            isError = error != null,
            supportingText = error,
        )
        Spacer(Modifier.height(NiroSpacing.md))
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(NiroSpacing.xs),
        ) {
            NiroPrimaryButton(text = stringResource(R.string.niro_save), onClick = onSave, enabled = !saving)
            if (onDelete != null) {
                NiroTextButton(
                    text = stringResource(R.string.niro_chat_delete),
                    onClick = onDelete,
                    contentColor = MaterialTheme.colorScheme.error,
                )
            }
            NiroTextButton(text = stringResource(R.string.niro_cancel), onClick = onCancel)
        }
    }
}

private data class PersonaDraft(val id: String?, val name: String, val instructions: String) {
    companion object {
        val Saver = listSaver<PersonaDraft?, String>(
            save = { if (it == null) emptyList() else listOf(it.id.orEmpty(), it.name, it.instructions) },
            restore = { if (it.isEmpty()) null else PersonaDraft(it[0].ifEmpty { null }, it[1], it[2]) },
        )
    }
}

/**
 * Custom persona CRUD plus the "which persona is active" choice.
 *
 * The active persona is a stored id, not a copy of its text, so editing the instructions changes the
 * next request instead of leaving a stale snapshot behind.
 */
@Composable
fun PersonaLibraryScreen(
    state: PromptLibraryState,
    onSave: (id: String?, name: String, instructions: String, requestId: String) -> Unit,
    onDelete: (String) -> Unit,
    onSelectActive: (String?) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val snackbar = remember { SnackbarHostState() }
    var draft by rememberSaveable(stateSaver = PersonaDraft.Saver) { mutableStateOf<PersonaDraft?>(null) }
    var formError by rememberSaveable { mutableStateOf<String?>(null) }
    var requestId by rememberSaveable { mutableStateOf<String?>(null) }
    val failedMessage = stringResource(R.string.niro_prompt_save_failed)
    val result = requestId?.let { state.saves[it] }
    val saving = requestId in state.pendingSaves
    LaunchedEffect(requestId, result, saving) {
        if (requestId != null && !saving) {
            if (result == true) draft = null else formError = failedMessage
            requestId = null
        }
    }
    var pendingDelete by remember { mutableStateOf<Persona?>(null) }
    val scope = rememberCoroutineScope()
    val deletedMsg = stringResource(R.string.niro_chat_delete)

    SettingsPageScaffold(
        title = stringResource(R.string.niro_settings_personas),
        onBack = onBack,
        snackbar = snackbar,
        testTag = "settings.personas",
    ) {
        Column(modifier = modifier.padding(horizontal = NiroSpacing.lg)) {
            Text(
                text = stringResource(R.string.niro_prompts_personas_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(NiroSpacing.md))
            val activeDraft = draft
            if (activeDraft != null) {
                PersonaForm(
                    draft = activeDraft,
                    error = formError,
                    saving = requestId != null,
                    onChange = { updated -> if (requestId == null) { draft = updated; formError = null } },
                    onCancel = { draft = null; formError = null },
                    onDelete = activeDraft.id?.let { id ->
                        { pendingDelete = state.personas.firstOrNull { it.id == id } }
                    },
                    onSave = {
                        val problem = personaProblem(activeDraft.name, activeDraft.instructions)
                        if (problem != null) {
                            formError = problem
                        } else {
                            if (requestId == null) {
                                val submit = UUID.randomUUID().toString()
                                requestId = submit
                                formError = null
                                onSave(activeDraft.id, activeDraft.name, activeDraft.instructions, submit)
                            }
                        }
                    },
                )
            } else {
                NiroGroupCard {
                    NiroRow(
                        title = stringResource(R.string.niro_prompts_new_persona),
                        supporting = stringResource(R.string.niro_prompts_new_persona_desc),
                        leadingIcon = Icons.Filled.Add,
                        onClick = {
                            draft = PersonaDraft(id = null, name = "", instructions = "")
                            formError = null
                        },
                    )
                }
            }
        }
        if (draft == null) {
            Spacer(Modifier.height(NiroSpacing.sm))
            SettingsGroup(
                header = stringResource(R.string.niro_prompts_active_persona),
                selectableGroup = true,
            ) {
                NiroRow(
                    title = stringResource(R.string.niro_prompts_none),
                    supporting = stringResource(R.string.niro_prompts_none_desc),
                    toggleState = state.activePersonaId == null,
                    toggleRole = Role.RadioButton,
                    onClick = { onSelectActive(null) },
                )
                state.personas.forEach { persona ->
                    NiroDivider()
                    NiroRow(
                        title = persona.name,
                        supporting = persona.instructions.lineSequence().firstOrNull().orEmpty(),
                        toggleState = state.activePersonaId == persona.id,
                        toggleRole = Role.RadioButton,
                        onClick = { onSelectActive(persona.id) },
                    )
                }
            }
            if (state.personas.isNotEmpty()) {
                Spacer(Modifier.height(NiroSpacing.sm))
                SettingsGroup(header = stringResource(R.string.niro_common_edit)) {
                    state.personas.forEachIndexed { index, persona ->
                        if (index > 0) NiroDivider()
                        NiroRow(
                            title = persona.name,
                            supporting = stringResource(R.string.niro_prompts_edit_instructions),
                            onClick = {
                                draft = PersonaDraft(persona.id, persona.name, persona.instructions)
                                formError = null
                            },
                        )
                    }
                }
            }
        }
    }

    pendingDelete?.let { persona ->
        NiroConfirmDialog(
            title = stringResource(R.string.niro_prompts_delete_persona_title),
            text = stringResource(R.string.niro_prompts_delete_persona_body, persona.name),
            confirmLabel = stringResource(R.string.niro_chat_delete),
            onConfirm = {
                if (draft?.id == persona.id) {
                    draft = null
                    formError = null
                }
                onDelete(persona.id)
                pendingDelete = null
                scope.launch { snackbar.showSnackbar("$deletedMsg: ${persona.name}") }
            },
            onDismiss = { pendingDelete = null },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PersonaForm(
    draft: PersonaDraft,
    error: String?,
    saving: Boolean,
    onChange: (PersonaDraft) -> Unit,
    onCancel: () -> Unit,
    onDelete: (() -> Unit)?,
    onSave: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().testTag("settings.personas.form")) {
        NiroTextField(
            value = draft.name,
            onValueChange = { onChange(draft.copy(name = it)) },
            label = stringResource(R.string.niro_projects_name_label),
            placeholder = stringResource(R.string.niro_prompts_persona_placeholder),
            isError = error != null,
        )
        Spacer(Modifier.height(NiroSpacing.md))
        NiroTextField(
            value = draft.instructions,
            onValueChange = { onChange(draft.copy(instructions = it)) },
            label = stringResource(R.string.niro_prompts_instructions_label),
            placeholder = stringResource(R.string.niro_prompts_instructions_placeholder),
            singleLine = false,
            minLines = 4,
            maxLines = 10,
            isError = error != null,
            supportingText = error,
        )
        Spacer(Modifier.height(NiroSpacing.md))
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(NiroSpacing.xs),
        ) {
            NiroPrimaryButton(text = stringResource(R.string.niro_save), onClick = onSave, enabled = !saving)
            if (onDelete != null) {
                NiroTextButton(
                    text = stringResource(R.string.niro_chat_delete),
                    onClick = onDelete,
                    contentColor = MaterialTheme.colorScheme.error,
                )
            }
            NiroTextButton(text = stringResource(R.string.niro_cancel), onClick = onCancel)
        }
    }
}
