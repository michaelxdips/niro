package com.niro.chat.data.canvas

import com.niro.chat.data.artifact.ArtifactSandbox
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Canvas versions on disk. The point of most of these assertions is not that text can be written: it
 * is that versions are append only, live inside the artifact sandbox that already exists, and refuse
 * an id or a size they cannot honour instead of writing something surprising.
 */
class CanvasStoreTest {

    private lateinit var base: File
    private lateinit var store: CanvasStore

    @Before
    fun setUp() {
        base = Files.createTempDirectory("canvas-store").toFile()
        store = CanvasStore(ArtifactSandbox(base))
    }

    @After
    fun tearDown() {
        base.deleteRecursively()
    }

    @Test
    fun `three saves produce v1 v2 v3 and never rewrite an older version`() {
        val one = store.save("notes", "first draft")
        val two = store.save("notes", "second draft")
        val three = store.save("notes", "third draft")

        assertEquals(1, (one as CanvasSaveResult.Saved).version.version)
        assertEquals(2, (two as CanvasSaveResult.Saved).version.version)
        assertEquals(3, (three as CanvasSaveResult.Saved).version.version)
        assertEquals(listOf(1, 2, 3), store.versions("notes"))
        assertEquals("first draft", store.read("notes", 1)!!.text)
        assertEquals("second draft", store.read("notes", 2)!!.text)
        assertEquals("third draft", store.read("notes", 3)!!.text)
        assertEquals(3, store.document("notes")!!.latestVersion)
    }

    @Test
    fun `versions live inside the existing artifact sandbox`() {
        store.save("notes", "hello")

        val expected = File(base, "canvas/notes/v1.txt")
        assertTrue("expected ${expected.path}", expected.isFile)
        assertEquals("hello", expected.readText())
    }

    @Test
    fun `an id that is not a plain slug is refused and writes nothing`() {
        listOf("../escape", "Upper", "with space", "", "a".repeat(64)).forEach { id ->
            val result = store.save(id, "text")
            assertTrue("$id should be refused, got $result", result is CanvasSaveResult.Refused)
        }
        val leftovers = File(base, "canvas").listFiles().orEmpty().filter { it.isDirectory }
        assertTrue("nothing should have been written: $leftovers", leftovers.isEmpty())
    }

    @Test
    fun `an oversized version is refused instead of truncated`() {
        val huge = "x".repeat(CanvasStore.MAX_BYTES + 1)

        val result = store.save("notes", huge)

        assertTrue(result is CanvasSaveResult.Refused)
        assertTrue((result as CanvasSaveResult.Refused).reason.contains("kB"))
        assertTrue(store.versions("notes").isEmpty())
    }

    @Test
    fun `an unknown document has no versions and reads as null`() {
        assertEquals(emptyList<Int>(), store.versions("missing"))
        assertNull(store.read("missing", 1))
        assertNull(store.document("missing"))
        assertEquals(emptyList<String>(), store.documentIds())
    }

    @Test
    fun `a version that was never written reads as null`() {
        store.save("notes", "only one")

        assertNull(store.read("notes", 2))
        assertNull(store.read("notes", 0))
        assertNull(store.read("notes", -1))
    }

    @Test
    fun `document ids lists valid documents in order and ignores stray directories`() {
        store.save("zeta", "z")
        store.save("alpha", "a")
        File(base, "canvas/unrelated").mkdirs()

        assertEquals(listOf("alpha", "zeta"), store.documentIds())
    }
}
