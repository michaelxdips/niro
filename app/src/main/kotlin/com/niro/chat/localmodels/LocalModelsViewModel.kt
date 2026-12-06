package com.niro.chat.localmodels

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.niro.chat.R
import com.niro.chat.data.SettingsStore
import com.niro.chat.ui.settings.LocalModelRow
import com.niro.chat.ui.settings.LocalModelsState
import com.niro.chat.ui.settings.LocalRuntimeAvailability
import com.niro.provider.local.ContentResolverSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Own this ViewModel above the settings route to retain imports across configuration changes. */
class LocalModelsViewModel(
    application: Application,
    private val repository: LocalModelsRepository,
    private val settingsStore: SettingsStore,
) : AndroidViewModel(application) {
    private val app = application
    private val detector = LocalRuntimeDetector({ installedLocalLibraryPresent(app) })
    private val _state = MutableStateFlow(LocalModelsState(busy = true))
    private var pendingUri: Uri? = null
    val state: StateFlow<LocalModelsState> = _state.asStateFlow()

    init {
        runOperation(initial = true) { null }
    }

    fun setEnabled(enabled: Boolean) {
        if (_state.value.busy) return
        if (!enabled) _state.value = _state.value.copy(enabled = false)
        runOperation {
            settingsStore.setLocalModelsEnabled(enabled)
            null
        }
    }

    /** A cancelled OpenDocument result is a no-op, including the current notice. */
    fun onDocumentSelected(uri: Uri?) {
        if (uri == null) return
        if (_state.value.busy) {
            pendingUri = uri
            return
        }
        runOperation {
            val name = if (uri.scheme == "content" && !uri.authority.isNullOrBlank()) documentName(uri) else null
            when (val result = repository.import(uri.toString(), name, ContentResolverSource(app.contentResolver))) {
                LocalModelImportResult.Cancelled, is LocalModelImportResult.Imported -> null
                is LocalModelImportResult.Failed -> result.reason
            }
        }
    }

    fun removeModel(id: String) {
        if (_state.value.busy) return
        runOperation {
            if (repository.removeModel(id)) null else "Could not remove the imported model or save its list."
        }
    }

    fun reportPickerUnavailable() {
        _state.value = _state.value.copy(notice = "The system file picker is unavailable on this device.")
    }

    private fun runOperation(initial: Boolean = false, action: suspend () -> String?) {
        if (!initial && _state.value.busy) return
        _state.value = _state.value.copy(busy = true, notice = null)
        viewModelScope.launch {
            try {
                val next = withContext(Dispatchers.IO) {
                    val notice = action()
                    val settings = repository.settings()
                    val enabled = settingsStore.settings.first().localModelsEnabled
                    val runtime = detector.detect(enabled)
                    val models = repository.providerModels(settings)
                    LocalModelsState(
                        moduleOnClasspath = true,
                        enabled = enabled,
                        runtime = runtime,
                        models = settings.models.map { LocalModelRow(it.id, it.displayName, it.byteSize, it.architecture) },
                        providerModels = models,
                        notice = notice ?: if (models.size != settings.models.size) {
                            "Some imported files are missing or inaccessible. Remove them from this list and import again."
                        } else null,
                    )
                }
                _state.value = next
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                val enabled = try {
                    settingsStore.settings.first().localModelsEnabled
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    false
                }
                _state.value = _state.value.copy(
                    enabled = enabled,
                    runtime = LocalRuntimeAvailability.BUILT_RUNTIME_UNVERIFIED,
                    busy = false,
                    notice = app.getString(R.string.niro_local_settings_error),
                )
            }
            pendingUri?.let { uri ->
                pendingUri = null
                onDocumentSelected(uri)
            }
        }
    }

    private fun documentName(uri: Uri): String? = try {
        app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
        }
    } catch (_: Exception) {
        null
    }
}
