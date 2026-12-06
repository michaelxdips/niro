package com.niro.chat.ui.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The shell's contract without a device: breakpoints, the five pillars, and the guarantee that a
 * pillar cannot point at a route nobody registered.
 */
class NiroShellModelTest {

    @Test
    fun aPhoneStaysCompactBelowSixHundredDp() {
        listOf(0f, 320f, 360f, 411f, 599.9f).forEach { width ->
            assertEquals("width $width", NiroWindowClass.COMPACT, NiroShellModel.windowClass(width))
        }
    }

    @Test
    fun aFoldableGetsTheRailFromSixHundredToEightHundredFortyDp() {
        listOf(600f, 673f, 720f, 800f, 840f).forEach { width ->
            assertEquals("width $width", NiroWindowClass.MEDIUM, NiroShellModel.windowClass(width))
        }
    }

    @Test
    fun aTabletGetsTheTwoPaneAboveEightHundredFortyDp() {
        listOf(840.1f, 1000f, 1280f, 1600f).forEach { width ->
            assertEquals("width $width", NiroWindowClass.EXPANDED, NiroShellModel.windowClass(width))
        }
    }

    @Test
    fun windowClassesOnlyEverGrowWithWidth() {
        val classes = (0..1600 step 10).map { NiroShellModel.windowClass(it.toFloat()).ordinal }
        assertTrue(classes.zipWithNext().all { (a, b) -> b >= a })
    }

    @Test
    fun theThreeWindowClassesUseTheLayoutsTheyClaim() {
        assertTrue(NiroWindowClass.COMPACT.usesDrawer)
        assertTrue(!NiroWindowClass.COMPACT.usesRail)
        assertTrue(NiroWindowClass.MEDIUM.usesRail)
        assertTrue(!NiroWindowClass.MEDIUM.usesTwoPane)
        assertTrue(NiroWindowClass.EXPANDED.usesRail)
        assertTrue(NiroWindowClass.EXPANDED.usesTwoPane)
    }

    @Test
    fun thereAreExactlyFivePillarsWithOneUniqueRouteEach() {
        val pillars = NiroShellModel.installed
        assertEquals(5, pillars.size)
        assertEquals(5, pillars.map { it.route }.toSet().size)
        pillars.forEach { pillar ->
            assertTrue("blank route for ${pillar.name}", pillar.route.isNotBlank())
            assertTrue("blank label for ${pillar.name}", pillar.label.isNotBlank())
            assertTrue("blank supporting text for ${pillar.name}", pillar.supporting.isNotBlank())
        }
    }

    @Test
    fun everyPillarRouteIsRegistered() {
        NiroShellModel.installed.forEach { pillar ->
            assertTrue("${pillar.name} points at an unregistered route ${pillar.route}", pillar.route in NiroRoutes.registered)
        }
    }

    @Test
    fun theWorkspacePillarsMatchTheRegisteredScreens() {
        assertEquals(NiroRoutes.CHAT, NiroPillar.CHATS.route)
        assertEquals(NiroRoutes.PROJECTS, NiroPillar.PROJECTS.route)
        assertEquals(NiroRoutes.FILES, NiroPillar.FILES.route)
        assertEquals(NiroRoutes.TASKS, NiroPillar.TASKS.route)
        assertEquals(NiroRoutes.AGENT_BRAIN, NiroPillar.AGENT_BRAIN.route)
    }

    @Test
    fun theAgentBrainPillarOpensTheHubInsteadOfMcpDirectly() {
        val pillar = NiroPillar.AGENT_BRAIN
        assertEquals("agent-brain", pillar.route)
        assertTrue("the hub must be registered", NiroRoutes.AGENT_BRAIN in NiroRoutes.registered)
        assertTrue("MCP must stay reachable as a row", NiroRoutes.MCP in NiroRoutes.registered)
        assertTrue("the hub is not the MCP screen", NiroRoutes.AGENT_BRAIN != NiroRoutes.MCP)
        assertNotNull(NiroShellModel.pillarForRoute(NiroRoutes.AGENT_BRAIN))
    }

    @Test
    fun theCanvasAndCompareRoutesAreRegisteredOnce() {
        assertEquals("canvas/{documentId}", NiroRoutes.CANVAS)
        assertEquals("compare", NiroRoutes.COMPARE)
        assertTrue(NiroRoutes.CANVAS in NiroRoutes.registered)
        assertTrue(NiroRoutes.CANVAS_ROOT in NiroRoutes.registered)
        assertEquals(com.niro.chat.ui.canvas.NiroCanvasRoutes.ROOT, NiroRoutes.CANVAS_ROOT)
        assertTrue(NiroRoutes.COMPARE in NiroRoutes.registered)
        assertEquals(NiroRoutes.CANVAS, com.niro.chat.ui.canvas.NiroCanvasRoutes.CANVAS)
        assertEquals(NiroRoutes.COMPARE, com.niro.chat.ui.compare.NiroCompareRoutes.COMPARE)
    }

    @Test
    fun everyRouteMapsBackToExactlyOnePillar() {
        NiroShellModel.installed.forEach { pillar ->
            assertEquals(pillar, NiroShellModel.pillarForRoute(pillar.route))
        }
        assertNull(NiroShellModel.pillarForRoute("not-a-route"))
    }

    @Test
    fun theTwoDrawerGroupsCoverEveryPillarOnce() {
        val workspace = NiroShellModel.inGroup(NiroPillarGroup.WORKSPACE)
        val agent = NiroShellModel.inGroup(NiroPillarGroup.AGENT)
        assertEquals(4, workspace.size)
        assertEquals(1, agent.size)
        assertEquals(NiroShellModel.installed.toSet(), (workspace + agent).toSet())
        assertTrue(workspace.none { it in agent })
        assertEquals(NiroPillar.AGENT_BRAIN, agent.single())
    }

    @Test
    fun theLivePanelOffersFiveDistinctKinds() {
        val kinds = NiroLivePanelKind.entries
        assertEquals(5, kinds.size)
        assertEquals(5, kinds.map { it.label }.toSet().size)
        kinds.forEach { assertNotNull(it.label.takeIf { label -> label.isNotBlank() }) }
    }
}
