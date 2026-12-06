package com.niro.tool.builtin

import com.niro.core.contracts.ToolResult
import com.niro.core.tools.clampUtf8
import kotlinx.coroutines.withTimeoutOrNull

/**
 * `execute_code`: many tool results in, one snippet out, so a chain of small steps costs one
 * inference instead of six.
 *
 * Layer 1 only. No shell, no Termux, no SSH, no host filesystem: the script reaches an engine that
 * exposes its own sandbox and nothing of the app. Three walls live here rather than in the engine,
 * because an engine is replaceable and a wall is not:
 *
 * - [ScriptPolicy] refuses absolute paths, `..` traversal, network hosts and host interop before
 *   execution, so a refusal never depends on the engine getting its own checks right.
 * - the wall clock is [withTimeoutOrNull] around [ScriptEngine.run]; a script cannot extend it and
 *   an engine that never returns is abandoned at the deadline.
 * - the output is clamped through [clampUtf8] to the same [OutputLimits.maxBytes] every tool obeys.
 *
 * Constructed without an engine it reports exactly that, and [BuiltinTools.register] does not put
 * it in the registry at all.
 */
class ExecuteCodeTool(
    sandbox: Sandbox,
    engine: ScriptEngine?,
    private val output: OutputLimits = OutputLimits(),
    private val script: ScriptLimits = ScriptLimits(),
) : SandboxedTool(sandbox) {

    private val runner: ScriptEngine = engine ?: NoScriptEngine
    private val policy = ScriptPolicy(sandbox)

    override val name: String = BuiltinTools.EXECUTE_CODE

    override val description: String =
        "Evaluate a short JavaScript snippet and return what it printed. No files, no network, " +
            "no app APIs; the wall clock, heap and output size are capped by the caller."

    override fun parametersSchema(): String = """
        {"type":"object","properties":{
          "script":{"type":"string","description":"JavaScript source. Use print(...) for output. No files, no network, no host APIs."},
          "timeout_ms":{"type":"integer","description":"Wall-clock ceiling in milliseconds, clamped to ${ScriptLimits.MIN_TIMEOUT_MS}..${ScriptLimits.MAX_TIMEOUT_MS}."}
        },"required":["script"]}
    """.trimIndent()

    override suspend fun execute(argumentsJson: String): ToolResult {
        val args = parseObject(argumentsJson) ?: return ToolResult.Failure("arguments are not a JSON object")
        val source = args.text("script") ?: return ToolResult.Failure("missing required argument: script")
        if (runner === NoScriptEngine) {
            return ToolResult.Failure("execute_code is unavailable: ${NoScriptEngine.REASON}")
        }
        val scriptSource = when (val verdict = policy.screen(source)) {
            is ScriptVerdict.Refused -> return ToolResult.Failure("execute_code refused: ${verdict.reason}")
            is ScriptVerdict.Allowed -> verdict.script
        }

        val timeout = script.clampTimeout(args.text("timeout_ms")?.toLongOrNull() ?: script.timeoutMs)
        val heap = script.clampHeap()
        val outcome = withTimeoutOrNull(timeout) { runner.run(scriptSource, timeout, heap) }
        return when (outcome) {
            null -> ToolResult.Failure(
                "execute_code stopped after ${timeout}ms: the wall-clock limit is enforced by the caller, not the script",
            )
            is ScriptOutcome.Success ->
                ToolResult.Success(clampUtf8(outcome.output.ifBlank { "(no output)" }, output.maxBytes))
            is ScriptOutcome.Failure -> ToolResult.Failure("execute_code failed: ${outcome.message}")
            is ScriptOutcome.Timeout ->
                ToolResult.Failure("execute_code stopped after ${outcome.timeoutMs}ms")
            is ScriptOutcome.Unavailable -> ToolResult.Failure("execute_code is unavailable: ${outcome.reason}")
        }
    }
}
