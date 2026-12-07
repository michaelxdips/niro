package com.niro.chat

import com.niro.chat.data.EphemeralChatPolicy
import com.niro.chat.data.EphemeralSessionGuard
import com.niro.chat.data.artifact.ArtifactSandbox
import com.niro.chat.data.modes.AgentExecutionProfile
import com.niro.chat.data.modes.AgentProfileAuthorization
import com.niro.chat.data.modes.AgentProfileStore
import com.niro.chat.data.projects.ProjectContextResolver
import com.niro.chat.data.projects.ProjectReferenceStore
import com.niro.chat.data.rag.ProjectDocumentIndexer
import com.niro.core.contracts.ToolEffect
import com.niro.core.contracts.ToolProvider
import com.niro.core.contracts.ToolResult
import com.niro.core.tools.AutonomyMode
import com.niro.core.tools.DenyFirstAuthorization
import com.niro.core.tools.ToolRegistry
import com.niro.core.tools.ToolTier
import java.io.File
import kotlin.io.path.createTempDirectory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Wave5SuperappCoreP1Test {

    @Test
    fun projectDocumentIndexerChunksWithProvenanceInvalidatesOnEditRemovesOnDeleteAndIsolatesProjects() {
        val tempRoot = createTempDirectory("niro-doc-index-test").toFile()
        try {
            val sandbox = ArtifactSandbox.under(tempRoot)
            val refs = ProjectReferenceStore(sandbox)
            val indexer = ProjectDocumentIndexer(
                referenceStore = refs,
                indexFile = File(tempRoot, "project-doc-index.json"),
                chunkSizeChars = 90,
                overlapChars = 20,
            )

            val docA = "Alpha protocol budget baseline verified cleanly across mobile workspaces here today. " +
                "Secondary telemetry marker epsilon remains isolated in Alpha."
            val docB = "Beta workspace notes about typography spacing and calendar integration."
            refs.import("proj-a", "spec.md", docA.toByteArray(Charsets.UTF_8))
            refs.import("proj-b", "notes.md", docB.toByteArray(Charsets.UTF_8))

            val countA = indexer.syncProject("proj-a")
            val countB = indexer.syncProject("proj-b")
            assertTrue(countA >= 2)
            assertEquals(1, countB)

            val hitsA = indexer.search("proj-a", "epsilon telemetry", limit = 5)
            assertEquals(1, hitsA.size)
            val hit = hitsA.first()
            assertEquals("proj-a", hit.projectId)
            assertEquals("spec.md", hit.fileName)
            assertTrue(hit.charEnd > hit.charStart)
            assertTrue(hit.contentHash.isNotBlank())
            val oldHash = hit.contentHash

            // Strict project isolation: Project A terms must never leak into Project B queries.
            assertTrue(indexer.search("proj-b", "epsilon telemetry", limit = 5).isEmpty())

            // Modify file in place -> re-sync must invalidate old hash and drop old content.
            val specFile = File(refs.directory("proj-a"), "spec.md")
            specFile.writeText("Alpha protocol updated cleanly without legacy marker zeta.", Charsets.UTF_8)
            indexer.syncProject("proj-a")
            assertTrue(indexer.search("proj-a", "epsilon", limit = 5).isEmpty())
            val updatedHits = indexer.search("proj-a", "zeta", limit = 5)
            assertEquals(1, updatedHits.size)
            assertTrue(updatedHits.first().contentHash != oldHash)

            // Deleting file removes it from the index on sync.
            assertTrue(refs.remove("proj-a", "spec.md"))
            indexer.syncProject("proj-a")
            assertTrue(indexer.search("proj-a", "zeta", limit = 5).isEmpty())
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun agentProfilePolicyEnforcesStrictReadOnlyPlanModeAcrossLocalAndRunnerTools() {
        val tempRoot = createTempDirectory("niro-profile-test").toFile()
        try {
            val registry = ToolRegistry().apply {
                register(fakeTool("file_read", ToolEffect.READ_ONLY))
                register(fakeTool("runner_git_status", ToolEffect.READ_ONLY))
                register(fakeTool("file_write", ToolEffect.MUTATING))
                register(fakeTool("runner_start_session", ToolEffect.EXTERNAL))
                register(fakeTool("runner_run_tests", ToolEffect.EXTERNAL))
                register(fakeTool("connector_draft_intent", ToolEffect.EXTERNAL))
            }
            val storeFile = File(tempRoot, "agent-profile.json")
            val store = AgentProfileStore(storeFile)
            assertEquals(AgentExecutionProfile.BUILD, store.state.value)

            val baseAuth = DenyFirstAuthorization(
                mode = { AutonomyMode.TRUST_WORKSPACE },
                unattended = setOf("file_read", "runner_git_status"),
            )
            val profiledAuth = AgentProfileAuthorization(
                delegate = baseAuth,
                activeProfile = { store.state.value },
                effectLookup = { name -> registry.get(name)?.effect },
            )

            store.setProfile(AgentExecutionProfile.PLAN)
            assertEquals(AgentExecutionProfile.PLAN, AgentProfileStore(storeFile).state.value)

            // PLAN permits declared READ_ONLY tools via delegate, and denies every non-READ_ONLY or unknown tool.
            assertEquals(ToolTier.READ_ONLY, profiledAuth.decide("file_read", "{}"))
            assertEquals(ToolTier.READ_ONLY, profiledAuth.decide("runner_git_status", "{}"))
            assertEquals(ToolTier.DENIED, profiledAuth.decide("file_write", """{"path":"notes.txt"}"""))
            assertEquals(ToolTier.DENIED, profiledAuth.decide("runner_start_session", """{"prompt":"edit"}"""))
            assertEquals(ToolTier.DENIED, profiledAuth.decide("runner_run_tests", """{"command":"./gradlew test"}"""))
            assertEquals(ToolTier.DENIED, profiledAuth.decide("connector_draft_intent", """{"action":"email"}"""))
            assertEquals(ToolTier.DENIED, profiledAuth.decide("unknown_tool", "{}"))

            // Explicit switch back to BUILD restores underlying authorization behavior.
            store.setProfile(AgentExecutionProfile.BUILD)
            assertEquals(ToolTier.READ_ONLY, profiledAuth.decide("file_write", """{"path":"notes.txt"}"""))
            assertEquals(ToolTier.CONFIRM, profiledAuth.decide("runner_start_session", """{"prompt":"edit"}"""))
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun projectContextResolverDiscoversRootAndSubfolderAgentsMdAndRejectsPathTraversal() {
        val tempRoot = createTempDirectory("niro-context-test").toFile()
        try {
            val outsideSecret = File(tempRoot, "secret.txt").apply {
                writeText("TOP_SECRET_CREDENTIAL", Charsets.UTF_8)
            }
            val workspace = File(tempRoot, "workspace").apply { mkdirs() }
            File(workspace, "AGENTS.md").writeText("Root repo rule: keep tests clean.", Charsets.UTF_8)
            val subDir = File(workspace, "app/feature").apply { mkdirs() }
            File(workspace, "app/AGENTS.md").writeText("App rule: use Material 3 tokens.", Charsets.UTF_8)
            File(subDir, "notes.md").writeText("Feature specification text", Charsets.UTF_8)

            val resolver = ProjectContextResolver()
            val result = resolver.resolveAll(
                rootDir = workspace,
                promptText = "Please inspect @app/feature/notes.md and @app/feature and avoid @../secret.txt plus contact@example.com",
                activeSubpath = "app/feature/notes.md",
            )

            assertEquals(listOf("AGENTS.md", "app/AGENTS.md"), result.instructions.map { it.relativePath })
            assertEquals(2, result.resolvedMentions.size)
            assertEquals("app/feature/notes.md", result.resolvedMentions[0].relativePath)
            assertFalse(result.resolvedMentions[0].isDirectory)
            assertTrue(result.resolvedMentions[0].sizeBytes > 0L)
            assertEquals("app/feature", result.resolvedMentions[1].relativePath)
            assertTrue(result.resolvedMentions[1].isDirectory)

            // Traversal token rejected and email address ignored (not misparsed as a file mention).
            assertEquals(listOf("../secret.txt"), result.rejectedMentions)
            assertTrue(outsideSecret.exists())
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun ephemeralChatPolicyBlocksPersistenceMemoryRagBackupConnectorsAndSummarizesDestinations() {
        val standard = EphemeralSessionGuard.policyFor(ephemeral = false)
        assertFalse(standard.ephemeral)
        assertTrue(standard.persistHistory)
        assertTrue(standard.allowMemoryWrite)
        assertTrue(standard.allowRagIndexing)
        assertTrue(standard.allowBackupExport)
        assertTrue(standard.allowConnectors)

        val ephemeral = EphemeralSessionGuard.policyFor(ephemeral = true)
        assertEquals(EphemeralChatPolicy.EPHEMERAL, ephemeral)
        assertFalse(EphemeralSessionGuard.canPersistHistory(ephemeral))
        assertFalse(EphemeralSessionGuard.canWriteMemory(ephemeral))
        assertFalse(EphemeralSessionGuard.canIndexRag(ephemeral))
        assertFalse(EphemeralSessionGuard.canIncludeInBackup(ephemeral))
        assertFalse(EphemeralSessionGuard.canUseConnectors(ephemeral))

        val ephSummary = EphemeralSessionGuard.summarizeDestinations(
            ephemeral = true,
            providerBaseUrl = "https://api.openai.com/v1",
            activeConnectorUrls = listOf("https://api.github.com"),
            activeRunnerUrl = "https://runner.local:8443",
        )
        assertTrue(ephSummary.ephemeral)
        assertEquals("api.openai.com", ephSummary.providerHost)
        assertTrue(ephSummary.connectorHosts.isEmpty())
        assertNull(ephSummary.runnerHost)

        val stdSummary = EphemeralSessionGuard.summarizeDestinations(
            ephemeral = false,
            providerBaseUrl = "https://api.openai.com/v1",
            activeConnectorUrls = listOf("https://api.github.com"),
            activeRunnerUrl = "https://runner.local:8443",
        )
        assertFalse(stdSummary.ephemeral)
        assertEquals(listOf("api.github.com"), stdSummary.connectorHosts)
        assertEquals("runner.local:8443", stdSummary.runnerHost)
    }

    private fun fakeTool(toolName: String, toolEffect: ToolEffect): ToolProvider = object : ToolProvider {
        override val name: String = toolName
        override val description: String = "fake $toolName"
        override val effect: ToolEffect = toolEffect
        override fun parametersSchema(): String = """{"type":"object"}"""
        override suspend fun execute(argumentsJson: String): ToolResult = ToolResult.Success("ok")
    }
}
