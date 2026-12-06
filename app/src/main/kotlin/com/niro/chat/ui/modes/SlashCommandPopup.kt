package com.niro.chat.ui.modes

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import com.niro.chat.R
import com.niro.chat.ui.theme.NiroMotion
import com.niro.chat.ui.theme.NiroShapeTokens
import com.niro.chat.ui.theme.NiroSpacing
import com.niro.chat.ui.theme.Wave8ComponentSpacing
import com.niro.chat.ui.theme.niroControlBorder
import com.niro.chat.ui.theme.niroFocusRing

/**
 * Slash command popup: a separate surface the host places above the composer.
 *
 * It draws nothing inside the input field and owns no state. [onSelect] receives the command; the
 * host replaces the token with [applySlashSelection] and runs [SlashCommand.action] when present.
 *
 * Every row is a 48dp target named by its token and its description, so a screen reader announces
 * "/fork, Copy this conversation into a new one" instead of a bare word.
 */
@Composable
fun SlashCommandPopup(
    state: SlashState,
    onSelect: (SlashCommand) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!state.active || state.items.isEmpty()) return
    val listState = rememberLazyListState()
    LaunchedEffect(state.selectedIndex, state.items.size) {
        if (state.items.isNotEmpty()) {
            val target = state.selectedIndex.coerceIn(0, state.items.lastIndex)
            if (NiroMotion.reduceMotion) {
                listState.scrollToItem(target)
            } else {
                listState.animateScrollToItem(target)
            }
        }
    }
    val container = MaterialTheme.colorScheme.surfaceContainerHigh
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .niroControlBorder(shape = NiroShapeTokens.field, fill = container)
            .testTag("chat.slash.popup"),
        shape = NiroShapeTokens.field,
        color = container,
        tonalElevation = Wave8ComponentSpacing.slashPopupTonalElevation,
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .heightIn(max = Wave8ComponentSpacing.slashPopupMaxHeight)
                .padding(vertical = NiroSpacing.xs),
        ) {
            itemsIndexed(state.items, key = { _, cmd -> cmd.id }) { index, command ->
                SlashRow(
                    command = command,
                    highlighted = index == state.selectedIndex,
                    onClick = { onSelect(command) },
                )
            }
        }
    }
}

@Composable
private fun SlashRow(command: SlashCommand, highlighted: Boolean, onClick: () -> Unit) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val description = remember(context, configuration, command) { localizedSlashDescription(context, command) }
    val background = if (highlighted) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val tokenColor = if (highlighted) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.primary
    }
    val descColor = if (highlighted) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = NiroSpacing.minTouchTarget)
            .clip(NiroShapeTokens.field)
            .background(background)
            .niroFocusRing(NiroShapeTokens.field)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.sm)
            .semantics(mergeDescendants = true) {
                contentDescription = "${command.token}. $description"
                selected = highlighted
            }
            .testTag("chat.slash.item.${command.id}"),
        verticalArrangement = Arrangement.spacedBy(NiroSpacing.xs),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = command.token,
                style = MaterialTheme.typography.labelLarge,
                color = tokenColor,
                maxLines = 1,
            )
            if (command.needsArguments) {
                Spacer(Modifier.width(NiroSpacing.xs))
                Text(
                    text = command.argumentHint,
                    style = MaterialTheme.typography.labelSmall,
                    color = descColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Text(
            text = description,
            style = MaterialTheme.typography.bodySmall,
            color = descColor,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

internal fun localizedSlashDescription(context: Context, command: SlashCommand): String {
    if (command in SlashCommands.builtIn) {
        val resource = when (command.action) {
            SlashAction.NEW_CHAT -> R.string.niro_slash_new
            SlashAction.CLEAR_DRAFT -> R.string.niro_slash_clear
            SlashAction.OPEN_MODEL_PICKER -> R.string.niro_slash_model
            SlashAction.ATTACH_FILE -> R.string.niro_slash_attach
            SlashAction.REWIND_LAST -> R.string.niro_slash_rewind
            SlashAction.FORK_CONVERSATION -> R.string.niro_slash_fork
            SlashAction.OPEN_PERSONAS -> R.string.niro_slash_persona
            SlashAction.OPEN_TEMPLATES -> R.string.niro_slash_templates
            SlashAction.OPEN_SETTINGS -> R.string.niro_slash_settings
            null -> null
        }
        if (resource != null) return context.getString(resource)
    }
    val prefix = "Insert template: "
    if (command.templateId != null && command.id == "template-${command.templateId}" &&
        command.action == null && command.description.startsWith(prefix) &&
        command.name == SlashCommands.slug(command.description.removePrefix(prefix))
    ) {
        return context.getString(R.string.niro_slash_template_insert, command.description.removePrefix(prefix))
    }
    return command.description
}
