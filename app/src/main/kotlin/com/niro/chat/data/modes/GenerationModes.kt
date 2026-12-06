package com.niro.chat.data.modes

import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * How the next turn should be answered.
 *
 * These are *request-shaping* modes, not decoration: [modeInstructions] is appended to the system
 * prompt, so choosing RESEARCH changes the instruction the model receives. The mapping is plain text
 * on purpose, because every provider in this app accepts a system message and none of them shares a
 * reasoning-effort parameter.
 */
enum class ComposerMode(
    val id: String,
    val label: String,
    val description: String,
) {
    FAST("fast", "Fast", "Answer directly, no extra steps"),
    THINKING("thinking", "Thinking", "Reason before answering, then commit"),
    RESEARCH("research", "Research", "Find sources and cite them"),
    AGENT("agent", "Agent", "Use tools and keep working until done"),
    ;

    companion object {
        fun fromId(id: String?): ComposerMode = entries.firstOrNull { it.id == id } ?: FAST

        /** Display order of the mode bar; a single source so UI and tests cannot disagree. */
        val ordered: List<ComposerMode> = listOf(FAST, THINKING, RESEARCH, AGENT)
    }
}

/** Reasoning budget hint. The model sees it as words, the UI shows it as a label. */
enum class ThinkingEffort(val id: String, val label: String, val description: String) {
    MINIMAL("minimal", "Minimal", "One pass, no outline"),
    LOW("low", "Low", "Short outline"),
    MEDIUM("medium", "Medium", "Balanced reasoning"),
    HIGH("high", "High", "Thorough reasoning, slower"),
    MAX("max", "Max", "Deepest reasoning budget"),
    ;

    companion object {
        fun fromId(id: String?): ThinkingEffort = entries.firstOrNull { it.id == id } ?: MEDIUM
        val ordered: List<ThinkingEffort> = listOf(MINIMAL, LOW, MEDIUM, HIGH, MAX)
    }
}

@Serializable
data class ModeSelection(
    val mode: String = ComposerMode.FAST.id,
    val effort: String = ThinkingEffort.MEDIUM.id,
) {
    val composerMode: ComposerMode get() = ComposerMode.fromId(mode)
    val thinkingEffort: ThinkingEffort get() = ThinkingEffort.fromId(effort)

    companion object {
        val DEFAULT = ModeSelection()
    }
}

/**
 * The instruction text a mode adds to the system prompt. Empty for [ComposerMode.FAST], because a
 * mode that claims to be fast should add nothing rather than a paragraph.
 */
fun modeInstructions(selection: ModeSelection): String {
    val mode = selection.composerMode
    if (mode == ComposerMode.FAST) return ""
    val effort = selection.thinkingEffort
    val body = when (mode) {
        ComposerMode.FAST -> ""
        ComposerMode.THINKING -> "Think the problem through before answering. Keep the reasoning out " +
            "of the final answer unless the user asks for it."
        ComposerMode.RESEARCH -> "Research the question with the available search tools. Prefer primary " +
            "sources, and cite every claim that did not come from the conversation."
        ComposerMode.AGENT -> "Work until the task is complete. Use the available tools rather than " +
            "asking the user to run commands, and report the real result of each step."
    }
    return "$body\nReasoning effort: ${effort.label.lowercase()} (${effort.description.lowercase()})."
}

/**
 * Persisted mode selection.
 *
 * Emits its current value immediately, so a composer opened before the first write already knows the
 * stored mode instead of flashing the default.
 */
class GenerationModeStore(
    private val file: File,
    private val json: Json = Json { prettyPrint = true; ignoreUnknownKeys = true; encodeDefaults = true },
) {

    private val current = MutableStateFlow(read())

    val state: StateFlow<ModeSelection> = current.asStateFlow()

    @Synchronized
    fun save(selection: ModeSelection) {
        val sanitized = ModeSelection(selection.composerMode.id, selection.thinkingEffort.id)
        current.value = sanitized
        file.parentFile?.mkdirs()
        val part = File(file.parentFile, "${file.name}.part")
        part.writeText(json.encodeToString(ModeSelection.serializer(), sanitized))
        if (file.exists() && !file.delete()) {
            part.delete()
            return
        }
        part.renameTo(file)
    }

    @Synchronized
    private fun read(): ModeSelection {
        if (!file.exists()) return ModeSelection.DEFAULT
        val raw = runCatching { file.readText() }.getOrNull() ?: return ModeSelection.DEFAULT
        val stored = runCatching { json.decodeFromString<ModeSelection>(raw) }.getOrNull()
            ?: return ModeSelection.DEFAULT
        return ModeSelection(stored.composerMode.id, stored.thinkingEffort.id)
    }
}
