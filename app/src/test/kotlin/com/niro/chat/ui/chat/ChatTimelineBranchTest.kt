package com.niro.chat.ui.chat

import com.niro.data.database.MessageEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A rewritten question has two durable rows. The transcript renders the branch the conversation
 * selected, exposes the count as "1 / 2", and hides the answer that belonged to the question the
 * rewrite replaced: an answer under a hidden question would read as a reply to the new one.
 */
class ChatTimelineBranchTest {

    @Test
    fun `only the selected rewrite of a question is rendered`() {
        val rows = listOf(
            message("u1", "USER", "first version", branch = "main", at = 1_000),
            message("a1", "ASSISTANT", "answer to the first version", parent = "u1", branch = "main", at = 1_100),
            message("u2", "USER", "rewritten version", branch = "branch-edit", at = 2_000),
        )

        val selected = buildChatTimeline(rows, selectedBranchId = "branch-edit")
        assertEquals(listOf("u2"), selected.map { it.id })

        val original = buildChatTimeline(rows, selectedBranchId = "main")
        assertEquals(listOf("u1", "a1"), original.map { it.id })
    }

    @Test
    fun `the rendered question carries its position among the rewrites`() {
        val rows = listOf(
            message("u1", "USER", "first", branch = "main", at = 1_000),
            message("u2", "USER", "second", branch = "branch-edit", at = 2_000),
        )
        val turn = buildChatTimeline(rows, selectedBranchId = "branch-edit").single()

        assertEquals(listOf("u1", "u2"), turn.branchIds)
        assertEquals(1, turn.branchIndex)
        assertEquals(2, turn.branchCount)
        assertTrue(turn.hasBranchNavigation)
    }

    @Test
    fun `an unbranched question offers no navigator`() {
        val rows = listOf(
            message("u1", "USER", "only question", at = 1_000),
            message("a1", "ASSISTANT", "answer", parent = "u1", at = 1_100),
        )
        val turn = buildChatTimeline(rows).first { it.role == ChatRole.USER }

        assertTrue(turn.branchIds.isEmpty())
        assertEquals(0, turn.branchIndex)
        assertFalse(turn.hasBranchNavigation)
    }

    @Test
    fun `without a stored selection the newest rewrite is shown`() {
        val rows = listOf(
            message("u1", "USER", "first", branch = "main", at = 1_000),
            message("u2", "USER", "second", branch = "branch-edit", at = 2_000),
        )
        assertEquals(listOf("u2"), buildChatTimeline(rows, selectedBranchId = null).map { it.id })
    }

    private fun message(
        id: String,
        role: String,
        text: String,
        parent: String? = null,
        branch: String = "main",
        at: Long = 0,
    ): MessageEntity = MessageEntity(
        id = id,
        conversationId = "c1",
        parentMessageId = parent,
        branchId = branch,
        role = role,
        content = text,
        reasoning = null,
        finalizedAtEpochMs = at,
        createdAtEpochMs = at,
        runId = null,
    )
}
