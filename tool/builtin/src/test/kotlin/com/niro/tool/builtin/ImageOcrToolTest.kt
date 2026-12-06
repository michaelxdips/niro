package com.niro.tool.builtin

import com.niro.core.contracts.ToolResult
import com.niro.core.tools.ToolRegistry
import com.niro.core.tools.ToolTier
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The OCR tool is only reachable when a host supplies an engine. Without one it must stay out of the
 * registry, and a manually constructed instance must still refuse with a readable reason.
 */
class ImageOcrToolTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun tool(engine: OcrEngine?): Pair<ImageOcrTool, Sandbox> {
        val sandbox = Sandbox.under(tmp.root)
        return ImageOcrTool(sandbox, engine) to sandbox
    }

    private fun image(sandbox: Sandbox): File =
        File(sandbox.root, "shot.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }

    @Test
    fun `a host with no engine is never offered the tool`() {
        val registry = ToolRegistry()

        BuiltinTools.register(registry, tmp.root)

        assertFalse(BuiltinTools.IMAGE_OCR in registry.names())
        assertFalse(BuiltinTools.IMAGE_OCR in BuiltinTools.tiersFor().keys)
    }

    @Test
    fun `an engine puts the tool in the registry with a read-only tier`() {
        val registry = ToolRegistry()
        val engine = OcrEngine { _, _ -> OcrOutcome.Recognized("hello") }

        BuiltinTools.register(registry, tmp.root, hosts = BuiltinHosts(ocr = engine))

        assertTrue(BuiltinTools.IMAGE_OCR in registry.names())
        assertNotNull(registry.get(BuiltinTools.IMAGE_OCR))
        assertEquals(ToolTier.READ_ONLY, BuiltinTools.authorization(engine).tierFor(BuiltinTools.IMAGE_OCR))
    }

    @Test
    fun `a null engine refuses instead of pretending`() = runBlocking {
        val (tool, sandbox) = tool(null)
        image(sandbox)

        val result = tool.execute("""{"path":"shot.png"}""")

        assertTrue(result is ToolResult.Failure)
        assertTrue((result as ToolResult.Failure).message.contains("no OCR engine configured"))
    }

    @Test
    fun `recognised text is returned through the output clamp`() = runBlocking {
        val (tool, sandbox) = tool { file, mime ->
            assertEquals("shot.png", file.name)
            assertEquals("image/png", mime)
            OcrOutcome.Recognized("invoice total 42")
        }
        image(sandbox)

        val result = tool.execute("""{"path":"shot.png"}""")

        assertEquals(ToolResult.Success("invoice total 42"), result)
    }

    @Test
    fun `an engine that runs but finds nothing says so`() = runBlocking {
        val (tool, sandbox) = tool { _, _ -> OcrOutcome.Recognized("  ") }
        image(sandbox)

        val result = tool.execute("""{"path":"shot.png"}""")

        assertEquals(ToolResult.Success("No text was recognised in this image."), result)
    }

    @Test
    fun `engine failures and unavailability are reported as failures`() = runBlocking {
        val (failing, sandbox) = tool { _, _ -> OcrOutcome.Failed("model missing") }
        image(sandbox)
        val failed = failing.execute("""{"path":"shot.png"}""")
        assertTrue(failed is ToolResult.Failure)
        assertTrue((failed as ToolResult.Failure).message.contains("model missing"))

        val (unavailable, _) = tool { _, _ -> OcrOutcome.Unavailable("language data absent") }
        val absent = unavailable.execute("""{"path":"shot.png"}""")
        assertTrue(absent is ToolResult.Failure)
        assertTrue((absent as ToolResult.Failure).message.contains("language data absent"))
    }

    @Test
    fun `a missing file and a non-image are refused before the engine runs`() = runBlocking {
        var calls = 0
        val (tool, sandbox) = tool { _, _ ->
            calls++
            OcrOutcome.Recognized("should not happen")
        }
        File(sandbox.root, "notes.txt").writeText("plain text")

        val missing = tool.execute("""{"path":"gone.png"}""")
        assertTrue(missing is ToolResult.Failure)
        assertTrue((missing as ToolResult.Failure).message.startsWith("no such file"))

        val wrongType = tool.execute("""{"path":"notes.txt"}""")
        assertTrue(wrongType is ToolResult.Failure)
        assertTrue((wrongType as ToolResult.Failure).message.startsWith("not an image"))

        val traversal = tool.execute("""{"path":"../escape.png"}""")
        assertTrue(traversal is ToolResult.Failure)
        assertEquals(0, calls)
    }
}
