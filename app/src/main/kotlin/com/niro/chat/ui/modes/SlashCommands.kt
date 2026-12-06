package com.niro.chat.ui.modes

import com.niro.chat.data.prompts.PromptTemplate

/**
 * Slash command state for the composer, as plain data plus pure transitions.
 *
 * This file owns no UI and no draft state: the composer host keeps `draft` and `cursor`, calls
 * [slashStateFor] after every edit, renders [SlashState.items] in a popup, and applies the chosen
 * command with [applySlashSelection]. That is the whole contract.
 */
enum class SlashAction {
    NEW_CHAT,
    OPEN_SETTINGS,
    OPEN_MODEL_PICKER,
    ATTACH_FILE,
    CLEAR_DRAFT,
    REWIND_LAST,
    FORK_CONVERSATION,
    OPEN_PERSONAS,
    OPEN_TEMPLATES,
}

data class SlashCommand(
    val id: String,
    /** Without the leading slash; [token] adds it. */
    val name: String,
    val description: String,
    val action: SlashAction? = null,
    val templateId: String? = null,
    val argumentHint: String = "",
) {
    val token: String get() = "/$name"
    val needsArguments: Boolean get() = argumentHint.isNotBlank()
}

object SlashCommands {

    /** Commands every session has. Each one maps to an action the host already implements. */
    val builtIn: List<SlashCommand> = listOf(
        SlashCommand("new", "new", "Start a new conversation", SlashAction.NEW_CHAT),
        SlashCommand("clear", "clear", "Clear the draft", SlashAction.CLEAR_DRAFT),
        SlashCommand("model", "model", "Choose the model", SlashAction.OPEN_MODEL_PICKER),
        SlashCommand("attach", "attach", "Attach a file", SlashAction.ATTACH_FILE),
        SlashCommand("rewind", "rewind", "Remove the answer after the last question", SlashAction.REWIND_LAST),
        SlashCommand("fork", "fork", "Copy this conversation into a new one", SlashAction.FORK_CONVERSATION),
        SlashCommand("persona", "persona", "Switch persona", SlashAction.OPEN_PERSONAS),
        SlashCommand("templates", "templates", "Manage prompt templates", SlashAction.OPEN_TEMPLATES),
        SlashCommand("settings", "settings", "Open settings", SlashAction.OPEN_SETTINGS),
    )

    /** Built-ins first, then one insertable command per stored template. */
    fun withTemplates(templates: List<PromptTemplate>): List<SlashCommand> =
        builtIn + templates.map { template ->
            SlashCommand(
                id = "template-${template.id}",
                name = slug(template.name),
                description = "Insert template: ${template.name}",
                templateId = template.id,
            )
        }

    /** "/daily-standup" style token derived from a human name. Never returns an empty string. */
    fun slug(name: String): String {
        val slug = name.trim().lowercase()
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
        return slug.ifEmpty { "template" }
    }
}

data class SlashState(
    val active: Boolean,
    val query: String = "",
    val replaceStart: Int = 0,
    val replaceEnd: Int = 0,
    val items: List<SlashCommand> = emptyList(),
    val selectedIndex: Int = 0,
) {
    val selected: SlashCommand? get() = items.getOrNull(selectedIndex)

    companion object {
        val INACTIVE = SlashState(active = false)
    }
}

/**
 * Detects a command token under the cursor.
 *
 * Active only when the word starts with `/` at the beginning of the draft or after whitespace, so
 * "and/or" and a date like "12/03" never open the popup.
 */
fun slashStateFor(
    text: String,
    cursor: Int,
    commands: List<SlashCommand>,
): SlashState {
    if (text.isEmpty()) return SlashState.INACTIVE
    val position = cursor.coerceIn(0, text.length)
    if (position == 0) return SlashState.INACTIVE

    var start = position
    while (start > 0 && !text[start - 1].isWhitespace()) start--
    if (start >= position || text[start] != '/') return SlashState.INACTIVE

    var end = position
    while (end < text.length && !text[end].isWhitespace()) end++

    val query = text.substring(start + 1, position)
    if (query.contains('\n')) return SlashState.INACTIVE

    val matches = commands
        .filter { it.name.startsWith(query, ignoreCase = true) }
        .sortedBy { if (it.name.equals(query, ignoreCase = true)) 0 else 1 }

    return SlashState(
        active = true,
        query = query,
        replaceStart = start,
        replaceEnd = end,
        items = matches,
        selectedIndex = 0,
    )
}

/** Moves the highlight, wrapping at both ends so a keyboard user never gets stuck. */
fun moveSlashSelection(state: SlashState, delta: Int): SlashState {
    if (!state.active || state.items.isEmpty()) return state
    val count = state.items.size
    val next = ((state.selectedIndex + delta) % count + count) % count
    return state.copy(selectedIndex = next)
}

data class SlashApplication(
    val text: String,
    val cursor: Int,
    val command: SlashCommand,
)

/**
 * Replaces the command token with its insertion text.
 *
 * @param templateBodies rendered template bodies keyed by template id. A template command with no
 *   body is not applied: inserting nothing would look like the command vanished.
 * @return null when the state has no usable selection.
 */
fun applySlashSelection(
    state: SlashState,
    text: String,
    templateBodies: Map<String, String> = emptyMap(),
): SlashApplication? {
    if (!state.active) return null
    val command = state.selected ?: return null
    val replacement = when {
        command.templateId != null -> templateBodies[command.templateId] ?: return null
        command.needsArguments -> command.token + " "
        else -> ""
    }
    val start = state.replaceStart.coerceIn(0, text.length)
    val end = state.replaceEnd.coerceIn(start, text.length)
    val updated = text.replaceRange(start, end, replacement)
    return SlashApplication(updated, (start + replacement.length).coerceIn(0, updated.length), command)
}
