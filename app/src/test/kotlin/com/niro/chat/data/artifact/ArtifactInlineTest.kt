package com.niro.chat.data.artifact

import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Fenced blocks in an assistant answer: they are deliverables with no file, so they must appear as
 * artifacts while being explicitly distinguishable from a file the tools wrote.
 */
class ArtifactInlineTest {

    private lateinit var base: File
    private lateinit var sandbox: ArtifactSandbox

    @Before
    fun setUp() {
        base = java.nio.file.Files.createTempDirectory("artifact-inline").toFile()
        sandbox = ArtifactSandbox(File(base, ArtifactSandbox.DIR_NAME).apply { mkdirs() })
    }

    @After
    fun tearDown() {
        base.deleteRecursively()
    }

    @Test
    fun `a fenced html block projects to one inline artifact`() {
        val message = """
            Here is the page:
            ```html
            <!DOCTYPE html><h1>Hi</h1>
            ```
        """.trimIndent()

        val artifact = projectInlineArtifacts(message).single()
        val content = artifact.content as ArtifactContent.Inline

        assertEquals(ArtifactKind.HTML, artifact.kind)
        assertEquals("text/html", artifact.mimeType)
        assertEquals("html", content.language)
        assertEquals("<!DOCTYPE html><h1>Hi</h1>", content.body)
        assertTrue(artifact.path.startsWith("inline/"))
        assertNull(artifact.absolutePath)
    }

    @Test
    fun `a fenced mermaid block projects to one inline artifact`() {
        val artifact = projectInlineArtifacts("```mermaid\ngraph TD\n  A --> B\n```").single()
        val content = artifact.content as ArtifactContent.Inline

        assertEquals(ArtifactKind.CODE, artifact.kind)
        assertEquals("mermaid", content.language)
        assertEquals("graph TD\n  A --> B", content.body)
        assertEquals("text/plain", artifact.mimeType)
    }

    @Test
    fun `other labels and unclosed fences produce nothing`() {
        val message = """
            ```kotlin
            fun main() = Unit
            ```
            ```html
            <p>never closed
        """.trimIndent()

        assertTrue(projectInlineArtifacts(message).isEmpty())
    }

    @Test
    fun `tilde fences and upper-case labels are accepted`() {
        val artifact = projectInlineArtifacts("~~~SVG\n<svg xmlns=\"http://www.w3.org/2000/svg\"/>\n~~~").single()
        assertEquals(ArtifactKind.SVG, artifact.kind)
        assertEquals("svg", (artifact.content as ArtifactContent.Inline).language)
    }

    @Test
    fun `a file backed artifact and an inline artifact are distinguishable`() {
        val file = File(sandbox.root, "docs/report.pdf").apply {
            parentFile?.mkdirs()
            writeText("pdf")
        }
        val fileArtifact = projectArtifacts(
            ArtifactCall("pdf_create", "wrote 3 bytes of PDF to docs/report.pdf"),
            sandbox,
        ).single()
        val inlineArtifact = projectInlineArtifacts("```svg\n<svg xmlns=\"http://www.w3.org/2000/svg\"/>\n```").single()

        val fileContent = fileArtifact.content as ArtifactContent.File
        assertEquals(file.canonicalPath, File(fileContent.absolutePath).canonicalPath)
        assertFalse(fileArtifact.isInline)
        assertNotNull(fileArtifact.absolutePath)

        assertTrue(inlineArtifact.content is ArtifactContent.Inline)
        assertTrue(inlineArtifact.isInline)
        assertNull(inlineArtifact.absolutePath)
    }

    @Test
    fun `a turn projects files and fenced blocks together`() {
        File(sandbox.root, "notes.md").apply {
            parentFile?.mkdirs()
            writeText("x")
        }
        val artifacts = projectArtifacts(
            listOf(ArtifactCall("file_write", "wrote 1 byte to notes.md")),
            sandbox,
            "```html\n<p>hi</p>\n```",
        )
        assertEquals(listOf("notes.md", "inline/block-1.html"), artifacts.map { it.path })
    }
}
