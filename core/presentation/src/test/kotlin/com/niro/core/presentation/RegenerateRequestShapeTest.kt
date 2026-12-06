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

/**
 * Shape of the regenerate request, independently re-derived from durable rows.
 *
 * Device evidence for the same shape: `workspace/verification/provider_capture/regenerate_6.json`
 * (roles user, assistant, user for a three-turn conversation where the middle answer was
 * regenerated).
 */
class RegenerateRequestShapeTest {

    private fun message(
        id: String,
        parent: String?,
        text: String,
        role: MessageRole,
        created: Long,
    ) = Message(
        id = MessageId(id),
        conversationId = ConversationId("c"),
        parentMessageId = parent?.let(::MessageId),
        branchId = BranchId("b-$id"),
        role = role,
        content = text,
        createdAtEpochMs = created,
    )

    /** Three turns plus a failed blank answer, so every exclusion rule has something to exclude. */
    private fun threeTurnsWithFailedSibling(): List<Message> = listOf(
        message("u1", null, "one", MessageRole.USER, 1),
        message("a1", "u1", "Hello from the mock server.", MessageRole.ASSISTANT, 2),
        message("u2", null, "two", MessageRole.USER, 3).copy(parentMessageId = MessageId("a1")),
        message("a2", "u2", "old answer being replaced", MessageRole.ASSISTANT, 4),
        message("failed", "u2", "", MessageRole.ASSISTANT, 5),
        message("u3", "a2", "three", MessageRole.USER, 6),
        message("a3", "u3", "answer three", MessageRole.ASSISTANT, 7),
    )

    @Test
    fun `regenerate history ends on the chosen user turn without the replaced answer or later turns`() {
        val messages = threeTurnsWithFailedSibling()

        val request = regenerateHistory(messages, MessageId("u2"))

        assertEquals(
            listOf(MessageId("u1"), MessageId("a1"), MessageId("u2")),
            request.map { it.id },
        )
        assertEquals(MessageRole.USER, request.last().role)
        assertEquals("two", request.last().content)
        // The sibling answer being replaced, the blank failed row, and everything after it are absent.
        assertTrue(request.none { it.parentMessageId == MessageId("u2") })
        assertTrue(request.none { it.createdAtEpochMs > 3 })
        assertFalse(request.any { it.role == MessageRole.ASSISTANT && it.content.isBlank() })
    }

    /**
     * Honest failing-first evidence: the shape the app used before the cut (the whole linear chain)
     * ends on an assistant message, carries the replaced sibling and the newer turn. If this ever
     * stops failing, the assertions below are no longer proving anything.
     */
    @Test
    fun `uncut history violates the regenerate shape`() {
        val messages = threeTurnsWithFailedSibling()

        val uncut = linearHistory(messages)

        assertEquals(MessageRole.ASSISTANT, uncut.last().role)
        assertTrue(uncut.any { it.id == MessageId("a2") })
        assertTrue(uncut.any { it.createdAtEpochMs > 3 })
        assertFalse(
            uncut.last().role == MessageRole.USER && uncut.none { it.parentMessageId == MessageId("u2") },
        )
    }

    @Test
    fun `selection picks the older answer and its descendants`() {
        val messages = threeTurnsWithFailedSibling()
            .map { if (it.id == MessageId("a2")) it.copy(createdAtEpochMs = 8) else it }
        // a3 descends from a2; choosing a2 keeps u3 reachable, while the fallback would pick a2 too.
        // Add a newer sibling for u1 to prove the explicit choice wins over "newest".
        val withNewerRootAnswer = messages + message("a1-new", "u1", "newer root answer", MessageRole.ASSISTANT, 9)

        val chosen = selectedBranch(withNewerRootAnswer, mapOf("u1" to "a1"))
        val fallback = selectedBranch(withNewerRootAnswer)

        assertEquals(listOf("u1", "a1", "u2", "a2", "u3", "a3"), chosen.map { it.id.value })
        assertEquals(listOf("u1", "a1-new"), fallback.map { it.id.value })
    }

    @Test
    fun `blank assistant rows never reach the request`() {
        val messages = listOf(
            message("u1", null, "one", MessageRole.USER, 1),
            message("blank", "u1", "", MessageRole.ASSISTANT, 2),
            message("u2", "blank", "two", MessageRole.USER, 3),
        )

        assertEquals(
            listOf(MessageId("u1"), MessageId("u2")),
            providerHistory(messages).map { it.id },
        )
    }
}
