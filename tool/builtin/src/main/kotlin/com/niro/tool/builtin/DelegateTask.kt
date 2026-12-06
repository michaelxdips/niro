package com.niro.tool.builtin

import com.niro.core.contracts.ToolProvider
import com.niro.core.contracts.ToolResult
import com.niro.core.tools.ToolRegistry
import com.niro.core.tools.clampUtf8
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** One tool call the subagent asked for. */
data class SubagentCall(val callId: String, val toolName: String, val argumentsJson: String)

/** One executed step, enough to rebuild a collapsible card without re-running anything. */
data class SubagentStep(
    val index: Int,
    val toolName: String,
    val argumentsJson: String,
    val output: String,
    val isError: Boolean,
)

sealed interface SubagentReply {
    /** The subagent is done; [text] is the only thing that returns to the parent. */
    data class Final(val text: String) : SubagentReply

    /** The subagent wants tools executed before its next turn. */
    data class Actions(val calls: List<SubagentCall>, val text: String? = null) : SubagentReply
}

data class SubagentTurn(
    val task: String,
    val step: Int,
    val budget: Int,
    val allowedTools: List<String>,
    val history: List<SubagentStep>,
)

/** The model behind a subagent. Kept as a port so the runtime is testable without a network. */
interface SubagentModel {
    suspend fun respond(turn: SubagentTurn): SubagentReply
}

enum class SubagentStatus { COMPLETED, BUDGET_EXHAUSTED, FAILED, REJECTED }

data class SubagentResult(
    val status: SubagentStatus,
    val answer: String?,
    val steps: List<SubagentStep>,
    val stepsUsed: Int,
    val budget: Int,
    val reason: String? = null,
) {
    /** Shape the integrator renders as one collapsed card in the transcript. */
    fun card(task: String): SubagentCard = SubagentCard(
        title = task.replace('\n', ' ').trim().take(CARD_TITLE_CHARS),
        status = status.name.lowercase(),
        stepsUsed = stepsUsed,
        budget = budget,
        steps = steps,
        answer = answer,
        collapsed = true,
    )

    companion object {
        const val CARD_TITLE_CHARS: Int = 80
    }
}

data class SubagentCard(
    val title: String,
    val status: String,
    val stepsUsed: Int,
    val budget: Int,
    val steps: List<SubagentStep>,
    val answer: String?,
    val collapsed: Boolean,
)

/**
 * Depth-1 subagent runtime: isolated context, read-only tool set, a hard step budget, and at most
 * [maxConcurrent] running at once.
 *
 * "Isolated" is enforced, not promised: the subagent never sees the parent conversation, the tool set
 * is an allowlist that excludes every writer, every clarifier (it would block on a sheet the user
 * cannot see inside a subagent) and `delegate_task` itself, so recursion cannot exist. Only the final
 * text leaves this class.
 */
class SubagentRuntime(
    private val model: SubagentModel,
    private val registry: ToolRegistry,
    private val budgetSteps: Int = DEFAULT_BUDGET_STEPS,
    maxConcurrent: Int = MAX_CONCURRENT,
    private val depth: Int = 1,
) {

    private val permits = Semaphore(maxConcurrent.coerceAtLeast(1))

    val allowedTools: Set<String> = READ_ONLY_TOOLS

    suspend fun run(task: String): SubagentResult {
        if (depth != 1) return SubagentResult(SubagentStatus.REJECTED, null, emptyList(), 0, budgetSteps, "only depth 1 is allowed")
        if (task.isBlank()) return SubagentResult(SubagentStatus.REJECTED, null, emptyList(), 0, budgetSteps, "task is blank")
        return permits.withPermit { loop(task) }
    }

    private suspend fun loop(task: String): SubagentResult {
        val steps = mutableListOf<SubagentStep>()
        var answer: String? = null
        var failure: String? = null
        var used = 0
        while (used < budgetSteps) {
            used++
            val reply = try {
                model.respond(SubagentTurn(task, used, budgetSteps, allowedTools.toList(), steps.toList()))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failure = e.message ?: e::class.simpleName ?: "subagent model failed"
                break
            }
            when (reply) {
                is SubagentReply.Final -> {
                    answer = reply.text
                    break
                }
                is SubagentReply.Actions -> {
                    if (reply.calls.isEmpty()) {
                        answer = reply.text.orEmpty()
                        break
                    }
                    reply.calls.forEach { call -> steps += execute(used, call) }
                }
            }
        }
        val status = when {
            failure != null -> SubagentStatus.FAILED
            answer != null -> SubagentStatus.COMPLETED
            else -> SubagentStatus.BUDGET_EXHAUSTED
        }
        return SubagentResult(status, answer, steps, used, budgetSteps, failure)
    }

    private suspend fun execute(step: Int, call: SubagentCall): SubagentStep {
        if (call.toolName !in allowedTools) {
            return SubagentStep(
                step,
                call.toolName,
                call.argumentsJson,
                "tool not permitted for a subagent: ${call.toolName}",
                isError = true,
            )
        }
        val tool = registry.get(call.toolName)
            ?: return SubagentStep(step, call.toolName, call.argumentsJson, "tool not available", isError = true)
        val result = runCatching { tool.execute(call.argumentsJson) }.getOrElse {
            return SubagentStep(
                step,
                call.toolName,
                call.argumentsJson,
                "tool failed: ${it.message ?: it::class.simpleName}",
                isError = true,
            )
        }
        return when (result) {
            is ToolResult.Success -> SubagentStep(
                step,
                call.toolName,
                call.argumentsJson,
                clampUtf8(result.content, STEP_OUTPUT_BYTES),
                isError = false,
            )
            is ToolResult.Failure -> SubagentStep(
                step,
                call.toolName,
                call.argumentsJson,
                clampUtf8(result.message, STEP_OUTPUT_BYTES),
                isError = true,
            )
            ToolResult.Denied -> SubagentStep(
                step,
                call.toolName,
                call.argumentsJson,
                "the user denied this tool",
                isError = true,
            )
        }
    }

    companion object {
        const val DEFAULT_BUDGET_STEPS: Int = 8
        const val MAX_CONCURRENT: Int = 2
        const val STEP_OUTPUT_BYTES: Int = 8_000

        /** Read-only, sandbox-respecting tools only. Writes stay with the parent, where they are confirmed. */
        val READ_ONLY_TOOLS: Set<String> = setOf(
            BuiltinTools.READ_FILE,
            BuiltinTools.LIST_FILES,
            BuiltinTools.GLOB_FILES,
            BuiltinTools.GREP_FILES,
            BuiltinTools.FILE_INFO,
            BuiltinTools.WEB_FETCH,
            BuiltinTools.WEB_SEARCH,
            BuiltinTools.CSV_READ,
            BuiltinTools.PDF_EXTRACT,
            BuiltinTools.DOCX_READ,
            BuiltinTools.XLSX_READ,
            BuiltinTools.MEMORY_SEARCH,
            BuiltinTools.TODO_LIST,
            BuiltinTools.DEVICE_INFO,
            BuiltinTools.SESSION_SEARCH,
        )
    }
}

/** Starts one depth-1 subagent and returns only its final summary plus the card data. */
class DelegateTaskTool(
    private val runtime: SubagentRuntime?,
    private val limits: OutputLimits = OutputLimits(),
) : ToolProvider {

    override val name: String = "delegate_task"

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
        val args = parseObject(argumentsJson) ?: return ToolResult.Failure("arguments are not a JSON object")
        val task = args.text("task")?.trim().orEmpty()
        if (task.isEmpty()) return ToolResult.Failure("missing required argument: task")
        val depth = args.int("depth") ?: 1
        if (depth != 1) {
            return ToolResult.Failure("only a depth-1 subagent is allowed; depth=$depth was refused")
        }
        val worker = runtime
            ?: return ToolResult.Failure("delegate_task is unavailable: no subagent runtime is wired in this build")
        val result = worker.run(task)
        val card = result.card(task)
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
}
