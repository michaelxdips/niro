package com.niro.chat

import com.niro.chat.agent.PluginInstallResult
import com.niro.chat.agent.SkillAndPluginRegistry
import com.niro.chat.data.ConversationMetaStore
import com.niro.chat.research.StudyNotebookStore
import com.niro.chat.research.StudySourceKind
import java.io.File
import kotlin.io.path.createTempDirectory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Wave6ProductivityAndExtensionsTest {

    @Test
    fun studyNotebookGeneratesSourceCitedCardsAndSurvivesRestart() {
        val tempRoot = createTempDirectory("niro-study-test").toFile()
        try {
            val file = File(tempRoot, "study-notebooks.json")
            val store = StudyNotebookStore(file)
            val nb = store.createNotebook("Distributed Consensus")
            store.addSource(
                notebookId = nb.notebookId,
                kind = StudySourceKind.PDF,
                locator = "raft.pdf#p4",
                title = "Raft Paper",
                excerpt = "Leader election uses randomized election timeouts to prevent split votes.",
            )
            store.addSource(
                notebookId = nb.notebookId,
                kind = StudySourceKind.WEB,
                locator = "https://raft.github.io/",
                title = "Raft Visualization",
                excerpt = "Followers transition to candidates if no heartbeat arrives before timeout.",
            )
            store.attachAudioOverview(nb.notebookId, relativePath = "audio/raft-summary.mp3", durationSeconds = 180)

            val deck = store.generateStudyCards(nb.notebookId)
            assertEquals(2, deck.size)
            assertTrue(deck.all { it.sourceLocator.isNotBlank() && it.question.isNotBlank() && it.answer.isNotBlank() })

            val reloaded = StudyNotebookStore(file)
            val loadedNb = reloaded.get(nb.notebookId)!!
            assertEquals(2, loadedNb.sources.size)
            assertEquals(2, loadedNb.cards.size)
            assertEquals("audio/raft-summary.mp3", loadedNb.audioAssetPath)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun conversationMetaStorePersistsPinArchiveUnreadAndFindsMessageMatches() {
        val tempRoot = createTempDirectory("niro-conv-meta-test").toFile()
        try {
            val file = File(tempRoot, "conversation-meta.json")
            val store = ConversationMetaStore(file)
            store.setPinned("chat-a", projectId = "proj-1", pinned = true)
            store.setUnread("chat-c", projectId = "proj-2", unread = true)
            store.setProject("chat-d", projectId = "proj-1")
            store.bulkArchiveForProject("proj-1", listOf("chat-a", "chat-d", "chat-c"))

            val reloaded = ConversationMetaStore(file)
            assertTrue(reloaded.metaFor("chat-a").pinned)
            assertTrue(reloaded.metaFor("chat-a").archived)
            assertTrue(reloaded.metaFor("chat-d").archived)
            // Bulk archive scoped to proj-1 must not touch chat-c belonging to proj-2.
            assertFalse(reloaded.metaFor("chat-c").archived)
            assertTrue(reloaded.metaFor("chat-c").unread)

            val matches = reloaded.findMatchingMessages(
                messages = listOf(
                    "m1" to "Initial setup",
                    "m2" to "Configured OAuth PKCE metadata endpoint",
                    "m3" to "Completed OAuth test",
                ),
                query = "OAuth PKCE",
            )
            assertEquals(listOf("m2"), matches)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun skillAndPluginRegistrySupportsVersionRollbackAndRejectsIncompatiblePluginContract() {
        val tempRoot = createTempDirectory("niro-ext-test").toFile()
        try {
            val file = File(tempRoot, "extensions.json")
            val registry = SkillAndPluginRegistry(file, hostContractVersion = "1.0")
            registry.installSkillVersion(
                skillId = "android-audit",
                version = 1,
                scopeProjectId = "proj-alpha",
                permissions = listOf("file_read"),
                instructions = "Read files and report issues.",
            )
            registry.installSkillVersion(
                skillId = "android-audit",
                version = 2,
                scopeProjectId = "proj-alpha",
                permissions = listOf("file_read", "web_search"),
                instructions = "Read files, search docs, report issues.",
            )
            assertEquals(2, registry.activeSkill("android-audit")?.version)

            val rolledBack = registry.rollbackSkill("android-audit")
            assertNotNull(rolledBack)
            assertEquals(1, rolledBack!!.version)

            val badPlugin = registry.installPlugin(
                pluginId = "future-ext",
                displayName = "Future Extension",
                requiredContractVersion = "2.0",
                capabilities = listOf("tool:future_run"),
                permissions = listOf("network"),
            )
            assertTrue(badPlugin is PluginInstallResult.IncompatibleContract)

            val goodPlugin = registry.installPlugin(
                pluginId = "clean-linter",
                displayName = "Clean Linter",
                requiredContractVersion = "1.0",
                capabilities = listOf("tool:lint_check"),
                permissions = listOf("file_read"),
            )
            assertTrue(goodPlugin is PluginInstallResult.Installed)
            assertTrue("tool:lint_check" in registry.enabledCapabilities())

            registry.setPluginEnabled("clean-linter", false)
            assertFalse("tool:lint_check" in registry.enabledCapabilities())

            val reloaded = SkillAndPluginRegistry(file, hostContractVersion = "1.0")
            assertEquals(1, reloaded.activeSkill("android-audit")?.version)
            assertFalse("tool:lint_check" in reloaded.enabledCapabilities())
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}
