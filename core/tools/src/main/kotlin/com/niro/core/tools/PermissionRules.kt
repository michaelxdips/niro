package com.niro.core.tools

/** What a rule does when it matches. Deny always wins over allow, regardless of order in the file. */
enum class PermissionEffect { ALLOW, DENY }

/**
 * One glob rule over `tool` or `tool` plus its arguments.
 *
 * Patterns are case-insensitive and matched against the tool name and the argument text together, so
 * `*rm -rf*` can forbid a dangerous command without needing per-tool special cases.
 */
data class PermissionRule(
    val pattern: String,
    val effect: PermissionEffect,
) {
    private val regex: Regex = glob(pattern.trim().lowercase())

    fun matches(toolName: String, argumentsJson: String): Boolean {
        val subject = "$toolName $argumentsJson".lowercase()
        return regex.matches(subject) || regex.matches(toolName.lowercase())
    }

    private companion object {
        /**
         * `*` is any run of characters and `?` is one. Everything else is literal, which keeps a rule
         * such as a path glob predictable instead of introducing a second regex dialect to reason about.
         */
        fun glob(pattern: String): Regex {
            val out = StringBuilder("^")
            for (c in pattern) {
                when (c) {
                    '*' -> out.append(".*")
                    '?' -> out.append('.')
                    in ".()+|^$@%[]{}\\".toCharArray() -> out.append('\\').append(c)
                    else -> out.append(c)
                }
            }
            return Regex(out.append('$').toString())
        }
    }
}

/**
 * Ordered permission evaluation with the one property that matters: a deny rule is absolute.
 *
 * It is evaluated before any allow rule and before any "already approved" cache, because a rule the
 * user wrote to forbid something must not be defeated by a tool they approved last week.
 *
 * Rules live here; the approval cache lives elsewhere. Mixing them is how a policy quietly stops
 * being a policy.
 */
class RuleBasedAuthorization(
    rules: List<PermissionRule> = emptyList(),
    private val fallback: ToolTier = ToolTier.CONFIRM,
) : ArgumentAwareAuthorization {

    private val denyRules = rules.filter { it.effect == PermissionEffect.DENY }
    private val allowRules = rules.filter { it.effect == PermissionEffect.ALLOW }

    override fun tierFor(toolName: String): ToolTier = decide(toolName, "")

    override fun decide(toolName: String, argumentsJson: String): ToolTier {
        if (denyRules.any { it.matches(toolName, argumentsJson) }) return ToolTier.DENIED
        if (allowRules.any { it.matches(toolName, argumentsJson) }) return ToolTier.READ_ONLY
        return fallback
    }

    /** The rules that produced a decision, for the UI to explain a refusal instead of just denying. */
    fun explainingRule(toolName: String, argumentsJson: String): PermissionRule? =
        denyRules.firstOrNull { it.matches(toolName, argumentsJson) }
            ?: allowRules.firstOrNull { it.matches(toolName, argumentsJson) }
}

/** How long an approval may stay unanswered before it is treated as a refusal. */
enum class PermissionScope {
    /** This call only. */
    ONCE,

    /** Every call with the same tool in the current conversation, kept in memory. */
    CONVERSATION,

    /** Every call with this tool, persisted. */
    ALWAYS,
}
