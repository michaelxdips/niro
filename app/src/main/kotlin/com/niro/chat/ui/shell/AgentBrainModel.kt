package com.niro.chat.ui.shell

import com.niro.chat.ui.modes.LibraryRoutes
import com.niro.chat.ui.settings.NiroSettingsRoutes

/**
 * Routes the Agent Brain hub and the advanced settings rows point at. They are declared here, next
 * to the hub's destination list, because the hub is the only place that navigates to them; the
 * navigation graph registers the same strings.
 */
object NiroAgentBrainRoutes {
    const val MODEL_ROUTING = "settings/model-routing"
    const val PROJECT_RAG = "settings/rag"
    const val LOCAL_MODELS = "settings/local-models"

    /** Every route this model owns, for the wiring test. */
    val owned: Set<String> = linkedSetOf(MODEL_ROUTING, PROJECT_RAG, LOCAL_MODELS)
}

/** The three groups the hub draws, in order. */
enum class AgentBrainSection(val title: String) {
    INSTRUCTIONS("Memory and instructions"),
    SERVERS("Tools and servers"),
    MODELS("Models and knowledge"),
}

/**
 * One row of the Agent Brain hub.
 *
 * The enum is the single place a destination is named, so the hub cannot list a row whose route
 * nobody registered. [route] is compared to the route constants in the wiring test.
 */
enum class AgentBrainDestination(
    val title: String,
    val supporting: String,
    val route: String,
    val section: AgentBrainSection,
) {
    MEMORY(
        title = "Memory",
        supporting = "What the model remembers about you and the work",
        route = NiroSettingsRoutes.MEMORY,
        section = AgentBrainSection.INSTRUCTIONS,
    ),
    SKILLS(
        title = "Skills",
        supporting = "Instruction packs the model can open on demand",
        route = NiroSettingsRoutes.SKILLS,
        section = AgentBrainSection.INSTRUCTIONS,
    ),
    PROMPT_TEMPLATES(
        title = "Prompt templates",
        supporting = "Reusable instructions you insert into a turn",
        route = LibraryRoutes.PROMPT_TEMPLATES,
        section = AgentBrainSection.INSTRUCTIONS,
    ),
    PERSONAS(
        title = "Personas",
        supporting = "A voice and standing instructions per character",
        route = LibraryRoutes.PERSONAS,
        section = AgentBrainSection.INSTRUCTIONS,
    ),
    MCP_SERVERS(
        title = "MCP servers",
        supporting = "Connect remote tools the model may call",
        route = NiroRoutes.MCP,
        section = AgentBrainSection.SERVERS,
    ),
    TOOLS(
        title = "Tools and permissions",
        supporting = "Autonomy, deny rules, and granted approvals",
        route = NiroSettingsRoutes.TOOLS_PERMISSIONS,
        section = AgentBrainSection.SERVERS,
    ),
    MODEL_ROUTING(
        title = "Smart model routing",
        supporting = "Rules that pick a provider and model per prompt",
        route = NiroAgentBrainRoutes.MODEL_ROUTING,
        section = AgentBrainSection.MODELS,
    ),
    PROJECT_RAG(
        title = "Project RAG",
        supporting = "Embedder endpoint and the keyword-only fallback",
        route = NiroAgentBrainRoutes.PROJECT_RAG,
        section = AgentBrainSection.MODELS,
    ),
    LOCAL_MODELS(
        title = "Local models",
        supporting = "GGUF files on this device, off by default",
        route = NiroAgentBrainRoutes.LOCAL_MODELS,
        section = AgentBrainSection.MODELS,
    ),
    ;

    companion object {
        fun inSection(section: AgentBrainSection): List<AgentBrainDestination> =
            entries.filter { it.section == section }
    }
}
