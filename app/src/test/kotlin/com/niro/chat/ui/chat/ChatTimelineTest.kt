package com.niro.chat.ui.chat

import com.niro.core.model.RunState
import com.niro.core.presentation.StreamingOverlay
import com.niro.data.database.MessageEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The merge of durable rows + streaming overlay is the one piece of chat presentation logic that can
 * silently duplicate or hide content, so it is pinned here.
 */
class ChatTimelineTest {

    private fun message(
        id: String,
        role: String,
        content: String = "",
        reasoning: String? = null,
        finalized: Boolean = true,
        createdAt: Long = 1_000L,
    ) = MessageEntity(
        id = id,
        conversationId = "c1",
        parentMessageId = null,
        branchId = "b1",
        role = role,
        content = content,
        reasoning = reasoning,
        finalizedAtEpochMs = if (finalized) createdAt + 5 else null,
        createdAtEpochMs = createdAt,
        runId = null,
    )

    @Test
    fun `overlay replaces the durable row it belongs to instead of appending a second turn`() {
        val messages = listOf(
            message("u1", "USER", "hi"),
            message("a1", "ASSISTANT", "", finalized = false),
        )
        val overlay = StreamingOverlay(
            runId = "r1",
            messageId = "a1",
            text = "partial answer",
            thinking = "considering",
            state = RunState.STREAMING,
        )
        val timeline = buildChatTimeline(messages, overlay)
        assertEquals(2, timeline.size)
        val answer = timeline[1]
        assertEquals("a1", answer.id)
        assertEquals("partial answer", answer.text)
        assertEquals("considering", answer.reasoning)
        assertTrue(answer.streaming)
        assertFalse(answer.canDelete)
        assertFalse(answer.canRegenerate)
    }

    @Test
    fun `overlay without a matching durable row is appended once`() {
        val messages = listOf(message("u1", "USER", "hi"))
        val overlay = StreamingOverlay("r1", "a9", "live", null, RunState.STREAMING)
        val timeline = buildChatTimeline(messages, overlay)
        assertEquals(2, timeline.size)
        assertEquals("a9", timeline.last().id)
        assertTrue(timeline.last().streaming)
    }

    @Test
    fun `finished assistant turns can be regenerated and deleted`() {
        val timeline = buildChatTimeline(
            listOf(message("u1", "USER", "hi"), message("a1", "ASSISTANT", "done")),
            overlay = null,
        )
        assertTrue(timeline[1].canRegenerate)
        assertTrue(timeline[1].canDelete)
        assertFalse(timeline[1].streaming)
    }

    @Test
    fun `finalized assistant turn with no content is flagged as empty`() {
        val timeline = buildChatTimeline(
            listOf(message("u1", "USER", "hi"), message("a1", "ASSISTANT", "   ")),
            overlay = null,
        )
        assertTrue(timeline[1].isEmptyAnswer)
    }

    @Test
    fun `unfinalized empty row is not flagged while nothing is streaming`() {
        val timeline = buildChatTimeline(
            listOf(message("u1", "USER", "hi"), message("a1", "ASSISTANT", "", finalized = false)),
            overlay = null,
        )
        assertFalse(timeline[1].isEmptyAnswer)
    }

    @Test
    fun `system messages are never rendered`() {
        val timeline = buildChatTimeline(
            listOf(message("s1", "SYSTEM", "secret"), message("u1", "USER", "hi")),
            overlay = null,
        )
        assertEquals(1, timeline.size)
        assertEquals(ChatRole.USER, timeline[0].role)
    }

    @Test
    fun `unknown roles degrade to assistant content rather than disappearing`() {
        val timeline = buildChatTimeline(listOf(message("x1", "weird", "text")), overlay = null)
        assertEquals(1, timeline.size)
        assertEquals(ChatRole.ASSISTANT, timeline[0].role)
    }

    @Test
    fun `author runs drive grouping gaps`() {
        val timeline = buildChatTimeline(
            listOf(
                message("u1", "USER", "one", createdAt = 1_000),
                message("a1", "ASSISTANT", "two", createdAt = 2_000),
                message("a2", "ASSISTANT", "three", createdAt = 3_000),
                message("u2", "USER", "four", createdAt = 4_000),
            ),
            overlay = null,
        )
        assertEquals(listOf(true, true, false, true), timeline.map { it.startsAuthorRun })
    }

    @Test
    fun `zero timestamps are treated as unknown rather than 1970`() {
        val entity = message("u1", "USER", "hi").copy(createdAtEpochMs = 0)
        val timeline = buildChatTimeline(listOf(entity), overlay = null)
        assertEquals(null, timeline[0].timestampEpochMs)
    }

    @Test
    fun `blank reasoning is dropped`() {
        val timeline = buildChatTimeline(listOf(message("a1", "ASSISTANT", "x", reasoning = "  ")), overlay = null)
        assertEquals(null, timeline[0].reasoning)
    }

    // --- duplicate-response regression (one turn, one active answer) ---

    @Test
    fun `regeneration siblings collapse to the newest answer`() {
        val timeline = buildChatTimeline(
            listOf(
                message("u1", "USER", "hello").copy(parentMessageId = null),
                message("a1", "ASSISTANT", "first answer").copy(parentMessageId = "u1", createdAtEpochMs = 1_100),
                message("a2", "ASSISTANT", "second answer").copy(parentMessageId = "u1", createdAtEpochMs = 1_200),
            ),
            overlay = null,
        )
        assertEquals(2, timeline.size)
        assertEquals("a2", timeline[1].id)
        assertEquals("second answer", timeline[1].text)
        assertEquals(1, timeline[1].olderVersionCount)
    }

    @Test
    fun `three generations report two earlier answers without extra bubbles`() {
        val timeline = buildChatTimeline(
            listOf(
                message("u1", "USER", "hello"),
                message("a1", "ASSISTANT", "v1").copy(parentMessageId = "u1", createdAtEpochMs = 1_100),
                message("a2", "ASSISTANT", "v2").copy(parentMessageId = "u1", createdAtEpochMs = 1_200),
                message("a3", "ASSISTANT", "v3").copy(parentMessageId = "u1", createdAtEpochMs = 1_300),
            ),
            overlay = null,
        )
        assertEquals(2, timeline.size)
        assertEquals("v3", timeline[1].text)
        assertEquals(2, timeline[1].olderVersionCount)
    }

    @Test
    fun `identical answers to different turns both stay visible`() {
        val timeline = buildChatTimeline(
            listOf(
                message("u1", "USER", "one"),
                message("a1", "ASSISTANT", "same text").copy(parentMessageId = "u1", createdAtEpochMs = 1_100),
                message("u2", "USER", "two"),
                message("a2", "ASSISTANT", "same text").copy(parentMessageId = "u2", createdAtEpochMs = 2_100),
            ),
            overlay = null,
        )
        assertEquals(4, timeline.size)
        assertEquals(0, timeline[1].olderVersionCount)
        assertEquals(0, timeline[3].olderVersionCount)
    }

    // --- answer-version selection (regenerated turns are readable, never stacked) ---

    private fun versionedMessages() = listOf(
        message("u1", "USER", "hello"),
        message("a1", "ASSISTANT", "first answer").copy(parentMessageId = "u1", createdAtEpochMs = 1_100),
        message("a2", "ASSISTANT", "second answer").copy(parentMessageId = "u1", createdAtEpochMs = 1_200),
        message("a3", "ASSISTANT", "third answer").copy(parentMessageId = "u1", createdAtEpochMs = 1_300),
    )

    @Test
    fun `newest version is active when no selection exists`() {
        val timeline = buildChatTimeline(versionedMessages(), overlay = null)
        assertEquals(2, timeline.size)
        assertEquals("a3", timeline[1].id)
        assertEquals(2, timeline[1].activeVersionIndex)
        assertEquals(listOf("a1", "a2", "a3"), timeline[1].versionIds)
        assertTrue(timeline[1].hasVersionNavigation)
    }

    @Test
    fun `selection picks the requested version and keeps siblings accessible`() {
        val timeline = buildChatTimeline(versionedMessages(), overlay = null, versionSelection = mapOf("u1" to "a1"))
        assertEquals(2, timeline.size)
        val answer = timeline[1]
        assertEquals("a1", answer.id)
        assertEquals("first answer", answer.text)
        assertEquals(0, answer.activeVersionIndex)
        assertEquals(3, answer.versionCount)
        // All three versions remain readable through the navigator.
        assertEquals(listOf("first answer", "second answer", "third answer"), answer.answerVersions.map { it.text })
        assertTrue(answer.answerVersions.any { it.id == "a2" })
    }

    @Test
    fun `a selection naming a foreign or unknown id falls back to the newest version`() {
        val timeline = buildChatTimeline(
            versionedMessages(),
            overlay = null,
            versionSelection = mapOf("u1" to "not-a-sibling", "other" to "a2"),
        )
        assertEquals("a3", timeline[1].id)
    }

    @Test
    fun `selecting an older version never adds a second bubble for the turn`() {
        val timeline = buildChatTimeline(versionedMessages(), overlay = null, versionSelection = mapOf("u1" to "a2"))
        assertEquals(2, timeline.size)
        assertEquals(1, timeline.count { it.role == ChatRole.ASSISTANT })
        assertEquals("a2", timeline[1].id)
    }

    @Test
    fun `a live overlay wins its own version group even when an older version is selected`() {
        val messages = versionedMessages().map { row ->
            if (row.id == "a3") row.copy(finalizedAtEpochMs = null) else row
        }
        val overlay = StreamingOverlay("r1", "a3", "streaming third", null, RunState.STREAMING)
        val timeline = buildChatTimeline(messages, overlay, versionSelection = mapOf("u1" to "a1"))
        val answers = timeline.filter { it.role == ChatRole.ASSISTANT }
        assertEquals(1, answers.size)
        assertEquals("a3", answers[0].id)
        assertEquals("streaming third", answers[0].text)
        assertTrue(answers[0].streaming)
    }

    @Test
    fun `runs end flags follow author changes`() {
        val timeline = buildChatTimeline(
            listOf(
                message("u1", "USER", "one", createdAt = 1_000),
                message("u2", "USER", "two", createdAt = 1_100),
                message("a1", "ASSISTANT", "answer", createdAt = 2_000),
            ),
            overlay = null,
        )
        assertEquals(listOf(false, true, true), timeline.map { it.endsAuthorRun })
        assertEquals(listOf(true, false, true), timeline.map { it.startsAuthorRun })
    }
}
