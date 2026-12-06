package com.niro.tool.builtin

/**
 * Layer 1 execution port: a JavaScript snippet evaluated inside the app sandbox.
 *
 * This is deliberately not a shell. There is no process spawn, no network and no host interop in
 * the contract: an engine receives source text, a wall clock and a heap ceiling, nothing else. A
 * host that bundles no runtime leaves the port null and [BuiltinTools.register] then does not
 * advertise `execute_code` at all, because a tool that can only fail wastes a model turn.
 *
 * The caller owns the walls: [ExecuteCodeTool] refuses path and host syntax before this method is
 * called, cancels at the deadline even when the engine would not, and clamps the output. An engine
 * that ignores [timeoutMs] is still cut off; an engine that ignores [heapLimitBytes] cannot be, so
 * applying the ceiling to the runtime before untrusted code runs is a hard requirement, not a hint.
 */
fun interface ScriptEngine {
    suspend fun run(script: String, timeoutMs: Long, heapLimitBytes: Long): ScriptOutcome
}

/** What a script engine can report. Empty output is a success; a missing engine is not. */
sealed interface ScriptOutcome {
    data class Success(val output: String) : ScriptOutcome

    /** The engine ran and the script itself failed. */
    data class Failure(val message: String) : ScriptOutcome

    /** The engine stopped because the wall clock ran out. */
    data class Timeout(val timeoutMs: Long) : ScriptOutcome

    /** No engine can run here: the build has no runtime, or this device cannot load one. */
    data class Unavailable(val reason: String) : ScriptOutcome
}

/**
 * The null engine, used when a tool is constructed without one.
 *
 * It refuses with the exact reason instead of returning empty output, so a missing runtime reads as
 * a missing runtime and never as a script that printed nothing.
 */
object NoScriptEngine : ScriptEngine {

    const val REASON: String = "no script engine is available in this build"

    override suspend fun run(script: String, timeoutMs: Long, heapLimitBytes: Long): ScriptOutcome =
        ScriptOutcome.Unavailable(REASON)
}
