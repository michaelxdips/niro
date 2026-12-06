package com.niro.tool.builtin

import com.niro.core.contracts.ToolResult
import com.niro.core.model.BranchId
import com.niro.core.model.ConversationId
import com.niro.core.model.Message
import com.niro.core.model.MessageId
import com.niro.core.model.MessageRole
import com.niro.core.presentation.ContextPolicy
import com.niro.core.presentation.DEFAULT_CONTEXT_WINDOW_TOKENS
import com.niro.core.presentation.projectContext
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextCompactTest {

    private fun history(count: Int, bigLast: Boolean = false): List<Message> {
        var parent: MessageId? = null
        return (0 until count).map { index ->
            val id = MessageId("m$index")
            val role = when (index % 4) {
                0 -> MessageRole.USER
                1 -> MessageRole.ASSISTANT
                2 -> MessageRole.TOOL
                else -> MessageRole.ASSISTANT
            }
            val content = when {
                bigLast && index == count - 1 -> "final answer " + "y".repeat(4_000)
                role == MessageRole.TOOL -> "old tool output $index " + "x".repeat(200)
                else -> "message $index"
            }
            Message(
                id = id,
                conversationId = ConversationId("c1"),
                parentMessageId = parent,
                branchId = BranchId("main"),
                role = role,
                content = content,
                createdAtEpochMs = index.toLong(),
            ).also { parent = id }
        }
    }

    @Test
    fun `the first three and the last twenty messages stay verbatim`() {
        val outcome = ContextCompactor().compact(null, history(40), ContextPolicy())
        val capsule = requireNotNull(outcome.capsule)

        assertEquals(3 + 1 + 20, outcome.messages.size)
        assertEquals(listOf("m0", "m1", "m2"), outcome.messages.take(3).map { it.id.value })
        assertEquals((20..39).map { "m$it" }, outcome.messages.takeLast(20).map { it.id.value })
        assertEquals(17, capsule.prunedMessageCount)
        assertEquals(17, capsule.coveredMessageIds.size)
    }

    @Test
    fun `old tool outputs are reduced in the capsule, not kept whole`() {
        val outcome = ContextCompactor().compact(null, history(40), ContextPolicy())
        val capsule = outcome.capsule!!

        assertEquals(4, capsule.prunedToolOutputs)
        assertTrue(capsule.text.contains("old tool output 6"))
        assertTrue("the 200 character payload must not survive", !capsule.text.contains("x".repeat(200)))
        assertTrue(capsule.text.contains("shorter message(s) omitted"))
    }

    @Test
    fun `token accounting equals what projectContext would send`() {
        val outcome = ContextCompactor().compact(null, history(40), ContextPolicy())

        val projected = projectContext(
            null,
            outcome.messages,
            ContextPolicy(contextWindowTokens = Int.MAX_VALUE),
        )

        assertEquals(outcome.estimatedTokensAfter, projected.estimatedTokens)
        assertEquals(0, projected.droppedMessageCount)
        assertTrue(outcome.estimatedTokensAfter < outcome.estimatedTokensBefore)
    }

    @Test
    fun `accounting includes the system prompt exactly once`() {
        val prompt = "You are Niro."

        val outcome = ContextCompactor().compact(prompt, history(40), ContextPolicy())
        val projected = projectContext(
            prompt,
            outcome.messages,
            ContextPolicy(contextWindowTokens = Int.MAX_VALUE),
        )

        assertEquals(outcome.estimatedTokensAfter, projected.estimatedTokens)
        assertEquals(prompt.length, projected.systemPrompt?.length)
    }

    @Test
    fun `a short history is left alone`() {
        val messages = history(10)

        val outcome = ContextCompactor().compact(null, messages, ContextPolicy())

        assertNull(outcome.capsule)
        assertEquals(messages.map { it.id }, outcome.messages.map { it.id })
    }

    @Test
    fun `auto compaction fires only when the projection is over its threshold`() {
        val compactor = ContextCompactor()
        val policy = ContextPolicy(contextWindowTokens = 1_000)
        val messages = history(40, bigLast = true)

        assertTrue(projectContext(null, messages, policy).shouldCompact)
        assertNotNull(compactor.autoCompact(null, messages, policy))
        assertNull(compactor.autoCompact(null, messages, ContextPolicy()))
    }

    @Test
    fun `a capsule that would not be smaller is skipped instead of growing the request`() {
        val messages = (0 until 30).map { index ->
            Message(
                id = MessageId("tiny$index"),
                conversationId = ConversationId("c1"),
                parentMessageId = if (index == 0) null else MessageId("tiny${index - 1}"),
                branchId = BranchId("main"),
                role = if (index % 2 == 0) MessageRole.USER else MessageRole.ASSISTANT,
                content = "turn $index",
                createdAtEpochMs = index.toLong(),
            )
        }

        val outcome = ContextCompactor().compact(null, messages, ContextPolicy())

        assertNull(outcome.capsule)
        assertEquals(messages.map { it.id }, outcome.messages.map { it.id })
        assertEquals(outcome.estimatedTokensBefore, outcome.estimatedTokensAfter)
        assertTrue(outcome.note.orEmpty().contains("would not reduce"))
    }

    @Test
    fun `the tool compacts an explicit history and reports the numbers`() = runBlocking {
        val rows = (0 until 30).joinToString(",") { index ->
            when {
                index % 3 == 2 -> """{"role":"tool","content":"tool output $index ${"z".repeat(500)}"}"""
                index % 3 == 0 -> """{"role":"user","content":"question $index"}"""
                else -> """{"role":"assistant","content":"answer $index"}"""
            }
        }

        val result = ContextCompactTool().execute("""{"messages":[$rows]}""")

        val content = (result as ToolResult.Success).content
        assertTrue(content.contains("compacted: pruned 7 message(s)"))
        assertTrue(content.contains("kept verbatim: 23"))
        assertTrue(content.contains("pruned tool outputs: 2"))
        assertTrue(content.contains("tokens:"))
        assertTrue(content.contains("capsule id:"))
    }

    @Test
    fun `the tool says nothing to compact for a short history`() = runBlocking {
        val result = ContextCompactTool().execute(
            """{"messages":[{"role":"user","content":"hi"},{"role":"assistant","content":"hello"}]}""",
        )

        assertTrue((result as ToolResult.Success).content.contains("nothing to compact"))
    }

    @Test
    fun `the tool refuses when neither a history nor a supplier exists`() = runBlocking {
        val result = ContextCompactTool().execute("{}")

        assertTrue((result as ToolResult.Failure).message.contains("needs a messages array"))
    }

    @Test
    fun `the tool uses the supplied conversation when no history is passed`() = runBlocking {
        val supplier = object : ContextSupplier {
            override suspend fun snapshot(): ContextSnapshot = ContextSnapshot(null, history(40))
        }

        val result = ContextCompactTool(supplier).execute("{}")

        val content = (result as ToolResult.Success).content
        assertTrue(content.contains("pruned 17 message(s)"))
        assertTrue(content.contains("of $DEFAULT_CONTEXT_WINDOW_TOKENS"))
    }
}
