package com.niro.chat.ui.settings

import com.niro.chat.ui.modes.LibraryRoutes
import com.niro.chat.ui.shell.NiroRoutes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Three rows, three registered routes, no duplicate: that is the whole contract of the group. */
class SettingsAdvancedEntriesTest {

    @Test
    fun `the group covers portability templates and personas`() {
        assertEquals(
            listOf(NiroRoutes.PORTABILITY, LibraryRoutes.PROMPT_TEMPLATES, LibraryRoutes.PERSONAS),
            settingsAdvancedEntries.map { it.route },
        )
    }

    @Test
    fun `every row has a title a description and a unique tag`() {
        val entries = settingsAdvancedEntries
        assertEquals(3, entries.size)
        assertEquals(3, entries.map { it.testTag }.toSet().size)
        assertEquals(3, entries.map { it.route }.toSet().size)
        entries.forEach { entry ->
            assertTrue("blank title", entry.title.isNotBlank())
            assertTrue("blank supporting", entry.supporting.isNotBlank())
            assertTrue("blank route", entry.route.isNotBlank())
        }
    }

    @Test
    fun `portability points at the shell route the graph already registers`() {
        val portability = settingsAdvancedEntries.single { it.route == NiroRoutes.PORTABILITY }
        assertTrue(NiroRoutes.PORTABILITY in NiroRoutes.registered)
        assertEquals("Portability", portability.title)
    }
}
