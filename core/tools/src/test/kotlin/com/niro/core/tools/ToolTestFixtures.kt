package com.niro.core.tools

import com.niro.core.contracts.StreamEvent
import com.niro.core.contracts.ToolEffect
import com.niro.core.contracts.ToolProvider
import com.niro.core.contracts.ToolResult

internal class FakeTool(
    override val name: String,
    override val effect: ToolEffect = ToolEffect.MUTATING,
    private val result: suspend (String) -> ToolResult = { ToolResult.Success("ok") },
) : ToolProvider {
    var executions: Int = 0
        private set

    override val description: String = "fake $name"

    override fun parametersSchema(): String = """{"type":"object","properties":{}}"""

    override suspend fun execute(argumentsJson: String): ToolResult {
        executions++
        return result(argumentsJson)
    }
}

internal fun call(
    name: String,
    argumentsJson: String = "{}",
    callId: String = "call-1",
): StreamEvent.ToolCallRequested =
    StreamEvent.ToolCallRequested(callId = callId, toolName = name, argumentsJson = argumentsJson)
