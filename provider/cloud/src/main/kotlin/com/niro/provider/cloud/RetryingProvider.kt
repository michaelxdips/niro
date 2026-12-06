package com.niro.provider.cloud

import com.niro.core.contracts.GenerationRequest
import com.niro.core.contracts.LlmProvider
import com.niro.core.contracts.ModelDescriptor
import com.niro.core.contracts.ProviderCapabilities
import com.niro.core.contracts.ProviderCredential
import com.niro.core.contracts.StreamEvent
import kotlinx.coroutines.flow.Flow

/**
 * Applies [retryProviderStream] to whichever provider it wraps.
 *
 * Retry lives at the composition root rather than inside the engine, because the rule is about the
 * transport: "the same request may be attempted again as long as nothing has been shown". A decorator
 * keeps [LlmProvider] implementations unaware of it and keeps `:core:presentation` free of a
 * dependency on this module.
 */
class RetryingProvider(
    private val delegate: LlmProvider,
    private val policy: RetryPolicy = RetryPolicy(),
) : LlmProvider {

    override val id = delegate.id

    override fun knownModels(): List<ModelDescriptor> = delegate.knownModels()

    override suspend fun listModels(credential: ProviderCredential): Result<List<ModelDescriptor>> =
        delegate.listModels(credential)

    override fun capabilities(): ProviderCapabilities = delegate.capabilities()

    override fun stream(request: GenerationRequest, credential: ProviderCredential): Flow<StreamEvent> =
        delegate.stream(request, credential).retryProviderStream(policy)
}
