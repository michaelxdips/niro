package com.niro.core.contracts

import kotlinx.coroutines.async
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClarificationChannelTest {

    private fun singleQuestion() = PendingClarification(
        id = "round-1",
        toolCallId = "call-1",
        questions = listOf(
            ClarificationQuestion(
                id = "format",
                question = "Which format?",
                options = listOf(
                    ClarificationOption("pdf", "PDF summary"),
                    ClarificationOption("md", "Markdown"),
                ),
            ),
        ),
        createdAtEpochMs = 1_000L,
    )

    @Test
    fun `the request stays visible until a human answers`() = runBlocking {
        val channel = ClarificationChannel()
        val call = async { channel.awaitClarification(singleQuestion()) }

        val pending = withTimeout(2_000) { channel.pending.filterNotNull().first() }
        assertEquals("round-1", pending.id)
        assertEquals(1, pending.questions.size)
        assertFalse(call.isCompleted)

        assertTrue(channel.submit(ClarificationAnswer(mapOf("format" to listOf("pdf")))))
        val outcome = call.await()

        assertTrue(outcome is ClarificationOutcome.Answered)
        assertEquals(
            listOf("pdf"),
            (outcome as ClarificationOutcome.Answered).answer.selectedFor("format"),
        )
        assertNull(channel.pending.value)
    }

    @Test
    fun `a single choice question refuses two options`() = runBlocking {
        val channel = ClarificationChannel()
        val call = async { channel.awaitClarification(singleQuestion()) }
        withTimeout(2_000) { channel.pending.filterNotNull().first() }

        val accepted = channel.submit(ClarificationAnswer(mapOf("format" to listOf("pdf", "md"))))

        assertFalse(accepted)
        assertFalse(call.isCompleted)
        channel.cancel()
        assertTrue(call.await() is ClarificationOutcome.Cancelled)
    }

    @Test
    fun `an unknown option id is refused`() = runBlocking<Unit> {
        val channel = ClarificationChannel()
        val call = async { channel.awaitClarification(singleQuestion()) }
        withTimeout(2_000) { channel.pending.filterNotNull().first() }

        assertFalse(channel.submit(ClarificationAnswer(mapOf("format" to listOf("docx")))))
        assertFalse(call.isCompleted)
        channel.cancel()
        call.await()
    }

    @Test
    fun `a multi choice question accepts several options`() = runBlocking {
        val question = ClarificationQuestion(
            id = "parts",
            question = "Which parts?",
            options = listOf(
                ClarificationOption("intro", "Intro"),
                ClarificationOption("data", "Data"),
                ClarificationOption("notes", "Notes"),
            ),
            selection = ClarificationSelection.MULTI,
        )
        val channel = ClarificationChannel()
        val call = async {
            channel.awaitClarification(singleQuestion().copy(questions = listOf(question)))
        }
        withTimeout(2_000) { channel.pending.filterNotNull().first() }

        assertTrue(channel.submit(ClarificationAnswer(mapOf("parts" to listOf("intro", "notes")))))

        val answer = (call.await() as ClarificationOutcome.Answered).answer
        assertEquals(listOf("intro", "notes"), answer.selectedFor("parts"))
    }

    @Test
    fun `free text satisfies a question that allows it`() = runBlocking {
        val question = ClarificationQuestion(
            id = "anything",
            question = "What should the title be?",
            options = emptyList(),
            allowText = true,
        )
        val channel = ClarificationChannel()
        val call = async {
            channel.awaitClarification(singleQuestion().copy(questions = listOf(question)))
        }
        withTimeout(2_000) { channel.pending.filterNotNull().first() }

        assertTrue(channel.submit(ClarificationAnswer(text = mapOf("anything" to "Quarterly report"))))

        assertEquals("Quarterly report", (call.await() as ClarificationOutcome.Answered).answer.textFor("anything"))
    }

    @Test
    fun `an unanswered question is refused rather than defaulted`() = runBlocking {
        val channel = ClarificationChannel()
        val call = async { channel.awaitClarification(singleQuestion()) }
        withTimeout(2_000) { channel.pending.filterNotNull().first() }

        assertFalse(channel.submit(ClarificationAnswer()))
        assertFalse(call.isCompleted)
        channel.cancel()
        assertTrue(call.await() is ClarificationOutcome.Cancelled)
    }

    @Test
    fun `cancel resolves as cancelled, never as an answer`() = runBlocking {
        val channel = ClarificationChannel()
        val call = async { channel.awaitClarification(singleQuestion()) }
        withTimeout(2_000) { channel.pending.filterNotNull().first() }

        assertTrue(channel.cancel())
        assertTrue(call.await() is ClarificationOutcome.Cancelled)
    }

    @Test
    fun `submitting with no pending round is refused`() {
        assertFalse(ClarificationChannel().submit(ClarificationAnswer()))
    }
}
