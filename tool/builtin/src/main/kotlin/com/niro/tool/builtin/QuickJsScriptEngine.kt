package com.niro.tool.builtin

import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.QuickJsException
import com.dokar.quickjs.QuickJsInterruptedException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Layer 1 engine: QuickJS in-process, no process, no filesystem, no sockets.
 *
 * Every wall [ScriptEngine] promises is applied before the first script statement runs:
 *
 * - [QuickJs.memoryLimit] is set to the caller's heap ceiling, so an allocation bomb is stopped by
 *   the runtime rather than by the Android low-memory killer.
 * - [QuickJs.evaluationTimeoutMillis] stops the native evaluator itself, which is what catches
 *   `while (true) {}`; a cooperative script is not required.
 * - cancellation of the calling coroutine interrupts the evaluation, so the caller's deadline still
 *   wins when the native timeout and the wall clock disagree.
 * - the runtime is closed in `finally`, so nothing survives a failed run.
 *
 * The script is wrapped in a function that supplies `print`, captures its lines and returns one
 * string. That keeps output on a single conversion path ([String]) instead of mapping whatever
 * JavaScript value the last statement happened to produce.
 *
 * Install it through [BuiltinHosts.scriptEngine]; without it `execute_code` is not registered.
 */
class QuickJsScriptEngine(
    private val jobs: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.Default,
) : ScriptEngine {

    override suspend fun run(script: String, timeoutMs: Long, heapLimitBytes: Long): ScriptOutcome =
        withContext(jobs) {
            val runtime = try {
                QuickJs.create(jobDispatcher = jobs)
            } catch (e: QuickJsException) {
                return@withContext ScriptOutcome.Unavailable("QuickJS could not start: ${e.message}")
            } catch (e: LinkageError) {
                // The AAR carries one .so per ABI; a device with none cannot run this engine.
                return@withContext ScriptOutcome.Unavailable(
                    "QuickJS native library is not available on this device: ${e.message ?: "linkage failed"}",
                )
            }
            try {
                runtime.memoryLimit = heapLimitBytes
                runtime.evaluationTimeoutMillis = timeoutMs
                ScriptOutcome.Success(runtime.evaluate<String>(program(script)))
            } catch (e: QuickJsInterruptedException) {
                ScriptOutcome.Timeout(timeoutMs)
            } catch (e: CancellationException) {
                runtime.interruptEvaluation()
                throw e
            } catch (e: QuickJsException) {
                ScriptOutcome.Failure(e.message ?: "the script failed")
            } finally {
                try {
                    runtime.close()
                } catch (ignored: Exception) {
                    // Closing a runtime that already failed must not replace the real outcome.
                }
            }
        }

    private companion object {
        /**
         * `print` is the only output surface. The snippet keeps its own function scope, so a
         * top-level declaration cannot collide with the wrapper's names.
         */
        const val PRELUDE: String = """
            (function () {
              var __niroLines = [];
              function print() {
                var parts = [];
                for (var i = 0; i < arguments.length; i++) {
                  var value = arguments[i];
                  parts.push(typeof value === 'string' ? value : JSON.stringify(value));
                }
                __niroLines.push(parts.join(' '));
              }
              (function () {
        """

        const val EPILOGUE: String = """
              }).call(globalThis);
              return __niroLines.join('\n');
            })()
        """

        fun program(source: String): String = PRELUDE + source + EPILOGUE
    }
}
