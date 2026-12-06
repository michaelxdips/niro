package com.niro.chat.agent

import java.io.File
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.UUID

/** The two markdown documents the user and the model both write to. */
enum class AgentFile(val fileName: String, val title: String) {
    MEMORY("MEMORY.md", "Memory"),
    USER("USER.md", "About the user"),
}

/** One note. Pinned notes are always sent; they are the ones the user decided matter. */
data class AgentNote(val text: String, val pinned: Boolean = false)

/** A frozen pair of note lists, ready to be rendered into one prompt. */
data class AgentNotesSnapshot(val memory: List<AgentNote>, val user: List<AgentNote>)

internal class AgentNotesDocument(val file: AgentFile, val path: File, val raw: String?) {
    val notes: List<AgentNote> = raw?.let(AgentNotesStore::parse).orEmpty()
}

internal enum class NoteChangeStatus { APPLIED, STALE, INVALID, FULL, FAILED }
internal data class NoteChange(val status: NoteChangeStatus, val document: AgentNotesDocument? = null)

/**
 * MEMORY.md and USER.md stay readable as markdown: `- text` or `- [pin] text`.
 * A hidden revision makes even a rewrite with identical bullets invalidate old row positions.
 */
class AgentNotesStore(private val dir: File) {
    fun read(file: AgentFile): List<AgentNote> = readDocument(file)?.notes.orEmpty()

    fun write(file: AgentFile, notes: List<AgentNote>): List<AgentNote> =
        change(file) { notes.map { it.copy(text = cleanText(it.text)) }.filter { it.text.isNotEmpty() }.take(MAX_NOTES) }
            .document?.notes.orEmpty()

    fun add(file: AgentFile, text: String, pinned: Boolean = false): List<AgentNote> =
        addNote(file, text, pinned).document?.notes.orEmpty()

    fun update(file: AgentFile, index: Int, text: String): List<AgentNote> =
        change(file) { current ->
            val note = current.getOrNull(index) ?: return@change null
            val clean = cleanText(text).takeIf(::validNote) ?: return@change null
            current.replacing(index, note.copy(text = clean))
        }.document?.notes.orEmpty()

    fun delete(file: AgentFile, index: Int): List<AgentNote> =
        change(file) { it.removing(index) }.document?.notes.orEmpty()

    fun togglePin(file: AgentFile, index: Int): List<AgentNote> =
        change(file) { it.togglingPin(index) }.document?.notes.orEmpty()

    fun snapshot(): AgentNotesSnapshot = AgentNotesSnapshot(read(AgentFile.MEMORY), read(AgentFile.USER))

    internal fun readDocument(file: AgentFile): AgentNotesDocument? = synchronized(lock) {
        runCatching { load(file) }.getOrNull()
    }

    internal fun addNote(file: AgentFile, text: String, pinned: Boolean): NoteChange {
        val clean = cleanText(text)
        if (!validNote(clean)) return NoteChange(NoteChangeStatus.INVALID, readDocument(file))
        return change(file, invalidStatus = NoteChangeStatus.FULL) { current ->
            if (current.size >= MAX_NOTES) null else current + AgentNote(clean, pinned)
        }
    }

    internal fun updateNote(document: AgentNotesDocument, index: Int, text: String, pinned: Boolean): NoteChange =
        change(document.file, document) { current ->
            val clean = cleanText(text)
            if (index in current.indices && validNote(clean)) current.replacing(index, AgentNote(clean, pinned)) else null
        }

    internal fun deleteNote(document: AgentNotesDocument, index: Int): NoteChange =
        change(document.file, document) { it.removing(index) }

    internal fun toggleNotePin(document: AgentNotesDocument, index: Int): NoteChange =
        change(document.file, document) { it.togglingPin(index) }

    private fun load(file: AgentFile): AgentNotesDocument {
        val target = File(dir, file.fileName).canonicalFile
        val raw = try {
            String(Files.readAllBytes(target.toPath()), Charsets.UTF_8)
        } catch (_: NoSuchFileException) {
            null
        }
        return AgentNotesDocument(file, target, raw)
    }

    private fun change(
        file: AgentFile,
        expected: AgentNotesDocument? = null,
        invalidStatus: NoteChangeStatus = NoteChangeStatus.INVALID,
        transform: (List<AgentNote>) -> List<AgentNote>?,
    ): NoteChange = synchronized(lock) {
        val current = readDocument(file) ?: return@synchronized NoteChange(NoteChangeStatus.FAILED)
        if (expected != null && (expected.path != current.path || expected.raw != current.raw)) {
            return@synchronized NoteChange(NoteChangeStatus.STALE, current)
        }
        val next = transform(current.notes) ?: return@synchronized NoteChange(invalidStatus, current)
        val body = buildString {
            append("# ").append(file.title).append('\n')
            append("<!-- Managed by Niro. One note per line. -->\n")
            append("<!-- Revision: ").append(UUID.randomUUID()).append(" -->\n\n")
            next.forEach { note ->
                append("- ")
                if (note.pinned) append("[pin] ")
                if ((!note.pinned && note.text.startsWith(PIN_MARKER)) || note.text.startsWith('\\')) append('\\')
                append(note.text).append('\n')
            }
        }
        val part = File(current.path.parentFile, "${file.fileName}.part")
        try {
            current.path.parentFile?.mkdirs()
            part.writeText(body)
            Files.move(part.toPath(), current.path.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            NoteChange(NoteChangeStatus.APPLIED, AgentNotesDocument(file, current.path, body))
        } catch (_: java.io.IOException) {
            NoteChange(NoteChangeStatus.FAILED, current)
        }
    }

    private fun List<AgentNote>.replacing(index: Int, note: AgentNote): List<AgentNote> =
        toMutableList().apply { set(index, note) }

    private fun List<AgentNote>.removing(index: Int): List<AgentNote>? =
        if (index in indices) toMutableList().apply { removeAt(index) } else null

    private fun List<AgentNote>.togglingPin(index: Int): List<AgentNote>? =
        getOrNull(index)?.let { replacing(index, it.copy(pinned = !it.pinned)) }

    companion object {
        const val MAX_NOTES = 200
        const val MAX_NOTE_CHARS = 4_000

        private const val PIN_MARKER = "[pin]"
        private val lock = Any()
        private fun cleanText(text: String): String = text.trim().replace("\r\n", " ").replace('\r', ' ').replace('\n', ' ')
        private fun validNote(text: String): Boolean = text.length in 1..MAX_NOTE_CHARS

        fun parse(raw: String): List<AgentNote> {
            val managedRevision = raw.lineSequence().take(3).any { it.startsWith("<!-- Revision: ") }
            return raw.lineSequence()
                .map { it.trim() }
                .filter { it.startsWith("- ") }
                .map { it.removePrefix("- ").trim() }
                .map { line ->
                    val pinned = line.startsWith(PIN_MARKER)
                    val text = if (pinned) line.removePrefix(PIN_MARKER).trim() else line
                    AgentNote(if (managedRevision) text.removePrefix("\\") else text, pinned)
                }
                .filter { it.text.isNotEmpty() }
                .toList()
        }
    }
}
