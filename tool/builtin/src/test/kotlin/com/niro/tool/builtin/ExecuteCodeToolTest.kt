package com.niro.tool.builtin

import com.niro.core.contracts.ToolResult
import com.niro.core.tools.ToolRegistry
import com.niro.core.tools.ToolTier
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * `execute_code` is offered only when a runtime exists, and every wall it promises holds without
 * one: path and host syntax is refused before an engine is called, the deadline is the caller's,
 * the heap ceiling is passed through, and the output is clamped like every other tool.
 */
class ExecuteCodeToolTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun withEngine(engine: ScriptEngine): ExecuteCodeTool =
        ExecuteCodeTool(Sandbox.under(tmp.root), engine)

    private fun withoutEngine(): ExecuteCodeTool =
        ExecuteCodeTool(Sandbox.under(tmp.root), null)

    private fun args(script: String, timeoutMs: Long? = null): String = buildJsonObject {
        put("script", script)
        if (timeoutMs != null) put("timeout_ms", timeoutMs)
    }.toString()

    @Test
    fun `a build with no engine never advertises execute_code`() {
        val registry = ToolRegistry()

        BuiltinTools.register(registry, tmp.root)

        assertFalse(BuiltinTools.EXECUTE_CODE in registry.names())
        assertFalse(BuiltinTools.EXECUTE_CODE in BuiltinTools.tiersFor().keys)
        assertFalse(BuiltinTools.EXECUTE_CODE in BuiltinTools.rules().map { it.pattern })
        assertEquals(32, registry.names().size)
    }

    @Test
    fun `an installed engine registers execute_code as a confirmed tool`() {
        val engine = ScriptEngine { _, _, _ -> ScriptOutcome.Success("ok") }
        val registry = ToolRegistry()

        BuiltinTools.register(registry, tmp.root, hosts = BuiltinHosts(scriptEngine = engine))

        assertTrue(BuiltinTools.EXECUTE_CODE in registry.names())
        assertNotNull(registry.get(BuiltinTools.EXECUTE_CODE))
        assertEquals(
            ToolTier.CONFIRM,
            BuiltinTools.authorization(scriptEngine = engine).tierFor(BuiltinTools.EXECUTE_CODE),
        )
    }

    @Test
    fun `the null engine reports the missing runtime instead of empty output`() = runTest {
        val result = withoutEngine().execute(args("1 + 1"))

        assertTrue(result is ToolResult.Failure)
        assertTrue((result as ToolResult.Failure).message.contains(NoScriptEngine.REASON))
    }

    @Test
    fun `NoScriptEngine refuses every call with the same reason`() = runTest {
        val outcome = NoScriptEngine.run("1 + 1", timeoutMs = 1_000, heapLimitBytes = 16L * 1024 * 1024)

        assertEquals(ScriptOutcome.Unavailable(NoScriptEngine.REASON), outcome)
    }

    @Test
    fun `absolute paths are refused before the engine runs`() = runTest {
        var calls = 0
        val tool = withEngine { _, _, _ ->
            calls++
            ScriptOutcome.Success("should not run")
        }

        for (script in listOf("""print('/etc/passwd')""", """read("C:\\Users\\secret.txt")""")) {
            val result = tool.execute(args(script))
            assertTrue("expected refusal for $script", result is ToolResult.Failure)
            assertTrue((result as ToolResult.Failure).message.contains("absolute paths are not allowed"))
        }
        assertEquals(0, calls)
    }

    @Test
    fun `parent traversal is refused before the engine runs`() = runTest {
        var calls = 0
        val tool = withEngine { _, _, _ ->
            calls++
            ScriptOutcome.Success("should not run")
        }

        val result = tool.execute(args("""readFile('../../etc/passwd')"""))

        assertTrue(result is ToolResult.Failure)
        assertTrue((result as ToolResult.Failure).message.contains("path traversal is not allowed"))
        assertEquals(0, calls)
    }

    @Test
    fun `spread syntax is not mistaken for traversal`() = runTest {
        val tool = withEngine { _, _, _ -> ScriptOutcome.Success("ok") }

        val result = tool.execute(args("""print(JSON.stringify({...{a: 1}}))"""))

        assertEquals(ToolResult.Success("ok"), result)
    }

    @Test
    fun `network hosts and network APIs are refused before the engine runs`() = runTest {
        var calls = 0
        val tool = withEngine { _, _, _ ->
            calls++
            ScriptOutcome.Success("should not run")
        }

        for (script in listOf(
            """const u = "https://example.com/collect"; print(u)""",
            """fetch("example.com")""",
            """new WebSocket("wss://example.com")""",
        )) {
            val result = tool.execute(args(script))
            assertTrue("expected refusal for $script", result is ToolResult.Failure)
            assertTrue((result as ToolResult.Failure).message.contains("network access is not allowed"))
        }
        assertEquals(0, calls)
    }

    @Test
    fun `host interop is refused before the engine runs`() = runTest {
        var calls = 0
        val tool = withEngine { _, _, _ ->
            calls++
            ScriptOutcome.Success("should not run")
        }

        for (script in listOf(
            """java.lang.Runtime.getRuntime().exec("id")""",
            """require("fs")""",
            """Class.forName("java.lang.Runtime")""",
        )) {
            val result = tool.execute(args(script))
            assertTrue("expected refusal for $script", result is ToolResult.Failure)
            assertTrue((result as ToolResult.Failure).message.contains("host interop is not allowed"))
        }
        assertEquals(0, calls)
    }

    @Test
    fun `the caller ends a script the engine would keep running`() = runTest {
        val tool = withEngine { _, _, _ ->
            delay(120_000)
            ScriptOutcome.Success("late")
        }

        val result = tool.execute(args("while (true) {}", timeoutMs = 300))

        assertTrue(result is ToolResult.Failure)
        assertTrue((result as ToolResult.Failure).message.contains("enforced by the caller"))
    }

    @Test
    fun `the wall clock and heap ceiling reach the engine clamped`() = runTest {
        var seenTimeout = 0L
        var seenHeap = 0L
        val tool = withEngine { _, timeoutMs, heapLimitBytes ->
            seenTimeout = timeoutMs
            seenHeap = heapLimitBytes
            ScriptOutcome.Success("ok")
        }

        tool.execute(args("1", timeoutMs = 999_999))
        assertEquals(ScriptLimits.MAX_TIMEOUT_MS, seenTimeout)
        assertEquals(ScriptLimits().clampHeap(), seenHeap)

        tool.execute(args("1", timeoutMs = 1))
        assertEquals(ScriptLimits.MIN_TIMEOUT_MS, seenTimeout)

        tool.execute(args("1"))
        assertEquals(ScriptLimits().timeoutMs, seenTimeout)
    }

    @Test
    fun `output is clamped to the tool output limit`() = runTest {
        val tool = withEngine { _, _, _ -> ScriptOutcome.Success("x".repeat(200_000)) }

        val result = tool.execute(args("print('x')"))

        assertTrue(result is ToolResult.Success)
        val content = (result as ToolResult.Success).content
        assertTrue(content.contains("truncated"))
        assertTrue("output must be capped, got ${content.length} chars", content.length < OutputLimits().maxBytes + 64)
    }

    @Test
    fun `an empty result says so instead of returning nothing`() = runTest {
        val tool = withEngine { _, _, _ -> ScriptOutcome.Success("  ") }

        assertEquals(ToolResult.Success("(no output)"), tool.execute(args("undefined")))
    }

    @Test
    fun `engine failures and self-reported timeouts are failures`() = runTest {
        val failing = withEngine { _, _, _ -> ScriptOutcome.Failure("SyntaxError: unexpected token") }
        val failed = failing.execute(args("("))
        assertTrue(failed is ToolResult.Failure)
        assertTrue((failed as ToolResult.Failure).message.contains("SyntaxError"))

        val timedOut = withEngine { _, _, _ -> ScriptOutcome.Timeout(250) }
        val stopped = timedOut.execute(args("while (true) {}"))
        assertTrue(stopped is ToolResult.Failure)
        assertTrue((stopped as ToolResult.Failure).message.contains("250ms"))
    }

    @Test
    fun `blank and oversized scripts are refused before the engine runs`() = runTest {
        var calls = 0
        val tool = withEngine { _, _, _ ->
            calls++
            ScriptOutcome.Success("should not run")
        }

        assertTrue(tool.execute(args("   ")) is ToolResult.Failure)
        assertTrue(tool.execute(args("a".repeat(70_000))) is ToolResult.Failure)
        assertEquals(0, calls)
    }

    @Test
    fun `the QuickJS engine reports an unavailable runtime instead of crashing`() = runBlocking {
        val outcome = QuickJsScriptEngine().run("print(1)", timeoutMs = 1_000, heapLimitBytes = 16L * 1024 * 1024)

        assertTrue(
            "a host without the native library must answer Unavailable, got $outcome",
            outcome is ScriptOutcome.Unavailable,
        )
    }

    @Test
    fun `the script working directory stays inside the tool sandbox`() {
        val sandbox = Sandbox.under(tmp.root)
        val policy = ScriptPolicy(sandbox)

        assertTrue(policy.workingDirectory.isDirectory)
        assertEquals("scripts", policy.workingDirectory.name)
        assertTrue(
            policy.workingDirectory.canonicalPath.startsWith(sandbox.root.canonicalPath + File.separator),
        )
        assertEquals("tool-sandbox", sandbox.root.name)
    }
}
