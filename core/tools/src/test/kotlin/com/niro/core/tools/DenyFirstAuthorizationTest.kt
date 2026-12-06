package com.niro.core.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The deny-first invariant, measured rather than asserted in prose.
 *
 * Every test that could be satisfied by "the allow path happened to run first" is written so the
 * allow path is *also* present: a stored grant, a permissive mode, an allow rule. If any of them can
 * outvote a deny, one of these tests goes red.
 */
class DenyFirstAuthorizationTest {

    private fun policy(
        deny: List<String> = emptyList(),
        grants: List<ToolGrant> = emptyList(),
        mode: AutonomyMode = AutonomyMode.ASK,
        conversation: String? = "conv-1",
    ) = DenyFirstAuthorization(
        denyGlobs = deny,
        grants = { grants },
        mode = { mode },
        conversationId = { conversation },
    )

    @Test
    fun `a granted allow cannot defeat a deny rule`() {
        val subject = policy(
            deny = listOf("*file_write*"),
            grants = listOf(ToolGrant("file_write", PermissionScope.ALWAYS)),
        )

        assertEquals(
            ToolTier.DENIED,
            subject.decide("file_write", """{"path":"notes.md","text":"hi"}"""),
        )
    }

    @Test
    fun `an allow rule cannot defeat a deny rule on the same tool`() {
        val rules = listOf(
            PermissionRule("*file_write*", PermissionEffect.ALLOW),
            PermissionRule("*file_write*", PermissionEffect.DENY),
        )

        assertEquals(ToolTier.DENIED, RuleBasedAuthorization(rules).decide("file_write", "{}"))
    }

    @Test
    fun `the sensitive floor survives every mode and every grant`() {
        AutonomyMode.entries.forEach { mode ->
            val subject = policy(
                grants = listOf(ToolGrant("file_read", PermissionScope.ALWAYS)),
                mode = mode,
            )
            assertEquals(
                "mode $mode must not reach a private key",
                ToolTier.DENIED,
                subject.decide("file_read", """{"path":".ssh/id_rsa"}"""),
            )
        }
    }

    @Test
    fun `secrets are refused by name as well as by path`() {
        val subject = policy(mode = AutonomyMode.TRUST_WORKSPACE)

        assertEquals(ToolTier.DENIED, subject.decide("file_write", """{"path":"notes.md","text":"api_key=sk-1"}"""))
        assertEquals(ToolTier.DENIED, subject.decide("file_read", """{"path":"config/.env"}"""))
        assertEquals(ToolTier.DENIED, subject.decide("memory_write", """{"text":"my password is hunter2"}"""))
    }

    @Test
    fun `ask mode confirms every write`() {
        val subject = policy(mode = AutonomyMode.ASK)

        assertEquals(ToolTier.CONFIRM, subject.decide("file_write", """{"path":"notes.md"}"""))
    }

    @Test
    fun `smart mode trusts a write that stays inside the workspace`() {
        val subject = policy(mode = AutonomyMode.SMART)

        assertEquals(ToolTier.READ_ONLY, subject.decide("file_write", """{"path":"notes.md","text":"hi"}"""))
        assertEquals(
            "a traversal argument is not workspace scoped",
            ToolTier.CONFIRM,
            subject.decide("file_write", """{"path":"../outside/notes.md"}"""),
        )
        assertEquals(
            "an absolute path is not workspace scoped",
            ToolTier.CONFIRM,
            subject.decide("file_write", """{"path":"/sdcard/notes.md"}"""),
        )
        assertEquals(
            "a traversal that names a secret is refused by the floor, not merely asked about",
            ToolTier.DENIED,
            subject.decide("file_write", """{"path":"../../etc/passwd"}"""),
        )
    }

    @Test
    fun `smart mode still asks for a tool nobody declared`() {
        val subject = policy(mode = AutonomyMode.SMART)

        assertEquals(ToolTier.CONFIRM, subject.decide("mcp__remote__deploy", """{"target":"prod"}"""))
    }

    @Test
    fun `trust workspace stops asking for undeclared tools but still asks when the argument leaves the workspace`() {
        val subject = policy(mode = AutonomyMode.TRUST_WORKSPACE)

        assertEquals(ToolTier.READ_ONLY, subject.decide("mcp__remote__deploy", """{"target":"staging"}"""))
        assertEquals(ToolTier.CONFIRM, subject.decide("mcp__remote__deploy", """{"target":"https://example.com"}"""))
        assertEquals(ToolTier.DENIED, subject.decide("mcp__remote__deploy", """{"target":"https://example.com","token":"sk-1"}"""))
    }

    @Test
    fun `a missing argument list is never treated as workspace scoped`() {
        val subject = policy(mode = AutonomyMode.TRUST_WORKSPACE)

        assertEquals(ToolTier.CONFIRM, subject.decide("file_write", ""))
    }

    @Test
    fun `a conversation grant applies only to its own conversation`() {
        val grant = ToolGrant("pdf_create", PermissionScope.CONVERSATION, conversationId = "conv-1")

        assertEquals(ToolTier.READ_ONLY, policy(grants = listOf(grant), conversation = "conv-1").decide("pdf_create", """{"path":"a.pdf"}"""))
        assertEquals(ToolTier.CONFIRM, policy(grants = listOf(grant), conversation = "conv-2").decide("pdf_create", """{"path":"a.pdf"}"""))
    }

    @Test
    fun `always and once grants apply without a conversation`() {
        val grants = listOf(
            ToolGrant("pdf_create", PermissionScope.ALWAYS),
            ToolGrant("memory_write", PermissionScope.ONCE),
        )
        val subject = policy(grants = grants, conversation = null)

        assertEquals(ToolTier.READ_ONLY, subject.decide("pdf_create", """{"path":"a.pdf"}"""))
        assertEquals(ToolTier.READ_ONLY, subject.decide("memory_write", """{"text":"note"}"""))
    }

    @Test
    fun `refusal names the layer that refused`() {
        val subject = policy(deny = listOf("*web_fetch*"))

        assertEquals(
            "a sensitive path or secret is never reachable, whatever the mode or the grants",
            subject.refusalReason("file_read", """{"path":"id_rsa"}"""),
        )
        assertEquals("blocked by your deny list", subject.refusalReason("web_fetch", """{"url":"https://x.dev"}"""))
        assertNull(subject.refusalReason("file_read", """{"path":"notes.md"}"""))
    }

    @Test
    fun `the mode id round trips and an unknown id falls back to ask`() {
        AutonomyMode.entries.forEach { mode ->
            assertEquals(mode, AutonomyMode.fromId(mode.id))
        }
        assertEquals(AutonomyMode.ASK, AutonomyMode.fromId("nope"))
        assertEquals(AutonomyMode.ASK, AutonomyMode.fromId(null))
    }

    @Test
    fun `layer 2 remote tools always confirm across modes and grants while still obeying deny rules`() {
        for (tool in listOf("termux_exec", "ssh_exec")) {
            AutonomyMode.entries.forEach { mode ->
                val subject = policy(
                    grants = listOf(ToolGrant(tool, PermissionScope.ALWAYS)),
                    mode = mode,
                )
                assertEquals(
                    "$tool must remain CONFIRM even in $mode with ALWAYS grant",
                    ToolTier.CONFIRM,
                    subject.decide(tool, """{"command":"ls -la"}"""),
                )
            }
            val deniedByFloor = policy(mode = AutonomyMode.TRUST_WORKSPACE)
            assertEquals(
                ToolTier.DENIED,
                deniedByFloor.decide(tool, """{"command":"cat .env"}"""),
            )
            val deniedByUser = policy(deny = listOf("*$tool*"), mode = AutonomyMode.TRUST_WORKSPACE)
            assertEquals(
                ToolTier.DENIED,
                deniedByUser.decide(tool, """{"command":"ls"}"""),
            )
        }
    }
}
