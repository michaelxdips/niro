package com.niro.tool.builtin

import com.niro.core.contracts.ToolResult
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class XlsxReadToolTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun sandbox() = Sandbox.under(tmp.root)

    /** Builds a workbook whose cells reference the shared string table, as a real producer does. */
    private fun xlsx(
        sandbox: Sandbox,
        name: String = "book.xlsx",
        shared: List<String> = listOf("Name", "Qty", "Bolt", "Nut"),
        sheetXml: String,
    ) {
        val file = File(sandbox.root, name)
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("xl/sharedStrings.xml"))
            val strings = buildString {
                append("""<?xml version="1.0"?><sst>""")
                shared.forEach { append("<si><t>").append(it).append("</t></si>") }
                append("</sst>")
            }
            zip.write(strings.toByteArray())
            zip.closeEntry()

            zip.putNextEntry(ZipEntry("xl/worksheets/sheet1.xml"))
            zip.write(sheetXml.toByteArray())
            zip.closeEntry()
        }
    }

    @Test
    fun `shared strings and numbers are rendered as a table`() = runBlocking {
        val sandbox = sandbox()
        xlsx(
            sandbox,
            sheetXml = """<worksheet><sheetData>
                <row><c r="A1" t="s"><v>0</v></c><c r="B1" t="s"><v>1</v></c></row>
                <row><c r="A2" t="s"><v>2</v></c><c r="B2"><v>42</v></c></row>
                <row><c r="A3" t="s"><v>3</v></c><c r="B3"><v>7</v></c></row>
            </sheetData></worksheet>""",
        )

        val result = XlsxReadTool(sandbox).execute("""{"path":"book.xlsx"}""") as ToolResult.Success

        assertEquals("Name | Qty\nBolt | 42\nNut | 7", result.content)
    }

    @Test
    fun `an inline string cell is read without the shared table`() = runBlocking {
        val sandbox = sandbox()
        xlsx(
            sandbox,
            sheetXml = """<worksheet><sheetData>
                <row><c r="A1" t="inlineStr"><is><t>inline value</t></is></c></row>
            </sheetData></worksheet>""",
        )

        val result = XlsxReadTool(sandbox).execute("""{"path":"book.xlsx"}""") as ToolResult.Success

        assertTrue(result.content.contains("inline value"))
    }

    @Test
    fun `a missing sheet is named in the failure`() = runBlocking {
        val sandbox = sandbox()
        xlsx(sandbox, sheetXml = """<worksheet><sheetData/></worksheet>""")

        val result = XlsxReadTool(sandbox).execute("""{"path":"book.xlsx","sheet":3}""")

        assertTrue((result as ToolResult.Failure).message.contains("sheet 3 does not exist"))
    }

    @Test
    fun `an empty sheet says so`() = runBlocking {
        val sandbox = sandbox()
        xlsx(sandbox, sheetXml = """<worksheet><sheetData></sheetData></worksheet>""")

        val result = XlsxReadTool(sandbox).execute("""{"path":"book.xlsx"}""") as ToolResult.Success

        assertTrue(result.content.contains("empty sheet"))
    }

    @Test
    fun `rows are capped and the count is disclosed`() = runBlocking {
        val sandbox = sandbox()
        val rows = (1..30).joinToString("") { i ->
            """<row><c r="A$i" t="s"><v>$i</v></c></row>"""
        }
        xlsx(sandbox, shared = (0..30).map { "row$it" }, sheetXml = """<worksheet><sheetData>$rows</sheetData></worksheet>""")

        val result = XlsxReadTool(sandbox).execute("""{"path":"book.xlsx","maxRows":5}""") as ToolResult.Success

        assertTrue(result.content.contains("more rows not shown"))
    }

    @Test
    fun `a non-xlsx file is refused`() = runBlocking {
        val sandbox = sandbox()
        File(sandbox.root, "a.csv").writeText("x")

        val result = XlsxReadTool(sandbox).execute("""{"path":"a.csv"}""")

        assertTrue((result as ToolResult.Failure).message.contains("not a .xlsx"))
    }

    @Test
    fun `a path outside the sandbox is refused`() = runBlocking {
        val result = XlsxReadTool(sandbox()).execute("""{"path":"../book.xlsx"}""")

        assertTrue((result as ToolResult.Failure).message.contains("traversal"))
    }

    @Test
    fun `entities in shared strings are unescaped`() {
        val strings = XlsxText.sharedStrings("""<sst><si><t>a &amp; b &lt;c&gt;</t></si></sst>""")

        assertEquals(listOf("a & b <c>"), strings)
    }
}

class FileCopyToolTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun sandbox() = Sandbox.under(tmp.root)

    @Test
    fun `a file is copied and the source survives`() = runBlocking {
        val sandbox = sandbox()
        File(sandbox.root, "a.txt").writeText("payload")

        val result = FileCopyTool(sandbox).execute("""{"from":"a.txt","to":"backup/a.txt"}""")

        assertTrue(result is ToolResult.Success)
        assertEquals("payload", File(sandbox.root, "backup/a.txt").readText())
        assertEquals("the source must never be removed", "payload", File(sandbox.root, "a.txt").readText())
    }

    @Test
    fun `a folder is copied recursively`() = runBlocking {
        val sandbox = sandbox()
        File(sandbox.root, "dir/sub").mkdirs()
        File(sandbox.root, "dir/one.txt").writeText("1")
        File(sandbox.root, "dir/sub/two.txt").writeText("2")

        val result = FileCopyTool(sandbox).execute("""{"from":"dir","to":"dir-copy"}""")

        assertTrue(result is ToolResult.Success)
        assertEquals("1", File(sandbox.root, "dir-copy/one.txt").readText())
        assertEquals("2", File(sandbox.root, "dir-copy/sub/two.txt").readText())
    }

    @Test
    fun `an existing target is never overwritten`() = runBlocking {
        val sandbox = sandbox()
        File(sandbox.root, "a.txt").writeText("new")
        File(sandbox.root, "b.txt").writeText("old")

        val result = FileCopyTool(sandbox).execute("""{"from":"a.txt","to":"b.txt"}""")

        assertTrue((result as ToolResult.Failure).message.contains("target already exists"))
        assertEquals("old", File(sandbox.root, "b.txt").readText())
    }

    @Test
    fun `a folder cannot be copied into itself`() = runBlocking {
        val sandbox = sandbox()
        File(sandbox.root, "dir").mkdirs()

        val result = FileCopyTool(sandbox).execute("""{"from":"dir","to":"dir/inner"}""")

        assertTrue((result as ToolResult.Failure).message.contains("into itself"))
        assertFalse(File(sandbox.root, "dir/inner").exists())
    }

    @Test
    fun `both sides are checked for escape`() = runBlocking {
        val sandbox = sandbox()
        File(sandbox.root, "a.txt").writeText("x")

        assertTrue(FileCopyTool(sandbox).execute("""{"from":"a.txt","to":"../out.txt"}""") is ToolResult.Failure)
        assertTrue(FileCopyTool(sandbox).execute("""{"from":"../a.txt","to":"b.txt"}""") is ToolResult.Failure)
        assertFalse(File(tmp.root, "out.txt").exists())
    }

    @Test
    fun `a missing source is reported`() = runBlocking {
        val result = FileCopyTool(sandbox()).execute("""{"from":"ghost.txt","to":"x.txt"}""")

        assertTrue((result as ToolResult.Failure).message.contains("no such path"))
    }
}
