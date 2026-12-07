package com.niro.provider.cloud

import com.niro.core.contracts.GenerationRequest
import com.niro.core.contracts.ModelDescriptor

/**
 * Known model capability hints plus pre-upload validation (`GAP-026`).
 * Unknown models retain `null` for tri-state capabilities so the UI shows them honestly as unknown.
 */
object ModelCapabilityMatrix {

    fun enrich(descriptor: ModelDescriptor): ModelDescriptor {
        val id = descriptor.modelId.value.lowercase()
        return when {
            id.startsWith("gpt-4o") || id.startsWith("gpt-4.1") || id.startsWith("gpt-5") -> descriptor.copy(
                supportsVision = true,
                supportsTools = true,
                supportsReasoning = descriptor.supportsReasoning ?: id.startsWith("gpt-5"),
                supportsStructuredOutput = true,
            )
            id.startsWith("o1") || id.startsWith("o3") || id.startsWith("o4") -> descriptor.copy(
                supportsVision = true,
                supportsTools = true,
                supportsReasoning = true,
                supportsStructuredOutput = true,
            )
            id.startsWith("claude-3-5") || id.startsWith("claude-3-7") ||
                id.startsWith("claude-sonnet-4") || id.startsWith("claude-opus-4") ||
                id.startsWith("claude-haiku-4") -> descriptor.copy(
                supportsVision = true,
                supportsTools = true,
                supportsReasoning = descriptor.supportsReasoning
                    ?: (id.startsWith("claude-3-7") || id.contains("-4")),
                supportsStructuredOutput = descriptor.supportsStructuredOutput ?: true,
            )
            id.startsWith("gemini-2") || id.startsWith("gemini-1.5") -> descriptor.copy(
                supportsVision = true,
                supportsTools = true,
                supportsReasoning = descriptor.supportsReasoning ?: id.startsWith("gemini-2"),
                supportsStructuredOutput = true,
                supportsAudio = true,
            )
            id.startsWith("deepseek-reasoner") -> descriptor.copy(
                supportsTools = true,
                supportsReasoning = true,
                supportsStructuredOutput = descriptor.supportsStructuredOutput ?: true,
            )
            id.startsWith("deepseek-chat") -> descriptor.copy(
                supportsTools = true,
                supportsReasoning = false,
                supportsStructuredOutput = descriptor.supportsStructuredOutput ?: true,
            )
            id.startsWith("minimax-m1") || id.startsWith("minimax-text") -> descriptor.copy(
                supportsTools = true,
                supportsReasoning = id.startsWith("minimax-m1"),
                supportsStructuredOutput = descriptor.supportsStructuredOutput ?: true,
            )
            else -> descriptor
        }
    }

    fun validateRequest(descriptor: ModelDescriptor, request: GenerationRequest): Result<Unit> {
        if (request.attachments.isNotEmpty() && !descriptor.supportsVision) {
            return Result.failure(
                IllegalArgumentException("Model '${descriptor.displayName}' does not support image attachments."),
            )
        }
        if (request.responseSchema != null && descriptor.supportsStructuredOutput == false) {
            return Result.failure(
                IllegalArgumentException("Model '${descriptor.displayName}' does not support structured JSON outputs."),
            )
        }
        return Result.success(Unit)
    }
}
