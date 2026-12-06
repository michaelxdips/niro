package com.niro.chat.data.prompts

import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Everything the prompt library screens render. Plain data, no Compose types. */
data class PromptLibraryState(
    val templates: List<PromptTemplate> = emptyList(),
    val personas: List<Persona> = emptyList(),
    val activePersonaId: String? = null,
    val error: String? = null,
    val saves: Map<String, Boolean> = emptyMap(),
    val pendingSaves: Set<String> = emptySet(),
) {
    val activePersona: Persona? get() = personas.firstOrNull { it.id == activePersonaId }
}

/** Which persona shapes the next turn. Persisted separately from the persona bodies. */
class ActivePersonaStore(private val file: File) {

    fun read(): String? {
        if (!file.exists()) return null
        val value = runCatching { file.readText().trim() }.getOrNull() ?: return null
        return value.ifEmpty { null }
    }

    fun write(id: String?) {
        if (id == null) {
            runCatching { file.delete() }
            return
        }
        file.parentFile?.mkdirs()
        file.writeText(id)
    }
}

/**
 * ViewModel-ready CRUD for prompt templates and personas.
 *
 * Storage work runs off the caller's thread; [state] is the single thing a screen collects. Validation
 * failures land in [PromptLibraryState.error] and change nothing on disk.
 */
class PromptLibraryController(
    private val templates: PromptTemplateStore,
    private val personas: PersonaStore,
    private val activePersona: ActivePersonaStore,
    private val scope: CoroutineScope,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    private val now: () -> Long = System::currentTimeMillis,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {

    private val current = MutableStateFlow(
        PromptLibraryState(
            templates = templates.all(),
            personas = personas.all(),
            activePersonaId = activePersona.read(),
        ),
    )

    val state: StateFlow<PromptLibraryState> = current.asStateFlow()

    private fun PromptLibraryState.recordSave(id: String?, ok: Boolean): PromptLibraryState =
        if (id == null) this else copy(
            saves = (saves + (id to ok)).entries.takeLastResults(), pendingSaves = pendingSaves - id,
        )

    private fun Set<Map.Entry<String, Boolean>>.takeLastResults(): Map<String, Boolean> =
        toList().takeLast(32).associate { it.key to it.value }

    fun saveTemplate(id: String?, name: String, body: String, requestId: String? = null) {
        val problem = promptTemplateProblem(name, body)
        if (problem != null) {
            current.update { it.copy(error = problem).recordSave(requestId, false) }
            return
        }
        if (requestId != null) current.update { it.copy(pendingSaves = it.pendingSaves + requestId) }
        scope.launch(dispatcher) {
            val template = PromptTemplate(
                id = id ?: newId(),
                name = name.trim(),
                body = body.trim(),
                createdAtEpochMs = now(),
            )
            val saved = runCatching { templates.upsert(template) }.getOrDefault(false)
            current.update { state -> state.copy(
                templates = if (saved) templates.all() else state.templates,
                error = if (saved) null else "Template could not be saved",
            ).recordSave(requestId, saved) }
        }
    }

    fun deleteTemplate(id: String) {
        scope.launch(dispatcher) {
            templates.remove(id)
            current.value = current.value.copy(templates = templates.all())
        }
    }

    fun savePersona(id: String?, name: String, instructions: String, requestId: String? = null) {
        val problem = personaProblem(name, instructions)
        if (problem != null) {
            current.update { it.copy(error = problem).recordSave(requestId, false) }
            return
        }
        if (requestId != null) current.update { it.copy(pendingSaves = it.pendingSaves + requestId) }
        scope.launch(dispatcher) {
            val persona = Persona(
                id = id ?: newId(),
                name = name.trim(),
                instructions = instructions.trim(),
                createdAtEpochMs = now(),
            )
            val saved = runCatching { personas.upsert(persona) }.getOrDefault(false)
            current.update { state -> state.copy(
                personas = if (saved) personas.all() else state.personas,
                error = if (saved) null else "Persona could not be saved",
            ).recordSave(requestId, saved) }
        }
    }

    fun deletePersona(id: String) {
        scope.launch(dispatcher) {
            personas.remove(id)
            val active = activePersona.read().takeIf { it != id }
            activePersona.write(active)
            current.value = current.value.copy(
                personas = personas.all(),
                activePersonaId = active,
            )
        }
    }

    fun selectPersona(id: String?) {
        scope.launch(dispatcher) {
            val exists = id == null || personas.find(id) != null
            val next = id.takeIf { exists }
            activePersona.write(next)
            current.value = current.value.copy(activePersonaId = next)
        }
    }
}
