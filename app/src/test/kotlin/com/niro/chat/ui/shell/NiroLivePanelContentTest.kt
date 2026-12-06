package com.niro.chat.ui.shell

import com.niro.chat.data.artifact.Artifact
import com.niro.chat.data.artifact.ArtifactContent
import com.niro.chat.data.artifact.ArtifactKind
import com.niro.tool.builtin.SubagentCard
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class NiroLivePanelContentTest {
    private fun artifact(name: String) = Artifact(
        kind = ArtifactKind.CODE,
        path = name,
        displayName = name,
        byteSize = 1,
        mimeType = "text/plain",
        content = ArtifactContent.Inline("x", "text"),
        toolName = "assistant",
    )

    @Test
    fun `artifact panel chooses selected then latest then empty`() {
        val selected = artifact("selected.txt")
        val latest = artifact("latest.txt")
        assertEquals(NiroLivePanelContent.Artifact(selected), resolveLivePanelContent(NiroLivePanelKind.ARTIFACT, selected, latest))
        assertEquals(NiroLivePanelContent.Artifact(latest), resolveLivePanelContent(NiroLivePanelKind.ARTIFACT, null, latest))
        assertEquals(NiroLivePanelContent.Artifact(null), resolveLivePanelContent(NiroLivePanelKind.ARTIFACT))
    }

    @Test
    fun `latest artifact follows message order and ignores missing or empty rows`() {
        val older = artifact("old.txt")
        val newer = artifact("new.txt")
        val map = linkedMapOf("new" to listOf(newer), "old" to listOf(older), "empty" to emptyList())
        assertEquals(newer, latestArtifactForMessages(listOf("old", "missing", "new", "empty"), map))
        assertEquals(null, latestArtifactForMessages(listOf("missing", "empty"), map))
    }

    @Test
    fun `artifact search reaches older pages and prefers the newest match`() = runTest {
        val older = artifact("older.txt")
        val newer = artifact("newer.txt")
        val pages = mapOf(5 to listOf(3, 4), 3 to listOf(1, 2))
        val artifacts = mapOf(1 to older, 4 to newer)
        val result = latestArtifactAcrossPages(
            loadNewest = { listOf(5, 6) },
            loadBefore = { first -> pages[first].orEmpty() },
            artifactOf = { message -> artifacts[message] },
        )
        assertEquals(newer, result)
    }

    @Test
    fun `artifact search returns empty after all pages have been checked`() = runTest {
        val result = latestArtifactAcrossPages(
            loadNewest = { listOf(3, 4) },
            loadBefore = { first -> if (first == 3) listOf(1, 2) else emptyList() },
            artifactOf = { _: Int -> null },
        )
        assertEquals(null, result)
    }

    @Test
    fun `canvas panel keeps selected document or shows library`() {
        assertEquals(NiroLivePanelContent.Canvas("notes"), resolveLivePanelContent(NiroLivePanelKind.CANVAS, canvasDocumentId = "notes"))
        assertEquals(NiroLivePanelContent.Canvas(null), resolveLivePanelContent(NiroLivePanelKind.CANVAS, canvasDocumentId = "  "))
    }

    @Test
    fun `files panel resolves to files`() {
        assertEquals(NiroLivePanelContent.Files, resolveLivePanelContent(NiroLivePanelKind.FILES))
    }

    @Test
    fun `subagent panel carries live cards including empty list`() {
        val card = SubagentCard("Task", "running", 0, 3, emptyList(), null, true)
        assertEquals(NiroLivePanelContent.Subagents(listOf(card)), resolveLivePanelContent(NiroLivePanelKind.SUBAGENT, subagentCards = listOf(card)))
        assertEquals(NiroLivePanelContent.Subagents(emptyList()), resolveLivePanelContent(NiroLivePanelKind.SUBAGENT))
    }

    @Test
    fun `compare panel resolves to comparison`() {
        assertEquals(NiroLivePanelContent.Compare, resolveLivePanelContent(NiroLivePanelKind.COMPARE))
    }
}
