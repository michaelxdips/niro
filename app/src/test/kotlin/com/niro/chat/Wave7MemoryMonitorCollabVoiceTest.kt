package com.niro.chat

import com.niro.chat.agent.MemoryNoteWriteOutcome
import com.niro.chat.agent.ScopedMemoryStore
import com.niro.chat.data.EphemeralChatPolicy
import com.niro.chat.data.canvas.ArtifactCollaborationStore
import com.niro.chat.data.canvas.ConnectorCardActionContract
import com.niro.chat.research.DriftSeverity
import com.niro.chat.research.SourceMonitorEngine
import com.niro.chat.voice.VoiceSegmentDraftStore
import java.io.File
import kotlin.io.path.createTempDirectory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Wave7MemoryMonitorCollabVoiceTest {

    @Test
    fun scopedMemoryEnforcesProjectIsolationExpiryApprovalAndEphemeralBlock() {
        val tempRoot = createTempDirectory("niro-scoped-mem-test").toFile()
        try {
            val file = File(tempRoot, "scoped-memory.json")
            val store = ScopedMemoryStore(file)

            val blocked = store.propose(
                projectId = "proj-a",
                content = "Private session secret",
                provenance = "chat-ephemeral",
                expiresAtEpochMs = null,
                policy = EphemeralChatPolicy.EPHEMERAL,
            )
            assertTrue(blocked is MemoryNoteWriteOutcome.BlockedByPolicy)

            val unapproved = (store.propose(
                projectId = "proj-a",
                content = "Pending candidate rule",
                provenance = "chat-1",
                expiresAtEpochMs = null,
                policy = EphemeralChatPolicy.STANDARD,
            ) as MemoryNoteWriteOutcome.Proposed).note
            assertTrue(store.activeNotesForProject("proj-a", nowEpochMs = 1_000L).isEmpty())

            store.approve(unapproved.noteId)
            val expired = (store.propose(
                projectId = "proj-a",
                content = "Short-lived sprint note",
                provenance = "chat-1",
                expiresAtEpochMs = 5_000L,
                policy = EphemeralChatPolicy.STANDARD,
            ) as MemoryNoteWriteOutcome.Proposed).note
            store.approve(expired.noteId)

            val other = (store.propose(
                projectId = "proj-b",
                content = "Project Beta only note",
                provenance = "chat-2",
                expiresAtEpochMs = null,
                policy = EphemeralChatPolicy.STANDARD,
            ) as MemoryNoteWriteOutcome.Proposed).note
            store.approve(other.noteId)

            val atT2000 = store.activeNotesForProject("proj-a", nowEpochMs = 2_000L)
            assertEquals(2, atT2000.size)
            val atT6000 = store.activeNotesForProject("proj-a", nowEpochMs = 6_000L)
            assertEquals(1, atT6000.size)
            assertEquals("Pending candidate rule", atT6000.first().content)
            assertFalse(atT6000.any { it.content.contains("Beta") })

            val reloaded = ScopedMemoryStore(file)
            assertEquals(1, reloaded.activeNotesForProject("proj-a", nowEpochMs = 6_000L).size)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun sourceMonitorClassifiesMaterialDriftLinksImpactedClaimsRespectsCostCapAndUnsubscribe() {
        val tempRoot = createTempDirectory("niro-src-monitor-test").toFile()
        try {
            val file = File(tempRoot, "source-monitors.json")
            val engine = SourceMonitorEngine(file)
            val sub = engine.subscribe(
                url = "https://example.org/spec",
                linkedClaimIds = listOf("claim-1"),
                baselineText = "Latency p95 must stay below 200ms.",
                maxBudgetUsd = 0.02,
            )

            val minor = engine.recordCheck(
                subId = sub.subId,
                newText = "Latency p95 must stay below 200ms! ",
                checkCostUsd = 0.01,
            ).getOrThrow()
            assertEquals(DriftSeverity.MINOR, minor.lastDrift)
            assertTrue(minor.impactedClaimIds.isEmpty())

            val material = engine.recordCheck(
                subId = sub.subId,
                newText = "Breaking change: p95 latency SLA changed to 500ms.",
                checkCostUsd = 0.01,
            ).getOrThrow()
            assertEquals(DriftSeverity.MATERIAL, material.lastDrift)
            assertEquals(listOf("claim-1"), material.impactedClaimIds)

            val overCap = engine.recordCheck(sub.subId, "Another fetch", checkCostUsd = 0.01)
            assertTrue(overCap.isFailure)

            engine.unsubscribe(sub.subId)
            assertFalse(SourceMonitorEngine(file).get(sub.subId)!!.active)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun artifactCollaborationAndConnectorCardContractEnforceRevocation() {
        val tempRoot = createTempDirectory("niro-collab-test").toFile()
        try {
            val store = ArtifactCollaborationStore(File(tempRoot, "artifact-collab.json"))
            store.grantAccess("doc-1", "alice", allowWrite = true)
            store.grantAccess("doc-1", "bob", allowWrite = true)

            assertTrue(store.addComment("doc-1", version = 1, authorId = "alice", body = "Check intro").isSuccess)
            assertTrue(store.addComment("doc-1", version = 1, authorId = "bob", body = "Fix table header").isSuccess)

            store.revokeAccess("doc-1", "bob")
            val denied = store.addComment("doc-1", version = 1, authorId = "bob", body = "Unauthorized edit")
            assertTrue(denied.isFailure)
            assertEquals(2, store.commentsFor("doc-1", version = 1).size)

            val card = ConnectorCardActionContract(
                connectorId = "github",
                actionId = "create_issue_draft",
                title = "Create Issue",
                fields = mapOf("repo" to "niro/app", "title" to "Fix bug"),
                requiresUserConfirmation = true,
            )
            assertTrue(card.validateExecution(revokedConnectors = emptySet()).isSuccess)
            assertTrue(card.validateExecution(revokedConnectors = setOf("github")).isFailure)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun voiceSegmentDraftStorePersistsSegmentsSwitchesLocaleAndEnforcesDurationCap() {
        val tempRoot = createTempDirectory("niro-voice-draft-test").toFile()
        try {
            val file = File(tempRoot, "voice-draft.json")
            val store = VoiceSegmentDraftStore(file, maxTotalDurationMs = 120_000L)
            val s1 = store.appendSegment("First thought", durationMs = 10_000L, localeTag = "en-US").getOrThrow()
            store.setLocale("id-ID")
            store.appendSegment("Langkah kedua", durationMs = 12_000L, localeTag = "id-ID").getOrThrow()
            store.editSegment(s1.segmentId, "First edited thought")

            val overCap = store.appendSegment("Too long clip", durationMs = 110_000L, localeTag = "id-ID")
            assertTrue(overCap.isFailure)

            val reloaded = VoiceSegmentDraftStore(file, maxTotalDurationMs = 120_000L)
            assertEquals("id-ID", reloaded.state.value.activeLocaleTag)
            assertEquals(2, reloaded.state.value.segments.size)
            assertEquals("First edited thought", reloaded.state.value.segments.first().text)
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}
