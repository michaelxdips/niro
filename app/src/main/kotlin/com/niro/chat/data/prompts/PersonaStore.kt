package com.niro.chat.data.prompts

import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** A named assistant instruction set the user can turn on for the next turns. */
@Serializable
data class Persona(
    val id: String,
    val name: String,
    val instructions: String,
    val createdAtEpochMs: Long = 0L,
)

const val MAX_PERSONA_INSTRUCTIONS = 8_000
const val MAX_PERSONA_NAME = 60

fun personaProblem(name: String, instructions: String): String? = when {
    name.isBlank() -> "Name is required"
    name.trim().length > MAX_PERSONA_NAME -> "Name must be $MAX_PERSONA_NAME characters or fewer"
    instructions.isBlank() -> "Instructions are required"
    instructions.length > MAX_PERSONA_INSTRUCTIONS ->
        "Instructions must be $MAX_PERSONA_INSTRUCTIONS characters or fewer"
    else -> null
}

/**
 * The text a persona adds to the system prompt, or an empty string for "none".
 *
 * The name is included so the model's answer style stays consistent when the user switches personas,
 * and so the instruction block is attributable if a user inspects the prompt preview later.
 */
fun personaSystemSuffix(persona: Persona?): String {
    if (persona == null) return ""
    val instructions = persona.instructions.trim()
    if (instructions.isEmpty()) return ""
    val name = persona.name.trim()
    return if (name.isEmpty()) instructions else "Persona: $name\n$instructions"
}

/** Personas on disk. Same atomic, plaintext-only rules as prompt templates. */
class PersonaStore(
    private val file: File,
    private val json: Json = Json { prettyPrint = true; ignoreUnknownKeys = true; encodeDefaults = true },
) {

    @Serializable
    private data class Document(
        val version: Int = 1,
        val personas: List<Persona> = emptyList(),
    )

    @Synchronized
    fun all(): List<Persona> = read().personas

    @Synchronized
    fun find(id: String): Persona? = read().personas.firstOrNull { it.id == id }

    @Synchronized
    fun upsert(persona: Persona): Boolean {
        if (personaProblem(persona.name, persona.instructions) != null) return false
        val trimmed = persona.copy(name = persona.name.trim(), instructions = persona.instructions.trim())
        val document = read()
        val next = if (document.personas.any { it.id == trimmed.id }) {
            document.personas.map { if (it.id == trimmed.id) trimmed else it }
        } else {
            document.personas + trimmed
        }
        write(document.copy(personas = next))
        return true
    }

    @Synchronized
    fun remove(id: String): Boolean {
        val document = read()
        val next = document.personas.filterNot { it.id == id }
        if (next.size == document.personas.size) return false
        write(document.copy(personas = next))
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
