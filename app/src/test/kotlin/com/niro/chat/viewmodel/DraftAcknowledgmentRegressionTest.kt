package com.niro.chat.viewmodel

import com.niro.chat.data.attachment.AttachmentKind
import com.niro.chat.data.attachment.StagedAttachment
import com.niro.core.presentation.SubmissionLedger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fix 1 (GAP-053) regression tests:
 * Acknowledgment must be scoped to conversation/new-draft owner, submission token, and draft revision
 * so delayed admissions never erase post-send edits or fail as STALE when Chat B submits.
 */
class DraftAcknowledgmentRegressionTest {

    private fun image(token: String, name: String = "$token.png") = StagedAttachment(
        kind = AttachmentKind.IMAGE,
        token = token,
        mimeType = "image/png",
        byteSize = 64L,
        sha256 = token,
        storedName = "$token.png",
        displayName = name,
    )

    private fun doc(token: String, name: String = "$token.txt") = StagedAttachment(
        kind = AttachmentKind.DOCUMENT,
        token = token,
        mimeType = "text/plain",
        byteSize = 32L,
        sha256 = token,
        storedName = "$token.txt",
        displayName = name,
        sandboxPath = "inbox/${token.take(8)}-$name",
    )

    @Test
    fun `delayed acknowledgment does not wipe text edited after send`() {
        val ledger = SubmissionLedger()
        val drafts = ChatDraftStore()

        drafts.updateText("conv-a", "First question")
        val submittedRevision = drafts.draftFor("conv-a").revision
        val token = ledger.begin("conv-a")

        // User edits text while admission is still in flight.
        drafts.updateText("conv-a", "First question + follow-up note")

        val ack = ledger.acknowledge("conv-a", token, accepted = true, queued = false)
        assertEquals(SubmissionLedger.Ack.CLEAR_DRAFT, ack)

        val cleared = drafts.acknowledge("conv-a", token, expectedRevision = submittedRevision)
        assertFalse("Ack for stale revision must not clear newer text", cleared)
        assertEquals("First question + follow-up note", drafts.draftFor("conv-a").text)
    }

    @Test
    fun `delayed acknowledgment does not wipe attachments added or changed after send`() {
        val ledger = SubmissionLedger()
        val drafts = ChatDraftStore()
        val docA = doc("sha-a", "a.txt")
        val imgB = image("sha-b", "b.png")

        drafts.updateText("conv-a", "Check attachment")
        drafts.addStaged("conv-a", listOf(docA))
        val submittedRevision = drafts.draftFor("conv-a").revision
        val token = ledger.begin("conv-a")

        // User adds another chip before admission settles.
        drafts.addStaged("conv-a", listOf(imgB))
        assertEquals(SubmissionLedger.Ack.CLEAR_DRAFT, ledger.acknowledge("conv-a", token, accepted = true))
        val cleared = drafts.acknowledge("conv-a", token, expectedRevision = submittedRevision)
        assertFalse(cleared)
        assertEquals("Check attachment", drafts.draftFor("conv-a").text)
        assertEquals(listOf(docA, imgB), drafts.draftFor("conv-a").staged)

        // Removing a chip after send also bumps revision and protects the remaining draft.
        val token2 = ledger.begin("conv-a")
        val rev2 = drafts.draftFor("conv-a").revision
        drafts.removeStaged("conv-a", docA)
        assertEquals(SubmissionLedger.Ack.CLEAR_DRAFT, ledger.acknowledge("conv-a", token2, accepted = true))
        assertFalse(drafts.acknowledge("conv-a", token2, expectedRevision = rev2))
        assertEquals(listOf(imgB), drafts.draftFor("conv-a").staged)
    }

    @Test
    fun `out of order A and B submissions do not make A stale and each clears only its own untouched revision`() {
        val ledger = SubmissionLedger()
        val drafts = ChatDraftStore()
        val imgA = image("sha-a", "a.png")
        val imgB = image("sha-b", "b.png")

        drafts.updateText("conv-a", "Prompt A")
        drafts.addStaged("conv-a", listOf(imgA))
        val revA = drafts.draftFor("conv-a").revision
        val tokenA = ledger.begin("conv-a")

        drafts.updateText("conv-b", "Prompt B")
        drafts.addStaged("conv-b", listOf(imgB))
        val revB = drafts.draftFor("conv-b").revision
        val tokenB = ledger.begin("conv-b")

        // B finishes first while A is still pending.
        assertEquals(SubmissionLedger.Ack.CLEAR_DRAFT, ledger.acknowledge("conv-b", tokenB, accepted = true))
        assertTrue(drafts.acknowledge("conv-b", tokenB, expectedRevision = revB))
        assertEquals("", drafts.draftFor("conv-b").text)
        assertTrue(drafts.draftFor("conv-b").staged.isEmpty())

        // User starts typing a new draft in B before delayed A settles.
        drafts.updateText("conv-b", "Next prompt in B")

        // Delayed A completes cleanly because ledger & revision are scoped per conversation.
        assertEquals(SubmissionLedger.Ack.CLEAR_DRAFT, ledger.acknowledge("conv-a", tokenA, accepted = true))
        assertTrue(drafts.acknowledge("conv-a", tokenA, expectedRevision = revA))
        assertEquals("", drafts.draftFor("conv-a").text)
        assertTrue(drafts.draftFor("conv-a").staged.isEmpty())
        assertEquals("Next prompt in B", drafts.draftFor("conv-b").text)
    }

    @Test
    fun `direct queued and rejected outcomes obey revision and token guarantees`() {
        val ledger = SubmissionLedger()
        val drafts = ChatDraftStore()
        val docA = doc("sha-q", "queued.txt")

        // Rejected keeps draft and attachments.
        drafts.updateText("conv-q", "Keep on reject")
        drafts.addStaged("conv-q", listOf(docA))
        val rev1 = drafts.draftFor("conv-q").revision
        val tReject = ledger.begin("conv-q")
        assertEquals(SubmissionLedger.Ack.KEEP_DRAFT, ledger.acknowledge("conv-q", tReject, accepted = false))
        assertEquals("Keep on reject", drafts.draftFor("conv-q").text)
        assertEquals(listOf(docA), drafts.draftFor("conv-q").staged)

        // Queued clears untouched revision once.
        val tQueued = ledger.begin("conv-q")
        assertEquals(
            SubmissionLedger.Ack.CLEAR_DRAFT_QUEUED,
            ledger.acknowledge("conv-q", tQueued, accepted = true, queued = true),
        )
        assertTrue(drafts.acknowledge("conv-q", tQueued, expectedRevision = rev1))
        assertEquals("", drafts.draftFor("conv-q").text)
        assertTrue(drafts.draftFor("conv-q").staged.isEmpty())
        assertEquals(SubmissionLedger.Ack.STALE, ledger.acknowledge("conv-q", tQueued, accepted = true, queued = true))
    }

    @Test
    fun `unsent new chat migration preserves revision and token across edit before ack`() {
        val ledger = SubmissionLedger()
        val drafts = ChatDraftStore()
        val slot = "__new_chat__:42"

        drafts.updateText(slot, "Initial new chat")
        val submittedRev = drafts.draftFor(slot).revision
        val token = ledger.begin(slot)

        // Conversation row is created for this send.
        drafts.migrateDraft(slot, "conv-created")
        ledger.migrate(slot, "conv-created")

        // User edits text under the newly created conversation before admission ack arrives.
        drafts.updateText("conv-created", "Initial new chat + edit")
        assertEquals(SubmissionLedger.Ack.CLEAR_DRAFT, ledger.acknowledge("conv-created", token, accepted = true))
        assertFalse(drafts.acknowledge("conv-created", token, expectedRevision = submittedRev))
        assertEquals("Initial new chat + edit", drafts.draftFor("conv-created").text)
    }
}
