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

class FileTools2Test {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun sandbox() = Sandbox.under(tmp.root)

    // ---- glob ------------------------------------------------------------------------------

    @Test
    fun `glob matches by extension`() = runBlocking {
        val sandbox = sandbox()
        File(sandbox.root, "notes").mkdirs()
        File(sandbox.root, "a.md").writeText("x")
        File(sandbox.root, "notes/b.md").writeText("y")
        File(sandbox.root, "c.txt").writeText("z")

        val result = FileGlobTool(sandbox).execute("""{"pattern":"**/*.md"}""") as ToolResult.Success

        assertTrue(result.content.contains("a.md"))
        assertTrue(result.content.contains("b.md"))
        assertFalse(result.content.contains("c.txt"))
    }

    @Test
    fun `glob says so when nothing matches`() = runBlocking {
        val result = FileGlobTool(sandbox()).execute("""{"pattern":"*.pdf"}""") as ToolResult.Success

        assertTrue(result.content.contains("no files match"))
    }

    @Test
    fun `glob cannot be used to escape the sandbox`() = runBlocking {
        val result = FileGlobTool(sandbox()).execute("""{"pattern":"*","path":"../"}""")

        assertTrue(result is ToolResult.Failure)
    }

    // ---- grep ------------------------------------------------------------------------------

    @Test
    fun `grep reports path, line number and text`() = runBlocking {
        val sandbox = sandbox()
        File(sandbox.root, "log.txt").writeText("alpha\nbeta\ngamma")

        val result = FileGrepTool(sandbox).execute("""{"pattern":"be.*"}""") as ToolResult.Success

        assertTrue(result.content.contains("log.txt:2: beta"))
    }

    @Test
    fun `grep honours an include glob`() = runBlocking {
        val sandbox = sandbox()
        File(sandbox.root, "a.md").writeText("target")
        File(sandbox.root, "b.txt").writeText("target")

        val result = FileGrepTool(sandbox).execute("""{"pattern":"target","include":"*.md"}""") as ToolResult.Success

        assertTrue(result.content.contains("a.md"))
        assertFalse(result.content.contains("b.txt"))
    }

    @Test
    fun `grep refuses an invalid regex instead of throwing`() = runBlocking {
        val result = FileGrepTool(sandbox()).execute("""{"pattern":"(["}""")

        assertTrue((result as ToolResult.Failure).message.contains("invalid regular expression"))
    }

    @Test
    fun `grep rejects malformed json without throwing`() = runBlocking {
        val result = FileGrepTool(sandbox()).execute("not json")

        assertTrue((result as ToolResult.Failure).message.contains("not a JSON object"))
    }

    @Test
    fun `grep skips binary files`() = runBlocking {
        val sandbox = sandbox()
        File(sandbox.root, "blob.bin").writeBytes(byteArrayOf(0, 65, 66, 0))

        val result = FileGrepTool(sandbox).execute("""{"pattern":"AB"}""") as ToolResult.Success

        assertTrue(result.content.contains("no matches"))
    }

    // ---- info ------------------------------------------------------------------------------

    @Test
    fun `info describes a file`() = runBlocking {
        val sandbox = sandbox()
        File(sandbox.root, "doc.md").writeText("12345")

        val result = FileInfoTool(sandbox).execute("""{"path":"doc.md"}""") as ToolResult.Success

        assertTrue(result.content.contains("size: 5 bytes"))
        assertTrue(result.content.contains("file, md"))
    }

    @Test
    fun `info describes a folder with its entry count`() = runBlocking {
        val sandbox = sandbox()
        File(sandbox.root, "dir").mkdirs()
        File(sandbox.root, "dir/a").writeText("x")

        val result = FileInfoTool(sandbox).execute("""{"path":"dir"}""") as ToolResult.Success

        assertTrue(result.content.contains("directory, 1 entries"))
    }

    // ---- delete ----------------------------------------------------------------------------

    @Test
    fun `delete moves into the trash rather than unlinking`() = runBlocking {
        val sandbox = sandbox()
        val target = File(sandbox.root, "gone.txt").apply { writeText("keep me") }

        val result = FileDeleteTool(sandbox).execute("""{"path":"gone.txt"}""") as ToolResult.Success

        assertFalse("the file must leave its old path", target.exists())
        assertTrue(result.content.contains(".trash/"))
        val trashed = File(sandbox.root, ".trash").listFiles()!!
        assertEquals(1, trashed.size)
        assertEquals("keep me", trashed.single().readText())
    }

    @Test
    fun `delete refuses the sandbox root`() = runBlocking {
        val result = FileDeleteTool(sandbox()).execute("""{"path":"."}""")

        assertTrue((result as ToolResult.Failure).message.contains("sandbox root"))
    }

    @Test
    fun `delete refuses a path outside the sandbox`() = runBlocking {
        val result = FileDeleteTool(sandbox()).execute("""{"path":"../outside.txt"}""")

        assertTrue((result as ToolResult.Failure).message.contains("traversal"))
    }

    // ---- move ------------------------------------------------------------------------------

    @Test
    fun `move renames and creates the destination folder`() = runBlocking {
        val sandbox = sandbox()
        File(sandbox.root, "src.txt").writeText("payload")

        val result = FileMoveTool(sandbox).execute("""{"from":"src.txt","to":"archive/2026/src.txt"}""")

        assertTrue(result is ToolResult.Success)
        assertEquals("payload", File(sandbox.root, "archive/2026/src.txt").readText())
        assertFalse(File(sandbox.root, "src.txt").exists())
    }

    @Test
    fun `move refuses to overwrite an existing target`() = runBlocking {
        val sandbox = sandbox()
        File(sandbox.root, "a.txt").writeText("a")
        File(sandbox.root, "b.txt").writeText("b")

        val result = FileMoveTool(sandbox).execute("""{"from":"a.txt","to":"b.txt"}""")

        assertTrue((result as ToolResult.Failure).message.contains("target already exists"))
        assertEquals("b", File(sandbox.root, "b.txt").readText())
    }

    @Test
    fun `move refuses a traversal on either side`() = runBlocking {
        val sandbox = sandbox()
        File(sandbox.root, "a.txt").writeText("a")

        assertTrue(
            FileMoveTool(sandbox).execute("""{"from":"a.txt","to":"../escape.txt"}""") is ToolResult.Failure,
        )
        assertTrue(
            FileMoveTool(sandbox).execute("""{"from":"../a.txt","to":"b.txt"}""") is ToolResult.Failure,
        )
    }
}
