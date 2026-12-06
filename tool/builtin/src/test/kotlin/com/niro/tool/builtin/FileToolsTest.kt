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

class FileToolsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun sandbox() = Sandbox.under(tmp.root)

    // ---- file_read -------------------------------------------------------------------------

    @Test
    fun `read returns the file content`() = runBlocking {
        val sandbox = sandbox()
        File(sandbox.root, "hello.txt").writeText("baris satu\nbaris dua")

        val result = FileReadTool(sandbox).execute("""{"path":"hello.txt"}""")

        assertEquals("baris satu\nbaris dua", (result as ToolResult.Success).content)
    }

    @Test
    fun `read refuses a path outside the sandbox`() = runBlocking {
        val result = FileReadTool(sandbox()).execute("""{"path":"../../../etc/passwd"}""")

        assertTrue(result is ToolResult.Failure)
        assertTrue((result as ToolResult.Failure).message.contains("traversal"))
    }

    @Test
    fun `read pages with offset and limit`() = runBlocking {
        val sandbox = sandbox()
        File(sandbox.root, "long.txt").writeText((1..10).joinToString("\n") { "line $it" })

        val result = FileReadTool(sandbox).execute("""{"path":"long.txt","offset":3,"limit":2}""")
            as ToolResult.Success

        assertTrue(result.content.startsWith("line 3\nline 4"))
        assertTrue(result.content.contains("[showing lines 3-4 of 10]"))
    }

    @Test
    fun `read refuses an offset past the end`() = runBlocking {
        val sandbox = sandbox()
        File(sandbox.root, "short.txt").writeText("one")

        val result = FileReadTool(sandbox).execute("""{"path":"short.txt","offset":9}""")

        assertTrue((result as ToolResult.Failure).message.contains("past the end"))
    }

    @Test
    fun `read refuses a binary file instead of decoding noise`() = runBlocking {
        val sandbox = sandbox()
        File(sandbox.root, "blob.bin").writeBytes(byteArrayOf(1, 2, 0, 4, 5))

        val result = FileReadTool(sandbox).execute("""{"path":"blob.bin"}""")

        assertTrue((result as ToolResult.Failure).message.contains("binary"))
    }

    @Test
    fun `read refuses a directory`() = runBlocking {
        val sandbox = sandbox()
        File(sandbox.root, "folder").mkdirs()

        val result = FileReadTool(sandbox).execute("""{"path":"folder"}""")

        assertTrue((result as ToolResult.Failure).message.contains("directory"))
    }

    @Test
    fun `read truncates an overlong line and says so`() = runBlocking {
        val sandbox = sandbox()
        File(sandbox.root, "wide.txt").writeText("x".repeat(50))

        val result = FileReadTool(sandbox, OutputLimits(maxLineLength = 10))
            .execute("""{"path":"wide.txt"}""") as ToolResult.Success

        assertEquals("x".repeat(10) + "... [truncated]", result.content)
    }

    @Test
    fun `read rejects malformed arguments without throwing`() = runBlocking {
        val result = FileReadTool(sandbox()).execute("not json")

        assertTrue((result as ToolResult.Failure).message.contains("not a JSON object"))
    }

    @Test
    fun `read reports a missing file`() = runBlocking {
        val result = FileReadTool(sandbox()).execute("""{"path":"nope.txt"}""")

        assertTrue((result as ToolResult.Failure).message.contains("no such file"))
    }

    // ---- file_write ------------------------------------------------------------------------

    @Test
    fun `write creates parents and leaves no part file behind`() = runBlocking {
        val sandbox = sandbox()

        val result = FileWriteTool(sandbox).execute(
            """{"path":"nested/dir/out.txt","content":"isi"}""",
        )

        assertTrue(result is ToolResult.Success)
        assertEquals("isi", File(sandbox.root, "nested/dir/out.txt").readText())
        assertFalse("atomic write must not leave a .part file", File(sandbox.root, "nested/dir/out.txt.part").exists())
    }

    @Test
    fun `write overwrites an existing file`() = runBlocking {
        val sandbox = sandbox()
        val target = File(sandbox.root, "out.txt").apply { writeText("lama") }

        FileWriteTool(sandbox).execute("""{"path":"out.txt","content":"baru"}""")

        assertEquals("baru", target.readText())
    }

    @Test
    fun `write refuses to escape the sandbox`() = runBlocking {
        val result = FileWriteTool(sandbox()).execute("""{"path":"../escaped.txt","content":"x"}""")

        assertTrue((result as ToolResult.Failure).message.contains("traversal"))
        assertFalse(File(tmp.root, "escaped.txt").exists())
    }

    @Test
    fun `write refuses missing content`() = runBlocking {
        val result = FileWriteTool(sandbox()).execute("""{"path":"a.txt"}""")

        assertTrue((result as ToolResult.Failure).message.contains("missing required argument: content"))
    }

    @Test
    fun `write refuses content over the cap`() = runBlocking {
        val sandbox = sandbox()
        val huge = "x".repeat(4 * 1024 * 1024 + 1)

        val result = FileWriteTool(sandbox).execute("""{"path":"huge.txt","content":"$huge"}""")

        assertTrue((result as ToolResult.Failure).message.contains("write cap"))
    }

    // ---- file_list -------------------------------------------------------------------------

    @Test
    fun `list reports files and folders`() = runBlocking {
        val sandbox = sandbox()
        File(sandbox.root, "a.txt").writeText("a")
        File(sandbox.root, "sub").mkdirs()

        val result = FileListTool(sandbox).execute("{}") as ToolResult.Success

        assertTrue(result.content.contains("a.txt"))
        assertTrue(result.content.contains("sub"))
    }

    @Test
    fun `list says empty rather than returning a blank answer`() = runBlocking {
        val result = FileListTool(sandbox()).execute("{}") as ToolResult.Success

        assertEquals("(empty)", result.content)
    }

    @Test
    fun `list is not recursive unless asked`() = runBlocking {
        val sandbox = sandbox()
        File(sandbox.root, "sub").mkdirs()
        File(sandbox.root, "sub/deep.txt").writeText("x")

        val flat = FileListTool(sandbox).execute("{}") as ToolResult.Success
        val deep = FileListTool(sandbox).execute("""{"recursive":true}""") as ToolResult.Success

        assertFalse(flat.content.contains("deep.txt"))
        assertTrue(deep.content.contains("deep.txt"))
    }

    @Test
    fun `list reports a missing folder`() = runBlocking {
        val result = FileListTool(sandbox()).execute("""{"path":"ghost"}""")

        assertTrue((result as ToolResult.Failure).message.contains("no such folder"))
    }
}
