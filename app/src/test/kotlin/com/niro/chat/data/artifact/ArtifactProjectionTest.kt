package com.niro.chat.data.artifact

import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The projection is the only thing deciding whether a tool call produced something the user can open.
 * These tests pin both halves of that answer: a real file is surfaced with the right kind, and a path
 * that exists but is not reachable from the sandbox is refused.
 */
class ArtifactProjectionTest {

    private lateinit var base: File
    private lateinit var root: File
    private lateinit var sandbox: ArtifactSandbox

    @Before
    fun setUp() {
        base = createTempDir("artifact-projection")
        root = File(base, "tool-sandbox").apply { mkdirs() }
        sandbox = ArtifactSandbox(root)
    }

    @After
    fun tearDown() {
        base.deleteRecursively()
    }

    private fun place(relative: String, bytes: ByteArray = "hello".toByteArray()): File {
        val file = File(root, relative)
        file.parentFile?.mkdirs()
        file.writeBytes(bytes)
        return file
    }

    private fun project(toolName: String, output: String, isError: Boolean = false): List<Artifact> =
        projectArtifacts(ArtifactCall(toolName = toolName, output = output, isError = isError), sandbox)

    @Test
    fun `pdf create output yields a pdf artifact with size and display name`() {
        place("docs/report.pdf", ByteArray(2048) { 1 })
        val artifacts = project("pdf_create", "wrote 2048 bytes of PDF to docs/report.pdf")

        assertEquals(1, artifacts.size)
        val artifact = artifacts.single()
        assertEquals(ArtifactKind.PDF, artifact.kind)
        assertEquals("docs/report.pdf", artifact.path)
        assertEquals("report.pdf", artifact.displayName)
        assertEquals(2048L, artifact.byteSize)
        assertEquals("application/pdf", artifact.mimeType)
        assertEquals("pdf_create", artifact.toolName)
        assertTrue(File(requireNotNull(artifact.absolutePath)).isFile)
    }

    @Test
    fun `every kind is recognised from its extension`() {
        val cases = mapOf(
            "a.png" to ArtifactKind.IMAGE,
            "a.html" to ArtifactKind.HTML,
            "a.svg" to ArtifactKind.SVG,
            "a.md" to ArtifactKind.MARKDOWN,
            "a.csv" to ArtifactKind.CSV,
            "a.kt" to ArtifactKind.CODE,
            "a.zip" to ArtifactKind.ARCHIVE,
            "a.bin" to ArtifactKind.OTHER,
        )
        for ((name, kind) in cases) {
            place(name)
            val artifacts = project("file_write", "wrote 5 bytes to $name")
            assertEquals("kind for $name", kind, artifacts.single().kind)
        }
    }

    @Test
    fun `uppercase extension is classified by its lower-case form`() {
        place("SHOUT.PDF")
        assertEquals(ArtifactKind.PDF, project("pdf_create", "wrote 5 bytes of PDF to SHOUT.PDF").single().kind)
    }

    @Test
    fun `a path named but not written is not an artifact`() {
        assertTrue(project("file_write", "wrote 5 bytes to docs/missing.pdf").isEmpty())
    }

    @Test
    fun `image_generate output yields an image artifact in ArtifactStrip`() {
        place("generated/image-123.png", byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47))
        val artifacts = project(
            "image_generate",
            "Generated image saved to generated/image-123.png (4 bytes, image/png).",
        )

        assertEquals(1, artifacts.size)
        val artifact = artifacts.single()
        assertEquals(ArtifactKind.IMAGE, artifact.kind)
        assertEquals("generated/image-123.png", artifact.path)
        assertEquals("image/png", artifact.mimeType)
        assertEquals("image_generate", artifact.toolName)
    }

    @Test
    fun `an error call produces nothing even when the path exists`() {
        place("docs/report.pdf")
        assertTrue(project("pdf_create", "wrote 5 bytes of PDF to docs/report.pdf", isError = true).isEmpty())
    }

    @Test
    fun `a read-only tool does not present the file it read`() {
        place("notes.md")
        assertTrue(project("file_read", "contents of notes.md follow").isEmpty())
    }

    @Test
    fun `traversal outside the sandbox is refused`() {
        File(base, "secret.pdf").writeText("outside") // exists, but one level above the root
        assertTrue(project("file_write", "wrote 7 bytes to ../secret.pdf").isEmpty())
    }

    @Test
    fun `absolute path outside the sandbox is refused`() {
        val outside = File(base, "outside.html").apply { writeText("<html></html>") }
        assertTrue(project("file_write", "wrote 13 bytes to ${outside.absolutePath}").isEmpty())
    }

    @Test
    fun `a directory is not an artifact`() {
        File(root, "folder.pdf").mkdirs()
        assertTrue(project("file_write", "wrote 0 bytes to folder.pdf").isEmpty())
    }

    @Test
    fun `nested paths keep their sandbox-relative form`() {
        place("out/a/b/deep.csv")
        val artifact = project("file_write", "wrote 5 bytes to out/a/b/deep.csv").single()
        assertEquals("out/a/b/deep.csv", artifact.path)
        assertEquals("deep.csv", artifact.displayName)
    }

    @Test
    fun `two calls writing the same file produce one card`() {
        place("report.pdf", ByteArray(10))
        val artifacts = projectArtifacts(
            listOf(
                ArtifactCall("pdf_create", "wrote 10 bytes of PDF to report.pdf"),
                ArtifactCall("file_write", "wrote 10 bytes to report.pdf"),
            ),
            sandbox,
        )
        assertEquals(1, artifacts.size)
    }

    @Test
    fun `several files in one output all appear, in encounter order`() {
        place("one.md")
        place("two.csv")
        val artifacts = projectArtifacts(
            ArtifactCall("archive_unzip", "extracted 2 files into .\nwrote one.md\nthen two.csv"),
            sandbox,
        )
        assertEquals(listOf("one.md", "two.csv"), artifacts.map { it.path })
    }

    @Test
    fun `text reads are bounded and binary is refused`() {
        val text = File(root, "a.md").apply { writeText("x".repeat(64)) }
        val read = readArtifactText(text, maxBytes = 16)
        assertEquals(16, read?.body?.length)
        assertTrue(read?.truncated == true)

        val binary = File(root, "b.bin").apply { writeBytes(byteArrayOf(0, 1, 2, 3)) }
        assertNull(readArtifactText(binary))
        assertNull(readArtifactText(File(root, "gone.txt")))
    }

    @Test
    fun `size label stays short`() {
        assertEquals("812 B", formatArtifactSize(812))
        assertEquals("1 kB", formatArtifactSize(1024))
        assertEquals("1.5 kB", formatArtifactSize(1536))
        assertEquals("2 MB", formatArtifactSize(2L * 1024 * 1024))
    }

    @Test
    fun `kind tables cover the unlisted case`() {
        assertEquals(ArtifactKind.OTHER, artifactKindOf(""))
        assertEquals(ArtifactKind.MARKDOWN, artifactKindOf("md"))
        assertEquals("application/octet-stream", artifactMimeType("weird"))
    }

    private fun createTempDir(prefix: String): File =
        java.nio.file.Files.createTempDirectory(prefix).toFile()
}
