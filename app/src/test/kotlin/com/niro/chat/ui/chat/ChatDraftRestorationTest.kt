package com.niro.chat.ui.chat

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChatDraftRestorationTest {
    @Test
    fun `restored edit draft waits for the same editable user message`() {
        val draft = MessageEditDraft("user-2", "  revised draft\n")
        val restored = with(MessageEditDraft.Saver) {
            checkNotNull(restore(checkNotNull(SaverScope { true }.save(draft))))
        }
        val other = ChatTurn("user-1", ChatRole.USER, "earlier")
        val target = ChatTurn("user-2", ChatRole.USER, "original")

        assertNull(restored.target(emptyList(), null))
        assertNull(restored.target(listOf(other), "user-1"))
        assertNull(restored.target(listOf(target), "user-1"))
        assertNull(restored.target(listOf(target.copy(role = ChatRole.ASSISTANT)), "user-2"))
        assertEquals(target, restored.target(listOf(other, target), "user-2"))
        assertEquals("  revised draft\n", restored.text)
    }

    @Test
    fun `restored composer draft is only cleared by a new acknowledged token`() {
        val submitted = ComposerTextDraft(text = "submitted").acknowledge(9L)
        assertEquals("", submitted.text)
        val typedAfterSend = submitted.copy(text = "new draft")
        val restored = with(ComposerTextDraft.Saver) {
            checkNotNull(restore(checkNotNull(SaverScope { true }.save(typedAfterSend))))
        }

        assertEquals("new draft", restored.acknowledge(9L).text)
        assertEquals("new draft", restored.acknowledge(null).text)
        assertEquals("", restored.acknowledge(10L).text)
    }
}
