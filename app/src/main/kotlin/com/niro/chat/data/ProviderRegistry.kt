package com.niro.chat.data

import com.niro.core.contracts.LlmProvider
import com.niro.core.model.ModelId
import com.niro.core.model.ProviderId
import com.niro.provider.cloud.AnthropicProvider
import com.niro.provider.cloud.GeminiProvider
import com.niro.provider.cloud.OpenAiCompatibleProvider
import com.niro.provider.cloud.OpenAiResponsesProvider
import com.niro.provider.cloud.ProviderNetworkProfile
import com.niro.provider.cloud.ReasoningStyle
import com.niro.provider.cloud.networkJsonTransport
import com.niro.provider.cloud.networkSseTransport

/**
 * Built-in provider catalogue.
 *
 * [implemented] is deliberately explicit: only protocols the app can actually speak are marked
 * implemented. Anthropic and Gemini need their own wire adapters and are listed but not selectable
 * for sending yet - claiming otherwise would be dishonest.
 */
data class BuiltInProvider(
    val id: String,
    val displayName: String,
    val defaultBaseUrl: String,
    val apiFormat: String,
    val implemented: Boolean,
    val requiresKey: Boolean = true,
)

object ProviderCatalog {
    val builtIns: List<BuiltInProvider> = listOf(
        BuiltInProvider("openai", "OpenAI", "https://api.openai.com/v1", CustomProviderConfig.ApiFormat.OPENAI, implemented = true),
        BuiltInProvider("deepseek", "DeepSeek", "https://api.deepseek.com/v1", CustomProviderConfig.ApiFormat.OPENAI, implemented = true),
        BuiltInProvider("minimax", "MiniMax", "https://api.minimax.io/v1", CustomProviderConfig.ApiFormat.OPENAI, implemented = true),
        BuiltInProvider("qwen", "Qwen", "https://dashscope.aliyuncs.com/compatible-mode/v1", CustomProviderConfig.ApiFormat.OPENAI, implemented = true),
        BuiltInProvider("groq", "Groq", "https://api.groq.com/openai/v1", CustomProviderConfig.ApiFormat.OPENAI, implemented = true),
        BuiltInProvider("openrouter", "Open Router", "https://openrouter.ai/api/v1", CustomProviderConfig.ApiFormat.OPENAI, implemented = true),
        BuiltInProvider("opencodego", "OpenCode Go", "https://opencode.ai/zen/v1", CustomProviderConfig.ApiFormat.OPENAI, implemented = true),
        BuiltInProvider("ollama", "Ollama", "http://127.0.0.1:11434/v1", CustomProviderConfig.ApiFormat.OPENAI, implemented = true, requiresKey = false),
        BuiltInProvider("anthropic", "Anthropic", "https://api.anthropic.com/v1", CustomProviderConfig.ApiFormat.ANTHROPIC, implemented = true),
        BuiltInProvider("google", "Google", "https://generativelanguage.googleapis.com/v1beta", CustomProviderConfig.ApiFormat.GEMINI, implemented = true),
    )
}

/**
 * Creates adapters from configuration. One place where a provider id becomes a real client.
 *
 * [networkProfile] resolves the per-provider proxy and extra headers. The default resolves to an
 * empty profile, so a build that has not wired the store behaves exactly as before; when the store is
 * supplied, streaming and model discovery share one proxied client and the transport merges the
 * extra headers behind the adapter's own, which keeps authentication authoritative.
 */
class ProviderFactory(
    private val credentials: com.niro.chat.security.SecureCredentialStore,
    private val networkProfile: (providerId: String) -> ProviderNetworkProfile = { ProviderNetworkProfile() },
) {

    fun create(config: ProviderConfig): LlmProvider {
        val profile = networkProfile(config.id)
        return when (config.apiFormat) {
            CustomProviderConfig.ApiFormat.OPENAI -> OpenAiCompatibleProvider(
                id = ProviderId(config.id),
                baseUrl = config.baseUrl,
                models = config.knownModels.toDescriptors(),
                transport = networkSseTransport(profile),
                // Each family uses a different reasoning knob (see provider/cloud ReasoningStyle): sending
                // `reasoning_effort` to Qwen or DeepSeek is simply the wrong field, so it is chosen here
                // rather than guessed inside the adapter.
                reasoningStyle = reasoningStyleFor(config.id),
                discovery = networkJsonTransport(profile),
            )
            CustomProviderConfig.ApiFormat.OPENAI_RESPONSES -> OpenAiResponsesProvider(
                id = ProviderId(config.id),
                baseUrl = config.baseUrl,
                models = config.knownModels.toDescriptors(),
                transport = networkSseTransport(profile),
                discovery = networkJsonTransport(profile),
            )
            CustomProviderConfig.ApiFormat.ANTHROPIC -> AnthropicProvider(
                id = ProviderId(config.id),
                baseUrl = config.baseUrl,
                models = config.knownModels.toDescriptors(),
                transport = networkSseTransport(profile),
                discovery = networkJsonTransport(profile),
            )
            CustomProviderConfig.ApiFormat.GEMINI -> GeminiProvider(
                id = ProviderId(config.id),
                baseUrl = config.baseUrl,
                models = config.knownModels.toDescriptors(),
                transport = networkSseTransport(profile),
                discovery = networkJsonTransport(profile),
            )
            else -> throw UnsupportedOperationException(
                "API format ${config.apiFormat} has no adapter; provider ${config.displayName} cannot send requests",
            )
        }
    }

    /**
     * Fails closed: an unreadable (corrupted) credential record must not crash the send path, and must
     * not be silently replaced by an empty string that looks like "no key". The caller surfaces the
     * resulting provider auth failure to the user.
     */
    fun credentialFor(providerId: String): com.niro.core.contracts.ProviderCredential {
        val secret = runCatching { credentials.get(providerId) }
            .onFailure { error ->
                // Deliberately no logging of the value; only the failure kind.
                secretsUnreadable[providerId] = error::class.simpleName ?: "credential read failed"
            }
            .getOrNull()
        return com.niro.core.contracts.ProviderCredential(secret.orEmpty())
    }

    /** Provider ids whose stored key could not be decrypted, with the failure kind (never the value). */
    val secretsUnreadable: MutableMap<String, String> = mutableMapOf()
}

data class ProviderConfig(
    val id: String,
    val displayName: String,
    val baseUrl: String,
    val apiFormat: String,
    val knownModels: List<KnownModel> = emptyList(),
)

/** Model catalogue entry → wire descriptor. One place, so every adapter sees the same shape. */
private fun List<KnownModel>.toDescriptors(): List<com.niro.core.contracts.ModelDescriptor> = map { model ->
    com.niro.provider.cloud.ModelCapabilityMatrix.enrich(
        com.niro.core.contracts.ModelDescriptor(
            modelId = ModelId(model.modelId),
            displayName = model.displayName,
            contextWindowTokens = model.contextWindowTokens,
        ),
    )
}

/**
 * Reasoning knob per provider family, resolved from the provider id.
 *
 * OpenRouter takes `reasoning: {effort}`, Qwen/DashScope compatible mode takes `enable_thinking`, and
 * DeepSeek's chat endpoint has no reasoning switch at all, telling it otherwise would produce a field
 * the API ignores. Custom providers default to the OpenAI effort field, which is the safest neutral.
 */
private fun reasoningStyleFor(providerId: String): ReasoningStyle = when (providerId) {
    "openrouter" -> ReasoningStyle.OPENROUTER
    "qwen" -> ReasoningStyle.QWEN_ENABLE_THINKING
    "deepseek" -> ReasoningStyle.DEEPSEEK
    "minimax" -> ReasoningStyle.MINIMAX
    else -> ReasoningStyle.OPENAI_EFFORT
}
