package com.niro.chat.ui.settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.niro.chat.R
import com.niro.chat.ui.components.NiroDivider
import com.niro.chat.ui.components.NiroRow
import com.niro.chat.ui.modes.LibraryRoutes
import com.niro.chat.ui.shell.NiroRoutes

/**
 * One row the settings home shows under Advanced. Kept as data so the wiring test can prove every
 * route exists without composing anything.
 */
data class SettingsAdvancedEntry(
    val title: String,
    val supporting: String,
    val route: String,
    val testTag: String,
)

/**
 * Portability, prompt templates and personas used to be reachable only from inside a screen that is
 * already open. These rows put them one tap from Settings.
 */
val settingsAdvancedEntries: List<SettingsAdvancedEntry> = listOf(
    SettingsAdvancedEntry(
        title = "Portability",
        supporting = "Export every conversation, import a GPT or Claude archive",
        route = NiroRoutes.PORTABILITY,
        testTag = "settings.advanced.portability",
    ),
    SettingsAdvancedEntry(
        title = "Prompt templates",
        supporting = "Reusable instructions you insert into a turn",
        route = LibraryRoutes.PROMPT_TEMPLATES,
        testTag = "settings.advanced.prompt-templates",
    ),
    SettingsAdvancedEntry(
        title = "Personas",
        supporting = "A voice and standing instructions per character",
        route = LibraryRoutes.PERSONAS,
        testTag = "settings.advanced.personas",
    ),
)

/**
 * The group the integrator drops into `SettingsHomeScreen`. It owns no navigation: the host passes
 * the route string to its own nav controller, so the same group works from any host.
 */
@Composable
fun SettingsAdvancedEntries(
    onOpenRoute: (String) -> Unit,
    modifier: Modifier = Modifier,
    entries: List<SettingsAdvancedEntry> = settingsAdvancedEntries,
) {
    SettingsGroup(header = stringResource(R.string.niro_settings_advanced)) {
        entries.forEachIndexed { index, entry ->
            if (index > 0) NiroDivider()
            val builtIn = entry in settingsAdvancedEntries
            val title = when {
                builtIn && entry.route == NiroRoutes.PORTABILITY -> stringResource(R.string.niro_settings_portability)
                builtIn && entry.route == LibraryRoutes.PROMPT_TEMPLATES -> stringResource(R.string.niro_settings_prompt_templates)
                builtIn && entry.route == LibraryRoutes.PERSONAS -> stringResource(R.string.niro_settings_personas)
                else -> entry.title
            }
            val description = when {
                builtIn && entry.route == NiroRoutes.PORTABILITY -> stringResource(R.string.niro_settings_portability_description)
                builtIn && entry.route == LibraryRoutes.PROMPT_TEMPLATES -> stringResource(R.string.niro_settings_prompt_templates_description)
                builtIn && entry.route == LibraryRoutes.PERSONAS -> stringResource(R.string.niro_settings_personas_description)
                else -> entry.supporting
            }
            NiroRow(
                title = title,
                supporting = description,
                trailingChevron = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                onClick = { onOpenRoute(entry.route) },
                modifier = modifier.testTag(entry.testTag),
            )
        }
    }
}
