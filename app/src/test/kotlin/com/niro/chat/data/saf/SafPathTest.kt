package com.niro.chat.data.saf

import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * SAF path and grant rules, which are the only parts of the workspace layer that can be proven on the
 * JVM: a tree URI needs a live content provider. What is proven here is what decides whether anything
 * is ever handed to `DocumentsContract` in the first place.
 */
class SafPathTest {

    @Test
    fun `root is the empty path and a single slash`() {
        assertEquals(SafPath.Check.Ok(emptyList()), SafPath.check(""))
        assertEquals(SafPath.Check.Ok(emptyList()), SafPath.check("/"))
        assertEquals(SafPath.Check.Ok(listOf("docs", "notes.md")), SafPath.check("docs/notes.md"))
    }

    @Test
    fun `traversal and absolute paths are refused before any provider call`() {
        assertTrue(SafPath.check("../secret") is SafPath.Check.Refused)
        assertTrue(SafPath.check("docs/../../secret") is SafPath.Check.Refused)
        assertTrue(SafPath.check("./notes.md") is SafPath.Check.Refused)
        assertTrue(SafPath.check("/sdcard/notes.md") is SafPath.Check.Refused)
        assertTrue(SafPath.check("docs//notes.md") is SafPath.Check.Refused)
    }

    @Test
    fun `control characters and backslashes are refused`() {
        assertTrue(SafPath.check("docs/\nnotes.md") is SafPath.Check.Refused)
        assertTrue(SafPath.check("docs\\notes.md") is SafPath.Check.Refused)
    }

    @Test
    fun `a name longer than the segment limit is refused`() {
        val longName = "a".repeat(SafPath.MAX_SEGMENT_LENGTH + 1)
        assertTrue(SafPath.check(longName) is SafPath.Check.Refused)
    }

    @Test
    fun `a mount is only mounted while its grant is still held`() {
        val mount = SafMount("content://tree/primary%3ADocuments", flags = 3)

        assertEquals(SafMountHealth.NOT_MOUNTED, SafMountStatus.classify(null, setOf(mount.treeUri)))
        assertEquals(SafMountHealth.MOUNTED, SafMountStatus.classify(mount, setOf(mount.treeUri)))
        assertEquals(
            "a persisted URI without a persisted grant is a revoked mount, not an empty one",
            SafMountHealth.PERMISSION_REVOKED,
            SafMountStatus.classify(mount, emptySet()),
        )
    }

    @Test
    fun `a read past the cap is refused instead of buffered`() {
        val overCap = runCatching { readAtMost(ByteArrayInputStream(ByteArray(2_048)), limit = 1_024) }

        assertTrue(overCap.isFailure)
        assertEquals(
            "exactly the cap is allowed",
            1_024,
            readAtMost(ByteArrayInputStream(ByteArray(1_024)), limit = 1_024).size,
        )
    }
}
