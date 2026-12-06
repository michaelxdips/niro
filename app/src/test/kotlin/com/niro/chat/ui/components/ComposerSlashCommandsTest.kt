package com.niro.chat.ui.components

import com.niro.chat.data.prompts.PromptTemplate
import com.niro.chat.ui.modes.SlashAction
import com.niro.chat.ui.modes.SlashCommand
import com.niro.chat.ui.modes.SlashState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The composer's slash surface: what opens the popup, what a template inserts, and which rows are
 * withheld when the host cannot perform them.
 *
 * The composer only ever reports a draft string, so every case here assumes the caret is at the end.
 */
class ComposerSlashCommandsTest {

    private val template = PromptTemplate(
        id = "t1",
        name = "Daily Standup",
        body = "Standup for {{project}} on {{date}}. Model: {{model}}. Notes: {{clipboard}}. Keep {{mystery}}.",
    )

    private fun host(
        templates: List<PromptTemplate> = listOf(template),
        supported: Set<SlashAction> = SlashAction.entries.toSet(),
    ) = ComposerSlashCommands(
        templates = { templates },
        supportedActions = supported,
        now = { 1_700_000_000_000L },
    )

    @Test
    fun aTemplateIsInvocableAndEveryKnownPlaceholderExpands() {
        val commands = host()
        val state = commands.stateFor("/daily")

        assertTrue(state.active)
        val command = state.items.first { it.templateId == "t1" }
        assertEquals("/daily-standup", command.token)

        val applied = commands.apply("/daily", state, project = "Niro", clipboard = "ship it", model = "gpt-5")
        assertTrue(applied != null)
        val text = applied!!.text
        assertTrue("project: $text", text.contains("Standup for Niro on "))
        assertTrue("model: $text", text.contains("Model: gpt-5"))
        assertTrue("clipboard: $text", text.contains("Notes: ship it"))
        assertFalse("date must be substituted", text.contains("{{date}}"))
        assertFalse("project must be substituted", text.contains("{{project}}"))
        assertTrue("an unknown placeholder stays visible so a typo is not swallowed", text.contains("{{mystery}}"))
    }

    @Test
    fun aSlashInsideAWordOrAfterTheTokenNeverOpensThePopup() {
        val commands = host()
        assertFalse(commands.stateFor("").active)
        assertFalse(commands.stateFor("and/or").active)
        assertFalse("the caret is assumed at the end, so a token on an earlier line is stale", commands.stateFor("/daily and more").active)
    }

    @Test
    fun aCommandTheHostCannotPerformIsNotListed() {
        val commands = host(supported = setOf(SlashAction.CLEAR_DRAFT, SlashAction.OPEN_MODEL_PICKER, SlashAction.ATTACH_FILE))
        val actions = commands.commands().mapNotNull { it.action }

        assertTrue(SlashAction.CLEAR_DRAFT in actions)
        assertFalse("no template screen is wired, so no row may pretend otherwise", SlashAction.OPEN_TEMPLATES in actions)
        assertFalse(SlashAction.OPEN_PERSONAS in actions)
        assertFalse(SlashAction.NEW_CHAT in actions)
        assertTrue("insertable templates need no host action", commands.commands().any { it.templateId == "t1" })
    }

    @Test
    fun aTemplateWithNoBodyIsNotApplied() {
        val empty = ComposerSlashCommands(templates = { emptyList() }, now = { 0L })
        val stale = SlashState(
            active = true,
            items = listOf(SlashCommand(id = "template-t1", name = "daily", description = "", templateId = "t1")),
            replaceStart = 0,
            replaceEnd = 6,
        )
        assertNull("inserting nothing would look like the command vanished", empty.apply("/daily", stale))
    }

    @Test
    fun aPlainTokenIsReplacedByItsInsertionText() {
        val commands = host()
        val state = commands.stateFor("/model")
        val applied = commands.apply("/model", state)

        assertTrue(applied != null)
        assertEquals("", applied!!.text)
        assertEquals(SlashAction.OPEN_MODEL_PICKER, applied.command.action)
    }
}
