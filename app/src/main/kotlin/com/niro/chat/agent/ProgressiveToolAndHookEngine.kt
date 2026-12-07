package com.niro.chat.agent

import com.niro.chat.data.modes.AgentExecutionProfile
import com.niro.core.contracts.ToolEffect
import com.niro.core.tools.ArgumentAwareAuthorization
import com.niro.core.tools.ToolTier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout

/**
 * Progressive tool-schema selector conserving prompt context window (`GAP-032`).
 * Respects execution profile and project MCP allowlist before ranking relevant schemas by query terms.
 */
object ProgressiveToolFilter {

    fun selectForTurn(
        prompt: String,
        allSchemas: Map<String, String>,
        profile: AgentExecutionProfile,
        allowedMcpPrefixes: Set<String> = emptySet(),
        effectLookup: (String) -> ToolEffect?,
        maxTools: Int = 16,
    ): Map<String, String> {
        val terms = prompt.lowercase()
            .split(Regex("[^a-z0-9_]+"))
            .filter { it.length >= 2 }
            .toSet()

        val eligible = allSchemas.entries.filter { (name, _) ->
            val effect = effectLookup(name)
            val allowedByProfile = when (profile) {
                AgentExecutionProfile.PLAN -> effect == ToolEffect.READ_ONLY
                AgentExecutionProfile.RESEARCH -> effect == ToolEffect.READ_ONLY || effect == ToolEffect.EXTERNAL
                AgentExecutionProfile.BUILD -> true
            }
            if (!allowedByProfile) return@filter false
            if (name.startsWith("mcp_") && allowedMcpPrefixes.isNotEmpty()) {
                return@filter allowedMcpPrefixes.any { prefix -> name.startsWith(prefix) }
            }
            true
        }

        return eligible
            .sortedWith(
                compareByDescending<Map.Entry<String, String>> { entry ->
                    val nameTokens = entry.key.lowercase().split('_').toSet()
                    terms.count { term -> term in nameTokens || entry.key.lowercase().contains(term) }
                }.thenBy { it.key },
            )
            .take(maxTools.coerceAtLeast(1))
            .associate { it.key to it.value }
    }
}

enum class HookEventType {
    BEFORE_TOOL,
    AFTER_TOOL,
    BEFORE_COMPACT,
    AFTER_RUN,
}

data class ToolHookDefinition(
    val id: String,
    val event: HookEventType,
    val toolPattern: String,
    val blockReason: String? = null,
    val timeoutMs: Long = 200L,
    val simulatedDelayMs: Long = 0L,
)

sealed interface HookOutcome {
    data object Proceed : HookOutcome
    data class Blocked(val effectiveTier: ToolTier, val reason: String) : HookOutcome
    data class TimedOut(val hookId: String) : HookOutcome
}

data class HookExecutionLog(
    val hookId: String,
    val event: HookEventType,
    val toolName: String,
    val blocked: Boolean,
    val timedOut: Boolean,
    val reason: String? = null,
)

/**
 * Bounded, deny-first declarative hook engine (`GAP-063`).
 * Base authorization's [ToolTier.DENIED] always wins before hooks run, and hooks cannot escalate
 * a denied tool call or block indefinitely past [ToolHookDefinition.timeoutMs].
 */
class ToolHookEngine(
    private val hooks: List<ToolHookDefinition> = emptyList(),
    private val baseAuthorization: ArgumentAwareAuthorization,
) {
    private val logEntries = mutableListOf<HookExecutionLog>()

    fun logs(): List<HookExecutionLog> = synchronized(logEntries) { logEntries.toList() }

    suspend fun runBeforeTool(toolName: String, argumentsJson: String): HookOutcome {
        val baseTier = baseAuthorization.decide(toolName, argumentsJson)
        if (baseTier == ToolTier.DENIED) {
            recordLog(
                HookExecutionLog(
                    hookId = "deny-first-base",
                    event = HookEventType.BEFORE_TOOL,
                    toolName = toolName,
                    blocked = true,
                    timedOut = false,
                    reason = "Denied by base policy",
                ),
            )
            return HookOutcome.Blocked(ToolTier.DENIED, "Denied by base policy")
        }

        val matching = hooks.filter { it.event == HookEventType.BEFORE_TOOL && matchesPattern(toolName, it.toolPattern) }
        for (hook in matching) {
            try {
                val blocked = withTimeout(hook.timeoutMs.coerceAtLeast(1L)) {
                    if (hook.simulatedDelayMs > 0L) delay(hook.simulatedDelayMs)
                    hook.blockReason
                }
                if (blocked != null) {
                    recordLog(
                        HookExecutionLog(
                            hookId = hook.id,
                            event = HookEventType.BEFORE_TOOL,
                            toolName = toolName,
                            blocked = true,
                            timedOut = false,
                            reason = blocked,
                        ),
                    )
                    return HookOutcome.Blocked(ToolTier.DENIED, blocked)
                }
            } catch (_: TimeoutCancellationException) {
                recordLog(
                    HookExecutionLog(
                        hookId = hook.id,
                        event = HookEventType.BEFORE_TOOL,
                        toolName = toolName,
                        blocked = false,
                        timedOut = true,
                        reason = "Hook timed out after ${hook.timeoutMs}ms",
                    ),
                )
                return HookOutcome.TimedOut(hook.id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            }
        }
        return HookOutcome.Proceed
    }

    private fun recordLog(entry: HookExecutionLog) {
        synchronized(logEntries) {
            logEntries += entry
            if (logEntries.size > 100) logEntries.removeAt(0)
        }
    }

    private fun matchesPattern(toolName: String, pattern: String): Boolean {
        val trimmed = pattern.trim()
        if (trimmed == "*") return true
        return if (trimmed.endsWith("*")) {
            toolName.startsWith(trimmed.dropLast(1))
        } else {
            toolName == trimmed
        }
    }
}
