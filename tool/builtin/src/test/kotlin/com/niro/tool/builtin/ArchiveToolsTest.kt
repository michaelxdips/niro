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

class ArchiveToolsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun sandbox() = Sandbox.under(tmp.root)

    private fun zipInto(sandbox: Sandbox, name: String, entries: Map<String, String>) {
        val target = File(sandbox.root, name)
        target.parentFile?.mkdirs()
        ZipOutputStream(target.outputStream()).use { zip ->
            for ((entryName, content) in entries) {
                zip.putNextEntry(ZipEntry(entryName))
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
        }
    }

    // ---- zip -------------------------------------------------------------------------------

    @Test
    fun `zip packs a folder and keeps relative names`() = runBlocking {
        val sandbox = sandbox()
        File(sandbox.root, "docs").mkdirs()
        File(sandbox.root, "docs/a.txt").writeText("a")
        File(sandbox.root, "docs/b.txt").writeText("b")

        val result = ArchiveZipTool(sandbox).execute("""{"source":"docs","output":"docs.zip"}""")

        assertTrue(result is ToolResult.Success)
        assertTrue(File(sandbox.root, "docs.zip").length() > 0)
        val names = java.util.zip.ZipFile(File(sandbox.root, "docs.zip")).use { z ->
            z.entries().toList().map { it.name }
        }
        assertEquals(listOf("a.txt", "b.txt"), names.sorted())
    }

    @Test
    fun `zip refuses a non-zip output name`() = runBlocking {
        val sandbox = sandbox()
        File(sandbox.root, "a.txt").writeText("a")

        val result = ArchiveZipTool(sandbox).execute("""{"source":"a.txt","output":"a.tar"}""")

        assertTrue((result as ToolResult.Failure).message.contains("must end with .zip"))
    }

    @Test
    fun `zip refuses to overwrite`() = runBlocking {
        val sandbox = sandbox()
        File(sandbox.root, "a.txt").writeText("a")
        File(sandbox.root, "a.zip").writeText("existing")

        val result = ArchiveZipTool(sandbox).execute("""{"source":"a.txt","output":"a.zip"}""")

        assertTrue((result as ToolResult.Failure).message.contains("already exists"))
    }

    // ---- unzip -----------------------------------------------------------------------------

    @Test
    fun `unzip extracts entries under the target folder`() = runBlocking {
        val sandbox = sandbox()
        zipInto(sandbox, "in.zip", mapOf("one.txt" to "1", "nested/two.txt" to "2"))

        val result = ArchiveUnzipTool(sandbox).execute("""{"archive":"in.zip","into":"out"}""")

        assertTrue(result is ToolResult.Success)
        assertEquals("1", File(sandbox.root, "out/one.txt").readText())
        assertEquals("2", File(sandbox.root, "out/nested/two.txt").readText())
    }

    @Test
    fun `unzip refuses a zip slip entry and writes nothing outside`() = runBlocking {
        val sandbox = sandbox()
        zipInto(sandbox, "evil.zip", mapOf("../../escaped.txt" to "pwned"))

        val result = ArchiveUnzipTool(sandbox).execute("""{"archive":"evil.zip","into":"out"}""")

        assertTrue((result as ToolResult.Failure).message.contains("unsafe archive entry"))
        assertFalse(File(tmp.root, "escaped.txt").exists())
    }

    @Test
    fun `unzip refuses an absolute entry`() = runBlocking {
        val sandbox = sandbox()
        zipInto(sandbox, "abs.zip", mapOf("/etc/evil" to "x"))

        val result = ArchiveUnzipTool(sandbox).execute("""{"archive":"abs.zip","into":"out"}""")

        assertTrue(result is ToolResult.Failure)
    }

    @Test
    fun `unzip refuses a drive-letter entry`() {
        assertFalse(ZipSafety.isSafeEntryName("C:/Windows/evil.dll"))
        assertFalse(ZipSafety.isSafeEntryName("..\\evil"))
        assertTrue(ZipSafety.isSafeEntryName("nested/fine.txt"))
    }

    @Test
    fun `unzip reports a missing archive`() = runBlocking {
        val result = ArchiveUnzipTool(sandbox()).execute("""{"archive":"ghost.zip","into":"out"}""")

        assertTrue((result as ToolResult.Failure).message.contains("no such archive"))
    }

    // ---- csv -------------------------------------------------------------------------------

    @Test
    fun `csv reads a simple table`() = runBlocking {
        val sandbox = sandbox()
        File(sandbox.root, "t.csv").writeText("a,b\n1,2")

        val result = CsvReadTool(sandbox).execute("""{"path":"t.csv"}""") as ToolResult.Success

        assertEquals("a | b\n1 | 2", result.content)
    }

    @Test
    fun `csv keeps a quoted comma inside one field`() = runBlocking {
        val sandbox = sandbox()
        File(sandbox.root, "t.csv").writeText("name,note\n\"Smith, John\",\"said \"\"hi\"\"\"")

        val result = CsvReadTool(sandbox).execute("""{"path":"t.csv"}""") as ToolResult.Success

        assertTrue(result.content.contains("Smith, John"))
        assertTrue(result.content.contains("said \"hi\""))
    }

    @Test
    fun `csv handles a newline inside quotes`() = runBlocking {
        val rows = Csv.parse("a\n\"line1\nline2\",b", ',')

        assertEquals(2, rows.size)
        assertEquals(listOf("a"), rows[0])
        assertEquals(listOf("line1\nline2", "b"), rows[1])
    }

    @Test
    fun `csv honours a custom delimiter`() = runBlocking {
        val sandbox = sandbox()
        File(sandbox.root, "t.tsv").writeText("a\tb\n1\t2")

        val result = CsvReadTool(sandbox).execute("""{"path":"t.tsv","delimiter":"\t"}""") as ToolResult.Success

        assertTrue(result.content.contains("a | b"))
    }

    @Test
    fun `csv caps rows and says how many are hidden`() = runBlocking {
        val sandbox = sandbox()
        File(sandbox.root, "big.csv").writeText((1..20).joinToString("\n") { "row$it" })

        val result = CsvReadTool(sandbox).execute("""{"path":"big.csv","limit":5}""") as ToolResult.Success

        assertTrue(result.content.contains("15 more rows not shown"))
    }
}
