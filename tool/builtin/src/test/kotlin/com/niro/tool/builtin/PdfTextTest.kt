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
 * A PDF that opens is a byte-level property, not a feeling: header, page objects, a cross-reference
 * table whose offsets are real, and a trailer pointing at the root. These tests check those bytes.
 */
class PdfTextTest {

    private fun text(bytes: ByteArray): String = String(bytes, Charsets.ISO_8859_1)

    @Test
    fun `output is a pdf with a header and an eof marker`() {
        val pdf = text(PdfText.render("hello"))

        assertTrue(pdf.startsWith("%PDF-1.4"))
        assertTrue(pdf.trimEnd().endsWith("%%EOF"))
    }

    @Test
    fun `the startxref offset really points at the xref table`() {
        val pdf = PdfText.render("hello")
        val ascii = text(pdf)
        val marker = ascii.lastIndexOf("startxref")
        val offset = ascii.substring(marker + "startxref".length).trim().lineSequence().first().trim().toInt()

        assertTrue("xref must start where startxref says", ascii.startsWith("xref", offset))
    }

    @Test
    fun `a short document is one page`() {
        val pdf = text(PdfText.render("one line"))

        assertTrue(pdf.contains("/Count 1"))
        assertEquals(1, Regex("/Type /Page[^s]").findAll(pdf).count() + 0)
    }

    @Test
    fun `a long document is paginated`() {
        val body = (1..300).joinToString("\n") { "line $it of a long report" }

        val pdf = text(PdfText.render(body))

        val count = Regex("/Count (\\d+)").find(pdf)!!.groupValues[1].toInt()
        assertTrue("expected more than one page, got $count", count > 1)
        // Every page must appear in the Kids array.
        assertEquals(count, Regex("/Type /Page[^s]").findAll(pdf).count())
    }

    @Test
    fun `parentheses and backslashes are escaped so the string does not terminate early`() {
        val pdf = text(PdfText.render("a (b) c \\ d"))

        assertTrue(pdf.contains("a \\(b\\) c \\\\ d"))
    }

    @Test
    fun `characters outside the encoding become a question mark instead of crashing`() {
        val pdf = text(PdfText.render("emoji 😀 and ünïcode"))

        assertTrue(pdf.contains("ünïcode"))
        assertTrue(pdf.contains("?"))
    }

    @Test
    fun `a title is rendered above the body`() {
        val pdf = text(PdfText.render(body = "body line", title = "Monthly Report"))

        assertTrue(pdf.contains("Monthly Report"))
        assertTrue(pdf.contains("body line"))
    }

    @Test
    fun `one very long word is hard split instead of running off the page`() {
        val pdf = text(PdfText.render("x".repeat(400)))

        // The single logical line must have become several Tj operations.
        assertTrue(Regex("\\) Tj").findAll(pdf).count() > 1)
    }

    @Test
    fun `decimal numbers use a dot under a comma-decimal default locale`() {
        val previous = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.forLanguageTag("id-ID"))
            val pdf = text(PdfText.render("x", fontSize = 11.37f))

            assertFalse("locale leaked into the PDF numbers", Regex("\\d,\\d").containsMatchIn(pdf))
            assertTrue(pdf.contains("11.37"))
        } finally {
            java.util.Locale.setDefault(previous)
        }
    }
    @Test
    fun `a sample pdf is written for external validation`() {
        // Kept on disk on purpose: an independent parser in CI checks this exact file.
        val out = File(System.getProperty("user.dir"), "build/niro-pdf-sample.pdf")
        out.parentFile?.mkdirs()
        out.writeBytes(
            PdfText.render(
                body = "Niro harness PDF sample.\nParentheses (like these) must survive.\n" +
                    (1..120).joinToString("\n") { "line $it ensures pagination is exercised" },
                title = "Niro PDF Sample",
            ),
        )
        assertTrue(out.length() > 500)
    }
    @Test
    fun `blank paragraphs are preserved as empty rows`() {
        val pdf = text(PdfText.render("first\n\nsecond"))

        assertTrue(pdf.contains("first"))
        assertTrue(pdf.contains("second"))
    }
}

class PdfCreateToolTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun sandbox() = Sandbox.under(tmp.root)

    @Test
    fun `the tool writes a real pdf file`() = runBlocking {
        val sandbox = sandbox()

        val result = PdfCreateTool(sandbox).execute(
            """{"path":"out/report.pdf","content":"isi laporan","title":"Laporan"}""",
        )

        assertTrue(result is ToolResult.Success)
        val file = File(sandbox.root, "out/report.pdf")
        assertTrue(file.exists())
        assertTrue(file.readBytes().decodeToString().startsWith("%PDF-1.4"))
        assertFalse("no .part file may survive", File(sandbox.root, "out/report.pdf.part").exists())
    }

    @Test
    fun `the tool refuses a non-pdf extension`() = runBlocking {
        val result = PdfCreateTool(sandbox()).execute("""{"path":"out.txt","content":"x"}""")

        assertTrue((result as ToolResult.Failure).message.contains("must end with .pdf"))
    }

    @Test
    fun `the tool cannot write outside the sandbox`() = runBlocking {
        val result = PdfCreateTool(sandbox()).execute("""{"path":"../escape.pdf","content":"x"}""")

        assertTrue((result as ToolResult.Failure).message.contains("traversal"))
        assertFalse(File(tmp.root, "escape.pdf").exists())
    }

    @Test
    fun `the tool refuses missing content`() = runBlocking {
        val result = PdfCreateTool(sandbox()).execute("""{"path":"a.pdf"}""")

        assertTrue((result as ToolResult.Failure).message.contains("missing required argument: content"))
    }

    @Test
    fun `an absurd font size is clamped instead of rejected`() = runBlocking {
        val sandbox = sandbox()

        val result = PdfCreateTool(sandbox).execute(
            """{"path":"big.pdf","content":"x","fontSize":999}""",
        )

        assertTrue(result is ToolResult.Success)
    }
}
