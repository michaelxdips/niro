package com.niro.tool.builtin

import com.niro.core.contracts.ToolResult
import com.niro.core.tools.ToolRegistry
import com.niro.core.tools.ToolTier
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ImageGenerateToolTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val fakePng = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        0x00, 0x00, 0x00, 0x0D,
    )

    private val fakeJpeg = byteArrayOf(
        0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10,
    )

    @Test
    fun `generates into default generated directory and includes revised prompt`() = runBlocking {
        val sandbox = Sandbox.under(tmp.root)
        var captured: ImageGenerationRequest? = null
        val tool = ImageGenerateTool(
            sandbox = sandbox,
            generator = { req ->
                captured = req
                ImageGenerationOutcome.Generated(
                    bytes = fakePng,
                    mimeType = "image/png",
                    revisedPrompt = "a sunlit evergreen atelier",
                )
            },
            now = { 123456789L },
        )

        val result = tool.execute("""{"prompt":"an evergreen studio","size":"1536x1024","quality":"high"}""")

        assertTrue(result is ToolResult.Success)
        val content = (result as ToolResult.Success).content
        assertTrue(content, content.contains("generated/image-123456789-"))
        assertTrue(content, content.contains(".png"))
        assertTrue(content, content.contains("Revised prompt: a sunlit evergreen atelier"))
        assertEquals("an evergreen studio", captured?.prompt)
        assertEquals("1536x1024", captured?.size)
        assertEquals("high", captured?.quality)

        val generatedDir = File(sandbox.root, "generated")
        val written = generatedDir.listFiles()?.single()!!
        assertArrayEquals(fakePng, written.readBytes())
    }

    @Test
    fun `generates to an explicit relative sandbox path and detects jpeg magic bytes`() = runBlocking {
        val sandbox = Sandbox.under(tmp.root)
        val tool = ImageGenerateTool(
            sandbox = sandbox,
            generator = { ImageGenerationOutcome.Generated(fakeJpeg, "image/jpeg") },
        )

        val result = tool.execute("""{"prompt":"mountain sunrise","path":"art/sunrise.jpg"}""")

        assertTrue(result is ToolResult.Success)
        val content = (result as ToolResult.Success).content
        assertTrue(content, content.contains("art/sunrise.jpg"))
        assertArrayEquals(fakeJpeg, File(sandbox.root, "art/sunrise.jpg").readBytes())
    }

    @Test
    fun `rejects invalid inputs, path escapes, missing backend, and non-image payloads`() = runBlocking {
        val sandbox = Sandbox.under(tmp.root)
        var backendCalls = 0
        val tool = ImageGenerateTool(
            sandbox = sandbox,
            generator = {
                backendCalls++
                ImageGenerationOutcome.Generated("not-an-image".toByteArray(), "text/plain")
            },
        )

        assertTrue(ImageGenerateTool(sandbox, null).execute("""{"prompt":"cat"}""") is ToolResult.Failure)
        assertTrue(tool.execute("""{"prompt":"   "}""") is ToolResult.Failure)
        assertTrue(tool.execute("""{"prompt":"cat","size":"huge"}""") is ToolResult.Failure)
        assertTrue(tool.execute("""{"prompt":"cat","quality":"ultra"}""") is ToolResult.Failure)
        assertTrue(tool.execute("""{"prompt":"cat","path":"../escape.png"}""") is ToolResult.Failure)
        assertTrue(tool.execute("""{"prompt":"cat","path":"/sdcard/out.png"}""") is ToolResult.Failure)
        assertTrue(tool.execute("""{"prompt":"cat","path":"out.exe"}""") is ToolResult.Failure)
        assertEquals("validation failures must not invoke backend", 0, backendCalls)

        val badPayload = tool.execute("""{"prompt":"cat"}""")
        assertTrue(badPayload is ToolResult.Failure)
        assertTrue((badPayload as ToolResult.Failure).message.contains("not a supported"))
        assertFalse(File(sandbox.root, "generated").exists())
    }

    @Test
    fun `unavailable and failed backend outcomes return ToolResult Failure`() = runBlocking {
        val sandbox = Sandbox.under(tmp.root)
        val unavailable = ImageGenerateTool(sandbox, { ImageGenerationOutcome.Unavailable("no key") })
        val failed = ImageGenerateTool(sandbox, { ImageGenerationOutcome.Failed("HTTP 400") })

        assertTrue((unavailable.execute("""{"prompt":"cat"}""") as ToolResult.Failure).message.contains("no key"))
        assertTrue((failed.execute("""{"prompt":"cat"}""") as ToolResult.Failure).message.contains("HTTP 400"))
    }

    @Test
    fun `BuiltinTools registers image_generate with CONFIRM tier only when host supplies generator`() {
        val withoutHost = ToolRegistry()
        BuiltinTools.register(withoutHost, tmp.root)
        assertFalse(withoutHost.names().contains(BuiltinTools.IMAGE_GENERATE))

        val withHost = ToolRegistry()
        val generator = ImageGenerator { ImageGenerationOutcome.Unavailable("test") }
        BuiltinTools.register(
            withHost,
            tmp.root,
            hosts = BuiltinHosts(imageGenerator = generator),
        )
        assertTrue(withHost.names().contains(BuiltinTools.IMAGE_GENERATE))
        assertEquals(ToolTier.CONFIRM, BuiltinTools.authorization(imageGenerator = generator).tierFor(BuiltinTools.IMAGE_GENERATE))
    }
}
