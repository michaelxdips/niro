package com.niro.chat.research

import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

@Serializable
enum class StudySourceKind {
    PDF,
    WEB,
    AUDIO,
    NOTE,
}

@Serializable
data class StudySourceItem(
    val sourceId: String,
    val kind: StudySourceKind,
    val locator: String,
    val title: String,
    val excerpt: String,
)

@Serializable
data class StudyCard(
    val cardId: String,
    val question: String,
    val answer: String,
    val sourceLocator: String,
    val sourceTitle: String,
)

@Serializable
data class StudyNotebook(
    val notebookId: String,
    val title: String,
    val sources: List<StudySourceItem> = emptyList(),
    val cards: List<StudyCard> = emptyList(),
    val audioAssetPath: String? = null,
    val audioDurationSeconds: Int? = null,
)

/**
 * Source-grounded Study Notebooks with flashcards, citations, and offline audio metadata (`GAP-038`).
 */
class StudyNotebookStore(
    private val file: File,
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true },
) {
    private val lock = Any()
    private val _notebooks = MutableStateFlow(load())
    val notebooks: StateFlow<List<StudyNotebook>> = _notebooks.asStateFlow()

    fun createNotebook(title: String): StudyNotebook = synchronized(lock) {
        val nb = StudyNotebook(
            notebookId = "nb-" + UUID.randomUUID().toString().take(8),
            title = title.trim(),
        )
        upsert(nb)
        nb
    }

    fun get(notebookId: String): StudyNotebook? = _notebooks.value.firstOrNull { it.notebookId == notebookId }

    fun addSource(
        notebookId: String,
        kind: StudySourceKind,
        locator: String,
        title: String,
        excerpt: String,
    ): StudyNotebook = synchronized(lock) {
        val current = get(notebookId) ?: throw IllegalArgumentException("Unknown notebook '$notebookId'.")
        val item = StudySourceItem(
            sourceId = "src-" + UUID.randomUUID().toString().take(8),
            kind = kind,
            locator = locator.trim(),
            title = title.trim(),
            excerpt = excerpt.trim(),
        )
        val updated = current.copy(sources = current.sources + item)
        upsert(updated)
        updated
    }

    fun attachAudioOverview(notebookId: String, relativePath: String, durationSeconds: Int): StudyNotebook =
        synchronized(lock) {
            val current = get(notebookId) ?: throw IllegalArgumentException("Unknown notebook '$notebookId'.")
            val updated = current.copy(
                audioAssetPath = relativePath.trim(),
                audioDurationSeconds = durationSeconds.coerceAtLeast(1),
            )
            upsert(updated)
            updated
        }

    fun generateStudyCards(notebookId: String): List<StudyCard> = synchronized(lock) {
        val current = get(notebookId) ?: throw IllegalArgumentException("Unknown notebook '$notebookId'.")
        val cards = current.sources.mapIndexed { idx, src ->
            StudyCard(
                cardId = "card-${idx + 1}",
                question = "What key fact does '${src.title}' (${src.kind.name}) establish?",
                answer = src.excerpt,
                sourceLocator = src.locator,
                sourceTitle = src.title,
            )
        }
        val updated = current.copy(cards = cards)
        upsert(updated)
        cards
    }

    private fun upsert(nb: StudyNotebook) {
        val next = (_notebooks.value.filterNot { it.notebookId == nb.notebookId } + nb).takeLast(MAX_NOTEBOOKS)
        _notebooks.value = next
        save(next)
    }

    private fun load(): List<StudyNotebook> {
        if (!file.exists()) return emptyList()
        val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return emptyList()
        return runCatching { json.decodeFromString(ListSerializer(StudyNotebook.serializer()), raw) }
            .getOrDefault(emptyList())
    }

    private fun save(items: List<StudyNotebook>) {
        file.parentFile?.mkdirs()
        val part = File(file.parentFile, file.name + ".part")
        try {
            part.writeText(json.encodeToString(ListSerializer(StudyNotebook.serializer()), items), Charsets.UTF_8)
            try {
                Files.move(part.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(part.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            part.delete()
        }
    }

    companion object {
        private const val MAX_NOTEBOOKS = 50
    }
}
