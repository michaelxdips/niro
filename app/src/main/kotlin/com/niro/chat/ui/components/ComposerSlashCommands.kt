package com.niro.chat.ui.components

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.niro.chat.NiroApplication
import com.niro.chat.data.prompts.PromptTemplate
import com.niro.chat.data.prompts.PromptTemplateStore
import com.niro.chat.data.prompts.TemplateContext
import com.niro.chat.data.prompts.formatTemplateDate
import com.niro.chat.data.prompts.renderPromptTemplate
import com.niro.chat.ui.modes.SlashAction
import com.niro.chat.ui.modes.SlashApplication
import com.niro.chat.ui.modes.SlashCommand
import com.niro.chat.ui.modes.SlashCommands
import com.niro.chat.ui.modes.SlashState
import com.niro.chat.ui.modes.applySlashSelection
import com.niro.chat.ui.modes.slashStateFor
import java.io.File

/**
 * Slash commands for the composer, over the same template library the settings screens edit.
 *
 * The composer is handed a draft string and nothing else, so **the caret is assumed to be at the end
 * of the draft**. A `/` token typed in the middle of an earlier line therefore keeps the popup shut;
 * that is the same rule [slashStateFor] already applies to a caret it can see, and it is the only
 * assumption this class makes about the field.
 *
 * A template command inserts the rendered body, with `{{date}}`, `{{project}}`, `{{clipboard}}` and
 * `{{model}}` substituted by [renderPromptTemplate]. A command whose action the host cannot perform is
 * not listed at all: a row that does nothing when tapped is worse than no row.
 */
class ComposerSlashCommands(
    private val templates: () -> List<PromptTemplate>,
    private val supportedActions: Set<SlashAction> = SlashAction.entries.toSet(),
    private val now: () -> Long = System::currentTimeMillis,
) {

    fun stateFor(draft: String): SlashState = slashStateFor(draft, draft.length, commands())

    fun commands(): List<SlashCommand> = SlashCommands.withTemplates(templates()).filter { command ->
        val action = command.action
        action == null || action in supportedActions
    }

    /**
     * Replaces the token with its insertion text. Null means the command could not be applied (a
     * template with no body, a stale state); the caller must then leave the draft untouched.
     */
    fun apply(
        draft: String,
        state: SlashState,
        project: String? = null,
        clipboard: String? = null,
        model: String? = null,
        command: SlashCommand? = state.selected,
    ): SlashApplication? {
        if (!state.active || command == null || command !in state.items) return null
        val current = stateFor(draft)
        if (current.query != state.query || current.replaceStart != state.replaceStart ||
            current.replaceEnd != state.replaceEnd
        ) return null
        val selectedIndex = current.items.indexOf(command)
        if (selectedIndex < 0) return null
        val context = TemplateContext(
            date = formatTemplateDate(now()),
            project = project,
            clipboard = clipboard,
            model = model,
        )
        val bodies = templates().associate { template ->
            template.id to renderPromptTemplate(template.body, context)
        }
        return applySlashSelection(current.copy(selectedIndex = selectedIndex), draft, bodies)
    }
}

/**
 * Live library first: the controller the settings screens write through, so a template saved a moment
 * ago is invocable without a restart. The file store is the fallback for a preview or a bare test.
 */
@Composable
fun rememberComposerSlashCommands(supportedActions: Set<SlashAction>): ComposerSlashCommands {
    val context = LocalContext.current.applicationContext
    return remember(context, supportedActions) {
        ComposerSlashCommands(
            templates = { libraryTemplates(context) },
            supportedActions = supportedActions,
        )
    }
}

/** `container.promptLibrary` when the real application is present, the on-disk store otherwise. */
fun libraryTemplates(context: Context): List<PromptTemplate> {
    val application = context.applicationContext as? NiroApplication
    if (application != null) {
        return runCatching { application.container.promptLibrary.state.value.templates }
            .getOrElse { PromptTemplateStore(templateFile(context)).all() }
    }
    return PromptTemplateStore(templateFile(context)).all()
}

/** Exactly the file `AppContainer.promptLibrary` reads. */
fun templateFile(context: Context): File = File(context.filesDir, "prompt-templates.json")
