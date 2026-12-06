package com.niro.chat.data.routing

import kotlinx.serialization.Serializable

/** Provider and model a turn is sent to. */
@Serializable
data class ModelRoute(
    val providerId: String,
    val modelId: String,
) {
    val label: String get() = "$providerId/$modelId"
}

/**
 * One routing rule.
 *
 * A rule matches when every condition it declares holds: the prompt length is inside
 * `[minPromptChars, maxPromptChars]` (both inclusive, either may be absent) and, when [keywords] is
 * not empty, at least one keyword occurs in the prompt. Keyword matching is case-insensitive
 * substring matching on purpose: this picks a model, it is not a search index, and word boundaries
 * would make "summarise" miss a rule written for "summary".
 *
 * A rule with no condition at all is refused by [validationErrors]: a catch-all rule that silently
 * outranks everything else is a configuration accident, not a routing policy.
 */
@Serializable
data class RoutingRule(
    val id: String,
    val title: String,
    val route: ModelRoute,
    val minPromptChars: Int? = null,
    val maxPromptChars: Int? = null,
    val keywords: List<String> = emptyList(),
    /** Higher first; ties break on [id] so the outcome never depends on list order. */
    val priority: Int = 0,
    val enabled: Boolean = true,
)

@Serializable
data class RoutingPolicy(
    val rules: List<RoutingRule> = emptyList(),
    /** Used when no rule matches. `null` means "keep the model the user already selected". */
    val defaultRoute: ModelRoute? = null,
)

enum class RoutingSource {
    /** The user named a model for this turn; rules do not apply. */
    EXPLICIT_OVERRIDE,
    RULE,
    DEFAULT,
}

/**
 * The choice plus the sentence that explains it. [reason] is user-visible copy: it names the rule and
 * the condition that fired, or says the default route was used, so the routing is never a black box.
 */
data class RoutingDecision(
    val route: ModelRoute,
    val source: RoutingSource,
    val reason: String,
    val ruleId: String? = null,
)

/**
 * Pure rule evaluation. No Android type, no I/O: the store persists the policy and this decides a
 * turn from it.
 *
 * Returns `null` only when no override, no rule and no default exist, which the caller must present
 * as "no route chosen" instead of picking a model on the user's behalf.
 */
object ModelRouter {

    fun decide(prompt: String, policy: RoutingPolicy, override: ModelRoute? = null): RoutingDecision? {
        if (override != null) {
            return RoutingDecision(
                route = override,
                source = RoutingSource.EXPLICIT_OVERRIDE,
                reason = "Explicit model override: ${override.label}",
            )
        }
        val ordered = policy.rules
            .filter { it.enabled }
            .sortedWith(compareByDescending<RoutingRule> { it.priority }.thenBy { it.id })
        ordered.forEach { rule ->
            val matched = matchReason(rule, prompt) ?: return@forEach
            return RoutingDecision(
                route = rule.route,
                source = RoutingSource.RULE,
                reason = "Rule \"${rule.title}\" matched: $matched",
                ruleId = rule.id,
            )
        }
        val fallback = policy.defaultRoute ?: return null
        return RoutingDecision(
            route = fallback,
            source = RoutingSource.DEFAULT,
            reason = "No rule matched, default route ${fallback.label}",
        )
    }

    /** What a rule matched, or `null` when it does not apply to [prompt]. */
    fun matchReason(rule: RoutingRule, prompt: String): String? {
        val length = prompt.length
        val parts = mutableListOf<String>()
        rule.minPromptChars?.let { minimum ->
            if (length < minimum) return null
            parts += "$length chars >= $minimum"
        }
        rule.maxPromptChars?.let { maximum ->
            if (length > maximum) return null
            parts += "$length chars <= $maximum"
        }
        val keywords = rule.keywords.filter { it.isNotBlank() }
        if (keywords.isNotEmpty()) {
            val matched = keywords.firstOrNull { prompt.contains(it, ignoreCase = true) } ?: return null
            parts += "keyword \"$matched\""
        }
        return if (parts.isEmpty()) null else parts.joinToString(", ")
    }

    /** Every reason [policy] may not be saved, empty when it is valid. */
    fun validationErrors(policy: RoutingPolicy): List<String> {
        val problems = mutableListOf<String>()
        policy.rules.groupBy { it.id }.filterValues { it.size > 1 }.keys.sorted().forEach { duplicate ->
            problems += "duplicate rule id \"$duplicate\""
        }
        policy.rules.forEach { rule ->
            val name = rule.id.ifBlank { "(blank id)" }
            if (rule.id.isBlank()) problems += "a rule has a blank id"
            if (rule.title.isBlank()) problems += "rule \"$name\" has a blank title"
            if (rule.route.providerId.isBlank() || rule.route.modelId.isBlank()) {
                problems += "rule \"$name\" has a blank provider or model"
            }
            val minimum = rule.minPromptChars
            val maximum = rule.maxPromptChars
            if (minimum != null && minimum < 0) problems += "rule \"$name\" has a negative minimum"
            if (maximum != null && maximum < 0) problems += "rule \"$name\" has a negative maximum"
            if (minimum != null && maximum != null && minimum > maximum) {
                problems += "rule \"$name\" has a minimum above its maximum"
            }
            if (minimum == null && maximum == null && rule.keywords.all { it.isBlank() }) {
                problems += "rule \"$name\" has no condition, so it would match every prompt"
            }
        }
        val fallback = policy.defaultRoute
        if (fallback != null && (fallback.providerId.isBlank() || fallback.modelId.isBlank())) {
            problems += "the default route has a blank provider or model"
        }
        return problems
    }
}
