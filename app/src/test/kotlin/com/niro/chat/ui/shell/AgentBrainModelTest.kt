package com.niro.chat.ui.shell

import com.niro.chat.ui.modes.LibraryRoutes
import com.niro.chat.ui.settings.NiroSettingsRoutes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The hub is a list of destinations, so the contract is data: every row names one unique route, and
 * the routes are the ones the navigation graph registers.
 */
class AgentBrainModelTest {

    @Test
    fun theHubHasNineDestinationsWithUniqueRoutes() {
        val destinations = AgentBrainDestination.entries
        assertEquals(9, destinations.size)
        assertEquals(9, destinations.map { it.route }.toSet().size)
        destinations.forEach { destination ->
            assertTrue("blank title for ${destination.name}", destination.title.isNotBlank())
            assertTrue("blank supporting for ${destination.name}", destination.supporting.isNotBlank())
            assertTrue("blank route for ${destination.name}", destination.route.isNotBlank())
        }
    }

    @Test
    fun everyRowPointsAtARouteTheGraphRegisters() {
        val registered = setOf(
            NiroSettingsRoutes.MEMORY,
            NiroSettingsRoutes.SKILLS,
            NiroSettingsRoutes.TOOLS_PERMISSIONS,
            LibraryRoutes.PROMPT_TEMPLATES,
            LibraryRoutes.PERSONAS,
            NiroRoutes.MCP,
            NiroAgentBrainRoutes.MODEL_ROUTING,
            NiroAgentBrainRoutes.PROJECT_RAG,
            NiroAgentBrainRoutes.LOCAL_MODELS,
        )
        assertEquals(
            registered,
            AgentBrainDestination.entries.map { it.route }.toSet(),
        )
        assertTrue(NiroAgentBrainRoutes.owned.all { it in registered })
    }

    @Test
    fun theSectionsCoverEveryRowExactlyOnce() {
        val grouped = AgentBrainSection.entries.flatMap { AgentBrainDestination.inSection(it) }
        assertEquals(AgentBrainDestination.entries.toSet(), grouped.toSet())
        assertEquals(AgentBrainDestination.entries.size, grouped.size)
        AgentBrainSection.entries.forEach { section ->
            assertTrue("empty section ${section.name}", AgentBrainDestination.inSection(section).isNotEmpty())
        }
    }

    @Test
    fun mcpIsARowInsideTheHubNotTheHubItself() {
        val mcp = AgentBrainDestination.entries.single { it.route == NiroRoutes.MCP }
        assertEquals(AgentBrainSection.SERVERS, mcp.section)
        assertTrue(AgentBrainDestination.entries.none { it.route == NiroRoutes.AGENT_BRAIN })
    }

    @Test
    fun theAdvancedRoutesAreDistinctFromTheHub() {
        assertEquals(3, NiroAgentBrainRoutes.owned.size)
        assertTrue(NiroRoutes.AGENT_BRAIN !in NiroAgentBrainRoutes.owned)
        assertTrue(NiroAgentBrainRoutes.MODEL_ROUTING.startsWith("settings/"))
        assertTrue(NiroAgentBrainRoutes.PROJECT_RAG.startsWith("settings/"))
        assertTrue(NiroAgentBrainRoutes.LOCAL_MODELS.startsWith("settings/"))
    }
}
