package com.niro.core.tools

import com.niro.core.contracts.RunToolScopeElement
import com.niro.core.contracts.StreamEvent
import com.niro.core.contracts.ToolEffect
import com.niro.core.contracts.ToolExecutionScope
import com.niro.core.contracts.ToolExecutionScopes
import com.niro.core.contracts.ToolProvider
import com.niro.core.contracts.ToolRoundResult
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Turns the tool calls a Run is waiting on into results the engine can hand back to the provider.
 *
 * Two hard stops live here, and neither is optional:
 * - [maxRounds] bounds one Run, so a model cannot loop tools forever on the user's credit.
 * - [confirm] must approve every [ToolTier.CONFIRM] call. Its default denies, so wiring the runner
 *   without a confirmation surface fails closed instead of executing silently.
 *
 * Every refusal still produces a result. Dropping a call instead would leave the provider with a
 * half-finished tool round, which many protocols reject outright.
 *
 * Calls at [ToolTier.READ_ONLY] do not mutate anything, so they run in parallel on a lane capped at
 * [DEFAULT_PARALLELISM]. Confirm-tier calls are strictly sequential: a permission prompt and the
 * mutation behind it must never interleave with another one. Results are written into their original
 * slot, so the transcript keeps call order no matter which execution finished first.
 */
class ToolRoundRunner(
    private val registry: ToolRegistry,
    private val authorization: ToolAuthorization,
    private val executor: ToolExecutor,
    private val maxRounds: Int = DEFAULT_MAX_ROUNDS,
    private val confirmTimeoutMs: Long = DEFAULT_CONFIRM_TIMEOUT_MS,
    private val confirm: suspend (StreamEvent.ToolCallRequested) -> Boolean = { false },
    private val parallelDispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(DEFAULT_PARALLELISM),
) {

    private class Plan(
        val index: Int,
        val call: StreamEvent.ToolCallRequested,
        val tool: ToolProvider?,
        val tier: ToolTier?,
    )

    suspend fun run(
        roundIndex: Int,
        calls: List<StreamEvent.ToolCallRequested>,
        scope: ToolExecutionScope? = null,
    ): List<ToolRoundResult> {
        if (calls.isEmpty()) return emptyList()
        if (roundIndex >= maxRounds) {
            return calls.map { it.refused("tool round budget exhausted (max $maxRounds)") }
        }

        val scopeContext = if (scope != null) {
            RunToolScopeElement(scope) + ToolExecutionScopes.currentRunIdThreadLocal.asContextElement(scope.runId)
        } else {
            EmptyCoroutineContext
        }

        val plans = calls.mapIndexed { index, call -> plan(index, call, scope) }
        return withContext(scopeContext) {
            coroutineScope {
                val results = arrayOfNulls<ToolRoundResult>(calls.size)
                val reads = plans.filter { plan ->
                    plan.tier == ToolTier.READ_ONLY && plan.tool?.effect == ToolEffect.READ_ONLY
                }
                val readIndices = reads.mapTo(HashSet()) { it.index }
                val jobs = reads.map { plan ->
                    launch(parallelDispatcher) {
                        val tool = plan.tool
                        results[plan.index] = if (tool == null) {
                            plan.call.refused("unknown tool: ${plan.call.toolName}")
                        } else {
                            executor.execute(tool, plan.call)
                        }
                    }
                }
                jobs.joinAll()
                // Mutations, denials, unknown tools, and auto-allowed writes run strictly one at a
                // time in call order after the parallel read lane completes.
                plans.filter { it.index !in readIndices }.forEach { plan ->
                    results[plan.index] = dispatch(plan)
                }
                results.map { it!! }
            }
        }
    }

    private fun plan(index: Int, call: StreamEvent.ToolCallRequested, scope: ToolExecutionScope?): Plan {
        val tool = registry.get(call.toolName)
        if (tool == null) return Plan(index, call, null, null)
        // Argument-aware policies see both scope and arguments before deciding.
        val tier = (authorization as? ArgumentAwareAuthorization)
            ?.decide(scope, call.toolName, call.argumentsJson)
            ?: authorization.tierFor(call.toolName)
        return Plan(index, call, tool, tier)
    }

    private suspend fun dispatch(plan: Plan): ToolRoundResult {
        val call = plan.call
        val tool = plan.tool ?: return call.refused("unknown tool: ${call.toolName}")
        return when (plan.tier) {
            ToolTier.DENIED -> call.refused(ToolExecutor.DENIED_OUTPUT)
            ToolTier.READ_ONLY -> executor.execute(tool, call)
            ToolTier.CONFIRM, null -> if (awaitUser(call)) executor.execute(tool, call)
            else call.refused("confirmation not granted for ${call.toolName}")
        }
    }

    /**
     * Waits for the human, but never forever. A dropped dialog, a cancelled notification or a
     * backgrounded app must all resolve to a refusal: an unanswered approval that blocks the Run
     * would leave the conversation permanently busy with no way out but a force stop.
     */
    private suspend fun awaitUser(call: StreamEvent.ToolCallRequested): Boolean =
        kotlinx.coroutines.withTimeoutOrNull(confirmTimeoutMs) { confirm(call) } ?: false

    private fun StreamEvent.ToolCallRequested.refused(message: String) = ToolRoundResult(
        callId = callId,
        toolName = toolName,
        argumentsJson = argumentsJson,
        output = message,
        isError = true,
        thoughtSignature = thoughtSignature,
    )

    companion object {
        const val DEFAULT_MAX_ROUNDS: Int = 8

        /** Two minutes: long enough to read an argument, short enough to never look hung. */
        const val DEFAULT_CONFIRM_TIMEOUT_MS: Long = 120_000

        /** Read-only lane width: enough overlap to hide latency, small enough to stay polite. */
        const val DEFAULT_PARALLELISM: Int = 4
    }
}
