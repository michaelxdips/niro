package com.niro.chat.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.niro.chat.AppContainer
import com.niro.chat.data.CustomProviderConfig
import com.niro.chat.data.KnownModel
import com.niro.chat.data.ProviderCatalog
import com.niro.chat.localmodels.LocalModelsAccess
import com.niro.core.contracts.ModelDescriptor
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Row model for the provider list: a provider plus everything the UI needs to describe it. */
data class ProviderRow(
    val id: String,
    val displayName: String,
    val baseUrl: String,
    val apiFormat: String,
    val implemented: Boolean,
    val hasKey: Boolean,
    val modelCount: Int,
    val isCustom: Boolean,
    val isActive: Boolean,
)

enum class ProviderCatalogStatus { LOADING, READY, FAILED }

internal class ProviderDetailNotice(val kind: Kind, val modelId: String = "", val count: Int = 0) {
    enum class Kind {
        LOAD_FAILED, DISCOVERY_UNAVAILABLE, DISCOVERY_FAILED, DISCOVERED, EDIT_FAILED,
        MODEL_ALREADY_LISTED, MODEL_ADDED, KEY_REMOVED, KEY_STORED, ACTIVATED,
    }
}

internal data class ProviderDetailState(
    val providerId: String,
    val models: List<KnownModel> = emptyList(),
    val loading: Boolean = false,
    val discovering: Boolean = false,
    val notice: ProviderDetailNotice? = null,
)

class ProvidersViewModel(private val container: AppContainer) : ViewModel() {

    private val _rows = MutableStateFlow<List<ProviderRow>>(emptyList())
    val rows: StateFlow<List<ProviderRow>> = _rows.asStateFlow()

    private val _catalogStatus = MutableStateFlow(ProviderCatalogStatus.LOADING)
    val catalogStatus: StateFlow<ProviderCatalogStatus> = _catalogStatus.asStateFlow()
    private var catalogJob: Job? = null

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    private val selection = ProviderModelSelection(
        scope = viewModelScope,
        loadModels = { id -> container.providerConfigs().firstOrNull { it.id == id }?.knownModels.orEmpty() },
        fetchModels = { id ->
            container.llmProvider(id)?.listModels(container.providers.credentialFor(id))
                ?.getOrThrow()?.map { it.toKnown(id) }
        },
        saveModels = container::saveModels,
        onModelsSaved = ::refresh,
    )
    internal val detail = selection.state

    fun refresh() {
        catalogJob?.cancel()
        catalogJob = viewModelScope.launch {
            _catalogStatus.value = ProviderCatalogStatus.LOADING
            try {
                val settings = container.currentSettings()
                _rows.value = container.providerConfigs().map { config ->
                    val builtIn = ProviderCatalog.builtIns.firstOrNull { it.id == config.id }
                    ProviderRow(
                        id = config.id,
                        displayName = config.displayName,
                        baseUrl = config.baseUrl,
                        apiFormat = config.apiFormat,
                        implemented = builtIn?.implemented ?: true,
                        hasKey = hasKey(config.id),
                        modelCount = config.knownModels.size,
                        isCustom = builtIn == null && config.id != LocalModelsAccess.PROVIDER_ID,
                        isActive = settings.activeProviderId == config.id,
                    )
                }
                _catalogStatus.value = ProviderCatalogStatus.READY
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _catalogStatus.value = ProviderCatalogStatus.FAILED
            }
        }
    }

    fun open(providerId: String) = selection.open(providerId)

    fun close(providerId: String) = selection.close(providerId)

    fun saveKey(providerId: String, key: String) {
        viewModelScope.launch {
            val kind = if (key.isBlank()) {
                container.credentials.remove(providerId)
                ProviderDetailNotice.Kind.KEY_REMOVED
            } else {
                container.credentials.put(providerId, key)
                ProviderDetailNotice.Kind.KEY_STORED
            }
            selection.showNotice(providerId, ProviderDetailNotice(kind))
            refresh()
        }
    }

    fun hasKey(providerId: String): Boolean = container.credentials.get(providerId)?.isNotBlank() == true

    fun discoverModels(providerId: String) = selection.discover(providerId)

    fun addManualModel(providerId: String, modelId: String) {
        if (modelId.isBlank()) return
        selection.editModels(providerId) { existing ->
            if (existing.any { it.modelId == modelId }) {
                ModelEdit(notice = ProviderDetailNotice(ProviderDetailNotice.Kind.MODEL_ALREADY_LISTED))
            } else {
                ModelEdit(
                    models = existing + KnownModel(providerId = providerId, modelId = modelId, displayName = modelId),
                    notice = ProviderDetailNotice(ProviderDetailNotice.Kind.MODEL_ADDED, modelId = modelId),
                )
            }
        }
    }

    fun removeModel(providerId: String, modelId: String) {
        selection.editModels(providerId) { existing -> ModelEdit(existing.filterNot { it.modelId == modelId }) }
    }

    fun activate(providerId: String, modelId: String?) {
        viewModelScope.launch {
            container.settings.updateSettings { it.copy(activeProviderId = providerId, activeModelId = modelId ?: it.activeModelId) }
            selection.showNotice(providerId, ProviderDetailNotice(ProviderDetailNotice.Kind.ACTIVATED))
            refresh()
        }
    }

    fun saveCustomProvider(id: String?, displayName: String, baseUrl: String, apiFormat: String) {
        viewModelScope.launch {
            val providerId = id ?: ("custom-" + UUID.randomUUID().toString().take(8))
            container.saveCustomProvider(
                CustomProviderConfig(id = providerId, displayName = displayName, baseUrl = baseUrl, apiFormat = apiFormat),
            )
            _message.value = "saved $displayName"
            refresh()
        }
    }

    fun removeProvider(providerId: String) {
        selection.close(providerId)
        viewModelScope.launch {
            container.removeProvider(providerId)
            _message.value = "removed $providerId"
            refresh()
        }
    }

    fun clearMessage() {
        _message.value = null
    }

    internal fun clearDetailNotice(providerId: String, notice: ProviderDetailNotice) =
        selection.clearNotice(providerId, notice)
}

internal data class ModelEdit(val models: List<KnownModel>? = null, val notice: ProviderDetailNotice? = null)

internal class ProviderModelSelection(
    private val scope: CoroutineScope,
    private val loadModels: suspend (String) -> List<KnownModel>,
    private val fetchModels: suspend (String) -> List<KnownModel>?,
    private val saveModels: suspend (String, List<KnownModel>) -> Unit,
    private val onModelsSaved: () -> Unit,
) {
    private val _state = MutableStateFlow<ProviderDetailState?>(null)
    val state = _state.asStateFlow()
    private val requestTokens = mutableMapOf<String, Any>()
    private var job: Job? = null

    fun open(providerId: String) {
        _state.value?.let { close(it.providerId) }
        _state.value = ProviderDetailState(providerId)
        request(providerId, ProviderDetailNotice.Kind.LOAD_FAILED) { token ->
            val models = loadModels(providerId)
            current(providerId, token)?.let { _state.value = it.copy(models = models) }
        }
    }

    fun close(providerId: String) {
        if (_state.value?.providerId != providerId) return
        requestTokens.remove(providerId)
        _state.value = null
        job?.cancel()
        job = null
    }

    fun discover(providerId: String) {
        request(providerId, ProviderDetailNotice.Kind.DISCOVERY_FAILED, discovering = true) { token ->
            val models = fetchModels(providerId)
            val active = current(providerId, token) ?: return@request
            if (models == null) {
                _state.value = active.copy(notice = ProviderDetailNotice(ProviderDetailNotice.Kind.DISCOVERY_UNAVAILABLE))
                return@request
            }
            persist(providerId, token, models, ProviderDetailNotice(ProviderDetailNotice.Kind.DISCOVERED, count = models.size))
        }
    }

    fun editModels(providerId: String, edit: (List<KnownModel>) -> ModelEdit) {
        request(providerId, ProviderDetailNotice.Kind.EDIT_FAILED) { token ->
            val result = edit(loadModels(providerId))
            val active = current(providerId, token) ?: return@request
            if (result.models == null) {
                _state.value = active.copy(notice = result.notice)
            } else {
                persist(providerId, token, result.models, result.notice)
            }
        }
    }

    fun showNotice(providerId: String, notice: ProviderDetailNotice) {
        val active = _state.value?.takeIf { it.providerId == providerId } ?: return
        _state.value = active.copy(notice = notice)
    }

    fun clearNotice(providerId: String, notice: ProviderDetailNotice) {
        val active = _state.value?.takeIf { it.providerId == providerId && it.notice === notice } ?: return
        _state.value = active.copy(notice = null)
    }

    private fun current(providerId: String, token: Any): ProviderDetailState? =
        _state.value?.takeIf { it.providerId == providerId && requestTokens[providerId] === token }

    private fun request(
        providerId: String,
        failure: ProviderDetailNotice.Kind,
        discovering: Boolean = false,
        work: suspend (token: Any) -> Unit,
    ) {
        val active = _state.value?.takeIf { it.providerId == providerId } ?: return
        val token = Any()
        requestTokens[providerId] = token
        job?.cancel()
        _state.value = active.copy(loading = !discovering, discovering = discovering, notice = null)
        job = scope.launch {
            try {
                work(token)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                current(providerId, token)?.let { _state.value = it.copy(notice = ProviderDetailNotice(failure)) }
            } finally {
                current(providerId, token)?.let { _state.value = it.copy(loading = false, discovering = false) }
            }
        }
    }

    private suspend fun persist(providerId: String, token: Any, models: List<KnownModel>, notice: ProviderDetailNotice?) {
        saveModels(providerId, models)
        val active = current(providerId, token) ?: return
        _state.value = active.copy(models = models, notice = notice)
        onModelsSaved()
    }
}

private fun ModelDescriptor.toKnown(providerId: String) = KnownModel(
    providerId = providerId,
    modelId = modelId.value,
    displayName = displayName,
    contextWindowTokens = contextWindowTokens,
)
