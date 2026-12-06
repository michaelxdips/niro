package com.niro.chat.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Settings input validation: invalid values must block Save instead of being silently sent. */
class SettingsValidationTest {

    @Test
    fun `absolute http and https urls are accepted`() {
        assertTrue(isValidBaseUrl("https://api.example.com/v1"))
        assertTrue(isValidBaseUrl("http://localhost:8080/v1"))
        assertTrue(isValidBaseUrl("  https://example.com  "))
    }

    @Test
    fun `relative and schemeless urls are rejected`() {
        assertFalse(isValidBaseUrl(""))
        assertFalse(isValidBaseUrl("example.com/v1"))
        assertFalse(isValidBaseUrl("ftp://example.com"))
        assertFalse(isValidBaseUrl("https://"))
        assertFalse(isValidBaseUrl("https:///v1"))
    }

    @Test
    fun `temperature accepts blank and the provider range`() {
        assertEquals(0.0, parseTemperature("")!!, 0.0001)
        assertEquals(0.0, parseTemperature("0")!!, 0.0001)
        assertEquals(1.5, parseTemperature("1.5")!!, 0.0001)
        assertEquals(2.0, parseTemperature("2")!!, 0.0001)
    }

    @Test
    fun `temperature rejects out of range and non numeric input`() {
        assertNull(parseTemperature("-0.1"))
        assertNull(parseTemperature("2.1"))
        assertNull(parseTemperature("warm"))
    }

    @Test
    fun `max tokens accepts blank and positive integers`() {
        assertEquals(0, parseMaxTokens(""))
        assertEquals(1, parseMaxTokens("1"))
        assertEquals(4096, parseMaxTokens("4096"))
    }

    @Test
    fun `max tokens rejects zero negative and non numeric input`() {
        assertNull(parseMaxTokens("0"))
        assertNull(parseMaxTokens("-5"))
        assertNull(parseMaxTokens("lots"))
    }
}
