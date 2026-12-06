package com.niro.chat.data.artifact

import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The guard every artifact read/share/save goes through. Each refusal here is a real path shape. */
class ArtifactSandboxTest {

    private lateinit var base: File
    private lateinit var sandbox: ArtifactSandbox

    @Before
    fun setUp() {
        base = java.nio.file.Files.createTempDirectory("artifact-sandbox").toFile()
        sandbox = ArtifactSandbox(File(base, ArtifactSandbox.DIR_NAME).apply { mkdirs() })
    }

    @After
    fun tearDown() {
        base.deleteRecursively()
    }

    private fun allowed(path: String): File? =
        (sandbox.resolve(path) as? ArtifactResolution.Allowed)?.file

    private fun refusal(path: String): String? =
        (sandbox.resolve(path) as? ArtifactResolution.Refused)?.reason

    @Test
    fun `a relative path inside the root resolves`() {
        val file = File(sandbox.root, "docs/report.pdf").apply {
            parentFile?.mkdirs()
            writeText("x")
        }
        assertEquals(file.canonicalFile, allowed("docs/report.pdf"))
        assertEquals("docs/report.pdf", sandbox.relative(file))
        assertEquals("docs/report.pdf", sandbox.displayName(file))
    }

    @Test
    fun `a missing file resolves for containment but not as a file`() {
        assertNotNull(allowed("later.txt"))
        assertTrue(sandbox.file("later.txt") is ArtifactResolution.Refused)
    }

    @Test
    fun `blank and control characters are refused`() {
        assertNotNull(refusal(""))
        assertNotNull(refusal("a\nb.txt"))
        assertNotNull(refusal("a\u0000b.txt"))
    }

    @Test
    fun `traversal is refused literally and with mixed separators`() {
        assertNotNull(refusal("../outside.pdf"))
        assertNotNull(refusal("docs/../../outside.pdf"))
        assertNotNull(refusal("docs\\..\\..\\outside.pdf"))
    }

    @Test
    fun `absolute and colon-bearing paths are refused`() {
        assertNotNull(refusal("/etc/passwd"))
        assertNotNull(refusal("\\windows\\win.ini"))
        assertNotNull(refusal("C:\\Windows\\win.ini"))
        assertNotNull(refusal("file:///etc/passwd"))
        assertNotNull(refusal("content://media/external/file/1"))
    }

    @Test
    fun `the root itself is not a file`() {
        assertNotNull(refusal("."))
        assertNotNull(refusal(""))
    }

    @Test
    fun `a directory is accepted for containment but refused as a file`() {
        File(sandbox.root, "folder").mkdirs()
        assertNotNull(allowed("folder"))
        assertTrue(sandbox.file("folder") is ArtifactResolution.Refused)
    }

    @Test
    fun `a sibling directory with the root name as prefix is outside`() {
        val sibling = File(base, ArtifactSandbox.DIR_NAME + "-evil").apply { mkdirs() }
        val victim = File(sibling, "secret.pdf").apply { writeText("x") }
        // The only way to name it is to escape the root; the literal check has to stop it.
        assertNotNull(refusal("../${sibling.name}/secret.pdf"))
        assertNull(sandbox.relative(victim))
    }

    @Test
    fun `outside files have no relative name`() {
        val outside = File(base, "outside.pdf").apply { writeText("x") }
        assertNull(sandbox.relative(outside))
    }

    @Test
    fun `under points at the directory the tools write to`() {
        val filesDir = File(base, "files").apply { mkdirs() }
        val created = ArtifactSandbox.under(filesDir)
        assertEquals(File(filesDir, "tool-sandbox").canonicalFile, created.root.canonicalFile)
        assertTrue(created.root.isDirectory)
    }
}
