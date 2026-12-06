package com.niro.chat.agent

import com.niro.core.contracts.GenerationRequest
import com.niro.core.contracts.LlmProvider
import com.niro.core.contracts.ProviderCredential
import com.niro.core.contracts.StreamEvent
import com.niro.core.model.BranchId
import com.niro.core.model.ConversationId
import com.niro.core.model.Message
import com.niro.core.model.MessageId
import com.niro.core.model.MessageRole
import com.niro.core.model.ModelId
import com.niro.tool.builtin.SubagentCall
import com.niro.tool.builtin.SubagentModel
import com.niro.tool.builtin.SubagentReply
import com.niro.tool.builtin.SubagentTurn
import kotlinx.coroutines.flow.toList
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * Drives the subagent lane with a real model.
 *
 * The subagent protocol is plain JSON in the answer, not native tool calling: a third-party gateway
 * can be asked for one object and every adapter already returns text, so the lane works on any
 * provider without a per-protocol tool-call path. The parent conversation never sees this transcript
 * because only [SubagentReply.Final] leaves the runtime.
 *
 * Nothing here retries or invents an answer. No configured provider, an unreadable credential, a
 * protocol error or a reply that is not the expected object all resolve to a sentence saying so,
 * which the runtime reports as its own failed step.
 */
class LlmSubagentModel(
    private val resolve: suspend () -> Session?,
) : SubagentModel {

    /** The provider, model and secret to use for one subagent turn. */
    data class Session(
        val provider: LlmProvider,
        val modelId: String,
        val credential: ProviderCredential,
    )

    override suspend fun respond(turn: SubagentTurn): SubagentReply {
        val session = resolve()
            ?: return SubagentReply.Final("No provider is configured, so this subagent cannot run.")
        val request = GenerationRequest(
            modelId = ModelId(session.modelId),
            messages = listOf(turnMessage(turn)),
            systemPrompt = SYSTEM_PROMPT,
            temperature = null,
            maxOutputTokens = MAX_OUTPUT_TOKENS,
            // No tools on the wire: the runtime executes the calls itself, through the read-only
            // allowlist it owns. Advertising a tool schema here would let the model bypass that list.
            tools = emptyMap(),
        )
        val events = runCatching {
            session.provider.stream(request, session.credential).toList()
        }.getOrElse { error ->
            return SubagentReply.Final("The subagent request failed: ${error.message ?: error::class.simpleName}")
        }
        val text = events.joinToString(separator = "") { event ->
            (event as? StreamEvent.TextDelta)?.text.orEmpty()
        }
        return parse(text)
    }

    private fun turnMessage(turn: SubagentTurn): Message = Message(
        id = MessageId("subagent-${turn.step}"),
        conversationId = ConversationId("subagent"),
        parentMessageId = null,
        branchId = BranchId("main"),
        role = MessageRole.USER,
        content = prompt(turn),
        createdAtEpochMs = 0L,
    )

    /**
     * One object per turn: either a tool request or the final answer.
     *
     * A reply that carries no object at all is returned verbatim, which is the honest reading of a
     * model that answered in prose: the runtime keeps it as the answer instead of losing it.
     */
    private fun parse(raw: String): SubagentReply {
        val objectText = extractFirstObject(raw)
            ?: return SubagentReply.Final(raw.trim().ifEmpty { "The subagent returned nothing." })
        val json = runCatching { Json.parseToJsonElement(objectText).jsonObject }.getOrNull()
            ?: return SubagentReply.Final(raw.trim())
        val answer = (json["answer"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
        val tool = (json["tool"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
        if (tool != null) {
            val arguments = json["arguments"] as? JsonObject
            return SubagentReply.Actions(
                calls = listOf(
                    SubagentCall(
                        callId = "step",
                        toolName = tool,
                        argumentsJson = arguments?.toString() ?: "{}",
                    ),
                ),
                text = answer,
            )
        }
        return SubagentReply.Final(answer ?: raw.trim())
    }

    /** First balanced `{...}` in the reply, so prose or a fence around the object does not break it. */
    private fun extractFirstObject(raw: String): String? {
        val start = raw.indexOf('{')
        if (start < 0) return null
        var depth = 0
        var inString = false
        var escaped = false
        for (index in start until raw.length) {
            val char = raw[index]
            when {
                escaped -> escaped = false
                char == '\\' && inString -> escaped = true
                char == '"' -> inString = !inString
                inString -> Unit
                char == '{' -> depth++
                char == '}' -> {
                    depth--
                    if (depth == 0) return raw.substring(start, index + 1)
                }
            }
        }
        return null
    }

    private fun prompt(turn: SubagentTurn): String = buildString {
        appendLine("Task: ${turn.task}")
        appendLine("Step ${turn.step + 1} of ${turn.budget}.")
        appendLine("Tools you may ask for: ${turn.allowedTools.joinToString(", ")}")
        if (turn.history.isEmpty()) {
            appendLine("No step has run yet.")
        } else {
            appendLine("Steps so far:")
            turn.history.forEach { step ->
                appendLine("- ${step.toolName} ${step.argumentsJson}")
                appendLine("  result: ${step.output.take(MAX_STEP_CHARS)}")
            }
        }
        appendLine("""Ask for tool calls with {"tool":"name","arguments":{...}} or answer with {"answer":"..."}.""")
    }

    private companion object {
        const val MAX_OUTPUT_TOKENS = 1024
        const val MAX_STEP_CHARS = 1200

        val SYSTEM_PROMPT = """
            You are a subagent working on one task, and you may only read.
            Reply with exactly one JSON object and no prose.
            To use a tool: {"tool":"<tool name>","arguments":{<json arguments>}}
            To finish: {"answer":"<the complete answer for the task>"}
            Never ask a question back. If the task cannot be done with the tools you were given,
            answer with what you did find and say what was missing.
        """.trimIndent()
    }
}
