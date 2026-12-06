package com.niro.tool.builtin

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNoException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The sandbox is the only thing standing between a model-supplied string and the user's storage.
 * Every refusal below is a real escape attempt, not a hypothetical.
 */
class SandboxTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun sandbox(): Sandbox = Sandbox.under(tmp.root)

    @Test
    fun `a plain relative path is allowed`() {
        val subject = sandbox()

        val result = subject.resolve("notes/today.txt")

        assertTrue(result is SandboxResolution.Allowed)
        assertTrue((result as SandboxResolution.Allowed).file.path.startsWith(subject.root.canonicalPath))
    }

    @Test
    fun `a traversal component is refused before the filesystem is touched`() {
        val subject = sandbox()

        val result = subject.resolve("../../etc/passwd")

        assertEquals(
            SandboxResolution.Refused("path traversal is not allowed: ../../etc/passwd"),
            result,
        )
    }

    @Test
    fun `a traversal hidden deeper in the path is still refused`() {
        val subject = sandbox()

        assertTrue(subject.resolve("a/b/../../../outside.txt") is SandboxResolution.Refused)
    }

    @Test
    fun `an absolute path is refused`() {
        val subject = sandbox()

        val result = subject.resolve("C:\\Windows\\System32\\drivers\\etc\\hosts")

        assertTrue(result is SandboxResolution.Refused)
        assertTrue((result as SandboxResolution.Refused).reason.contains("absolute"))
    }

    @Test
    fun `a path with a newline is refused`() {
        val subject = sandbox()

        val result = subject.resolve("ok.txt\nforged line")

        assertTrue(result is SandboxResolution.Refused)
        assertTrue((result as SandboxResolution.Refused).reason.contains("control character"))
    }

    @Test
    fun `a symlink pointing outside the sandbox is refused`() {
        val subject = sandbox()
        val outside = File(tmp.root, "outside.txt").apply { writeText("secret") }
        val link = File(subject.root, "sneaky.txt")
        try {
            java.nio.file.Files.createSymbolicLink(link.toPath(), outside.toPath())
        } catch (e: Exception) {
            // Windows needs Developer Mode or elevation to create symlinks; skip rather than lie.
            assumeNoException(e)
        }

        val result = subject.resolve("sneaky.txt")

        assertTrue("symlink escape must be refused", result is SandboxResolution.Refused)
    }

    @Test
    fun `the root itself is allowed and displays as a dot`() {
        val subject = sandbox()

        val result = subject.resolve(".")

        val allowed = result as SandboxResolution.Allowed
        assertEquals(".", subject.displayName(allowed.file))
    }

    @Test
    fun `a blank path is refused`() {
        assertTrue(sandbox().resolve("  ") is SandboxResolution.Refused)
    }
}
