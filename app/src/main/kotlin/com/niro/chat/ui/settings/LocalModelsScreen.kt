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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.niro.chat.R
import com.niro.chat.ui.components.NiroConfirmDialog
import com.niro.chat.ui.components.NiroDivider
import com.niro.chat.ui.components.NiroRow
import com.niro.chat.ui.components.NiroTextButton
import com.niro.chat.ui.components.NiroTonalButton
import com.niro.chat.ui.theme.NiroSpacing
import com.niro.chat.ui.theme.niroLiveRegion
import com.niro.provider.local.LocalModel
import com.niro.provider.local.LocalModelSettings

/** Whether this build even has the GGUF module and its native library. */
enum class LocalRuntimeAvailability {
    /** `:provider:local` is not on the app classpath: no import, no list, no switch. */
    NOT_BUILT,

    /** The module is there, but `libniro_llama.so` is absent: import still works, loading cannot. */
    BUILT_RUNTIME_ABSENT,

    /** The library has not been loaded, so its loadability is not known. */
    BUILT_RUNTIME_UNVERIFIED,

    /** The native library loaded successfully. This does not validate individual model files. */
    BUILT_RUNTIME_READY,
}

/** One imported GGUF file, described for the list. */
data class LocalModelRow(
    val id: String,
    val displayName: String,
    val byteSize: Long,
    val architecture: String?,
)

/** UI state and the single guarded snapshot exposed to the model picker integration. */
data class LocalModelsState(
    val moduleOnClasspath: Boolean = true,
    val enabled: Boolean = false,
    val runtime: LocalRuntimeAvailability = LocalRuntimeAvailability.BUILT_RUNTIME_UNVERIFIED,
    val models: List<LocalModelRow> = emptyList(),
    val notice: String? = null,
    val busy: Boolean = false,
    val providerModels: List<LocalModel> = emptyList(),
) {
    private val pickerEnabled: Boolean
        get() = moduleOnClasspath && enabled && !busy && runtime == LocalRuntimeAvailability.BUILT_RUNTIME_READY

    val pickerModels: List<LocalModelRow>
        get() = if (pickerEnabled) models.filter { row -> providerModels.any { it.id == row.id } } else emptyList()

    val pickerProviderSettings: LocalModelSettings
        get() = LocalModelSettings(
            enabled = pickerEnabled,
            models = if (pickerEnabled) providerModels.filter { candidate -> models.any { it.id == candidate.id } }
            else emptyList(),
        )
}

/**
 * The status sentence. It never says "ready" for a build that cannot load anything, and it never
 * implies a disabled feature is doing work.
 */
fun localModelsStatus(state: LocalModelsState): String = when {
    !state.moduleOnClasspath ->
        "Local inference is not built into this app: the GGUF module is not on the classpath and no " +
            "libniro_llama.so ships with this build. There is nothing to enable, import or load yet."
    state.busy ->
        "Updating local models. Models are temporarily hidden from the picker."
    state.runtime == LocalRuntimeAvailability.BUILT_RUNTIME_ABSENT ->
        "The GGUF runtime library is missing or could not be loaded on this device. " +
            "Imported files stay on disk and are not offered to any model picker."
    !state.enabled ->
        "Local models are off. No new local model appears in the picker."
    state.runtime == LocalRuntimeAvailability.BUILT_RUNTIME_UNVERIFIED ||
        state.runtime == LocalRuntimeAvailability.NOT_BUILT ->
        "The local runtime has not been verified. Models are hidden from the picker."
    state.models.isEmpty() ->
        "On, but no GGUF file has been imported yet."
    else ->
        "${state.models.size} GGUF model(s) imported. The runtime loaded, but each model still needs to load."
}

/** The switch and the importer only exist when the module is actually linked in. */
fun localModelsControlsAvailable(state: LocalModelsState): Boolean = state.moduleOnClasspath

/** Local GGUF models: the opt-in switch, SAF importer, and imported list. */
@Composable
fun LocalModelsScreen(
    state: LocalModelsState,
    onToggleEnabled: (Boolean) -> Unit,
    onPickModelFile: () -> Unit,
    onRemoveModel: (String) -> Unit,
    onUseModel: (String) -> Unit,
    onBack: () -> Unit,
) {
    val snackbar = remember { SnackbarHostState() }
    var pendingRemove by remember { mutableStateOf<LocalModelRow?>(null) }

    pendingRemove?.let { model ->
        NiroConfirmDialog(
            title = stringResource(R.string.niro_local_remove_confirm_title),
            text = stringResource(R.string.niro_local_remove_confirm_body, model.displayName),
            confirmLabel = stringResource(R.string.niro_remove),
            onConfirm = {
                onRemoveModel(model.id)
                pendingRemove = null
            },
            onDismiss = { pendingRemove = null },
        )
    }

    SettingsPageScaffold(
        title = stringResource(R.string.niro_brain_local_models),
        onBack = onBack,
        snackbar = snackbar,
        testTag = "local-models.screen",
    ) {
        SettingsGroup(header = stringResource(R.string.niro_local_status_header)) {
            SettingsCardBody(verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(NiroSpacing.xs)) {
                Text(
                    text = localizedModelsStatus(state),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("local-models.status")
                        .niroLiveRegion(),
                )
                Text(
                    text = stringResource(R.string.niro_local_capabilities),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                state.notice?.let { message ->
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.niroLiveRegion(),
                    )
                }
            }
        }

        if (!localModelsControlsAvailable(state)) return@SettingsPageScaffold

        SettingsGroup(header = stringResource(R.string.niro_local_inference_header)) {
            NiroRow(
                title = stringResource(R.string.niro_local_enable_title),
                supporting = stringResource(R.string.niro_local_enable_desc),
                enabled = !state.busy,
                toggleState = state.enabled,
                onClick = { onToggleEnabled(!state.enabled) },
                modifier = Modifier.testTag("local-models.enabled"),
            )
        }

        SettingsGroup(header = stringResource(R.string.niro_settings_models)) {
            if (state.models.isEmpty()) {
                Text(
                    text = stringResource(R.string.niro_local_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(NiroSpacing.lg)
                        .niroLiveRegion(),
                )
            }
            state.models.forEachIndexed { index, model ->
                if (index > 0) NiroDivider()
                val removeDesc = stringResource(R.string.niro_local_remove_copy_desc, model.displayName)
                NiroRow(
                    title = model.displayName,
                    supporting = localizedModelSummary(model),
                    badge = when {
                        !state.enabled -> stringResource(R.string.niro_local_hidden_badge)
                        state.runtime != LocalRuntimeAvailability.BUILT_RUNTIME_READY -> stringResource(
                            R.string.niro_local_runtime_unavailable,
                        )
                        else -> null
                    },
                    modifier = Modifier.testTag("local-models.model.${model.id}"),
                    trailing = {
                        Column {
                            if (state.pickerModels.any { it.id == model.id }) {
                                NiroTextButton(
                                    text = stringResource(R.string.niro_local_use),
                                    onClick = { onUseModel(model.id) },
                                    modifier = Modifier.testTag("local-models.use.${model.id}"),
                                )
                            }
                            NiroTextButton(
                                text = stringResource(R.string.niro_local_remove_copy),
                                onClick = { pendingRemove = model },
                                enabled = !state.busy,
                                modifier = Modifier
                                    .semantics { contentDescription = removeDesc }
                                    .testTag("local-models.remove.${model.id}"),
                            )
                        }
                    },
                )
            }
            NiroDivider()
            Text(
                text = stringResource(R.string.niro_local_remove_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.sm),
            )
            NiroTonalButton(
                text = stringResource(R.string.niro_local_import_gguf),
                onClick = onPickModelFile,
                enabled = !state.busy,
                modifier = Modifier
                    .padding(NiroSpacing.lg)
                    .testTag("local-models.import"),
            )
        }
    }
}

@Composable
private fun localizedModelsStatus(state: LocalModelsState): String = when {
    !state.moduleOnClasspath -> stringResource(R.string.niro_local_status_not_built)
    state.busy -> stringResource(R.string.niro_local_status_busy)
    state.runtime == LocalRuntimeAvailability.BUILT_RUNTIME_ABSENT -> stringResource(R.string.niro_local_status_absent)
    !state.enabled -> stringResource(R.string.niro_local_status_off)
    state.runtime == LocalRuntimeAvailability.BUILT_RUNTIME_UNVERIFIED ||
        state.runtime == LocalRuntimeAvailability.NOT_BUILT -> stringResource(R.string.niro_local_status_unverified)
    state.models.isEmpty() -> stringResource(R.string.niro_local_status_empty)
    else -> stringResource(R.string.niro_local_status_ready, state.models.size)
}

@Composable
private fun localizedModelSummary(model: LocalModelRow): String {
    val sizeMb = model.byteSize / (1024 * 1024)
    val architecture = model.architecture?.takeIf { it.isNotBlank() }
        ?: stringResource(R.string.niro_local_unknown_arch)
    return stringResource(R.string.niro_local_summary, sizeMb, architecture)
}

/** Size and architecture reported from the imported file. */
fun localModelSummary(model: LocalModelRow): String {
    val sizeMb = model.byteSize / (1024 * 1024)
    val architecture = model.architecture?.takeIf { it.isNotBlank() } ?: "unknown architecture"
    return "$sizeMb MB, $architecture"
}
