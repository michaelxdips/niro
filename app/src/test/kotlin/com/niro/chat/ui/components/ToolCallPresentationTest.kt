package com.niro.chat.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM tests for the pure tool-call projection (no Android, no Room, no Compose). */
class ToolCallPresentationTest {

    private fun input(
        arguments: String = """{"path":"notes.txt"}""",
        output: String = "done",
        isError: Boolean = false,
        startedAt: Long = 1_000L,
        endedAt: Long = 1_400L,
    ) = ToolCallInput(
        toolName = "read_file",
        argumentsJson = arguments,
        output = output,
        isError = isError,
        startedAtEpochMs = startedAt,
        endedAtEpochMs = endedAt,
    )

    // --- argument summary ---------------------------------------------------------------------

    @Test
    fun `valid object arguments become a one-line key value summary`() {
        assertEquals(
            "path=notes.txt, limit=5",
            summarizeToolArguments("""{"path":"notes.txt","limit":5}"""),
        )
    }

    @Test
    fun `compact json whitespace collapses and escaping is not shown`() {
        assertEquals(
            """path=notes with spaces""",
            summarizeToolArguments("{\n  \"path\": \"notes with spaces\"\n}"),
        )
    }

    @Test
    fun `summary is truncated to eighty characters with an ellipsis`() {
        val summary = summarizeToolArguments("""{"path":"${"x".repeat(200)}"}""")
        assertEquals(80, summary.length)
        assertTrue(summary.startsWith("path=xxx"))
        assertTrue(summary.endsWith("…"))
    }

    @Test
    fun `invalid json falls back to the collapsed raw text`() {
        assertEquals(
            "not json { broken",
            summarizeToolArguments("  not json\n{ broken  "),
        )
    }

    @Test
    fun `invalid json fallback is still bounded to one line and eighty characters`() {
        val summary = summarizeToolArguments("x".repeat(500) + "\n" + "y".repeat(500))
        assertEquals(80, summary.length)
        assertTrue(summary.endsWith("…"))
        assertTrue(!summary.contains('\n'))
    }

    @Test
    fun `blank arguments fall back to a readable label instead of an empty line`() {
        assertEquals("No arguments", summarizeToolArguments(""))
        assertEquals("No arguments", summarizeToolArguments("   \n "))
        assertEquals("No arguments", summarizeToolArguments("{}"))
    }

    @Test
    fun `non-object json values stay readable as a single line`() {
        assertEquals("[\"a\",\"b\"]", summarizeToolArguments("""["a","b"]"""))
    }

    // --- duration -----------------------------------------------------------------------------

    @Test
    fun `durations under one second keep one decimal`() {
        assertEquals("0.4 s", formatToolCallDuration(400))
        assertEquals("0.0 s", formatToolCallDuration(0))
        assertEquals("0.9 s", formatToolCallDuration(999))
        assertEquals("0.0 s", formatToolCallDuration(-5))
    }

    @Test
    fun `durations from one second to a minute use whole seconds`() {
        assertEquals("1 s", formatToolCallDuration(1_000))
        assertEquals("12 s", formatToolCallDuration(12_000))
        assertEquals("12 s", formatToolCallDuration(12_999))
        assertEquals("59 s", formatToolCallDuration(59_999))
    }

    @Test
    fun `durations of a minute and above use padded minutes and seconds`() {
        assertEquals("1 m 00 s", formatToolCallDuration(60_000))
        assertEquals("1 m 05 s", formatToolCallDuration(65_000))
        assertEquals("59 m 59 s", formatToolCallDuration(3_599_000))
    }

    // --- status and projection ----------------------------------------------------------------

    @Test
    fun `an open call is running and has no duration`() {
        val model = input(endedAt = 0L).toDisplayModel()
        assertEquals(ToolCallStatus.RUNNING, model.status)
        assertNull(model.durationLabel)
    }

    @Test
    fun `a closed error call is failed`() {
        val model = input(isError = true, output = "boom").toDisplayModel()
        assertEquals(ToolCallStatus.FAILED, model.status)
        assertEquals("0.4 s", model.durationLabel)
    }

    @Test
    fun `a closed successful call is done`() {
        val model = input(isError = false).toDisplayModel()
        assertEquals(ToolCallStatus.DONE, model.status)
        assertEquals("0.4 s", model.durationLabel)
    }

    @Test
    fun `display model keeps the full payloads for the expanded body`() {
        val arguments = """{"path":"${"y".repeat(300)}"}"""
        val output = "line 1\n" + "z".repeat(1_000)
        val model = input(arguments = arguments, output = output).toDisplayModel()
        assertEquals("read_file", model.toolName)
        assertEquals(arguments, model.argumentsJson)
        assertEquals(output, model.output)
        assertEquals(80, model.argumentSummary.length)
    }
}
