package com.niro.chat.ui.chat

import com.niro.data.database.MessageEntity
import com.niro.data.database.MessageStatus
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The transcript must not present a failed or stopped Run as a finished answer. These tests pin the
 * mapping that makes that possible; without them the row's `status` column is decorative.
 */
class ChatTimelineOutcomeTest {

    private fun message(
        id: String,
        status: String,
        content: String = "partial answer",
        role: String = "ASSISTANT",
        parent: String? = "u1",
    ) = MessageEntity(
        id = id,
        conversationId = "c1",
        parentMessageId = parent,
        branchId = "b1",
        role = role,
        content = content,
        reasoning = null,
        finalizedAtEpochMs = 100L,
        createdAtEpochMs = 10L,
        runId = "r1",
        status = status,
    )

    @Test
    fun `a failed run is marked as failed, not as a finished answer`() {
        val turns = buildChatTimeline(listOf(message("a1", MessageStatus.FAILED)))

        assertEquals(TurnOutcome.FAILED, turns.single().outcome)
    }

    @Test
    fun `a cancelled run keeps its partial text and is marked stopped`() {
        val turns = buildChatTimeline(listOf(message("a1", MessageStatus.CANCELLED)))

        assertEquals(TurnOutcome.STOPPED, turns.single().outcome)
        assertEquals("a stopped run still shows what it produced", "partial answer", turns.single().text)
    }

    @Test
    fun `a complete run is complete`() {
        val turns = buildChatTimeline(listOf(message("a1", MessageStatus.COMPLETE)))

        assertEquals(TurnOutcome.COMPLETE, turns.single().outcome)
    }

    @Test
    fun `a row left streaming by a process death is shown as stopped, never as complete`() {
        val turns = buildChatTimeline(listOf(message("a1", MessageStatus.STREAMING)))

        assertEquals(TurnOutcome.STOPPED, turns.single().outcome)
    }

    @Test
    fun `the outcome survives when the row is the visible sibling`() {
        val older = message("a1", MessageStatus.COMPLETE, content = "first")
        val newer = message("a2", MessageStatus.FAILED, content = "second")

        val turns = buildChatTimeline(listOf(older, newer))

        assertEquals(1, turns.size)
        assertEquals("a2", turns.single().id)
        assertEquals(TurnOutcome.FAILED, turns.single().outcome)
    }
}
