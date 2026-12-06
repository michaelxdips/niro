package com.niro.chat.data.prompts

import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptTemplateTest {

    private val context = TemplateContext(
        date = "12 Mar 2026",
        project = "Project Niro",
        clipboard = "selected text",
        model = "model-x",
    )

    @Test
    fun `every supported placeholder is substituted`() {
        val rendered = renderPromptTemplate(
            "On {{date}} in {{project}}, using {{model}}: {{clipboard}}",
            context,
        )
        assertEquals("On 12 Mar 2026 in Project Niro, using model-x: selected text", rendered)
    }

    @Test
    fun `spacing and case inside braces still match`() {
        assertEquals("2026", renderPromptTemplate("{{ DATE }}", TemplateContext(date = "2026")))
    }

    @Test
    fun `a known placeholder with no value becomes empty`() {
        assertEquals("Clipboard: ", renderPromptTemplate("Clipboard: {{clipboard}}", TemplateContext(date = "x")))
    }

    @Test
    fun `an unknown placeholder is left visible`() {
        assertEquals("{{tone}} this", renderPromptTemplate("{{tone}} this", context))
    }

    @Test
    fun `validation names the first problem`() {
        assertEquals("Name is required", promptTemplateProblem("  ", "body"))
        assertEquals("Prompt body is required", promptTemplateProblem("name", " "))
        assertNull(promptTemplateProblem("name", "Summarise {{project}}"))
        assertTrue(promptTemplateProblem("name", "x".repeat(MAX_TEMPLATE_BODY + 1))!!.contains("characters or fewer"))
    }

    @Test
    fun `date formatting is timezone explicit so it is reproducible`() {
        // 2026-03-12T00:00:00Z
        val epoch = 1_773_273_600_000L
        assertEquals("12 Mar 2026", formatTemplateDate(epoch, ZoneId.of("UTC"), Locale.US))
    }

    @Test
    fun `persona suffix carries the name and instructions`() {
        val persona = Persona(id = "p1", name = "Reviewer", instructions = "Check line numbers.")
        assertEquals("Persona: Reviewer\nCheck line numbers.", personaSystemSuffix(persona))
        assertEquals("", personaSystemSuffix(null))
        assertEquals("", personaSystemSuffix(persona.copy(instructions = "  ")))
    }

    @Test
    fun `persona validation rejects empty fields`() {
        assertEquals("Name is required", personaProblem("", "do things"))
        assertEquals("Instructions are required", personaProblem("name", ""))
        assertNull(personaProblem("name", "do things"))
    }
}
