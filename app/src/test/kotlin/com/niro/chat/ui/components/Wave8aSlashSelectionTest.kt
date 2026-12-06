package com.niro.chat.ui.components

import com.niro.chat.data.prompts.PromptTemplate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class Wave8aSlashSelectionTest {
    private val template = PromptTemplate(id = "summary", name = "Summarize", body = "Summarize this for {{project}}.")

    @Test
    fun clickingANonHighlightedTemplateAppliesThatTemplate() {
        val commands = ComposerSlashCommands(templates = { listOf(template) })
        val draft = "/"
        val state = commands.stateFor(draft)
        val clicked = state.items.single { it.templateId == template.id }
        assertNotEquals(state.selected, clicked)

        val applied = requireNotNull(commands.apply(draft, state, project = "Niro", command = clicked))
        assertEquals(clicked, applied.command)
        assertEquals("Summarize this for Niro.", applied.text)
    }

    @Test
    fun aStaleSelectionDoesNotReplaceNewText() {
        val commands = ComposerSlashCommands(templates = { listOf(template) })
        val state = commands.stateFor("/s")
        val clicked = state.items.single { it.templateId == template.id }

        assertNull(commands.apply("/m", state, command = clicked))
    }
}
