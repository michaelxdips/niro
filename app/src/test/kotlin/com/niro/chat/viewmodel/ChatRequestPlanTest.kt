package com.niro.chat.viewmodel

import com.niro.chat.data.routing.ModelRoute
import com.niro.chat.data.routing.RoutingPolicy
import com.niro.chat.data.routing.RoutingRule
import com.niro.core.model.BranchId
import com.niro.core.model.ConversationId
import com.niro.core.model.Message
import com.niro.core.model.MessageId
import com.niro.core.model.MessageRole
import com.niro.core.presentation.ContextPolicy
import com.niro.tool.builtin.estimateContextTokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Compaction happens before the request is assembled, and only when the projection asks for it. */
class ChatRequestPlanContextTest {

    @Test
    fun `a long history crossing the threshold carries a capsule with honest counts`() {
        val messages = history(40)

        val planned = ChatRequestPlan.context(
            systemPrompt = "You are Niro.",
            messages = messages,
            policy = ContextPolicy(contextWindowTokens = 3_500),
        )

        assertNotNull("a 4000 token history must compact into a 3500 token window", planned.capsule)
        val capsule = planned.capsule!!
        assertEquals(17, capsule.prunedMessageCount)
        assertEquals(2, capsule.prunedToolOutputs)
        // Head (3) + capsule (1) + tail (20): the request is genuinely smaller than the transcript.
        assertEquals(24, planned.messages.size)
        assertTrue(
            "the capsule text must be what the provider receives",
            planned.messages.any { it.role == MessageRole.SYSTEM && it.content == capsule.text },
        )
    }

    @Test
    fun `post-compaction output exceeding a 1000 token window is trimmed to fit while keeping the last user turn`() {
        val messages = history(40)
        val systemPrompt = "You are Niro."

        val planned = ChatRequestPlan.context(
            systemPrompt = systemPrompt,
            messages = messages,
            policy = ContextPolicy(contextWindowTokens = 1_000),
        )

        assertNotNull(planned.capsule)
        val totalTokens = estimateContextTokens(systemPrompt, planned.messages)
        assertTrue("expected <= 1000 tokens after post-compaction trim, got $totalTokens", totalTokens <= 1_000)
        assertTrue(
            "last user turn m38 must remain protected",
            planned.messages.any { it.id == MessageId("m38") && it.role == MessageRole.USER },
        )
    }

    @Test
    fun `post-compaction trimming drops old tool outputs in the tail before newer verbatim turns`() {
        val messages = (0 until 40).map { index ->
            when (index) {
                25, 29 -> message(index, MessageRole.TOOL, "heavy tool output $index " + "t".repeat(1_200))
                else -> message(index, if (index % 2 == 0) MessageRole.USER else MessageRole.ASSISTANT, "short turn $index")
            }
        }

        val planned = ChatRequestPlan.context(
            systemPrompt = "You are Niro.",
            messages = messages,
            policy = ContextPolicy(contextWindowTokens = 400),
        )

        assertTrue(estimateContextTokens("You are Niro.", planned.messages) <= 400)
        assertFalse(planned.messages.any { it.id == MessageId("m25") })
        assertFalse(planned.messages.any { it.id == MessageId("m29") })
        assertTrue(planned.messages.any { it.id == MessageId("m30") })
        assertTrue(planned.messages.any { it.id == MessageId("m38") && it.role == MessageRole.USER })
    }

    @Test
    fun `post-compaction honors reserveOutputTokens and drops the capsule if only the last user turn fits`() {
        val messages = history(38) + message(38, MessageRole.USER, "final question " + "q".repeat(2_985))
        val systemPrompt = "You are Niro."

        val planned = ChatRequestPlan.context(
            systemPrompt = systemPrompt,
            messages = messages,
            policy = ContextPolicy(
                contextWindowTokens = 1_000,
                reserveOutputTokens = 200,
                compactionThreshold = 0.7,
            ),
        )

        assertNull("capsule should be dropped when budget is 800 tokens and last user turn is 750 tokens", planned.capsule)
        assertEquals(listOf(MessageId("m38")), planned.messages.map { it.id })
        assertTrue(estimateContextTokens(systemPrompt, planned.messages) <= 800)
    }

    @Test
    fun `a history inside the window is untouched and shows no capsule`() {
        val messages = history(12)

        val planned = ChatRequestPlan.context(
            systemPrompt = null,
            messages = messages,
            policy = ContextPolicy(contextWindowTokens = 1_000_000),
        )

        assertNull(planned.capsule)
        assertEquals(12, planned.messages.size)
    }

    @Test
    fun `a capsule that would not shrink the request is refused`() {
        // Thirty near-empty turns: the summary costs more than the turns it would replace.
        val messages = (0 until 30).map { index ->
            message(index, if (index % 2 == 0) MessageRole.USER else MessageRole.ASSISTANT, "x")
        }

        val planned = ChatRequestPlan.context(
            systemPrompt = null,
            messages = messages,
            policy = ContextPolicy(contextWindowTokens = 4, compactionThreshold = 0.01),
        )

        assertNull(planned.capsule)
    }

    private fun history(count: Int): List<Message> = (0 until count).map { index ->
        val role = when {
            index == 5 || index == 6 -> MessageRole.TOOL
            index % 2 == 0 -> MessageRole.USER
            else -> MessageRole.ASSISTANT
        }
        message(index, role, "message $index " + "body ".repeat(80))
    }

    private fun message(index: Int, role: MessageRole, text: String): Message = Message(
        id = MessageId("m$index"),
        conversationId = ConversationId("c1"),
        parentMessageId = if (index == 0) null else MessageId("m${index - 1}"),
        branchId = BranchId("main"),
        role = role,
        content = text,
        createdAtEpochMs = index.toLong(),
        finalizedAtEpochMs = index.toLong(),
    )
}

/** The title automation may only replace a title it owns, which is the whole point of the CAS. */
class ChatRequestPlanTitleTest {

    @Test
    fun `a title the user typed is never replaced`() {
        assertNull(ChatRequestPlan.autoTitle("My own name", "Fix the login bug"))
    }

    @Test
    fun `an untitled conversation gets the first line of the question`() {
        assertEquals("Fix the login bug", ChatRequestPlan.autoTitle(null, "Fix the login bug"))
        assertEquals("Fix the login bug", ChatRequestPlan.autoTitle("   ", "Fix the login bug"))
    }

    @Test
    fun `a question with nothing to name stays untitled`() {
        assertNull(ChatRequestPlan.autoTitle(null, "```\ncode only\n```"))
        assertNull(ChatRequestPlan.autoTitle(null, "   "))
    }
}

/** Routing may change the model, must say why, and must never pick a provider this build lacks. */
class ChatRequestPlanRouteTest {

    private val current = ModelRoute("openai", "gpt-small")
    private val longPromptRule = RoutingRule(
        id = "long",
        title = "Long prompts",
        route = ModelRoute("anthropic", "claude-large"),
        minPromptChars = 10,
    )

    @Test
    fun `no rule and no default keeps the model the user picked`() {
        val choice = ChatRequestPlan.route(current, RoutingPolicy(), "hello", available = { true })

        assertEquals(current, choice.route)
        assertFalse(choice.applied)
        assertNull("keeping the selection must not announce anything", choice.reason)
    }

    @Test
    fun `a matching rule is applied and its reason names the rule`() {
        val project = ModelRoute("local", "project-model")
        val choice = ChatRequestPlan.route(
            current = current,
            policy = RoutingPolicy(rules = listOf(longPromptRule), defaultRoute = project),
            prompt = "please summarise this document",
            available = { true },
        )

        assertEquals(longPromptRule.route, choice.route)
        assertTrue(choice.applied)
        assertNotNull(choice.reason)
        val reason = choice.reason!!
        assertTrue(reason, reason.startsWith("Rule \"Long prompts\" matched:"))
        assertTrue(reason, reason.contains("chars >= 10"))
    }

    @Test
    fun `a rule naming an unconfigured provider keeps the current model and says so`() {
        val choice = ChatRequestPlan.route(
            current = current,
            policy = RoutingPolicy(rules = listOf(longPromptRule)),
            prompt = "please summarise this document",
            available = { route -> route != longPromptRule.route },
        )

        assertEquals(current, choice.route)
        assertFalse(choice.applied)
        assertNotNull(choice.reason)
        val reason = choice.reason!!
        assertTrue(reason, reason.contains("not configured"))
        assertTrue(reason, reason.contains("openai/gpt-small"))
    }

    @Test
    fun `the default route is used when no rule matches`() {
        val fallback = ModelRoute("groq", "fast")
        val choice = ChatRequestPlan.route(
            current = current,
            policy = RoutingPolicy(rules = listOf(longPromptRule), defaultRoute = fallback),
            prompt = "hi",
            available = { true },
        )

        assertEquals(fallback, choice.route)
        assertTrue(choice.applied)
        assertNotNull(choice.reason)
        val reason = choice.reason!!
        assertTrue(reason, reason.contains("default route groq/fast"))
    }
}
