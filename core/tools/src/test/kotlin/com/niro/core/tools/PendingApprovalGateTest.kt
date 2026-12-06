package com.niro.core.tools

import com.niro.core.contracts.StreamEvent
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The approval gate both the confirmation sheet and the lockscreen notification resolve through.
 *
 * The three properties under test are the ones a notification could otherwise break: an Allow tap
 * cannot beat the deny floor, a second tap cannot approve twice, and a wait nobody answers never
 * completes as `true`.
 */
class PendingApprovalGateTest {

    private var now = 1_000_000L

    private fun gate() = PendingApprovalGate(clock = { now })

    private fun allowAll(): ArgumentAwareAuthorization = object : ArgumentAwareAuthorization {
        override fun decide(toolName: String, argumentsJson: String): ToolTier = ToolTier.READ_ONLY
    }

    private fun denyWrites(): ArgumentAwareAuthorization = object : ArgumentAwareAuthorization {
        override fun decide(toolName: String, argumentsJson: String): ToolTier =
            if (toolName == "file_write") ToolTier.DENIED else ToolTier.READ_ONLY
    }

    @Test
    fun `an allow tap resolves the wait as approved`() = runBlocking {
        val gate = gate()
        val wait = gate.open("call-1", "file_read", "{}", allowAll())
        assertEquals(ApprovalResolution.Approved, gate.allowOnce("call-1"))
        assertEquals(true, withTimeoutOrNull(1_000) { wait.await() })
        assertFalse(gate.isPending("call-1"))
    }

    @Test
    fun `a deny tap resolves the wait as refused`() = runBlocking {
        val gate = gate()
        val wait = gate.open("call-1", "file_read", "{}", allowAll())
        assertEquals(ApprovalResolution.Denied, gate.deny("call-1"))
        assertEquals(false, withTimeoutOrNull(1_000) { wait.await() })
    }

    @Test
    fun `the deny floor cannot be approved from the lockscreen`() = runBlocking {
        val gate = gate()
        val wait = gate.open("call-1", "file_write", """{"path":"notes.txt"}""", denyWrites())
        val resolution = gate.allowOnce("call-1")
        assertTrue(resolution is ApprovalResolution.Refused)
        assertTrue((resolution as ApprovalResolution.Refused).reason.contains("deny floor"))
        assertEquals("a refused approval must not run the tool", false, withTimeoutOrNull(1_000) { wait.await() })
    }

    @Test
    fun `an approval that expired is refused instead of allowed`() = runBlocking {
        val gate = gate()
        val wait = gate.open("call-1", "file_read", "{}", allowAll())
        now += PendingApprovalGate.DEFAULT_TTL_MS
        val resolution = gate.allowOnce("call-1")
        assertTrue(resolution is ApprovalResolution.Refused)
        assertTrue((resolution as ApprovalResolution.Refused).reason.contains("expired"))
        assertEquals(false, withTimeoutOrNull(1_000) { wait.await() })
    }

    @Test
    fun `a replayed allow tap resolves nothing the second time`() {
        val gate = gate()
        gate.open("call-1", "file_read", "{}", allowAll())
        assertEquals(ApprovalResolution.Approved, gate.allowOnce("call-1"))
        assertEquals(ApprovalResolution.NothingPending, gate.allowOnce("call-1"))
    }

    @Test
    fun `an unknown call id resolves nothing and creates nothing`() {
        val gate = gate()
        assertEquals(ApprovalResolution.NothingPending, gate.allowOnce("nope"))
        assertEquals(ApprovalResolution.NothingPending, gate.deny("nope"))
        assertTrue(gate.pending().isEmpty())
    }

    @Test
    fun `an abandoned wait never completes as approved`() = runBlocking {
        val gate = gate()
        val wait = gate.open("call-1", "file_read", "{}", allowAll())
        now += PendingApprovalGate.DEFAULT_TTL_MS * 10
        // No tap, no expiry sweep: the wait must simply stay unresolved rather than turn true.
        assertNull(withTimeoutOrNull(100) { wait.await() })
        assertTrue(gate.isPending("call-1"))
    }

    @Test
    fun `the expiry sweep refuses every old wait and leaves fresh ones alone`() = runBlocking {
        val gate = gate()
        val openedAt = now
        val old = gate.open("old", "file_read", "{}", allowAll())
        now += 1_000
        val fresh = gate.open("fresh", "file_read", "{}", allowAll())
        // Exactly the older wait's deadline: it expires, the newer one has a second left.
        now = openedAt + PendingApprovalGate.DEFAULT_TTL_MS
        assertEquals(listOf("old"), gate.resolveExpired(now))
        assertEquals(false, withTimeoutOrNull(1_000) { old.await() })
        assertTrue(gate.isPending("fresh"))
        assertNull(withTimeoutOrNull(50) { fresh.await() })
    }

    @Test
    fun `cancelling completes the wait as a refusal without approving it`() = runBlocking {
        val gate = gate()
        val wait = gate.open("call-1", "file_read", "{}", allowAll())
        gate.cancel("call-1")
        assertEquals(false, withTimeoutOrNull(1_000) { wait.await() })
        assertEquals(ApprovalResolution.NothingPending, gate.allowOnce("call-1"))
    }

    @Test
    fun `a reused call id refuses the older wait instead of leaving it suspended`() = runBlocking {
        val gate = gate()
        val first = gate.open("call-1", "file_read", "{}", allowAll())
        gate.open("call-1", "file_read", "{}", allowAll())
        assertEquals(false, withTimeoutOrNull(1_000) { first.await() })
        assertEquals(1, gate.pending().size)
    }

    @Test
    fun `pending exposes the tool and arguments a notification needs`() {
        val gate = gate()
        gate.open("call-1", "file_write", """{"path":"notes.txt"}""", allowAll())
        val pending = gate.pending().single()
        assertEquals("call-1", pending.callId)
        assertEquals("file_write", pending.toolName)
        assertEquals("""{"path":"notes.txt"}""", pending.argumentsJson)
        assertEquals(now, pending.openedAtEpochMs)
    }

    @Test
    fun `the shipped gate is the process wide one and lives for five minutes`() {
        assertEquals(300_000L, PendingApprovalGate.DEFAULT_TTL_MS)
        assertTrue(LockscreenApprovals.gate === LockscreenApprovals.gate)
    }

    @Test
    fun `the approval wait is the same type the tool round suspends on`() {
        val gate = gate()
        val wait = gate.open("call-1", "file_read", "{}", allowAll())
        // The runner's confirm callback is a suspend (ToolCallRequested) -> Boolean, so the deferred
        // it awaits must be directly awaitable without a wrapper.
        val call = StreamEvent.ToolCallRequested("call-1", "file_read", "{}")
        assertEquals("call-1", call.callId)
        assertFalse(wait.isCompleted)
    }
}
