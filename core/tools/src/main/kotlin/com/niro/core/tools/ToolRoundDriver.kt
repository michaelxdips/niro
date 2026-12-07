package com.niro.core.tools

import com.niro.core.contracts.StreamEvent
import com.niro.core.contracts.ToolExecutionScope
import com.niro.core.contracts.ToolRoundResult

/** What a WAITING_FOR_TOOL signal produced. */
sealed interface ToolRoundOutcome {
    /** The calls for this round, already resolved through the gate and the executor. */
    data class Produced(val runId: String, val roundIndex: Int, val results: List<ToolRoundResult>) :
        ToolRoundOutcome

    /** Nothing to do: no calls, or a round whose result was already produced. */
    data object Ignored : ToolRoundOutcome
}

/**
 * Bridges the engine's `WAITING_FOR_TOOL` state to [ToolRoundRunner], and enforces the two stops that
 * a round budget alone cannot: the same call repeated, and output that has already filled the run.
 *
 * Three guards, each with a different failure it prevents:
 * - **Duplicate round**: the engine republishes its overlay on every transition, so the same call-id
 *   set arrives more than once. Handled twice, tools run twice and the provider gets a duplicated
 *   round. Remembered per Run by call id.
 * - **Repetition**: a model that asks for the same tool with the same arguments again is not making
 *   progress, it is spinning. Compared without call id, because a retry gets a fresh id.
 * - **Output budget**: each tool result is already capped, but ten of them are not. Once a run has
 *   produced more than [maxOutputBytesPerRun], further rounds are refused instead of feeding a
 *   growing prompt back to a paid endpoint.
 *
 * Every refusal is returned as an error result so the model is told to stop, rather than the round
 * silently disappearing and leaving the provider with a half-finished tool exchange.
 *
 * The caller sends the returned results to `GenerationEngine.continueWithToolResults`. This class
 * knows nothing about the engine, so it stays testable on the JVM.
 */
class ToolRoundDriver(
    private val runner: ToolRoundRunner,
    private val maxIdenticalRounds: Int = DEFAULT_MAX_IDENTICAL_ROUNDS,
    private val maxOutputBytesPerRun: Int = DEFAULT_MAX_OUTPUT_BYTES_PER_RUN,
    /**
     * The turn budget the engine owns, when the caller shares it. A spent budget refuses to start
     * another round here, before a tool runs; the engine publishes the matching Continue state.
     */
    private val budgetFor: (String) -> IterationBudget? = { null },
) {

    private val rounds = mutableMapOf<String, Int>()
    private val lastHandled = mutableMapOf<String, String>()
    private val repeats = mutableMapOf<String, MutableMap<String, Int>>()
    private val outputBytes = mutableMapOf<String, Int>()

    suspend fun onWaitingForTool(
        runId: String,
        calls: List<StreamEvent.ToolCallRequested>,
        scope: ToolExecutionScope? = null,
    ): ToolRoundOutcome {
        if (calls.isEmpty()) return ToolRoundOutcome.Ignored
        val callIds = calls.joinToString("|") { it.callId }
        if (lastHandled[runId] == callIds) return ToolRoundOutcome.Ignored

        val roundIndex = rounds.getOrDefault(runId, 0)
        // Register first: a refusal must still consume the round, or the guard can be bypassed by
        // retrying with new ids while the counters stand still.
        lastHandled[runId] = callIds
        rounds[runId] = roundIndex + 1

        val semantic = calls.joinToString("|") { "${it.toolName}:${it.argumentsJson}" }
        val seen = repeats.getOrPut(runId) { mutableMapOf() }
        val times = (seen[semantic] ?: 0) + 1
        seen[semantic] = times

        if (times > maxIdenticalRounds) {
            return ToolRoundOutcome.Produced(
                runId,
                roundIndex,
                calls.map { it.refused("the same call was repeated $times times; stop retrying and answer with what you have") },
            )
        }
        if (outputBytes.getOrDefault(runId, 0) >= maxOutputBytesPerRun) {
            return ToolRoundOutcome.Produced(
                runId,
                roundIndex,
                calls.map { it.refused("the tool output budget for this run is exhausted; answer with what you have") },
            )
        }
        // The turn budget is the outer loop gate. Refuse the round here, with a valid result for
        // every call, so the provider never sees a dangling tool_use and the engine can park the
        // run in its Continue state instead of failing it.
        val budget = budgetFor(runId)
        if (budget != null && budget.exhausted) {
            return ToolRoundOutcome.Produced(
                runId,
                roundIndex,
                calls.map { it.refused(BUDGET_EXHAUSTED_OUTPUT) },
            )
        }

        val results = runner.run(roundIndex, calls, scope)
        outputBytes[runId] = outputBytes.getOrDefault(runId, 0) + results.sumOf { it.output.length }
        return ToolRoundOutcome.Produced(runId, roundIndex, results)
    }

    /** Rounds already handled for a Run, for the budget the UI may want to show. */
    fun roundsFor(runId: String): Int = rounds.getOrDefault(runId, 0)

    /** Output bytes produced so far by a Run's tool calls. */
    fun outputBytesFor(runId: String): Int = outputBytes.getOrDefault(runId, 0)

    /** Drops the bookkeeping of a settled Run so a reused id cannot inherit its history. */
    fun forget(runId: String) {
        rounds.remove(runId)
        lastHandled.remove(runId)
        repeats.remove(runId)
        outputBytes.remove(runId)
    }

    private fun StreamEvent.ToolCallRequested.refused(message: String) = ToolRoundResult(
        callId = callId,
        toolName = toolName,
        argumentsJson = argumentsJson,
        output = message,
        isError = true,
    )

    companion object {
        /** Three identical attempts is a pattern; a fourth is a loop. */
        const val DEFAULT_MAX_IDENTICAL_ROUNDS: Int = 3

        /** Roughly eight full-size tool results before the run has to answer. */
        const val DEFAULT_MAX_OUTPUT_BYTES_PER_RUN: Int = 400_000

        /** Model-facing text when the turn budget is spent and the human must press Continue. */
        const val BUDGET_EXHAUSTED_OUTPUT: String =
            "the step budget for this turn is exhausted; press Continue to grant more steps, or answer with what you have"
    }
}
