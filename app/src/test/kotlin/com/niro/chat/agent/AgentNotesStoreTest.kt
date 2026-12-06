package com.niro.chat.agent

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** MEMORY.md and USER.md round trip, pin included, and a rewrite leaves no part file behind. */
class AgentNotesStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun store() = AgentNotesStore(File(tmp.root, "agent"))

    @Test
    fun `notes round trip through the markdown file`() {
        val subject = store()
        subject.add(AgentFile.MEMORY, "uses a Pixel")
        subject.add(AgentFile.MEMORY, "prefers dark themes", pinned = true)

        val reopened = AgentNotesStore(File(tmp.root, "agent"))

        assertEquals(
            listOf(AgentNote("uses a Pixel"), AgentNote("prefers dark themes", pinned = true)),
            reopened.read(AgentFile.MEMORY),
        )
    }

    @Test
    fun `memory and user are separate documents`() {
        val subject = store()
        subject.add(AgentFile.MEMORY, "memory note")
        subject.add(AgentFile.USER, "user note")

        assertTrue(File(tmp.root, "agent/MEMORY.md").exists())
        assertTrue(File(tmp.root, "agent/USER.md").exists())
        assertEquals(listOf("memory note"), subject.read(AgentFile.MEMORY).map { it.text })
        assertEquals(listOf("user note"), subject.read(AgentFile.USER).map { it.text })
    }

    @Test
    fun `edit keeps the pin state`() {
        val subject = store()
        subject.add(AgentFile.MEMORY, "old", pinned = true)

        subject.update(AgentFile.MEMORY, 0, "new")

        assertEquals(listOf(AgentNote("new", pinned = true)), subject.read(AgentFile.MEMORY))
    }

    @Test
    fun `pin toggles and delete removes exactly one note`() {
        val subject = store()
        subject.add(AgentFile.MEMORY, "a")
        subject.add(AgentFile.MEMORY, "b")

        subject.togglePin(AgentFile.MEMORY, 1)
        subject.delete(AgentFile.MEMORY, 0)

        assertEquals(listOf(AgentNote("b", pinned = true)), subject.read(AgentFile.MEMORY))
    }

    @Test
    fun `an empty note is refused rather than written as an empty bullet`() {
        val subject = store()
        subject.add(AgentFile.MEMORY, "   ")

        assertTrue(subject.read(AgentFile.MEMORY).isEmpty())
    }

    @Test
    fun `an overlong note is refused and the stored list is unchanged`() {
        val subject = store()
        subject.add(AgentFile.MEMORY, "kept")

        subject.add(AgentFile.MEMORY, "x".repeat(AgentNotesStore.MAX_NOTE_CHARS + 1))

        assertEquals(1, subject.read(AgentFile.MEMORY).size)
    }

    @Test
    fun `a corrupt file reads as empty instead of crashing the settings screen`() {
        val dir = File(tmp.root, "agent").apply { mkdirs() }
        File(dir, "MEMORY.md").writeText("\u0000\u0001 not much of a document")

        assertTrue(store().read(AgentFile.MEMORY).isEmpty())
    }

    @Test
    fun `an out of range index is a no-op`() {
        val subject = store()
        subject.add(AgentFile.MEMORY, "only")

        subject.delete(AgentFile.MEMORY, 5)
        subject.update(AgentFile.MEMORY, 5, "nothing")
        subject.togglePin(AgentFile.MEMORY, 5)

        assertEquals(listOf(AgentNote("only")), subject.read(AgentFile.MEMORY))
    }

    @Test
    fun `a rewrite leaves no part file behind`() {
        val subject = store()
        subject.add(AgentFile.MEMORY, "note")

        assertFalse(File(tmp.root, "agent/MEMORY.md.part").exists())
    }

    @Test
    fun `revision check rejects stale edits even when bullet text is identical`() {
        val subject = store()
        val initial = requireNotNull(subject.addNote(AgentFile.MEMORY, "first note", pinned = false).document)
        val sameTextRewritten = requireNotNull(subject.updateNote(initial, 0, "first note", pinned = false).document)

        val staleUpdate = subject.updateNote(initial, 0, "overwritten", pinned = true)
        assertEquals(NoteChangeStatus.STALE, staleUpdate.status)
        assertEquals(sameTextRewritten.raw, staleUpdate.document?.raw)

        val staleDelete = subject.deleteNote(initial, 0)
        assertEquals(NoteChangeStatus.STALE, staleDelete.status)

        val stalePin = subject.toggleNotePin(initial, 0)
        assertEquals(NoteChangeStatus.STALE, stalePin.status)

        assertEquals(listOf(AgentNote("first note", pinned = false)), subject.read(AgentFile.MEMORY))

        val applied = subject.toggleNotePin(sameTextRewritten, 0)
        assertEquals(NoteChangeStatus.APPLIED, applied.status)
        assertEquals(listOf(AgentNote("first note", pinned = true)), subject.read(AgentFile.MEMORY))
    }

    @Test
    fun `addNote distinguishes invalid input from full document`() {
        val subject = store()
        assertEquals(NoteChangeStatus.INVALID, subject.addNote(AgentFile.MEMORY, "   ", false).status)
        assertEquals(
            NoteChangeStatus.INVALID,
            subject.addNote(AgentFile.MEMORY, "x".repeat(AgentNotesStore.MAX_NOTE_CHARS + 1), false).status,
        )

        repeat(AgentNotesStore.MAX_NOTES) { i ->
            assertEquals(NoteChangeStatus.APPLIED, subject.addNote(AgentFile.MEMORY, "note-$i", false).status)
        }
        assertEquals(NoteChangeStatus.FULL, subject.addNote(AgentFile.MEMORY, "one too many", false).status)
        assertEquals(AgentNotesStore.MAX_NOTES, subject.read(AgentFile.MEMORY).size)
    }
}
