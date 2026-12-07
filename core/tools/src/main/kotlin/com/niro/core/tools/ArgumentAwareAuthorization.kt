package com.niro.core.tools

import com.niro.core.contracts.ToolExecutionScope

/**
 * A [ToolAuthorization] that also sees the arguments.
 *
 * The plain interface answers "may this tool run at all"; this one answers "may it run *with these
 * arguments*", which is the only way a rule like `*rm -rf*` can exist.
 */
interface ArgumentAwareAuthorization : ToolAuthorization {
    fun decide(toolName: String, argumentsJson: String): ToolTier

    fun decide(scope: ToolExecutionScope?, toolName: String, argumentsJson: String): ToolTier =
        decide(toolName, argumentsJson)

    override fun tierFor(toolName: String): ToolTier = decide(toolName, "")
}

/** Lets a conversation-scoped approval layer sit in front of the rule engine. */
class ScopedAuthorization(
    private val rules: ArgumentAwareAuthorization,
    private val approvedForConversation: (String) -> Boolean,
) : ArgumentAwareAuthorization {

    override fun decide(toolName: String, argumentsJson: String): ToolTier =
        decide(scope = null, toolName = toolName, argumentsJson = argumentsJson)

    override fun decide(scope: ToolExecutionScope?, toolName: String, argumentsJson: String): ToolTier {
        // Deny is checked first and cannot be overridden by an approval from this conversation.
        val decision = rules.decide(scope, toolName, argumentsJson)
        if (decision == ToolTier.DENIED) return ToolTier.DENIED
        if (approvedForConversation(toolName)) return ToolTier.READ_ONLY
        return decision
    }
}
