package com.niro.chat.ui.modes

import com.niro.chat.data.prompts.PromptTemplate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SlashCommandsTest {

    private val template = PromptTemplate(id = "t1", name = "Daily Standup", body = "Summarise {{project}}")

    @Test
    fun `a slash at the start opens the popup`() {
        val state = slashStateFor("/", 1, SlashCommands.builtIn)
        assertTrue(state.active)
        assertEquals("", state.query)
        assertTrue(state.items.isNotEmpty())
    }

    @Test
    fun `typing filters by prefix`() {
        val state = slashStateFor("/re", 3, SlashCommands.builtIn)
        assertTrue(state.active)
        assertEquals(listOf("rewind"), state.items.map { it.name })
        assertEquals(0, state.replaceStart)
        assertEquals(3, state.replaceEnd)
    }

    @Test
    fun `a slash after whitespace opens at that word only`() {
        val text = "please /fo"
        val state = slashStateFor(text, text.length, SlashCommands.builtIn)
        assertTrue(state.active)
        assertEquals(7, state.replaceStart)
        assertEquals(listOf("fork"), state.items.map { it.name })
    }

    @Test
    fun `a slash inside a word is not a command`() {
        assertFalse(slashStateFor("and/or", 7, SlashCommands.builtIn).active)
        assertFalse(slashStateFor("12/03", 5, SlashCommands.builtIn).active)
    }

    @Test
    fun `an exact match ranks first`() {
        val commands = listOf(
            SlashCommand("model", "model", "Choose the model"),
            SlashCommand("mode", "mode", "Mode bar"),
        )
        val state = slashStateFor("/mode", 5, commands)
        assertEquals(listOf("mode", "model"), state.items.map { it.name })
    }

    @Test
    fun `selection wraps in both directions`() {
        val state = slashStateFor("/", 1, SlashCommands.builtIn)
        val last = moveSlashSelection(state, -1)
        assertEquals(state.items.lastIndex, last.selectedIndex)
        assertEquals(0, moveSlashSelection(last, 1).selectedIndex)
    }

    @Test
    fun `applying an action command removes its token`() {
        val text = "hello /for"
        val state = slashStateFor(text, text.length, SlashCommands.builtIn)
        val applied = applySlashSelection(state, text)!!
        assertEquals("hello ", applied.text)
        assertEquals(SlashAction.FORK_CONVERSATION, applied.command.action)
        assertEquals(applied.text.length, applied.cursor)
    }

    @Test
    fun `applying a template inserts its rendered body`() {
        val commands = SlashCommands.withTemplates(listOf(template))
        val text = "/daily-standup"
        val state = slashStateFor(text, text.length, commands)
        assertEquals(listOf("daily-standup"), state.items.map { it.name })
        val applied = applySlashSelection(state, text, mapOf("t1" to "Summarise Project Niro"))!!
        assertEquals("Summarise Project Niro", applied.text)
        assertEquals("t1", applied.command.templateId)
    }

    @Test
    fun `a template with no rendered body is not applied`() {
        val commands = SlashCommands.withTemplates(listOf(template))
        val text = "/daily-standup"
        val state = slashStateFor(text, text.length, commands)
        assertNull(applySlashSelection(state, text))
    }

    @Test
    fun `an inactive state applies nothing`() {
        assertNull(applySlashSelection(SlashState.INACTIVE, "plain text"))
    }

    @Test
    fun `template slugs are safe tokens`() {
        assertEquals("daily-standup", SlashCommands.slug("Daily Standup"))
        assertEquals("review-pr", SlashCommands.slug("Review / PR!"))
        assertEquals("template", SlashCommands.slug("###"))
    }
}
