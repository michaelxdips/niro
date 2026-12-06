package com.niro.tool.builtin

import com.niro.core.tools.DenyFirstAuthorization
import com.niro.core.tools.ToolTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The scheduled-run policy, asserted as a property over the whole tier map rather than tool by tool:
 * a tool added later cannot silently become "ask" in a run where nobody is there to answer.
 */
class ScheduledRunPolicyTest {

    private val policy = ScheduledRunPolicy.authorization()

    @Test
    fun `an approved read-only tool runs without asking`() {
        for (tool in ScheduledRunPolicy.APPROVED_TOOLS) {
            assertEquals(tool, ToolTier.READ_ONLY, policy.decide(tool, """{"path":"notes.txt"}"""))
        }
    }

    @Test
    fun `every excluded tool is refused, including the ones that would block or recurse`() {
        for (tool in ScheduledRunPolicy.EXCLUDED_TOOLS) {
            assertEquals(tool, ToolTier.DENIED, policy.decide(tool, """{"path":"notes.txt"}"""))
        }
        assertTrue(BuiltinTools.CLARIFY in ScheduledRunPolicy.EXCLUDED_TOOLS)
        assertTrue(BuiltinTools.TASK_CREATE in ScheduledRunPolicy.EXCLUDED_TOOLS)
        assertTrue(BuiltinTools.WRITE_FILE in ScheduledRunPolicy.EXCLUDED_TOOLS)
    }

    @Test
    fun `no tool is ever set to CONFIRM during a scheduled run`() {
        val names = BuiltinTools.tiers.keys +
            ScheduledRunPolicy.APPROVED_TOOLS +
            ScheduledRunPolicy.EXCLUDED_TOOLS +
            setOf("mcp__server__tool", "an_unknown_future_tool")
        for (tool in names) {
            assertNotEquals(tool, ToolTier.CONFIRM, policy.decide(tool, """{"a":1}"""))
        }
    }

    @Test
    fun `the decision matches the builtin tier map wherever the two overlap`() {
        for ((tool, tier) in BuiltinTools.tiers) {
            val expected = when {
                tool in ScheduledRunPolicy.APPROVED_TOOLS -> ToolTier.READ_ONLY
                else -> ToolTier.DENIED
            }
            assertEquals("$tool declared as $tier", expected, policy.decide(tool, "{}"))
        }
    }

    @Test
    fun `the deny floor is applied before the allowlist`() {
        assertEquals(
            ToolTier.DENIED,
            policy.decide(BuiltinTools.READ_FILE, """{"path":".ssh/id_rsa"}"""),
        )
    }

    @Test
    fun `a user deny glob still wins inside a scheduled run`() {
        val withDenyList = ScopedRunAuthorization(
            floor = DenyFirstAuthorization(denyGlobs = listOf("*private-notes*")),
        )
        assertEquals(
            ToolTier.DENIED,
            withDenyList.decide(BuiltinTools.READ_FILE, """{"path":"private-notes.txt"}"""),
        )
        assertEquals(
            ToolTier.READ_ONLY,
            withDenyList.decide(BuiltinTools.READ_FILE, """{"path":"shared.txt"}"""),
        )
    }

    @Test
    fun `a tier lookup without arguments is the same answer as with them`() {
        assertEquals(policy.decide(BuiltinTools.READ_FILE, "{}"), policy.tierFor(BuiltinTools.READ_FILE))
        assertEquals(policy.decide(BuiltinTools.WRITE_FILE, "{}"), policy.tierFor(BuiltinTools.WRITE_FILE))
    }

    @Test
    fun `the refusal text explains why the tool did not run`() {
        assertTrue(ScheduledRunPolicy.REFUSAL.contains("scheduled run"))
        assertTrue(ScheduledRunPolicy.REFUSAL.contains("read-only"))
    }
}
