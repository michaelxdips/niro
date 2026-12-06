package com.niro.tool.builtin

import com.niro.core.contracts.ClarificationAnswer
import com.niro.core.contracts.ClarificationChannel
import com.niro.core.contracts.ToolResult
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClarifyToolTest {

    private fun twoQuestions() = """
        {"tool_call_id":"call-7","questions":[
          {"id":"format","question":"Which format?","selection":"single","options":[
            {"id":"pdf","label":"PDF summary"},{"id":"md","label":"Markdown"}]},
          {"id":"parts","question":"Which parts?","selection":"multi","options":[
            {"id":"intro","label":"Intro"},{"id":"data","label":"Data"},{"id":"notes","label":"Notes"}]}]}
    """.trimIndent()

    @Test
    fun `clarify refuses when no channel is wired`() = runBlocking {
        val result = ClarifyTool(null).execute(twoQuestions())

        assertTrue((result as ToolResult.Failure).message.contains("no clarification channel"))
    }

    @Test
    fun `clarify refuses zero questions`() = runBlocking {
        val result = ClarifyTool(ClarificationChannel()).execute("""{"questions":[]}""")

        assertTrue((result as ToolResult.Failure).message.contains("1 to 5"))
    }

    @Test
    fun `clarify refuses six questions`() = runBlocking {
        val questions = (1..6).joinToString(",") {
            """{"id":"q$it","question":"Q$it?","options":[{"id":"a","label":"A"}]}"""
        }
        val result = ClarifyTool(ClarificationChannel()).execute("""{"questions":[$questions]}""")

        assertTrue((result as ToolResult.Failure).message.contains("1 to 5"))
    }

    @Test
    fun `clarify refuses duplicate question ids`() = runBlocking {
        val result = ClarifyTool(ClarificationChannel()).execute(
            """{"questions":[
              {"id":"q","question":"One?","options":[{"id":"a","label":"A"}]},
              {"id":"q","question":"Two?","options":[{"id":"a","label":"A"}]}]}""",
        )

        assertTrue((result as ToolResult.Failure).message.contains("valid question"))
    }

    @Test
    fun `an invalid answer does not resume the tool`() = runBlocking {
        val channel = ClarificationChannel()
        val tool = ClarifyTool(channel)
        val call = async { tool.execute(twoQuestions()) }
        withTimeout(2_000) { channel.pending.filterNotNull().first() }

        val tooMany = channel.submit(
            ClarificationAnswer(
                selected = mapOf("format" to listOf("pdf", "md"), "parts" to listOf("intro")),
            ),
        )

        assertFalse("single choice must reject two options", tooMany)
        delay(50)
        assertFalse("an invalid answer must not resume the tool", call.isCompleted)
        assertTrue(channel.cancel())
        assertTrue((call.await() as ToolResult.Failure).message.contains("cancelled"))
    }

    @Test
    fun `a valid answer resumes the tool with the labels the user saw`() = runBlocking {
        val channel = ClarificationChannel()
        val tool = ClarifyTool(channel)
        val call = async { tool.execute(twoQuestions()) }
        withTimeout(2_000) { channel.pending.filterNotNull().first() }

        val accepted = channel.submit(
            ClarificationAnswer(
                selected = mapOf("format" to listOf("pdf"), "parts" to listOf("intro", "notes")),
                text = mapOf("parts" to "plus a short appendix"),
            ),
        )

        assertTrue(accepted)
        val result = call.await() as ToolResult.Success
        assertTrue(result.content.contains("PDF summary"))
        assertTrue(result.content.contains("Intro, Notes (plus a short appendix)"))
        assertFalse("the multi question must not be forced to one label", result.content.contains("Markdown"))
    }

    @Test
    fun `clarify never answers itself and never times out into a guess`() = runBlocking {
        val channel = ClarificationChannel()
        val call = async { ClarifyTool(channel).execute(twoQuestions()) }
        val pending = withTimeout(2_000) { channel.pending.filterNotNull().first() }

        delay(200)

        assertFalse("no auto answer", call.isCompleted)
        assertTrue(pending.questions.size == 2)
        assertTrue(channel.cancel())
        assertTrue(call.await() is ToolResult.Failure)
    }

    @Test
    fun `submitting with nothing pending is refused`() {
        val channel = ClarificationChannel()

        assertFalse(channel.submit(ClarificationAnswer()))
    }
}
