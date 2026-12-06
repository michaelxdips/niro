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

/** Long conversation, one explicit compaction boundary, and a selected older answer at that boundary. */
class LongConversationContextTest {

    private fun turn(index: Int, parent: MessageId?): List<Message> {
        val user = Message(
            id = MessageId("u$index"),
            conversationId = ConversationId("c"),
            parentMessageId = parent,
            branchId = BranchId("b$index"),
            role = MessageRole.USER,
            content = "question $index " + "x".repeat(60),
            createdAtEpochMs = index * 2L,
        )
        val answer = Message(
            id = MessageId("a$index"),
            conversationId = ConversationId("c"),
            parentMessageId = user.id,
            branchId = BranchId("b$index"),
            role = MessageRole.ASSISTANT,
            content = "answer $index " + "y".repeat(60),
            createdAtEpochMs = index * 2L + 1,
        )
        return listOf(user, answer)
    }

    /** 150 turns = 300 messages; the boundary is the answer of turn 75. */
    private fun longConversation(): List<Message> {
        val messages = mutableListOf<Message>()
        var parent: MessageId? = null
        for (turnIndex in 1..150) {
            val pair = turn(turnIndex, parent)
            messages += pair
            parent = pair.last().id
        }
        return messages
    }

    @Test
    fun `compaction trims only the request, keeps branch-linear role-correct history`() {
        val durable = longConversation().toList()
        val projected = projectContext(
            systemPrompt = "be brief",
            messages = durable,
            policy = ContextPolicy(contextWindowTokens = 400),
        )

        assertEquals("durable rows are never dropped by a request projection", 300, durable.size)
        assertTrue(projected.droppedMessageCount > 0)
        assertEquals(300, projected.messages.size + projected.droppedMessageCount)
        assertTrue(projected.shouldCompact)
        assertEquals(MessageId("a150"), projected.messages.last().id)
        assertEquals(MessageRole.USER, projected.messages.first().role)
        // Every kept message is the parent of the next one: no sibling branches, no gaps.
        projected.messages.zipWithNext().forEach { (older, newer) ->
            assertEquals(older.id, newer.parentMessageId)
        }
        projected.messages.forEachIndexed { index, message ->
            assertEquals(
                if (index % 2 == 0) MessageRole.USER else MessageRole.ASSISTANT,
                message.role,
            )
        }
    }

    @Test
    fun `selected older answer at the boundary keeps its own descendants`() {
        val durable = longConversation()
        val boundaryAnswer = durable.first { it.id == MessageId("a75") }
        val alternative = Message(
            id = MessageId("a75-alt"),
            conversationId = ConversationId("c"),
            parentMessageId = MessageId("u75"),
            branchId = BranchId("b75-alt"),
            role = MessageRole.ASSISTANT,
            content = "a different answer to turn 75",
            createdAtEpochMs = 10_000,
        )
        val messages = durable + alternative
        val selection = mapOf("u75" to "a75")

        val selected = selectedBranch(messages, selection)
        val fallback = selectedBranch(messages)
        val projected = projectContext(null, selected, ContextPolicy(contextWindowTokens = 400))

        assertEquals(300, selected.size)
        assertEquals(MessageId("a150"), selected.last().id)
        // Without the stored choice the newer sibling wins and the rest of the conversation vanishes.
        assertEquals(MessageId("a75-alt"), fallback.last().id)
        assertFalse(selected.any { it.id == MessageId("a75-alt") })
        assertEquals(MessageId("a150"), projected.messages.last().id)
        projected.messages.zipWithNext().forEach { (older, newer) ->
            assertEquals(older.id, newer.parentMessageId)
        }
        assertEquals(boundaryAnswer.id, selected.first { it.id == MessageId("a75") }.id)
    }
}
