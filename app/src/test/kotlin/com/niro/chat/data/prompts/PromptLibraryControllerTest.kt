package com.niro.chat.data.prompts

import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PromptLibraryControllerTest {

    @get:Rule
    val temporary = TemporaryFolder()

    private fun controller(): PromptLibraryController {
        val folder = temporary.root
        return PromptLibraryController(
            templates = PromptTemplateStore(File(folder, "templates.json")),
            personas = PersonaStore(File(folder, "personas.json")),
            activePersona = ActivePersonaStore(File(folder, "active-persona")),
            scope = CoroutineScope(Dispatchers.Unconfined),
            newId = { "fixed-id" },
            now = { 1_000L },
            dispatcher = Dispatchers.Unconfined,
        )
    }

    @Test
    fun `each form receives only its own save outcome`() {
        val controller = controller()
        controller.saveTemplate(null, "", "draft", "template-failed")
        controller.savePersona(null, "Reviewer", "Keep the evidence", "persona-saved")
        assertEquals(false, controller.state.value.saves["template-failed"])
        assertEquals(true, controller.state.value.saves["persona-saved"])
        assertTrue(controller.state.value.templates.isEmpty())
        assertTrue(controller.state.value.pendingSaves.isEmpty())
    }

    @Test
    fun `template create edit and delete`() {
        val controller = controller()
        controller.saveTemplate(null, "Daily", "Summarise {{project}}")
        var state = controller.state.value
        assertEquals(1, state.templates.size)
        assertEquals("fixed-id", state.templates.single().id)
        assertNull(state.error)

        controller.saveTemplate("fixed-id", "Daily", "Summarise {{project}} for {{date}}")
        state = controller.state.value
        assertEquals(1, state.templates.size)
        assertTrue(state.templates.single().body.contains("{{date}}"))

        controller.deleteTemplate("fixed-id")
        assertTrue(controller.state.value.templates.isEmpty())
    }

    @Test
    fun `invalid template is refused and nothing is written`() {
        val controller = controller()
        controller.saveTemplate(null, "  ", "body")
        val state = controller.state.value
        assertTrue(state.templates.isEmpty())
        assertEquals("Name is required", state.error)
    }

    @Test
    fun `persona activation persists and deleting the active persona clears it`() {
        val folder = temporary.root
        val controller = controller()
        controller.savePersona(null, "Reviewer", "Check line numbers")
        assertEquals(1, controller.state.value.personas.size)

        controller.selectPersona("fixed-id")
        assertEquals("fixed-id", controller.state.value.activePersonaId)
        assertEquals("fixed-id", ActivePersonaStore(File(folder, "active-persona")).read())

        controller.deletePersona("fixed-id")
        assertEquals(null, controller.state.value.activePersonaId)
        assertTrue(controller.state.value.personas.isEmpty())
        assertNull(ActivePersonaStore(File(folder, "active-persona")).read())
    }

    @Test
    fun `selecting a persona that does not exist keeps the current choice`() {
        val controller = controller()
        controller.selectPersona("ghost")
        assertNull(controller.state.value.activePersonaId)
    }

    @Test
    fun `stores reload the saved library from disk`() {
        val folder = temporary.root
        val templatesFile = File(folder, "templates.json")
        val personasFile = File(folder, "personas.json")
        PromptTemplateStore(templatesFile).upsert(PromptTemplate("t", "Name", "Body", 1L))
        PersonaStore(personasFile).upsert(Persona("p", "Persona", "Act", 1L))

        assertNotNull(PromptTemplateStore(templatesFile).find("t"))
        assertNotNull(PersonaStore(personasFile).find("p"))
        assertEquals(1, PersonaStore(personasFile).all().size)
    }
}
