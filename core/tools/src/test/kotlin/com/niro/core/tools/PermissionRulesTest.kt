package com.niro.core.tools

import com.niro.core.contracts.ToolResult
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The rule engine, tested on the property that actually protects the user: deny is absolute and is
 * evaluated before allow, before approval caches, and before any "trust" decision.
 */
class PermissionRulesTest {

    @Test
    fun `an unnamed tool falls back to the configured default`() {
        val authorization = RuleBasedAuthorization(fallback = ToolTier.CONFIRM)

        assertEquals(ToolTier.CONFIRM, authorization.decide("file_write", "{}"))
    }

    @Test
    fun `a deny rule wins over an allow rule for the same tool`() {
        val authorization = RuleBasedAuthorization(
            rules = listOf(
                PermissionRule("*file_write*", PermissionEffect.ALLOW),
                PermissionRule("*file_write*", PermissionEffect.DENY),
            ),
        )

        assertEquals(ToolTier.DENIED, authorization.decide("file_write", """{"path":"a"}"""))
    }

    @Test
    fun `deny is absolute even when it is listed last`() {
        val authorization = RuleBasedAuthorization(
            rules = listOf(
                PermissionRule("file_*", PermissionEffect.ALLOW),
                PermissionRule("*secret*", PermissionEffect.DENY),
            ),
        )

        assertEquals(ToolTier.DENIED, authorization.decide("file_write", """{"path":"secret.txt"}"""))
        assertEquals(ToolTier.READ_ONLY, authorization.decide("file_write", """{"path":"notes.txt"}"""))
    }

    @Test
    fun `a deny pattern on the arguments blocks the call`() {
        val authorization = RuleBasedAuthorization(
            rules = listOf(PermissionRule("*rm -rf*", PermissionEffect.DENY)),
        )

        assertEquals(ToolTier.DENIED, authorization.decide("shell", """{"command":"rm -rf /"}"""))
        assertEquals(ToolTier.CONFIRM, authorization.decide("shell", """{"command":"ls"}"""))
    }

    @Test
    fun `matching is case insensitive`() {
        val authorization = RuleBasedAuthorization(
            rules = listOf(PermissionRule("*DELETE*", PermissionEffect.DENY)),
        )

        assertEquals(ToolTier.DENIED, authorization.decide("file_delete", "{}"))
    }

    @Test
    fun `an allow rule makes the tool unattended`() {
        val authorization = RuleBasedAuthorization(
            rules = listOf(PermissionRule("file_read*", PermissionEffect.ALLOW)),
        )

        assertEquals(ToolTier.READ_ONLY, authorization.decide("file_read", """{"path":"a"}"""))
    }

    @Test
    fun `the explaining rule is reported so a refusal can be justified`() {
        val deny = PermissionRule("*secret*", PermissionEffect.DENY)
        val authorization = RuleBasedAuthorization(listOf(deny))

        assertEquals(deny, authorization.explainingRule("file_read", """{"path":"secret.txt"}"""))
    }

    @Test
    fun `a conversation approval cannot override a deny rule`() {
        val rules = RuleBasedAuthorization(
            rules = listOf(PermissionRule("*file_delete*", PermissionEffect.DENY)),
        )
        val scoped = ScopedAuthorization(rules) { tool -> tool == "file_delete" }

        assertEquals(ToolTier.DENIED, scoped.decide("file_delete", "{}"))
    }

    @Test
    fun `a conversation approval removes the prompt for an ordinary tool`() {
        val rules = RuleBasedAuthorization(fallback = ToolTier.CONFIRM)
        val scoped = ScopedAuthorization(rules) { tool -> tool == "file_write" }

        assertEquals(ToolTier.READ_ONLY, scoped.decide("file_write", "{}"))
        assertEquals(ToolTier.CONFIRM, scoped.decide("pdf_create", "{}"))
    }
}

/** The approval wait must end in a refusal, never in a permanently busy conversation. */
class ConfirmationTimeoutTest {

    private class NoopTool(override val name: String) : com.niro.core.contracts.ToolProvider {
        var runs = 0
        override val description = "noop"
        override fun parametersSchema(): String = "{}"
        override suspend fun execute(argumentsJson: String): ToolResult {
            runs++
            return ToolResult.Success("ran")
        }
    }

    private fun call(name: String) = com.niro.core.contracts.StreamEvent.ToolCallRequested("c1", name, "{}")

    @Test
    fun `an unanswered confirmation times out into a refusal`() = runBlocking {
        val tool = NoopTool("file_write")
        val registry = ToolRegistry().apply { register(tool) }
        val runner = ToolRoundRunner(
            registry = registry,
            authorization = RuleBasedAuthorization(fallback = ToolTier.CONFIRM),
            executor = ToolExecutor(),
            confirmTimeoutMs = 50,
            confirm = {
                delay(10_000)
                true
            },
        )

        val results = runner.run(0, listOf(call("file_write")))

        assertTrue(results.single().isError)
        assertTrue(results.single().output.contains("confirmation not granted"))
        assertEquals("a timed-out approval must not run the tool", 0, tool.runs)
    }

    @Test
    fun `an approved confirmation runs the tool`() = runBlocking {
        val tool = NoopTool("file_write")
        val registry = ToolRegistry().apply { register(tool) }
        val runner = ToolRoundRunner(
            registry = registry,
            authorization = RuleBasedAuthorization(fallback = ToolTier.CONFIRM),
            executor = ToolExecutor(),
            confirmTimeoutMs = 5_000,
            confirm = { true },
        )

        val results = runner.run(0, listOf(call("file_write")))

        assertEquals(false, results.single().isError)
        assertEquals(1, tool.runs)
    }
}
