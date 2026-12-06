package com.niro.chat.ui.settings

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.AltRoute
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.AutoStories
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Face
import androidx.compose.material.icons.filled.FindInPage
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.niro.chat.R
import com.niro.chat.ui.components.NiroDivider
import com.niro.chat.ui.components.NiroRow
import com.niro.chat.ui.shell.AgentBrainDestination
import com.niro.chat.ui.shell.AgentBrainSection
import com.niro.chat.ui.shell.LocalNiroHasNavigationRail

/**
 * The fifth pillar's screen: one place that opens everything about how the agent thinks.
 *
 * The hub is deliberately a list of real destinations. Every row comes from
 * [AgentBrainDestination], and the wiring test pins each route to a registered screen, so the hub
 * cannot grow a row that navigates nowhere.
 */
@Composable
fun AgentBrainHubScreen(
    onOpenRoute: (String) -> Unit,
    onBack: () -> Unit,
    destinations: List<AgentBrainDestination> = AgentBrainDestination.entries,
) {
    val snackbar = remember { SnackbarHostState() }
    SettingsPageScaffold(
        title = stringResource(R.string.niro_pillar_agent_brain),
        onBack = onBack,
        snackbar = snackbar,
        testTag = "agent-brain",
        showBackButton = !LocalNiroHasNavigationRail.current,
    ) {
        AgentBrainSection.entries.forEach { section ->
            val rows = destinations.filter { it.section == section }
            if (rows.isEmpty()) return@forEach
            SettingsGroup(header = stringResource(brainSectionTitleResource(section))) {
                rows.forEachIndexed { index, destination ->
                    if (index > 0) NiroDivider()
                    NiroRow(
                        title = stringResource(brainDestinationTitleResource(destination)),
                        supporting = stringResource(brainDestinationSupportingResource(destination)),
                        leadingIcon = destination.icon(),
                        tonalIconBadge = true,
                        trailingChevron = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        onClick = { onOpenRoute(destination.route) },
                        modifier = Modifier.testTag(
                            "agent-brain.${destination.name.lowercase()}",
                        ),
                    )
                }
            }
        }
    }
}

private fun AgentBrainDestination.icon(): ImageVector = when (this) {
    AgentBrainDestination.MEMORY -> Icons.Filled.Psychology
    AgentBrainDestination.SKILLS -> Icons.Filled.AutoStories
    AgentBrainDestination.PROMPT_TEMPLATES -> Icons.Filled.EditNote
    AgentBrainDestination.PERSONAS -> Icons.Filled.Face
    AgentBrainDestination.MCP_SERVERS -> Icons.Filled.Extension
    AgentBrainDestination.TOOLS -> Icons.Filled.Security
    AgentBrainDestination.MODEL_ROUTING -> Icons.AutoMirrored.Filled.AltRoute
    AgentBrainDestination.PROJECT_RAG -> Icons.Filled.FindInPage
    AgentBrainDestination.LOCAL_MODELS -> Icons.Filled.Memory
}

@StringRes
internal fun brainSectionTitleResource(section: AgentBrainSection): Int = when (section) {
    AgentBrainSection.INSTRUCTIONS -> R.string.niro_brain_instructions
    AgentBrainSection.SERVERS -> R.string.niro_brain_servers
    AgentBrainSection.MODELS -> R.string.niro_brain_models
}

@StringRes
internal fun brainDestinationTitleResource(destination: AgentBrainDestination): Int = when (destination) {
    AgentBrainDestination.MEMORY -> R.string.niro_settings_memory
    AgentBrainDestination.SKILLS -> R.string.niro_settings_skills
    AgentBrainDestination.PROMPT_TEMPLATES -> R.string.niro_settings_prompt_templates
    AgentBrainDestination.PERSONAS -> R.string.niro_settings_personas
    AgentBrainDestination.MCP_SERVERS -> R.string.niro_settings_mcp
    AgentBrainDestination.TOOLS -> R.string.niro_settings_tools
    AgentBrainDestination.MODEL_ROUTING -> R.string.niro_brain_model_routing
    AgentBrainDestination.PROJECT_RAG -> R.string.niro_brain_project_rag
    AgentBrainDestination.LOCAL_MODELS -> R.string.niro_brain_local_models
}

@StringRes
internal fun brainDestinationSupportingResource(destination: AgentBrainDestination): Int = when (destination) {
    AgentBrainDestination.MEMORY -> R.string.niro_settings_memory_description
    AgentBrainDestination.SKILLS -> R.string.niro_settings_skills_description
    AgentBrainDestination.PROMPT_TEMPLATES -> R.string.niro_settings_prompt_templates_description
    AgentBrainDestination.PERSONAS -> R.string.niro_settings_personas_description
    AgentBrainDestination.MCP_SERVERS -> R.string.niro_settings_mcp_description
    AgentBrainDestination.TOOLS -> R.string.niro_settings_tools_description
    AgentBrainDestination.MODEL_ROUTING -> R.string.niro_brain_model_routing_description
    AgentBrainDestination.PROJECT_RAG -> R.string.niro_brain_project_rag_description
    AgentBrainDestination.LOCAL_MODELS -> R.string.niro_brain_local_models_description
}
