package com.niro.chat.ui.chat

import com.niro.chat.R
import com.niro.chat.data.branch.BranchRefusal
import com.niro.chat.viewmodel.branchRefusalMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ChatErrorLocalizationTest {
    @Test
    fun everyBranchRefusalHasATranslationResource() {
        BranchRefusal.entries.forEach { reason ->
            assertNotNull("No translation for $reason", knownChatErrorResource(branchRefusalMessage(reason)))
        }
    }

    @Test
    fun knownErrorsResolveAndUnknownProviderTextIsNotDiscarded() {
        assertEquals(R.string.niro_error_no_provider, knownChatErrorResource("no provider configured"))
        assertEquals(R.string.niro_error_no_model, knownChatErrorResource("no model selected"))
        assertEquals(R.string.niro_error_busy, knownChatErrorResource("still answering - stop it first"))
        assertEquals(R.string.niro_error_attachment_unreadable, knownChatErrorResource("attachment could not be read"))
        assertEquals(R.string.niro_error_attachment_unreadable, knownChatErrorResource("Attachment could not be read"))
        assertEquals(R.string.niro_error_document_tools_required, knownChatErrorResource("this model cannot read attached documents without tools"))
        assertEquals(R.string.niro_local_selection_unavailable, knownChatErrorResource("local models are disabled or unavailable"))
        assertNull(knownChatErrorResource("unknown provider error"))
    }
}
