package com.niro.chat.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure derivation tests for the card state the transcript renders. */
class ToolCardStateTest {

    private fun input(
        output: String = "done",
        isError: Boolean = false,
        endedAt: Long = 1_400L,
    ) = ToolCallInput(
        toolName = "file_read",
        argumentsJson = """{"path":"notes.txt"}""",
        output = output,
        isError = isError,
        startedAtEpochMs = 1_000L,
        endedAtEpochMs = endedAt,
    )

    @Test
    fun `a call without an end stamp is live running`() {
        assertEquals(ToolCardState.LIVE_RUNNING, input(endedAt = 0L).toCardState())
    }

    @Test
    fun `a finished successful call is done`() {
        assertEquals(ToolCardState.DONE, input().toCardState())
        assertFalse(ToolCardState.DONE.isFailure)
    }

    @Test
    fun `a policy denial is neutral and not a failure`() {
        val denied = input(output = "denied by policy", isError = true).toCardState()

        assertEquals(ToolCardState.DENIED, denied)
        assertFalse("a refusal is not an error", denied.isFailure)
        assertTrue(isPolicyDenial("denied by policy"))
    }

    @Test
    fun `a confirmation refusal is also neutral`() {
        val refused = input(output = "confirmation not granted for file_write", isError = true).toCardState()

        assertEquals(ToolCardState.DENIED, refused)
        assertFalse(refused.isFailure)
    }

    @Test
    fun `a real tool error is failed`() {
        val failed = input(output = "no such file: notes.txt", isError = true).toCardState()

        assertEquals(ToolCardState.FAILED, failed)
        assertTrue(failed.isFailure)
    }

    @Test
    fun `text that merely mentions denial is not treated as a denial`() {
        assertFalse(isPolicyDenial("the request was not denied by policy, it timed out"))
        assertEquals(
            ToolCardState.FAILED,
            input(output = "the request was not denied by policy, it timed out", isError = true).toCardState(),
        )
    }

    @Test
    fun `a successful tool that happens to print the denial phrase is still done`() {
        assertEquals(ToolCardState.DONE, input(output = "denied by policy", isError = false).toCardState())
    }
}
