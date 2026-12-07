package com.niro.core.tools

import com.niro.core.contracts.StreamEvent
import com.niro.core.contracts.ToolProvider
import com.niro.core.contracts.ToolResult
import com.niro.core.contracts.ToolRoundResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Runs one tool call and always returns a [ToolRoundResult].
 *
 * A tool is third-party code as far as the engine is concerned: it can throw, hang, or return a
 * megabyte. None of those may reach the engine as an exception or as an unbounded prompt, so this is
 * the single place where failures become data and output is clamped.
 */
class ToolExecutor(
    private val maxOutputBytes: Int = DEFAULT_MAX_OUTPUT_BYTES,
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
) {

    suspend fun execute(tool: ToolProvider, call: StreamEvent.ToolCallRequested): ToolRoundResult {
        val result = withTimeoutOrNull(timeoutMs) {
            try {
                tool.execute(call.argumentsJson)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                ToolResult.Failure(e.message ?: e::class.simpleName ?: "tool failed")
            }
        } ?: ToolResult.Failure("timed out after ${timeoutMs}ms")

        val (output, isError) = when (result) {
            is ToolResult.Success -> clamp(result.content) to false
            is ToolResult.Failure -> clamp(result.message) to true
            ToolResult.Denied -> DENIED_OUTPUT to true
        }
        return ToolRoundResult(
            callId = call.callId,
            toolName = call.toolName,
            argumentsJson = call.argumentsJson,
            output = output,
            isError = isError,
            thoughtSignature = call.thoughtSignature,
        )
    }

    /**
     * Truncates on a UTF-8 code point boundary, never mid-sequence: a half-decoded character would
     * reach the model as U+FFFD and read as data corruption.
     */
    private fun clamp(text: String): String = clampUtf8(text, maxOutputBytes)

    companion object {
        const val DEFAULT_MAX_OUTPUT_BYTES: Int = 64 * 1024
        const val DEFAULT_TIMEOUT_MS: Long = 30_000
        const val DENIED_OUTPUT: String = "denied by policy"
    }
}
