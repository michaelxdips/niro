package com.niro.core.presentation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Gate B contract: a rejected submission keeps the draft, an accepted one clears it exactly once, and a
 * late acknowledgment for an older submission cannot clear newer text.
 */
class SubmissionLedgerTest {

    @Test
    fun `rejected submission keeps the draft`() {
        val ledger = SubmissionLedger()
        val token = ledger.begin()

        assertEquals(SubmissionLedger.Ack.KEEP_DRAFT, ledger.acknowledge(token, accepted = false))
        assertNull(ledger.pendingToken)
    }

    @Test
    fun `direct acceptance clears the draft exactly once`() {
        val ledger = SubmissionLedger()
        val token = ledger.begin()

        assertEquals(SubmissionLedger.Ack.CLEAR_DRAFT, ledger.acknowledge(token, accepted = true))
        // A second acknowledgment for the same token is stale, so the UI cannot clear twice.
        assertEquals(SubmissionLedger.Ack.STALE, ledger.acknowledge(token, accepted = true))
    }

    @Test
    fun `queued acceptance clears the draft after queue admission`() {
        val ledger = SubmissionLedger()
        val token = ledger.begin()

        assertEquals(
            SubmissionLedger.Ack.CLEAR_DRAFT_QUEUED,
            ledger.acknowledge(token, accepted = true, queued = true),
        )
    }

    @Test
    fun `a late acknowledgment cannot clear a newer draft`() {
        val ledger = SubmissionLedger()
        val first = ledger.begin()
        val second = ledger.begin()

        assertEquals(SubmissionLedger.Ack.STALE, ledger.acknowledge(first, accepted = true))
        assertEquals(second, ledger.pendingToken)
        assertEquals(SubmissionLedger.Ack.CLEAR_DRAFT, ledger.acknowledge(second, accepted = true))
    }

    @Test
    fun `cancelled submission cannot clear the draft later`() {
        val ledger = SubmissionLedger()
        val token = ledger.begin()
        ledger.cancel(token)

        assertEquals(SubmissionLedger.Ack.STALE, ledger.acknowledge(token, accepted = true))
        assertNull(ledger.pendingToken)
    }

    @Test
    fun `chat B submission does not make delayed chat A submission stale`() {
        val ledger = SubmissionLedger()
        val tokenA = ledger.begin("conv-a")
        val tokenB = ledger.begin("conv-b")

        assertEquals(tokenA, ledger.pendingToken("conv-a"))
        assertEquals(tokenB, ledger.pendingToken("conv-b"))

        // B resolves first.
        assertEquals(SubmissionLedger.Ack.CLEAR_DRAFT, ledger.acknowledge("conv-b", tokenB, accepted = true))
        assertNull(ledger.pendingToken("conv-b"))

        // Delayed A acknowledgment must still clear A instead of returning STALE.
        assertEquals(tokenA, ledger.pendingToken("conv-a"))
        assertEquals(SubmissionLedger.Ack.CLEAR_DRAFT, ledger.acknowledge("conv-a", tokenA, accepted = true))
        assertNull(ledger.pendingToken("conv-a"))
    }

    @Test
    fun `migrated new-chat scope keeps pending token intact until resolved`() {
        val ledger = SubmissionLedger()
        val token = ledger.begin("__new_chat__:1")
        ledger.migrate("__new_chat__:1", "conv-created")

        assertNull(ledger.pendingToken("__new_chat__:1"))
        assertEquals(token, ledger.pendingToken("conv-created"))
        assertEquals(
            SubmissionLedger.Ack.CLEAR_DRAFT_QUEUED,
            ledger.acknowledge("conv-created", token, accepted = true, queued = true),
        )
        assertNull(ledger.pendingToken("conv-created"))
    }
}
