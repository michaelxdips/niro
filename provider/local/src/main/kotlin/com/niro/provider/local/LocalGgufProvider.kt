package com.niro.provider.local

import com.niro.core.contracts.GenerationError
import com.niro.core.contracts.GenerationRequest
import com.niro.core.contracts.LlmProvider
import com.niro.core.contracts.ModelDescriptor
import com.niro.core.contracts.ProviderCapabilities
import com.niro.core.contracts.ProviderCredential
import com.niro.core.contracts.StreamEvent
import com.niro.core.model.ModelId
import com.niro.core.model.ProviderId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * GGUF provider over the JNI bridge. The settings snapshot is taken at construction on purpose: the
 * factory builds a new instance whenever the Settings switch changes, so a disabled snapshot can
 * never be revived.
 */
class LocalGgufProvider(
    private val settings: LocalModelSettings,
    private val bridge: LlamaBridgeApi,
    private val lifecycle: LocalModelLifecycle,
) : LlmProvider {

    private val generationMutex = Mutex()

    override val id: ProviderId = ProviderId(PROVIDER_ID)

    override fun knownModels(): List<ModelDescriptor> = settings.pickerModels().map { model ->
        ModelDescriptor(
            modelId = ModelId(model.id),
            displayName = model.displayName,
            supportsVision = false,
            supportsTools = false,
            contextWindowTokens = model.contextLength,
        )
    }

    override suspend fun listModels(credential: ProviderCredential): Result<List<ModelDescriptor>> =
        Result.success(knownModels())

    /** Local llama inference has no tool-call or image path in this bridge, so both say false. */
    override fun capabilities(): ProviderCapabilities = ProviderCapabilities(
        temperature = true,
        maxOutputTokens = true,
        systemPrompt = true,
        thinking = false,
        tools = false,
        attachments = false,
    )

    override fun stream(request: GenerationRequest, credential: ProviderCredential): Flow<StreamEvent> = channelFlow {
        if (!settings.enabled) {
            send(StreamEvent.Failed(GenerationError.BadRequest("local inference is disabled in Settings")))
            return@channelFlow
        }
        val model = settings.pickerModels().firstOrNull { it.id == request.modelId.value }
        if (model == null) {
            send(StreamEvent.Failed(GenerationError.BadRequest("model ${request.modelId.value} is not imported")))
            return@channelFlow
        }
        if (request.tools.isNotEmpty()) {
            send(StreamEvent.Failed(GenerationError.BadRequest("local models do not support tool calls yet")))
            return@channelFlow
        }
        if (request.attachments.isNotEmpty()) {
            send(StreamEvent.Failed(GenerationError.BadRequest("local models do not support attachments")))
            return@channelFlow
        }

        val loaded = lifecycle.load(model, settings.threadCount).getOrElse { error ->
            send(
                StreamEvent.Failed(
                    GenerationError.BadRequest(
                        "cannot load ${model.displayName}: ${error.message ?: "native load failed"}",
                    ),
                ),
            )
            return@channelFlow
        }

        val prompt = renderPrompt(request)
        val maxOutputTokens = (request.maxOutputTokens ?: model.contextLength).coerceAtLeast(1)
        val temperature = (request.temperature ?: DEFAULT_TEMPERATURE).toFloat()

        try {
            generationMutex.withLock {
                val tokens = Channel<StreamEvent>(Channel.UNLIMITED)
                val generator = launch(Dispatchers.IO) {
                    try {
                        val written = bridge.generate(loaded.handle, prompt, maxOutputTokens, temperature) { token ->
                            tokens.trySend(StreamEvent.TextDelta(token)).isSuccess
                        }
                        if (written < 0) throw IllegalStateException("native generation failed with code $written")
                        tokens.close()
                    } catch (t: Throwable) {
                        tokens.close(t)
                    }
                }
                try {
                    for (event in tokens) send(event)
                } finally {
                    generator.cancel()
                }
            }
            send(StreamEvent.Completed("stop"))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            send(StreamEvent.Failed(GenerationError.BadRequest(e.message ?: "local generation failed")))
        } finally {
            bridge.cancel(loaded.handle)
            lifecycle.unload()
        }
    }

    /**
     * Prompt form used by the bridge: one `role: content` line per message, then the assistant cue.
     * ponytail: no per-architecture chat template yet; add when a model misbehaves on ChatML.
     */
    private fun renderPrompt(request: GenerationRequest): String = buildString {
        request.systemPrompt?.takeIf { it.isNotBlank() }?.let { append("system: ").append(it).append('\n') }
        request.messages.forEach { message ->
            append(message.role.name.lowercase()).append(": ").append(message.content).append('\n')
        }
        append("assistant:")
    }

    private companion object {
        const val PROVIDER_ID = "local-gguf"
        const val DEFAULT_TEMPERATURE = 0.7
    }
}
