package com.niro.tool.builtin

import com.niro.core.contracts.ToolResult
import java.io.File
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MemoryToolsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun sandbox() = Sandbox.under(tmp.root)

    @Test
    fun `an empty memory says so instead of returning nothing`() = runBlocking {
        val result = MemoryTools(sandbox()).execute("{}") as ToolResult.Success

        assertTrue(result.content.contains("memory is empty"))
    }

    @Test
    fun `a written note is found by search later`() = runBlocking {
        val sandbox = sandbox()

        MemoryTools.Write(sandbox).execute("""{"text":"prefers dark mode"}""")
        val result = MemoryTools(sandbox).execute("""{"query":"dark mode"}""") as ToolResult.Success

        assertTrue(result.content.contains("prefers dark mode"))
        assertTrue("notes carry a timestamp", result.content.contains("] "))
    }

    @Test
    fun `search is case insensitive and survives a new process`() = runBlocking {
        val sandbox = sandbox()
        MemoryTools.Write(sandbox).execute("""{"text":"project codename Niro"}""")

        // A second tool instance reads the same file: nothing lives in memory of the object.
        val result = MemoryTools(Sandbox.under(tmp.root)).execute("""{"query":"CODENAME"}""") as ToolResult.Success

        assertTrue(result.content.contains("Niro"))
    }

    @Test
    fun `a missing hit is reported as such`() = runBlocking {
        val sandbox = sandbox()
        MemoryTools.Write(sandbox).execute("""{"text":"alpha"}""")

        val result = MemoryTools(sandbox).execute("""{"query":"beta"}""") as ToolResult.Success

        assertTrue(result.content.contains("no memory matches"))
    }

    @Test
    fun `an empty note is refused`() = runBlocking {
        val result = MemoryTools.Write(sandbox()).execute("""{"text":"   "}""")

        assertTrue((result as ToolResult.Failure).message.contains("missing required argument"))
    }

    @Test
    fun `a note over the length cap is refused`() = runBlocking {
        val huge = "x".repeat(2_001)

        val result = MemoryTools.Write(sandbox()).execute("""{"text":"$huge"}""")

        assertTrue((result as ToolResult.Failure).message.contains("longer than"))
    }
}

class TodoToolsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun sandbox() = Sandbox.under(tmp.root)

    @Test
    fun `an empty plan says so`() = runBlocking {
        val result = TodoListTool(sandbox()).execute("{}") as ToolResult.Success

        assertTrue(result.content.contains("no tasks"))
    }

    @Test
    fun `add then list numbers the items`() = runBlocking {
        val sandbox = sandbox()

        TodoUpdateTool(sandbox).execute("""{"action":"add","text":"read the PDF"}""")
        TodoUpdateTool(sandbox).execute("""{"action":"add","text":"summarise it"}""")
        val result = TodoListTool(sandbox).execute("{}") as ToolResult.Success

        assertTrue(result.content.contains("1. read the PDF"))
        assertTrue(result.content.contains("2. summarise it"))
    }

    @Test
    fun `done removes exactly one item`() = runBlocking {
        val sandbox = sandbox()
        TodoUpdateTool(sandbox).execute("""{"action":"add","text":"a"}""")
        TodoUpdateTool(sandbox).execute("""{"action":"add","text":"b"}""")

        val update = TodoUpdateTool(sandbox).execute("""{"action":"done","index":1}""")
        val list = TodoListTool(sandbox).execute("{}") as ToolResult.Success

        assertTrue(update is ToolResult.Success)
        assertTrue(list.content.contains("b"))
        assertFalse(list.content.contains("a"))
    }

    @Test
    fun `done refuses an index outside the plan`() = runBlocking {
        val result = TodoUpdateTool(sandbox()).execute("""{"action":"done","index":7}""")

        assertTrue((result as ToolResult.Failure).message.contains("outside"))
    }

    @Test
    fun `clear empties the plan`() = runBlocking {
        val sandbox = sandbox()
        TodoUpdateTool(sandbox).execute("""{"action":"add","text":"a"}""")

        TodoUpdateTool(sandbox).execute("""{"action":"clear"}""")

        assertTrue((TodoListTool(sandbox).execute("{}") as ToolResult.Success).content.contains("no tasks"))
    }

    @Test
    fun `an unknown action is refused`() = runBlocking {
        val result = TodoUpdateTool(sandbox()).execute("""{"action":"explode"}""")

        assertTrue((result as ToolResult.Failure).message.contains("unknown action"))
    }
}

class DocumentToolsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun sandbox() = Sandbox.under(tmp.root)

    private fun docx(sandbox: Sandbox, paragraphs: List<String>) {
        val file = File(sandbox.root, "doc.docx")
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("word/document.xml"))
            val xml = buildString {
                append("""<?xml version="1.0"?><w:document><w:body>""")
                paragraphs.forEach { append("<w:p><w:r><w:t>$it</w:t></w:r></w:p>") }
                append("</w:body></w:document>")
            }
            zip.write(xml.toByteArray())
            zip.closeEntry()
        }
    }

    @Test
    fun `docx text is extracted with paragraph breaks`() = runBlocking {
        val sandbox = sandbox()
        docx(sandbox, listOf("Baris pertama", "Baris kedua"))

        val result = DocxReadTool(sandbox).execute("""{"path":"doc.docx"}""") as ToolResult.Success

        assertTrue(result.content.contains("Baris pertama"))
        assertTrue(result.content.contains("Baris kedua"))
        assertTrue("paragraphs must not run together", result.content.contains("\n"))
    }

    @Test
    fun `docx entities are unescaped`() = runBlocking {
        val sandbox = sandbox()
        docx(sandbox, listOf("a &amp; b &lt;c&gt;"))

        val result = DocxReadTool(sandbox).execute("""{"path":"doc.docx"}""") as ToolResult.Success

        assertTrue(result.content.contains("a & b <c>"))
    }

    @Test
    fun `docx refuses a widget that is not a document`() = runBlocking {
        val result = DocxReadTool(sandbox()).execute("""{"path":"missing.docx"}""")

        assertTrue((result as ToolResult.Failure).message.contains("no such file"))
    }

    @Test
    fun `docx refuses the wrong extension`() = runBlocking {
        val sandbox = sandbox()
        File(sandbox.root, "a.txt").writeText("x")

        val result = DocxReadTool(sandbox).execute("""{"path":"a.txt"}""")

        assertTrue((result as ToolResult.Failure).message.contains("not a .docx"))
    }

    @Test
    fun `pdf text round trips through create and extract`() = runBlocking {
        val sandbox = sandbox()
        PdfCreateTool(sandbox).execute(
            """{"path":"r.pdf","content":"Ringkasan laporan\nBaris kedua","title":"Judul"}""",
        )

        val result = PdfExtractTextTool(sandbox).execute("""{"path":"r.pdf"}""") as ToolResult.Success

        assertTrue(result.content.contains("Judul"))
        assertTrue(result.content.contains("Ringkasan laporan"))
        assertTrue(result.content.contains("Baris kedua"))
    }

    @Test
    fun `pdf extract handles a flate compressed content stream`() = runBlocking {
        val sandbox = sandbox()
        val content = "BT /F1 12 Tf 50 780 Td (compressed hello) Tj ET"
        val deflater = Deflater()
        deflater.setInput(content.toByteArray(Charsets.ISO_8859_1))
        deflater.finish()
        val buffer = ByteArray(4096)
        val length = deflater.deflate(buffer)
        deflater.end()

        val pdf = buildString {
            append("%PDF-1.4\n")
            append("4 0 obj << /Length $length /Filter /FlateDecode >>\nstream\n")
            append(String(buffer, 0, length, Charsets.ISO_8859_1))
            append("\nendstream\nendobj\n%%EOF\n")
        }
        File(sandbox.root, "z.pdf").writeBytes(pdf.toByteArray(Charsets.ISO_8859_1))

        val result = PdfExtractTextTool(sandbox).execute("""{"path":"z.pdf"}""") as ToolResult.Success

        assertTrue(result.content.contains("compressed hello"))
    }

    @Test
    fun `pdf extract refuses a file that is not a pdf`() = runBlocking {
        val sandbox = sandbox()
        File(sandbox.root, "fake.pdf").writeText("not a pdf at all")

        val result = PdfExtractTextTool(sandbox).execute("""{"path":"fake.pdf"}""")

        assertTrue((result as ToolResult.Failure).message.contains("missing the %PDF- header"))
    }

    @Test
    fun `pdf extract reports a document with no text`() = runBlocking {
        val sandbox = sandbox()
        File(sandbox.root, "empty.pdf").writeText("%PDF-1.4\n%%EOF")

        val result = PdfExtractTextTool(sandbox).execute("""{"path":"empty.pdf"}""")

        assertTrue((result as ToolResult.Failure).message.contains("no extractable text"))
    }
}
