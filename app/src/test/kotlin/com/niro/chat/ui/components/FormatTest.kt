package com.niro.chat.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

/** Display formatting: relative time, model chip label, token/usage badges, durations. */
class FormatTest {

    private val minute = 60_000L
    private val hour = 60 * minute
    private val day = 24 * hour

    @Test
    fun `relative time buckets`() {
        val now = 1_700_000_000_000L
        assertEquals("now", formatRelativeTime(now, now))
        assertEquals("now", formatRelativeTime(now - 59_000, now))
        assertEquals("1m ago", formatRelativeTime(now - minute, now))
        assertEquals("59m ago", formatRelativeTime(now - 59 * minute, now))
        assertEquals("1h ago", formatRelativeTime(now - hour, now))
        assertEquals("23h ago", formatRelativeTime(now - 23 * hour, now))
        assertEquals("1d ago", formatRelativeTime(now - day, now))
        assertEquals("6d ago", formatRelativeTime(now - 6 * day, now))
    }

    @Test
    fun `relative time falls back to a date beyond a week`() {
        val now = 1_700_000_000_000L
        val value = formatRelativeTime(now - 30 * day, now)
        assertEquals(false, value.endsWith("ago"))
        assertEquals(true, value.any { it.isDigit() })
    }

    @Test
    fun `future timestamps read as now rather than negative ages`() {
        val now = 1_700_000_000_000L
        assertEquals("now", formatRelativeTime(now + day, now))
    }

    @Test
    fun `model chip label never blank and never invents a model`() {
        assertEquals("No model selected", modelChipLabel(null, null))
        assertEquals("No model selected", modelChipLabel("", ""))
        assertEquals("openai · no model", modelChipLabel("openai", null))
        assertEquals("gpt-4o-mini", modelChipLabel("openai", "gpt-4o-mini"))
        assertEquals("GPT-4o mini", modelChipLabel("openai", "gpt-4o-mini", "GPT-4o mini"))
        assertEquals("gpt-4o-mini", modelChipLabel("openai", "gpt-4o-mini", "   "))
    }

    @Test
    fun `token counts stay short`() {
        assertEquals("0", formatTokenCount(0))
        assertEquals("950", formatTokenCount(950))
        assertEquals("1.2k", formatTokenCount(1_200))
        assertEquals("128k", formatTokenCount(128_000))
        assertEquals("1.2M", formatTokenCount(1_200_000))
    }

    @Test
    fun `usage label requires a real window`() {
        assertEquals(",", usageLabel(1_000, 0))
        assertEquals("1.2k / 128k", usageLabel(1_200, 128_000))
    }

    @Test
    fun `durations are human readable`() {
        assertEquals("840ms", formatDuration(840))
        assertEquals("4.2s", formatDuration(4_200))
        assertEquals("1m 05s", formatDuration(65_000))
    }

    @Test
    fun `clock time is zero padded`() {
        val formatted = formatClockTime(0)
        assertEquals(5, formatted.length)
        assertEquals(':', formatted[2])
    }
}
