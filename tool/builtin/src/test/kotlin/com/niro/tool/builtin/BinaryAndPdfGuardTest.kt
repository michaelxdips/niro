package com.niro.tool.builtin

import com.niro.core.contracts.ToolResult
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BinaryAndPdfGuardTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun sandbox() = Sandbox.under(tmp.root)

    @Test
    fun `file_read refuses a NUL byte with the offset in the message`() = runBlocking {
        val sandbox = sandbox()
        File(sandbox.root, "blob.bin").writeBytes(byteArrayOf(1, 2, 0, 4))

        val result = FileReadTool(sandbox).execute("""{"path":"blob.bin"}""")

        val message = (result as ToolResult.Failure).message
        assertTrue(message.contains("looks binary"))
        assertTrue(message.contains("NUL byte at offset 2"))
    }

    @Test
    fun `file_read refuses invalid utf8 instead of emitting replacement characters`() = runBlocking {
        val sandbox = sandbox()
        File(sandbox.root, "latin.bin").writeBytes(byteArrayOf(0xc3.toByte(), 0x28, 0x41))

        val result = FileReadTool(sandbox).execute("""{"path":"latin.bin"}""")

        assertTrue((result as ToolResult.Failure).message.contains("not valid UTF-8"))
    }

    @Test
    fun `file_read refuses a control byte flood with a count`() = runBlocking {
        val sandbox = sandbox()
        File(sandbox.root, "control.bin").writeBytes(ByteArray(64) { 0x01 })

        val result = FileReadTool(sandbox).execute("""{"path":"control.bin"}""")

        assertTrue((result as ToolResult.Failure).message.contains("control bytes"))
    }

    @Test
    fun `file_read refuses utf16 text and says what to do`() = runBlocking {
        val sandbox = sandbox()
        File(sandbox.root, "wide.txt").writeBytes(byteArrayOf(0xff.toByte(), 0xfe.toByte(), 0x41, 0x00))

        val result = FileReadTool(sandbox).execute("""{"path":"wide.txt"}""")

        assertTrue((result as ToolResult.Failure).message.contains("UTF-16"))
    }

    @Test
    fun `file_read still reads normal utf8 text with multibyte characters`() = runBlocking {
        val sandbox = sandbox()
        File(sandbox.root, "text.txt").writeText("baris satu\nbaris dua \u00e9\u00e8")

        val result = FileReadTool(sandbox).execute("""{"path":"text.txt"}""")

        assertTrue(result is ToolResult.Success)
        assertTrue((result as ToolResult.Success).content.startsWith("baris satu"))
    }

    @Test
    fun `file_grep skips binary files instead of matching noise`() = runBlocking {
        val sandbox = sandbox()
        File(sandbox.root, "blob.bin").writeBytes(byteArrayOf(0x41, 0x00, 0x42))
        File(sandbox.root, "text.txt").writeText("A real line")

        val result = FileGrepTool(sandbox).execute("""{"pattern":"A"}""") as ToolResult.Success

        assertTrue(result.content.contains("text.txt"))
        assertFalse(result.content.contains("blob.bin"))
    }

    @Test
    fun `pdf read names a password protected document as encrypted`() = runBlocking {
        val sandbox = sandbox()
        File(sandbox.root, "locked.pdf").writeText("%PDF-1.4\n5 0 obj << /Filter /Standard >> endobj\n/Encrypt 5 0 R\n%%EOF\n")

        val result = PdfExtractTextTool(sandbox).execute("""{"path":"locked.pdf"}""")

        val message = (result as ToolResult.Failure).message
        assertTrue(message.contains("password protected"))
        assertFalse(message.contains("corrupt"))
    }

    @Test
    fun `pdf read names a truncated document as corrupt`() = runBlocking {
        val sandbox = sandbox()
        File(sandbox.root, "broken.pdf").writeText("%PDF-1.4\n1 0 obj << /Length 4 >>\nstream\nabcd")

        val result = PdfExtractTextTool(sandbox).execute("""{"path":"broken.pdf"}""")

        val message = (result as ToolResult.Failure).message
        assertTrue(message.contains("corrupt"))
        assertFalse(message.contains("password protected"))
    }
}
