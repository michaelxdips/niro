package com.niro.chat.lan

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LanViewsTest {

    @Test
    fun loginAndChatIncludeAccessibilityAndInteractiveStates() {
        val loginHtml = LanViews.login(error = null)
        assertTrue(loginHtml.contains(":focus-visible"))
        assertTrue(loginHtml.contains("button:hover"))
        assertTrue(loginHtml.contains("button:active"))
        assertTrue(loginHtml.contains("min-height: 44px"))
        assertTrue(loginHtml.contains("--selected-fg: #0f1a15"))
        assertFalse(loginHtml.contains("text-transform: uppercase"))
    }

    @Test
    fun escapeAndChatHtmlRenderSafely() {
        val conv = LanConversation(id = "c<1>", title = "Test & \"Quote\"", updatedAtEpochMs = 1_700_000_000_000L)
        val transcript = LanTranscript(
            conversation = conv,
            messages = listOf(LanMessage(role = "assistant", text = "<script>alert(1)</script>", atEpochMs = 1_700_000_000_000L)),
        )
        val html = LanViews.chat(listOf(conv), transcript, notice = null)
        assertTrue(html.contains("Test &amp; &quot;Quote&quot;"))
        assertTrue(html.contains("&lt;script&gt;alert(1)&lt;/script&gt;"))
        assertFalse(html.contains("<script>"))
        assertTrue(html.contains("class=\"selected\""))
    }
}
