package com.niro.chat.agent

import com.niro.chat.data.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The freeze contract: the prompt is composed once, from a snapshot, and a later edit cannot change
 * what the model was already told.
 */
class PromptComposerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun store() = AgentNotesStore(File(tmp.root, "agent"))

    private val settings = AppSettings(systemPrompt = "Be brief.")

    @Test
    fun `every section the composer is given reaches the prompt`() {
        val prompt = PromptComposer.compose(
            settings = settings,
            memory = listOf(AgentNote("the user prefers PDF summaries")),
            user = listOf(AgentNote("writes in Indonesian", pinned = true)),
            skills = listOf(SkillSummary("pdf-tools", "Create and inspect PDFs")),
        )

        assertTrue(prompt.contains("Be brief."))
        assertTrue(prompt.contains("the user prefers PDF summaries"))
        assertTrue(prompt.contains("writes in Indonesian"))
        assertTrue(prompt.contains("pdf-tools: Create and inspect PDFs"))
        assertTrue("the header explains progressive disclosure", prompt.contains("skill_view"))
    }

    @Test
    fun `empty sections are omitted instead of leaving an empty heading`() {
        val prompt = PromptComposer.compose(AppSettings(), emptyList(), emptyList(), emptyList())

        assertFalse(prompt.contains("## What you remember"))
        assertFalse(prompt.contains("## About the user"))
        assertFalse(prompt.contains("## Skills"))
        assertFalse(prompt.contains("## Operating instructions"))
    }

    @Test
    fun `the same inputs produce exactly the same prompt`() {
        val memory = listOf(AgentNote("a"), AgentNote("b", pinned = true))
        val first = PromptComposer.compose(settings, memory, emptyList(), emptyList())
        val second = PromptComposer.compose(settings, memory, emptyList(), emptyList())

        assertEquals("a prompt that varies between calls is not a frozen snapshot", first, second)
    }

    @Test
    fun `pinned notes are rendered before unpinned ones`() {
        val prompt = PromptComposer.compose(
            AppSettings(),
            listOf(AgentNote("plain note"), AgentNote("pinned note", pinned = true)),
            emptyList(),
            emptyList(),
        )

        assertTrue(prompt.indexOf("pinned note") < prompt.indexOf("plain note"))
    }

    @Test
    fun `a long memory block is capped instead of growing every turn`() {
        val big = (1..200).map { AgentNote("note $it ${"x".repeat(100)}") }
        val prompt = PromptComposer.compose(AppSettings(), big, emptyList(), emptyList())
        val memorySection = prompt.substringAfter("## What you remember")

        assertTrue(memorySection.length <= PromptComposer.MAX_BLOCK_CHARS + 8)
    }

    @Test
    fun `editing memory after a session opened does not change that session`() {
        val notes = store()
        notes.add(AgentFile.MEMORY, "the user is Michael")
        val session = PromptSession.open(settings, notes, emptyList())

        notes.add(AgentFile.MEMORY, "a fact learned later")
        notes.delete(AgentFile.MEMORY, 0)

        assertTrue(session.systemPrompt.contains("the user is Michael"))
        assertFalse("a mid-conversation edit must not reach a frozen session", session.systemPrompt.contains("a fact learned later"))
    }

    @Test
    fun `the next session does see the edit`() {
        val notes = store()
        notes.add(AgentFile.MEMORY, "first")
        val first = PromptSession.open(settings, notes, emptyList())

        notes.add(AgentFile.MEMORY, "second")
        val second = PromptSession.open(settings, notes, emptyList())

        assertFalse(first.systemPrompt.contains("second"))
        assertTrue(second.systemPrompt.contains("second"))
    }

    @Test
    fun `the session snapshot keeps the note list it was built from`() {
        val notes = store()
        notes.add(AgentFile.USER, "prefers metric units", pinned = true)
        val session = PromptSession.open(settings, notes, emptyList())

        assertEquals(listOf(AgentNote("prefers metric units", pinned = true)), session.snapshot.user)
    }

    @Test
    fun `a conversation keeps one frozen session until it is forgotten`() {
        val notes = store()
        notes.add(AgentFile.MEMORY, "the user is Michael")
        val sessions = PromptSessionStore(notes)

        val first = sessions.sessionFor("conv-a", settings).systemPrompt
        notes.add(AgentFile.MEMORY, "learned later")

        assertEquals(first, sessions.sessionFor("conv-a", settings).systemPrompt)
        assertEquals(1, sessions.size)

        sessions.forget("conv-a")

        assertTrue(sessions.sessionFor("conv-a", settings).systemPrompt.contains("learned later"))
    }

    @Test
    fun `two conversations open their own snapshots`() {
        val notes = store()
        val sessions = PromptSessionStore(notes)

        sessions.sessionFor("conv-a", settings)
        notes.add(AgentFile.MEMORY, "only in the second session")
        sessions.sessionFor("conv-b", settings)

        assertEquals(2, sessions.size)
        assertFalse(sessions.sessionFor("conv-a", settings).systemPrompt.contains("only in the second session"))
        assertTrue(sessions.sessionFor("conv-b", settings).systemPrompt.contains("only in the second session"))
    }
}
