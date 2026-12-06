package com.niro.chat.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.niro.chat.R
import com.niro.chat.data.rag.RagSettings
import com.niro.chat.data.rag.validationError
import com.niro.chat.ui.components.NiroPrimaryButton
import com.niro.chat.ui.components.NiroRow
import com.niro.chat.ui.components.NiroTextField
import com.niro.chat.ui.components.NiroVSpace
import com.niro.chat.ui.theme.NiroSpacing
import com.niro.chat.ui.theme.niroLiveRegion

/**
 * One honest sentence about the retrieval path.
 *
 * "Off" and "not usable" are different states: an enabled embedder with a broken endpoint must not
 * read as working, and an off embedder must say that retrieval is keyword-only instead of pretending
 * vectors exist.
 */
fun ragStatusLine(settings: RagSettings): String {
    if (!settings.enabled) {
        return "Embeddings are off. Project retrieval answers from keywords and labels the answer as keyword-only."
    }
    val problem = validationError(settings)
    if (problem != null) return "Enabled, but not usable yet: $problem"
    return "Embeddings configured: ${settings.model} at ${settings.endpoint}. Connection and credentials have not been verified here."
}

/** Only an enabled embedder requires a valid endpoint. */
fun canSaveRagSettings(settings: RagSettings): Boolean =
    !settings.enabled || validationError(settings) == null

internal enum class RagSaveResult { SAVED, REJECTED }

internal data class RagEditorState(
    val saved: RagSettings,
    val draft: RagSettings = saved,
    val result: RagSaveResult? = null,
) {
    val hasUnsavedChanges: Boolean get() = draft != saved
    val draftProblem: String? get() = if (draft.enabled) validationError(draft) else null

    fun edit(next: RagSettings): RagEditorState = copy(draft = next, result = null)

    fun save(onSave: (RagSettings) -> Boolean): RagEditorState = when {
        !canSaveRagSettings(draft) -> this
        onSave(draft) -> copy(saved = draft, result = RagSaveResult.SAVED)
        else -> copy(result = RagSaveResult.REJECTED)
    }
}

/**
 * Project RAG settings: the embedder endpoint, the model, and the credential record name.
 *
 * The key is never typed here. [RagSettings.credentialId] names a record in the secure store, so a
 * screenshot of this screen cannot leak anything.
 */
@Composable
fun RagSettingsScreen(
    initial: RagSettings,
    onSave: (RagSettings) -> Boolean,
    onBack: () -> Unit,
) {
    val snackbar = remember { SnackbarHostState() }
    var state by remember { mutableStateOf(RagEditorState(initial)) }
    val draft = state.draft
    val saved = state.saved

    SettingsPageScaffold(
        title = stringResource(R.string.niro_brain_project_rag),
        onBack = onBack,
        snackbar = snackbar,
        testTag = "rag.screen",
    ) {
        SettingsGroup(header = stringResource(R.string.niro_rag_embeddings_header)) {
            NiroRow(
                title = stringResource(R.string.niro_rag_use_embedder),
                supporting = stringResource(R.string.niro_rag_use_embedder_desc),
                trailingChevron = null,
                toggleState = draft.enabled,
                onClick = { state = state.edit(draft.copy(enabled = !draft.enabled)) },
                modifier = Modifier.testTag("rag.enabled"),
            )
            Column(Modifier.padding(NiroSpacing.lg)) {
                Text(
                    text = stringResource(R.string.niro_rag_saved_status, localizedRagStatusLine(saved)),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (saved.enabled && validationError(saved) != null) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("rag.status")
                        .niroLiveRegion(),
                )
                if (state.hasUnsavedChanges) {
                    NiroVSpace(NiroSpacing.xs)
                    Text(
                        text = stringResource(R.string.niro_rag_unsaved_changes),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("rag.unsaved")
                            .niroLiveRegion(),
                    )
                }
            }
        }

        SettingsGroup(header = stringResource(R.string.niro_providers_endpoint_header)) {
            Column(Modifier.padding(NiroSpacing.lg)) {
                NiroTextField(
                    value = draft.endpoint,
                    onValueChange = { state = state.edit(draft.copy(endpoint = it)) },
                    label = stringResource(R.string.niro_rag_endpoint_label),
                    placeholder = RagSettings.DEFAULT_ENDPOINT,
                    modifier = Modifier.testTag("rag.endpoint"),
                )
                NiroVSpace(NiroSpacing.sm)
                NiroTextField(
                    value = draft.model,
                    onValueChange = { state = state.edit(draft.copy(model = it)) },
                    label = stringResource(R.string.niro_routing_field_model),
                    placeholder = RagSettings.DEFAULT_MODEL,
                    modifier = Modifier.testTag("rag.model"),
                )
                NiroVSpace(NiroSpacing.sm)
                NiroTextField(
                    value = draft.credentialId,
                    onValueChange = { state = state.edit(draft.copy(credentialId = it)) },
                    label = stringResource(R.string.niro_rag_credential_label),
                    placeholder = RagSettings.DEFAULT_CREDENTIAL_ID,
                    supportingText = stringResource(R.string.niro_rag_credential_hint),
                    modifier = Modifier.testTag("rag.credential"),
                )
                state.draftProblem?.let { problem ->
                    NiroVSpace(NiroSpacing.xs)
                    Text(
                        text = problem,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.niroLiveRegion(),
                    )
                }
                NiroVSpace(NiroSpacing.sm)
                NiroPrimaryButton(
                    text = stringResource(R.string.niro_save),
                    onClick = { state = state.save(onSave) },
                    enabled = canSaveRagSettings(draft),
                    modifier = Modifier.testTag("rag.save"),
                )
                state.result?.let { result ->
                    NiroVSpace(NiroSpacing.xs)
                    Text(
                        text = stringResource(
                            if (result == RagSaveResult.SAVED) R.string.niro_saved else R.string.niro_rag_save_error,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (result == RagSaveResult.SAVED) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.error
                        },
                        modifier = Modifier.niroLiveRegion(),
                    )
                }
            }
        }

        SettingsGroup(header = stringResource(R.string.niro_rag_limit_header)) {
            Text(
                text = stringResource(R.string.niro_rag_limit_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(NiroSpacing.lg)
                    .niroLiveRegion(),
            )
        }
    }
}

@Composable
private fun localizedRagStatusLine(settings: RagSettings): String {
    if (!settings.enabled) return stringResource(R.string.niro_rag_status_off)
    val problem = validationError(settings)
    if (problem != null) return stringResource(R.string.niro_rag_status_broken, problem)
    return stringResource(R.string.niro_rag_configured_unverified, settings.model, settings.endpoint)
}
