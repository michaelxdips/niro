package com.niro.chat.ui.shell

import com.niro.chat.ui.drawer.RecencyBucket
import com.niro.chat.ui.drawer.groupConversationsByRecency
import com.niro.chat.ui.theme.FlagshipSplitPane
import com.niro.chat.ui.theme.NiroNavTransitions
import com.niro.chat.ui.theme.clampAndSnapSplitRatio
import com.niro.data.database.ConversationEntity
import java.io.File
import java.util.Calendar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SplitPaneAndDrawerTest {

    @Test
    fun splitPaneRatioClampsAndSnapsDeterministically() {
        assertEquals(FlagshipSplitPane.minRatio, clampAndSnapSplitRatio(-1f), 0.0001f)
        assertEquals(FlagshipSplitPane.maxRatio, clampAndSnapSplitRatio(2f), 0.0001f)
        assertEquals(FlagshipSplitPane.snapMidpoint, clampAndSnapSplitRatio(0.49f), 0.0001f)
        assertEquals(FlagshipSplitPane.snapMidpoint, clampAndSnapSplitRatio(0.52f), 0.0001f)
        assertEquals(0.65f, clampAndSnapSplitRatio(0.65f), 0.0001f)
    }

    @Test
    fun groupConversationsByRecencyAssignsAllChronologicalBuckets() {
        val now = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 3, 14, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val day = 86_400_000L
        fun conv(id: String, updatedAt: Long) = ConversationEntity(
            id = id,
            title = id,
            createdAtEpochMs = updatedAt,
            updatedAtEpochMs = updatedAt,
            selectedBranchId = null,
            projectId = null,
        )
        val entries = listOf(
            conv("today", now - 60_000L),
            conv("yesterday", now - day),
            conv("week", now - 4 * day),
            conv("older", now - 20 * day),
        )
        val grouped = groupConversationsByRecency(entries, now)
        assertEquals(
            listOf(RecencyBucket.TODAY, RecencyBucket.YESTERDAY, RecencyBucket.WEEK, RecencyBucket.OLDER),
            grouped.map { it.first },
        )
        assertEquals("today", grouped[0].second.single().id)
        assertEquals("older", grouped[3].second.single().id)
    }

    @Test
    fun compactDrawerDoesNotNestSecondModalDrawerSheetInMainActivityOrShell() {
        val start = File(System.getProperty("user.dir")).absoluteFile
        val mainRoot = generateSequence(start) { it.parentFile }
            .map { File(it, "app/src/main/kotlin/com/niro/chat") }
            .first { it.isDirectory }
        val mainActivity = mainRoot.resolve("MainActivity.kt").readText()
        assertTrue(
            "MainActivity must pass wrapInSheet = false to ConversationDrawerContent",
            mainActivity.contains("wrapInSheet = false"),
        )
        assertFalse(
            "NiroWorkspaceShell compactDrawer must not double-bound or wrap extra inside verticalScroll",
            mainRoot.resolve("ui/shell/NiroWorkspaceShell.kt").readText().contains("verticalScroll("),
        )
        assertTrue(
            "NiroWorkspaceShell must provide LocalNiroHasNavigationRail for rail/sidebar workspaces",
            mainRoot.resolve("ui/shell/NiroWorkspaceShell.kt").readText().contains("LocalNiroHasNavigationRail provides true"),
        )
        val chatSurface = mainRoot.resolve("ui/chat/ChatSurface.kt").readText()
        assertTrue(
            "ChatSurface must pass thinkingEffort and onOpenEffortSheet into ComposerBar",
            chatSurface.contains("thinkingEffort = modeSelection.thinkingEffort") &&
                chatSurface.contains("onOpenEffortSheet = { effortSheetOpen = true }"),
        )
        assertTrue(NiroNavTransitions.isPillarRoute(NiroRoutes.AGENT_BRAIN))
    }

    @Test
    fun livePanelOnlyAppearsOnChatRoute() {
        assertTrue(isLivePanelRoute(NiroRoutes.CHAT))
        assertFalse(isLivePanelRoute(NiroRoutes.PROJECTS))
        assertFalse(isLivePanelRoute(NiroRoutes.FILES))
        assertFalse(isLivePanelRoute(NiroRoutes.TASKS))
        assertFalse(isLivePanelRoute(NiroRoutes.AGENT_BRAIN))
        assertFalse(isLivePanelRoute("settings"))
        assertFalse(isLivePanelRoute(NiroRoutes.MCP))
    }
}
