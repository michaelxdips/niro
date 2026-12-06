package com.niro.core.presentation

import com.niro.core.model.MessageId
import com.niro.core.model.RunId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The durable streaming contract: coalesced snapshots, a real flush barrier, fail-closed rejection,
 * cancellation that cannot hang, and an order a later snapshot can never reverse.
 */
class StreamingCheckpointWriterTest {

    private val messageId = MessageId("m1")
    private val runId = RunId("r1")

    private fun checkpoint(content: String, message: MessageId = messageId) =
        StreamingCheckpoint(messageId = message, runId = runId, content = content)

    private fun scope(testScope: TestScope) =
        CoroutineScope(StandardTestDispatcher(testScope.testScheduler) + Job())

    private fun newWriter(
        testScope: TestScope,
        onFailure: (Throwable) -> Unit = {},
        persist: suspend (StreamingCheckpoint) -> Boolean,
    ) = StreamingCheckpointWriter(scope(testScope), persist, onFailure)

    @Test
    fun `flush persists the coalesced snapshot and completes the barrier`() = runTest {
        val writes = mutableListOf<String>()
        val writer = newWriter(this) { snapshot ->
            writes += snapshot.content
            true
        }

        assertNotNull(writer.enqueue(checkpoint("Hel")))
        assertNotNull(writer.enqueue(checkpoint("Hello")))
        // Three enqueues, one durable write: only the newest snapshot of a message matters.
        assertTrue(writer.flush(checkpoint("Hello world")))

        assertEquals(listOf("Hello world"), writes)
        writer.cancelAndJoin()
    }

    @Test
    fun `persisted snapshots are ordered and never regress`() = runTest {
        val writes = mutableListOf<String>()
        val writer = newWriter(this) { snapshot ->
            writes += snapshot.content
            true
        }

        listOf("a", "ab", "abc").forEach { assertTrue(writer.flush(checkpoint(it))) }

        assertEquals(listOf("a", "ab", "abc"), writes)
        writer.cancelAndJoin()
    }

    @Test
    fun `terminal flush wins over an older queued snapshot`() = runTest {
        val writes = mutableListOf<String>()
        val writer = newWriter(this) { snapshot ->
            writes += snapshot.content
            true
        }

        writer.enqueue(checkpoint("older snapshot"))
        assertTrue(writer.flush(checkpoint("final answer")))
        writer.cancelAndJoin()
        assertNull(writer.enqueue(checkpoint("after close")))

        assertEquals(listOf("final answer"), writes)
    }

    @Test
    fun `coalescing is per message so a paused neighbour still persists`() = runTest {
        val writes = mutableListOf<String>()
        val writer = newWriter(this) { snapshot ->
            writes += snapshot.content
            true
        }
        val other = MessageId("m2")

        writer.enqueue(checkpoint("first-a", messageId))
        writer.enqueue(checkpoint("second-b", other))
        writer.enqueue(checkpoint("first-ab", messageId))

        assertTrue(writer.flush(checkpoint("first-ab", messageId)))
        assertTrue(writer.flush(checkpoint("second-b", other)))
        writer.cancelAndJoin()

        assertEquals(listOf("first-ab", "second-b"), writes)
    }

    @Test
    fun `closed writer rejects new snapshots and fails the barrier`() = runTest {
        val writer = newWriter(this) { true }

        writer.cancelAndJoin()

        assertTrue(writer.isClosed)
        assertNull(writer.enqueue(checkpoint("late")))
        assertFalse(writer.flush(checkpoint("late")))
    }

    @Test
    fun `persistence failure is reported once and closes the writer`() = runTest {
        val reported = mutableListOf<Throwable>()
        val writer = newWriter(this, onFailure = { reported += it }) { false }

        assertFalse(writer.flush(checkpoint("x")))
        assertEquals(1, reported.size)
        assertTrue(writer.isClosed)
        assertNull(writer.enqueue(checkpoint("y")))
        // A second rejected flush must not double-report: the failure is a state, not an event storm.
        assertFalse(writer.flush(checkpoint("y")))
        assertEquals(1, reported.size)
    }

    @Test
    fun `cancelling mid-write releases the barrier instead of hanging`() = runTest {
        val entered = CompletableDeferred<Unit>()
        val never = CompletableDeferred<Unit>()
        val writerScope = scope(this)
        val writer = StreamingCheckpointWriter(writerScope, persist = {
            entered.complete(Unit)
            never.await()
            true
        })

        val barrier = async { writer.flush(checkpoint("in flight")) }
        advanceUntilIdle()
        assertTrue(entered.isCompleted)

        writerScope.cancel()

        assertFalse(withTimeout(1_000) { barrier.await() })
    }

    @Test
    fun `process interruption leaves only the last durable prefix`() = runTest {
        val durable = mutableListOf<String>()
        val writerScope = scope(this)
        val writer = StreamingCheckpointWriter(writerScope, persist = { snapshot ->
            durable += snapshot.content
            true
        })

        assertTrue(writer.flush(checkpoint("partial ")))
        // Enqueued but the "process" dies before the writer picks it up.
        writer.enqueue(checkpoint("partial answer"))
        writerScope.cancel()
        advanceUntilIdle()

        assertEquals(listOf("partial "), durable)
        assertNull(writer.enqueue(checkpoint("after death")))
    }
}
