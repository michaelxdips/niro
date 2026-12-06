package com.niro.chat.viewmodel

import com.niro.core.contracts.ToolProvider
import com.niro.core.contracts.ToolResult
import com.niro.core.tools.clampUtf8
import com.niro.tool.builtin.OutputLimits
import com.niro.tool.builtin.SubagentCard
import com.niro.tool.builtin.SubagentRuntime
import com.niro.tool.builtin.SubagentStatus
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Name the transcript and the registry use for the depth-1 subagent lane. */
const val SUBAGENT_TOOL_NAME: String = "delegate_task"

/**
 * The same `delegate_task` the tool surface already advertises, with one addition: the typed
 * [com.niro.tool.builtin.SubagentResult] is published as a card before its text is returned.
 *
 * The runtime only hands its per-step detail to its own caller, and the builtin tool keeps that
 * result to itself, so a transcript could show "subagent completed" and nothing else. This tool
 * keeps the exact arguments, refusal strings and result text of the builtin (proved by a parity
 * test), and additionally reports the card the runtime already knows how to build.
 */
class ObservedDelegateTaskTool(
    private val runtime: SubagentRuntime,
    private val conversationId: () -> String?,
    private val onCard: (conversationId: String?, card: SubagentCard) -> Unit,
    private val limits: OutputLimits = OutputLimits(),
) : ToolProvider {

    override val name: String = SUBAGENT_TOOL_NAME

    override val description: String =
        "Run one depth-1 subagent with an isolated context, read-only tools and an 8 step budget. " +
            "Only its summary comes back."

    override fun parametersSchema(): String = """
        {"type":"object","properties":{
          "task":{"type":"string","description":"What the subagent should investigate or summarise."},
          "depth":{"type":"integer","description":"Must be 1. Nested delegation is refused."}
        },"required":["task"]}
    """.trimIndent()

    override suspend fun execute(argumentsJson: String): ToolResult {
        val arguments = parseArguments(argumentsJson)
            ?: return ToolResult.Failure("arguments are not a JSON object")
        val task = arguments.string("task")?.trim().orEmpty()
        if (task.isEmpty()) return ToolResult.Failure("missing required argument: task")
        val depth = arguments.string("depth")?.toIntOrNull() ?: 1
        if (depth != 1) {
            return ToolResult.Failure("only a depth-1 subagent is allowed; depth=$depth was refused")
        }
        val result = runtime.run(task)
        val card = result.card(task)
        // Published even when the subagent failed: a card that only exists on success would hide the
        // one run the user needs to see.
        onCard(conversationId(), card)
        val head = "subagent ${card.status}: ${card.stepsUsed} of ${card.budget} step(s), " +
            "${card.steps.count { it.isError }} failed step(s)"
        return when (result.status) {
            SubagentStatus.COMPLETED -> ToolResult.Success(
                clampUtf8(head + "\n" + (result.answer ?: "(no summary)"), limits.maxBytes),
            )
            SubagentStatus.BUDGET_EXHAUSTED -> ToolResult.Failure(
                clampUtf8(head + "; the step budget ran out before a final answer", limits.maxBytes),
            )
            SubagentStatus.FAILED -> ToolResult.Failure(
                clampUtf8(head + "; ${result.reason ?: "the subagent failed"}", limits.maxBytes),
            )
            SubagentStatus.REJECTED -> ToolResult.Failure(head + "; ${result.reason ?: "rejected"}")
        }
    }

    private fun parseArguments(argumentsJson: String): JsonObject? =
        runCatching { Json.parseToJsonElement(argumentsJson) as? JsonObject }.getOrNull()

    private fun JsonObject.string(name: String): String? =
        (this[name] as? JsonPrimitive)?.contentOrNull
}
