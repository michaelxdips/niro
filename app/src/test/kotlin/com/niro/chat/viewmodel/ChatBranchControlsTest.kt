package com.niro.chat.viewmodel

import com.niro.chat.data.branch.BranchRefusal
import com.niro.data.database.MessageEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The transcript may offer "Edit" on exactly one row, and every refusal the branch service can
 * return has to reach the user as a sentence. Both rules are pure, so both are tested here.
 */
class ChatBranchControlsTest {

    @Test
    fun `the newest user message is the only editable row`() {
        val rows = listOf(
            message("u1", "USER", "first", at = 1_000),
            message("a1", "ASSISTANT", "answer", parent = "u1", at = 1_100),
            message("u2", "USER", "second", parent = "a1", at = 2_000),
            message("a2", "ASSISTANT", "answer", parent = "u2", at = 2_100),
        )
        assertEquals("u2", latestEditableUserMessageId(rows))
    }

    @Test
    fun `a conversation without a user message offers no edit`() {
        assertNull(latestEditableUserMessageId(emptyList()))
        assertNull(latestEditableUserMessageId(listOf(message("a1", "ASSISTANT", "only an answer"))))
    }

    @Test
    fun `an active run is refused with an instruction, not silence`() {
        assertEquals("still answering - stop it first", busyRefusal(true))
        assertNull(busyRefusal(false))
    }

    @Test
    fun `every refusal says what was refused and what to do instead`() {
        BranchRefusal.values().forEach { reason ->
            assertTrue("refusal $reason produced no words", branchRefusalMessage(reason).isNotBlank())
        }
        assertTrue(branchRefusalMessage(BranchRefusal.NOT_LATEST_USER_MESSAGE).contains("rewind"))
        assertTrue(branchRefusalMessage(BranchRefusal.ACTIVE_RUN).contains("stop it first"))
        assertEquals("the message was not changed", branchRefusalMessage(BranchRefusal.UNCHANGED_TEXT))
    }

    private fun message(
        id: String,
        role: String,
        text: String,
        parent: String? = null,
        at: Long = 0,
    ): MessageEntity = MessageEntity(
        id = id,
        conversationId = "c1",
        parentMessageId = parent,
        branchId = "main",
        role = role,
        content = text,
        reasoning = null,
        finalizedAtEpochMs = at,
        createdAtEpochMs = at,
        runId = null,
    )
}
