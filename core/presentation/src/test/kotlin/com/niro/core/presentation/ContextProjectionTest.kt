package com.niro.core.presentation

import com.niro.core.model.BranchId
import com.niro.core.model.ConversationId
import com.niro.core.model.Message
import com.niro.core.model.MessageId
import com.niro.core.model.MessageRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextProjectionTest {

    private fun message(
        id: String,
        parent: String?,
        text: String,
        role: MessageRole = MessageRole.USER,
        reasoning: String? = null,
    ) = Message(
        id = MessageId(id),
        conversationId = ConversationId("c"),
        parentMessageId = parent?.let(::MessageId),
        branchId = BranchId("b-$id"),
        role = role,
        content = text,
        reasoning = reasoning,
        createdAtEpochMs = 1L,
    )

    @Test
    fun `estimator is documented characters over four rounded up`() {
        assertEquals(CHARS_PER_TOKEN_ESTIMATE, 4)
        assertEquals(1, estimateTextTokens("a"))
        assertEquals(1, estimateTextTokens("abcd"))
        assertEquals(2, estimateTextTokens("abcde"))
    }

    @Test
    fun `linear history follows parents and excludes unselected sibling branches`() {
        val messages = listOf(
            message("u1", null, "root"),
            message("a1", "u1", "old answer", MessageRole.ASSISTANT),
            message("a2", "u1", "selected answer", MessageRole.ASSISTANT),
            message("u2", "a2", "follow up"),
        )
        assertEquals(listOf("u1", "a2", "u2"), linearHistory(messages).map { it.id.value })
    }

    @Test
    fun `drops oldest messages until the budget fits`() {
        val messages = (1..4).map { message("m$it", if (it == 1) null else "m${it - 1}", "12345678") }
        val projected = projectContext("1234", messages, ContextPolicy(contextWindowTokens = 5))

        assertEquals(2, projected.droppedMessageCount)
        assertEquals(listOf("m3", "m4"), projected.messages.map { it.id.value })
        assertEquals(1 + 2 + 2, projected.estimatedTokens)
        assertEquals("1234", projected.systemPrompt)
    }

    @Test
    fun `keeps the newest message even when it alone exceeds the budget`() {
        val messages = listOf(message("u1", null, "x".repeat(400)))
        val projected = projectContext("sys", messages, ContextPolicy(contextWindowTokens = 1))

        assertEquals(0, projected.droppedMessageCount)
        assertEquals(1, projected.messages.size)
        assertTrue(projected.shouldCompact)
    }

    @Test
    fun `reserved output tokens shrink the history budget`() {
        val messages = (1..3).map { message("m$it", if (it == 1) null else "m${it - 1}", "12345678") }
        val projected = projectContext(
            systemPrompt = null,
            messages = messages,
            policy = ContextPolicy(contextWindowTokens = 10, reserveOutputTokens = 7),
        )
        // budget 3 tokens, each message 2 tokens: only the newest fits, the previous one is dropped.
        assertEquals(1, projected.messages.size)
        assertEquals(2, projected.droppedMessageCount)
    }

    @Test
    fun `counts reasoning tokens and uses them for the compaction trigger`() {
        val messages = listOf(
            message("u1", null, "12345678", reasoning = "12345678"),
            message("a1", "u1", "12345678", MessageRole.ASSISTANT),
        )
        val projected = projectContext(null, messages, ContextPolicy(contextWindowTokens = 8))

        assertEquals(6, projected.estimatedTokens)
        assertFalse(projected.shouldCompact)

        val compaction = projectContext(null, messages, ContextPolicy(contextWindowTokens = 7))
        assertEquals(6, compaction.estimatedTokens)
        assertTrue(compaction.shouldCompact)
    }

    @Test
    fun `unknown window disables trimming and compaction`() {
        val messages = (1..20).map { message("m$it", if (it == 1) null else "m${it - 1}", "x".repeat(100)) }
        val projected = projectContext("sys", messages, ContextPolicy(contextWindowTokens = 0))

        assertEquals(20, projected.messages.size)
        assertEquals(0, projected.droppedMessageCount)
        assertEquals(0.0, projected.fractionOrZero(), 0.0)
        assertFalse(projected.shouldCompact)
    }

    @Test
    fun `custom compaction threshold is honoured`() {
        val messages = listOf(message("u1", null, "x".repeat(400)))
        val projected = projectContext(
            null,
            messages,
            ContextPolicy(contextWindowTokens = 100, compactionThreshold = 0.5),
        )
        assertTrue(projected.estimatedTokens >= 50)
        assertTrue(projected.shouldCompact)
    }

    private fun ProjectedContext.fractionOrZero(): Double =
        if (contextWindowTokens <= 0) 0.0 else estimatedTokens.toDouble() / contextWindowTokens
}
