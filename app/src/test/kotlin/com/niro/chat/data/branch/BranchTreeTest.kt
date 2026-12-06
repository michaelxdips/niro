package com.niro.chat.data.branch

import com.niro.data.database.MessageEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Branch arithmetic is pure, so the tree rules are proven without an Android runtime. */
class BranchTreeTest {

    private fun message(
        id: String,
        parent: String? = null,
        branch: String = "main",
        role: String = "ASSISTANT",
        at: Long = 0,
        content: String = id,
    ) = MessageEntity(
        id = id,
        conversationId = "c1",
        parentMessageId = parent,
        branchId = branch,
        role = role,
        content = content,
        reasoning = null,
        finalizedAtEpochMs = at,
        createdAtEpochMs = at,
        runId = null,
    )

    @Test
    fun `selected branch walks its ancestors even when they live on another branch`() {
        val messages = listOf(
            message("u1", role = "USER", at = 1),
            message("a1", parent = "u1", at = 2),
            message("u2", parent = "a1", branch = "main", role = "USER", at = 3),
            message("a2-b", parent = "a1", branch = "side", at = 4),
        )
        val path = resolveBranchPath(messages, "side").map { it.id }
        assertEquals(listOf("u1", "a1", "a2-b"), path)
    }

    @Test
    fun `no selection keeps insertion order`() {
        val messages = listOf(message("b", at = 2), message("a", at = 1))
        assertEquals(listOf("a", "b"), resolveBranchPath(messages, null).map { it.id })
    }

    @Test
    fun `a selection that names no row falls back to the whole history instead of hiding it`() {
        val messages = listOf(message("a", at = 1), message("b", at = 2))
        assertEquals(listOf("a", "b"), resolveBranchPath(messages, "gone").map { it.id })
    }

    @Test
    fun `siblings are ordered by creation and a position reports its index`() {
        val messages = listOf(
            message("u1", role = "USER", at = 1),
            message("a1", parent = "u1", at = 2),
            message("a2", parent = "u1", at = 3),
            message("a3", parent = "u1", at = 4),
        )
        val position = branchPosition(messages, "a2")!!
        assertEquals(1, position.index)
        assertEquals(3, position.count)
        assertEquals(listOf("a1", "a2", "a3"), position.ids)
        assertTrue(position.hasSiblings)
    }

    @Test
    fun `a lone answer has no sibling navigation`() {
        val messages = listOf(message("u1", role = "USER", at = 1), message("a1", parent = "u1", at = 2))
        val position = branchPosition(messages, "a1")!!
        assertEquals(0, position.index)
        assertEquals(1, position.count)
        assertFalse(position.hasSiblings)
    }

    @Test
    fun `a position for a missing message is null`() {
        assertNull(branchPosition(listOf(message("a", at = 1)), "nope"))
    }

    @Test
    fun `prefix path is the root to leaf chain`() {
        val messages = listOf(
            message("u1", role = "USER", at = 1),
            message("a1", parent = "u1", at = 2),
            message("u2", parent = "a1", role = "USER", at = 3),
        )
        assertEquals(listOf("u1", "a1", "u2"), prefixPath(messages, "u2")!!.map { it.id })
        assertNull(prefixPath(messages, "missing"))
    }

    @Test
    fun `only the newest user message is editable in place`() {
        val messages = listOf(
            message("u1", role = "USER", at = 1),
            message("a1", parent = "u1", at = 2),
            message("u2", parent = "a1", role = "USER", at = 3),
        )
        assertTrue(isLatestUserMessage(messages, "u2"))
        assertFalse(isLatestUserMessage(messages, "u1"))
        assertFalse(isLatestUserMessage(messages, "a1"))
    }

    @Test
    fun `children are the direct answers of a message`() {
        val messages = listOf(
            message("u1", role = "USER", at = 1),
            message("a1", parent = "u1", at = 2),
            message("a2", parent = "u1", at = 3),
            message("u2", parent = "a1", role = "USER", at = 4),
        )
        assertEquals(listOf("a1", "a2"), childIds(messages, "u1"))
        assertEquals(listOf("u2"), childIds(messages, "a1"))
    }

    @Test
    fun `re-parenting cannot create a cycle`() {
        val messages = listOf(
            message("a", at = 1),
            message("b", parent = "a", at = 2),
            message("c", parent = "b", at = 3),
        )
        assertTrue(wouldCycle(messages, "a", "c"))
        assertTrue(wouldCycle(messages, "a", "a"))
        assertFalse(wouldCycle(messages, "a", null))
        assertFalse(wouldCycle(messages, "c", "a"))
    }
}
