package com.niro.chat.data.prompts

import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Prompt templates on disk. Plain text, atomic replace, no secret ever stored here. */
class PromptTemplateStore(
    private val file: File,
    private val json: Json = Json { prettyPrint = true; ignoreUnknownKeys = true; encodeDefaults = true },
) {

    @Serializable
    private data class Document(
        val version: Int = 1,
        val templates: List<PromptTemplate> = emptyList(),
    )

    @Synchronized
    fun all(): List<PromptTemplate> = read().templates

    @Synchronized
    fun find(id: String): PromptTemplate? = read().templates.firstOrNull { it.id == id }

    /** True when written; false when the name/body is invalid, in which case nothing changes. */
    @Synchronized
    fun upsert(template: PromptTemplate): Boolean {
        if (promptTemplateProblem(template.name, template.body) != null) return false
        val trimmed = template.copy(name = template.name.trim(), body = template.body.trim())
        val document = read()
        val next = if (document.templates.any { it.id == trimmed.id }) {
            document.templates.map { if (it.id == trimmed.id) trimmed else it }
        } else {
            document.templates + trimmed
        }
        write(document.copy(templates = next))
        return true
    }

    @Synchronized
    fun remove(id: String): Boolean {
        val document = read()
        val next = document.templates.filterNot { it.id == id }
        if (next.size == document.templates.size) return false
        write(document.copy(templates = next))
        return true
    }

    private fun read(): Document {
        if (!file.exists()) return Document()
        val raw = runCatching { file.readText() }.getOrNull() ?: return Document()
        return runCatching { json.decodeFromString<Document>(raw) }.getOrElse { Document() }
    }

    private fun write(document: Document) {
        file.parentFile?.mkdirs()
        val encoded = json.encodeToString(Document.serializer(), document)
        val part = File(file.parentFile, "${file.name}.part")
        part.writeText(encoded)
        if (file.exists() && !file.delete()) {
            part.delete()
            return
        }
        part.renameTo(file)
    }
}
