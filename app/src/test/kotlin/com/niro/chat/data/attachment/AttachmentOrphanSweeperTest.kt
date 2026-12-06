package com.niro.chat.data.attachment

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Orphan sweep policy: a file is deleted only when nothing references it **and** it is older than the
 * grace window. The window exists because the reference row is inserted after the bytes; sweeping in
 * that gap would delete a file the user just picked.
 */
class AttachmentOrphanSweeperTest {

    @get:Rule
    val temporary = TemporaryFolder()

    private val now = 1_000_000L
    private val grace = 60_000L

    private fun store() = AttachmentStore(temporary.root)
    private fun sweeper() = AttachmentOrphanSweeper(store(), clock = { now }, graceMs = grace)

    private fun agedFile(name: String, ageMs: Long): File =
        File(temporary.root, name).also { it.setLastModified(now - ageMs) }

    @Test
    fun `unreferenced file inside the grace window is kept`() {
        val stored = store().store("fresh".toByteArray(), "text/plain").getOrThrow()
        agedFile(stored.storedName, ageMs = grace - 1)

        val sweep = sweeper().sweep(referenced = emptySet())

        assertEquals(emptyList<String>(), sweep.deleted)
        assertEquals(1, sweep.keptUnreferenced)
        assertTrue(File(temporary.root, stored.storedName).exists())
    }

    @Test
    fun `unreferenced file older than the window is deleted`() {
        val stored = store().store("stale".toByteArray(), "text/plain").getOrThrow()
        agedFile(stored.storedName, ageMs = grace + 1)

        val sweep = sweeper().sweep(referenced = emptySet())

        assertEquals(listOf(stored.storedName), sweep.deleted)
        assertEquals(0, sweep.keptUnreferenced)
        assertFalse(File(temporary.root, stored.storedName).exists())
    }

    @Test
    fun `referenced file is kept no matter how old it is`() {
        val stored = store().store("kept".toByteArray(), "image/png").getOrThrow()
        agedFile(stored.storedName, ageMs = 10 * grace)

        val sweep = sweeper().sweep(referenced = setOf(stored.storedName))

        assertEquals(emptyList<String>(), sweep.deleted)
        assertEquals(0, sweep.keptUnreferenced)
        assertTrue(File(temporary.root, stored.storedName).exists())
    }

    @Test
    fun `one sweep handles a mix and leaves foreign files alone`() {
        val orphan = store().store("orphan".toByteArray(), "text/plain").getOrThrow()
        val referenced = store().store("referenced".toByteArray(), "text/plain").getOrThrow()
        agedFile(orphan.storedName, ageMs = grace + 1)
        agedFile(referenced.storedName, ageMs = grace + 1)
        val part = File(temporary.root, "${"a".repeat(64)}.png.part").also { it.writeText("half") }
        part.setLastModified(now - 10 * grace)
        val foreign = File(temporary.root, "user-notes.txt").also { it.writeText("mine") }
        foreign.setLastModified(now - 10 * grace)

        val sweep = sweeper().sweep(referenced = setOf(referenced.storedName))

        assertEquals(listOf(orphan.storedName), sweep.deleted)
        assertTrue(part.exists())
        assertTrue(foreign.exists())
        assertTrue(File(temporary.root, referenced.storedName).exists())
    }
}
