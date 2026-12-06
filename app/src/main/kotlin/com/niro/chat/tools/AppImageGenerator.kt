package com.niro.chat.tools

import com.niro.chat.AppContainer
import com.niro.chat.data.CustomProviderConfig
import com.niro.chat.localmodels.LocalModelsAccess
import com.niro.provider.cloud.CloudImageResult
import com.niro.provider.cloud.GeminiImageClient
import com.niro.provider.cloud.OpenAiImageClient
import com.niro.tool.builtin.ImageGenerationOutcome
import com.niro.tool.builtin.ImageGenerationRequest
import com.niro.tool.builtin.ImageGenerator

/**
 * Resolves the active BYOK provider configuration, credential, and network profile on demand to
 * execute `image_generate`.
 */
class AppImageGenerator(
    private val container: AppContainer,
) : ImageGenerator {

    override suspend fun generate(request: ImageGenerationRequest): ImageGenerationOutcome {
        val settings = container.currentSettings()
        val providerId = settings.activeProviderId
            ?: return ImageGenerationOutcome.Unavailable("no active provider is configured")
        if (providerId == LocalModelsAccess.PROVIDER_ID) {
            return ImageGenerationOutcome.Unavailable("local GGUF models do not support image generation")
        }
        val config = container.providerConfigs(includeLocal = false).firstOrNull { it.id == providerId }
            ?: return ImageGenerationOutcome.Unavailable("active provider $providerId was not found")

        val credential = container.providers.credentialFor(providerId)
        val requiresKey = providerId != "ollama"
        if (requiresKey && credential.secret.isBlank()) {
            return ImageGenerationOutcome.Unavailable("no API key is configured for ${config.displayName}")
        }

        val profile = container.providerNetwork.resolved(providerId).profile
        val result = when (config.apiFormat) {
            CustomProviderConfig.ApiFormat.OPENAI,
            CustomProviderConfig.ApiFormat.OPENAI_RESPONSES -> OpenAiImageClient(
                baseUrl = config.baseUrl,
                apiKey = credential.secret,
                profile = profile,
            ).generate(
                prompt = request.prompt,
                size = request.size,
                quality = request.quality,
                model = request.model,
            )

            CustomProviderConfig.ApiFormat.GEMINI -> GeminiImageClient(
                baseUrl = config.baseUrl,
                apiKey = credential.secret,
                profile = profile,
            ).generate(
                prompt = request.prompt,
                model = request.model,
            )

            else -> return ImageGenerationOutcome.Unavailable(
                "provider ${config.displayName} (${config.apiFormat}) does not expose an image generation endpoint",
            )
        }

        return when (result) {
            is CloudImageResult.Success -> ImageGenerationOutcome.Generated(
                bytes = result.bytes,
                mimeType = result.mimeType,
                revisedPrompt = result.revisedPrompt,
            )
            is CloudImageResult.Failure -> ImageGenerationOutcome.Failed(result.message)
        }
    }
}
