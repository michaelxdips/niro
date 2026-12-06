package com.niro.chat.ui.components

import org.junit.Assert.*
import org.junit.Test

/** Catches exposing unsafe schemes or credential-bearing URLs as tappable answer links. */
class MarkdownLinkPolicyTest {
    @Test fun absoluteWebUrlsAreActionable() {
        listOf("https://example.com/docs?q=compose#insets", "http://localhost:8080/help", "HTTPS://EXAMPLE.COM").forEach {
            assertTrue(it, isSafeWebLink(it))
        }
    }

    @Test fun unsafeOrMalformedUrlsRemainPlainText() {
        listOf("javascript:alert(1)", "file:///etc/passwd", "intent://open", "ftp://example.com", "//example.com", "/help", "https://", "https://user:pass@example.com", "https://example.com/a b", "https://example.com/\nfoo", "").forEach {
            assertFalse(it, isSafeWebLink(it))
        }
    }
}
