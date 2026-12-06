package com.niro.chat.localmodels

import com.niro.chat.data.SettingsStore
import com.niro.chat.ui.settings.LocalModelRow
import com.niro.chat.ui.settings.LocalModelsState
import com.niro.chat.ui.settings.LocalRuntimeAvailability
import com.niro.core.contracts.GenerationError
import com.niro.core.contracts.GenerationRequest
import com.niro.core.contracts.LlmProvider
import com.niro.core.contracts.ModelDescriptor
import com.niro.core.contracts.ProviderCredential
import com.niro.core.contracts.StreamEvent
import com.niro.provider.local.LocalProviderStart
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Resolves the picker from persisted settings and rechecks them before each local run. */
class LocalModelsAccess(
    private val repository: LocalModelsRepository,
    private val detector: LocalRuntimeDetector,
    private val picker: LocalModelsPicker = LocalModelsPicker(),
    private val settingsStore: SettingsStore,
) {
    private val slot = Mutex()

    suspend fun provider(): LlmProvider? {
        val current = resolve() ?: return null
        return object : LlmProvider {
            override val id = current.id
            override fun knownModels(): List<ModelDescriptor> = current.knownModels()
            override fun capabilities() = current.capabilities()
            override suspend fun listModels(credential: ProviderCredential): Result<List<ModelDescriptor>> =
                Result.success(withContext(Dispatchers.IO) { resolve()?.knownModels().orEmpty() })

            override fun stream(request: GenerationRequest, credential: ProviderCredential): Flow<StreamEvent> = flow {
                slot.withLock {
                    val available = withContext(Dispatchers.IO) { resolve() }
                    if (available == null) {
                        emit(StreamEvent.Failed(GenerationError.BadRequest("local models are disabled or unavailable")))
                    } else {
                        val text = request.messages.lastOrNull { it.role == com.niro.core.model.MessageRole.USER }?.content.orEmpty()
                        if (!com.niro.chat.data.attachment.AttachmentPrompt.canSendDocuments(emptyList(), available.capabilities().tools, text)) {
                            emit(StreamEvent.Failed(GenerationError.BadRequest(com.niro.chat.data.attachment.AttachmentPrompt.DOCUMENT_TOOLS_ERROR)))
                        } else {
                            emitAll(available.stream(request, credential))
                        }
                    }
                }
            }
        }
    }

    private suspend fun resolve(): LlmProvider? = try {
        if (settingsStore.settings.first().localModelsEnabled) resolveEnabled() else null
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        null
    }

    private fun resolveEnabled(): LlmProvider? = synchronized(repository) {
        try {
            val settings = repository.settings()
            val models = repository.providerModels(settings)
            if (models.isEmpty()) return@synchronized null
            val runtime = detector.detect(true)
            if (runtime != LocalRuntimeAvailability.BUILT_RUNTIME_READY) return@synchronized null
            val state = LocalModelsState(
                enabled = true,
                runtime = runtime,
                models = settings.models.map { LocalModelRow(it.id, it.displayName, it.byteSize, it.architecture) },
                providerModels = models,
            )
            (picker.start(state) as? LocalProviderStart.Ready)?.provider
        } catch (_: Exception) {
            null
        } catch (_: LinkageError) {
            null
        }
    }

    companion object {
        const val PROVIDER_ID = "local-gguf"
    }
}
