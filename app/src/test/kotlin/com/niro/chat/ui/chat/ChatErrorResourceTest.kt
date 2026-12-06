package com.niro.chat.ui.chat

import com.niro.chat.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChatErrorResourceTest {
    @Test
    fun mapsKnownRefusalsAndLeavesProviderErrorsUntouched() {
        assertEquals(R.string.niro_error_no_provider, chatErrorResource("no provider configured"))
        assertEquals(R.string.niro_error_no_model, chatErrorResource("no model selected"))
        assertEquals(R.string.niro_error_busy, chatErrorResource("still answering - stop it first"))
        assertEquals(R.string.niro_error_message_missing, chatErrorResource("that message is no longer in this conversation"))
        assertEquals(R.string.niro_error_edit_latest, chatErrorResource("only your newest message can be edited - rewind to it first to change an older one"))
        assertNull(chatErrorResource("provider returned a custom error"))
        assertNull(chatErrorResource(null))
    }

    @Test
    fun extractsOnlyProviderUnavailableMessages() {
        assertEquals("provider-1", unavailableProviderId("provider provider-1 cannot send requests yet"))
        assertNull(unavailableProviderId("provider  cannot send requests yet"))
        assertNull(unavailableProviderId("provider cannot send requests yet"))
        assertNull(unavailableProviderId("custom provider error"))
        assertNull(unavailableProviderId(null))
    }
}
