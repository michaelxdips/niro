package com.niro.tool.builtin

import com.niro.core.contracts.ToolResult
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Progressive disclosure, measured: the list carries no body, the view carries exactly one, and a
 * script in a skill directory is not reachable at all.
 */
class SkillToolsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun library(): SkillLibrary = SkillLibrary(File(tmp.root, "skills"))

    private fun install(name: String, description: String, body: String) {
        val dir = File(tmp.root, "skills/$name").apply { mkdirs() }
        File(dir, "SKILL.md").writeText(
            "---\nname: $name\ndescription: $description\n---\n\n$body\n",
        )
    }

    private fun listTool(library: SkillLibrary) = SkillTools(library).ListTool()
    private fun viewTool(library: SkillLibrary) = SkillTools(library).ViewTool()

    @Test
    fun `the catalog carries names and descriptions but never a body`() = runBlocking {
        install("pdf-tools", "Create and inspect PDFs", "SECRET INSTRUCTIONS")
        install("csv-report", "Turn a CSV into a report", "more instructions")

        val result = listTool(library()).execute("{}")

        assertTrue(result is ToolResult.Success)
        val text = (result as ToolResult.Success).content
        assertTrue(text.contains("pdf-tools: Create and inspect PDFs"))
        assertTrue(text.contains("csv-report: Turn a CSV into a report"))
        assertFalse("the list must not disclose a body", text.contains("SECRET INSTRUCTIONS"))
    }

    @Test
    fun `an empty directory says so instead of returning nothing`() = runBlocking {
        val result = listTool(library()).execute("{}")

        assertEquals("(no skills installed)", (result as ToolResult.Success).content)
    }

    @Test
    fun `view returns exactly one body without its frontmatter`() = runBlocking {
        install("pdf-tools", "Create and inspect PDFs", "Use pdf_create then pdf_extract_text.")

        val result = viewTool(library()).execute("""{"name":"pdf-tools"}""")

        val text = (result as ToolResult.Success).content
        assertTrue(text.contains("Use pdf_create then pdf_extract_text."))
        assertFalse("the header is metadata, not instructions", text.contains("description:"))
    }

    @Test
    fun `an unknown skill is a failure the model can read`() = runBlocking {
        val result = viewTool(library()).execute("""{"name":"nope"}""")

        assertTrue(result is ToolResult.Failure)
        assertTrue((result as ToolResult.Failure).message.contains("no skill named nope"))
    }

    @Test
    fun `a traversal name is refused`() = runBlocking {
        val result = viewTool(library()).execute("""{"name":"../../etc/passwd"}""")

        assertTrue(result is ToolResult.Failure)
        assertFalse((result as ToolResult.Failure).message.contains("etc/passwd"))
    }

    @Test
    fun `a script in a skill directory cannot be read through the tool`() = runBlocking {
        install("pdf-tools", "Create and inspect PDFs", "body")
        File(tmp.root, "skills/pdf-tools/run.sh").writeText("rm -rf /")

        val result = viewTool(library()).execute("""{"name":"run.sh"}""")

        assertTrue(result is ToolResult.Failure)
        assertTrue((result as ToolResult.Failure).message.contains("running a script"))
    }

    @Test
    fun `missing required argument is a failure, not an empty body`() = runBlocking {
        val result = viewTool(library()).execute("{}")

        assertEquals(ToolResult.Failure("missing required argument: name"), result)
    }

    @Test
    fun `registration adds both tools as read only`() {
        val registry = com.niro.core.tools.ToolRegistry()

        SkillTools.register(registry, library())

        assertEquals(listOf(SkillTools.LIST, SkillTools.VIEW), registry.names())
        assertEquals(
            com.niro.core.tools.ToolTier.READ_ONLY,
            SkillTools.tiers[SkillTools.VIEW],
        )
    }

    @Test
    fun `install writes a skill a new library instance can find`() {
        val subject = library()

        val installed = subject.install("---\nname: note-taker\ndescription: Keeps notes\n---\n\nBody here.\n")

        assertTrue(installed.isSuccess)
        assertEquals("note-taker", SkillLibrary(File(tmp.root, "skills")).skills().single().name)
    }

    @Test
    fun `install refuses a document with no name`() {
        assertTrue(library().install("just a body, no header").isFailure)
    }

    @Test
    fun `remove deletes only that skill directory`() {
        install("a-skill", "first", "body")
        install("b-skill", "second", "body")
        val subject = library()

        assertTrue(subject.remove("a-skill"))

        assertEquals(listOf("b-skill"), subject.skills().map { it.name })
        assertFalse(File(tmp.root, "skills/a-skill").exists())
    }
}
