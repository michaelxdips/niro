package com.niro.chat.ui.settings

import com.niro.chat.data.network.ProxySpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderNetworkDraftsTest {
    @Test
    fun `drafts stay isolated per provider and fall back to saved proxy`() {
        val drafts = ProviderNetworkDrafts()
        val providers = listOf("openai", "anthropic")
        val savedOpenAi = ProxySpec("socks5", "127.0.0.1", 1080)

        assertEquals("openai", drafts.selected(providers))
        assertEquals("127.0.0.1", drafts.draft("openai", savedOpenAi).host)
        assertEquals("", drafts.draft("anthropic", null).host)

        drafts.update("openai", savedOpenAi) {
            it.copy(host = "proxy.local", headerName = "X-Custom", headerValue = "super-secret")
        }
        drafts.select(providers, "anthropic")

        assertEquals("anthropic", drafts.selected(providers))
        assertEquals("", drafts.draft("anthropic", null).host)
        assertEquals("proxy.local", drafts.draft("openai", savedOpenAi).host)
        assertEquals("X-Custom", drafts.draft("openai", savedOpenAi).headerName)
        assertFalse(drafts.draft("openai", savedOpenAi).toString().contains("super-secret"))
    }

    @Test
    fun `retain evicts removed providers and withSelected drops stale callbacks`() {
        val drafts = ProviderNetworkDrafts()
        val initial = listOf("openai", "anthropic")
        drafts.select(initial, "anthropic")
        drafts.update("anthropic", null) { it.copy(host = "a.internal") }
        drafts.update("openai", null) { it.copy(host = "o.internal") }

        var firedForAnthropic = false
        drafts.withSelected(initial, "openai") { firedForAnthropic = true }
        assertFalse(firedForAnthropic)

        drafts.withSelected(initial, "anthropic") { firedForAnthropic = true }
        assertTrue(firedForAnthropic)

        val reduced = listOf("openai")
        drafts.retain(reduced)
        assertEquals("openai", drafts.selected(reduced))
        assertEquals("", drafts.draft("anthropic", null).host)
        assertEquals("o.internal", drafts.draft("openai", null).host)

        drafts.retain(emptyList())
        assertNull(drafts.selected(emptyList()))
    }
}
