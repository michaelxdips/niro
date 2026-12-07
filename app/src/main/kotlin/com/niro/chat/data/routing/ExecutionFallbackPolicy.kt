package com.niro.chat.data.routing

enum class ExecutionLocality {
    LOCAL_DEVICE,
    USER_RUNNER,
    CLOUD_API,
}

enum class FailureCategory {
    NETWORK,
    QUOTA,
    CAPABILITY_MISMATCH,
}

sealed interface FallbackDecision {
    data object AllowAutomaticRetry : FallbackDecision
    data class RequiresUserConsent(val reason: String, val targetLocality: ExecutionLocality, val targetProviderId: String) :
        FallbackDecision
    data class Blocked(val reason: String) : FallbackDecision
}

/**
 * Explicit execution locality and provider fallback policy (`GAP-027`, `GAP-075`).
 * Never silently moves attachments across providers or shifts local/runner payloads to cloud APIs.
 */
object ExecutionFallbackPolicy {

    fun evaluate(
        failureCategory: FailureCategory,
        fromLocality: ExecutionLocality,
        toLocality: ExecutionLocality,
        fromProviderId: String,
        toProviderId: String,
        hasAttachments: Boolean,
    ): FallbackDecision {
        if (fromLocality != toLocality) {
            return FallbackDecision.RequiresUserConsent(
                reason = "Changing execution locality from ${fromLocality.name} to ${toLocality.name} requires explicit user approval.",
                targetLocality = toLocality,
                targetProviderId = toProviderId,
            )
        }
        val switchingProvider = fromProviderId != toProviderId
        if (switchingProvider && hasAttachments) {
            return FallbackDecision.RequiresUserConsent(
                reason = "Moving attachments from '$fromProviderId' to '$toProviderId' requires explicit user approval.",
                targetLocality = toLocality,
                targetProviderId = toProviderId,
            )
        }
        if (switchingProvider && (failureCategory == FailureCategory.QUOTA || failureCategory == FailureCategory.CAPABILITY_MISMATCH)) {
            return FallbackDecision.RequiresUserConsent(
                reason = "Switching provider to '$toProviderId' after ${failureCategory.name} requires confirmation.",
                targetLocality = toLocality,
                targetProviderId = toProviderId,
            )
        }
        return FallbackDecision.AllowAutomaticRetry
    }
}
