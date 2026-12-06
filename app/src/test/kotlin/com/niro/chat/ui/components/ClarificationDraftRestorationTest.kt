package com.niro.chat.ui.components

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Test

class ClarificationDraftRestorationTest {
    @Test
    fun `same clarification restores each question's selection and untrimmed text`() {
        val draft = ClarificationDraft(
            requestId = "clarify-1",
            selected = mapOf("tone" to listOf("neutral"), "topics" to listOf("history", "music")),
            texts = mapOf("topics" to "  local notes\n", "context" to "some context"),
        )
        val restored = with(ClarificationDraft.Saver) {
            checkNotNull(restore(checkNotNull(SaverScope { true }.save(draft))))
        }.forRequest("clarify-1")

        assertEquals(listOf("neutral"), restored.selected["tone"])
        assertEquals(listOf("history", "music"), restored.selected["topics"])
        assertEquals("  local notes\n", restored.texts["topics"])
        assertEquals("some context", restored.texts["context"])
    }

    @Test
    fun `another request never inherits answers for reused question IDs`() {
        val draft = ClarificationDraft("old", mapOf("q" to listOf("option")), mapOf("q" to "private draft"))
        val restored = with(ClarificationDraft.Saver) {
            checkNotNull(restore(checkNotNull(SaverScope { true }.save(draft))))
        }

        assertEquals(ClarificationDraft("new"), restored.forRequest("new"))
    }
}
