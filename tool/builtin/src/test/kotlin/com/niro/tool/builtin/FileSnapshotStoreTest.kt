package com.niro.tool.builtin

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The history is content addressed and bounded; both properties are byte-level claims. */
class FileSnapshotStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun store() = FileSnapshotStore(File(tmp.root, "snapshots"))

    @Test
    fun `the snapshot id is the content digest`() {
        val store = store()
        val content = "hello snapshot".toByteArray()

        val version = store.snapshot("a.txt", content)

        assertEquals(sha256Hex(content), version.id)
        assertEquals(content.size, version.byteSize)
    }

    @Test
    fun `identical content is not stored twice`() {
        val store = store()
        val content = "same".toByteArray()

        store.snapshot("a.txt", content)
        store.snapshot("a.txt", content)

        assertEquals(1, store.versions("a.txt").size)
        assertEquals(1, File(tmp.root, "snapshots/blobs").listFiles()!!.size)
    }

    @Test
    fun `different paths share one blob for the same bytes`() {
        val store = store()
        val content = "shared".toByteArray()

        store.snapshot("a.txt", content)
        store.snapshot("b.txt", content)

        assertEquals(1, File(tmp.root, "snapshots/blobs").listFiles()!!.size)
        assertEquals(1, store.versions("a.txt").size)
        assertEquals(1, store.versions("b.txt").size)
    }

    @Test
    fun `history keeps only the newest twenty versions and deletes the pruned blobs`() {
        val store = store()
        val ids = (1..25).map { index ->
            store.snapshot("a.txt", "version $index".toByteArray()).id
        }

        val kept = store.versions("a.txt").map { it.id }

        assertEquals(20, kept.size)
        assertEquals(ids.takeLast(20), kept)
        ids.take(5).forEach { pruned -> assertNull("pruned blob must be gone", store.content(pruned)) }
        assertEquals(20, File(tmp.root, "snapshots/blobs").listFiles()!!.size)
    }

    @Test
    fun `restore puts the old bytes back atomically`() {
        val store = store()
        val first = store.snapshot("a.txt", "first".toByteArray())
        store.snapshot("a.txt", "second".toByteArray())
        val file = File(tmp.root, "a.txt").apply { writeText("second") }

        assertTrue(store.restore("a.txt", first.id, file))

        assertEquals("first", file.readText())
        assertFalse(File(tmp.root, "a.txt.part").exists())
    }

    @Test
    fun `restore refuses an id that never belonged to the path`() {
        val store = store()
        val other = store.snapshot("other.txt", "content".toByteArray())
        val file = File(tmp.root, "a.txt").apply { writeText("keep me") }

        assertFalse(store.restore("a.txt", other.id, file))
        assertEquals("keep me", file.readText())
    }

    @Test
    fun `a fresh store has no history`() {
        assertTrue(store().versions("nothing.txt").isEmpty())
    }
}
