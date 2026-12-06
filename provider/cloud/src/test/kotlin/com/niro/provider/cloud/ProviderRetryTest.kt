package com.niro.provider.cloud

import com.niro.core.contracts.GenerationError
import com.niro.core.contracts.StreamEvent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Retry rules and error classification. The test names state the guarantee because the "no retry
 * after content" rule is the one a future change is most likely to break silently.
 */
class ProviderRetryTest {

    private fun scripted(vararg attempts: List<StreamEvent>): Flow<StreamEvent> {
        var index = 0
        return flow {
            val events = attempts[minOf(index, attempts.lastIndex)]
            index += 1
            events.forEach { emit(it) }
        }
    }

    /** Collects [flow] while recording requested waits instead of actually sleeping. */
    private suspend fun runWithPolicy(
        flow: Flow<StreamEvent>,
        policy: RetryPolicy = RetryPolicy(),
    ): Pair<List<StreamEvent>, List<Long>> {
        val sleeps = mutableListOf<Long>()
        val events = flow.retryProviderStream(policy) { sleeps += it }.toList()
        return events to sleeps
    }

    @Test
    fun `honours Retry-After on 429 before any content`() = runTest {
        val flow = scripted(
            listOf(StreamEvent.Failed(GenerationError.RateLimited("slow down", retryAfterSeconds = 3))),
            listOf(StreamEvent.TextDelta("ok"), StreamEvent.Completed("stop")),
        )
        val (events, sleeps) = runWithPolicy(flow)

        assertEquals(listOf(StreamEvent.TextDelta("ok"), StreamEvent.Completed("stop")), events)
        assertEquals(listOf(3_000L), sleeps)
    }

    @Test
    fun `retries 5xx with exponential backoff until success`() = runTest {
        val flow = scripted(
            listOf(StreamEvent.Failed(GenerationError.ServerError(503, "unavailable"))),
            listOf(StreamEvent.Failed(GenerationError.Timeout("read timeout"))),
            listOf(StreamEvent.TextDelta("ok"), StreamEvent.Completed("stop")),
        )
        val (events, sleeps) = runWithPolicy(flow, RetryPolicy(maxAttempts = 3))

        assertEquals(StreamEvent.Completed("stop"), events.last())
        assertEquals(listOf(500L, 1_000L), sleeps)
    }

    @Test
    fun `caps an oversized Retry-After at the policy maximum`() = runTest {
        val flow = scripted(
            listOf(StreamEvent.Failed(GenerationError.RateLimited("later", retryAfterSeconds = 600))),
            listOf(StreamEvent.TextDelta("ok"), StreamEvent.Completed("stop")),
        )
        val (_, sleeps) = runWithPolicy(flow, RetryPolicy(maxAttempts = 2, initialDelayMs = 500, maxDelayMs = 8_000))

        assertEquals(listOf(8_000L), sleeps)
    }

    @Test
    fun `never retries after content was already streamed because replay would duplicate it`() = runTest {
        val flow = scripted(
            listOf(
                StreamEvent.TextDelta("partial"),
                StreamEvent.Failed(GenerationError.ServerError(500, "mid stream")),
            ),
            listOf(StreamEvent.TextDelta("duplicate"), StreamEvent.Completed("stop")),
        )
        val (events, sleeps) = runWithPolicy(flow)

        assertEquals(
            listOf(StreamEvent.TextDelta("partial"), (events.last() as StreamEvent.Failed)),
            events,
        )
        assertTrue((events.last() as StreamEvent.Failed).error is GenerationError.ServerError)
        assertTrue(sleeps.isEmpty())
    }

    @Test
    fun `never retries a non retryable bad request`() = runTest {
        val flow = scripted(
            listOf(StreamEvent.Failed(GenerationError.BadRequest("unsupported parameter"))),
            listOf(StreamEvent.TextDelta("unexpected"), StreamEvent.Completed("stop")),
        )
        val (events, sleeps) = runWithPolicy(flow)

        assertEquals(1, events.size)
        assertTrue((events.single() as StreamEvent.Failed).error is GenerationError.BadRequest)
        assertTrue(sleeps.isEmpty())
    }

    @Test
    fun `stops after maxAttempts and emits exactly one failure`() = runTest {
        val flow = scripted(
            listOf(StreamEvent.Failed(GenerationError.ServerError(500, "a"))),
            listOf(StreamEvent.Failed(GenerationError.ServerError(500, "b"))),
            listOf(StreamEvent.Failed(GenerationError.ServerError(500, "c"))),
            listOf(StreamEvent.TextDelta("late"), StreamEvent.Completed("stop")),
        )
        val (events, sleeps) = runWithPolicy(flow, RetryPolicy(maxAttempts = 2))

        assertEquals(1, events.count { it is StreamEvent.Failed })
        assertEquals(1, sleeps.size)
    }

    @Test
    fun `classifies retryable statuses and carries Retry-After`() {
        assertTrue(classifyHttpError(408, "request timeout").retryable)
        assertTrue(classifyHttpError(429, "slow", retryAfterSeconds = 12).let {
            (it as GenerationError.RateLimited).retryAfterSeconds == 12L && it.retryable
        })
        assertTrue(classifyHttpError(500, "boom").retryable)
        assertTrue(classifyHttpError(503, "boom", retryAfterSeconds = 5).let {
            (it as GenerationError.ServerError).retryAfterSeconds == 5L && it.retryable
        })
        assertFalse(classifyHttpError(400, "bad").retryable)
        assertFalse(classifyHttpError(401, "no").retryable)
    }

    @Test
    fun `parses both Retry-After forms and rejects garbage`() {
        assertEquals(120L, parseRetryAfter("120"))
        assertEquals(0L, parseRetryAfter("-4"))
        assertNull(parseRetryAfter("not-a-number"))
        assertNull(parseRetryAfter(null))
        val httpDate = java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME
            .format(java.time.ZonedDateTime.now(java.time.ZoneOffset.UTC).plusSeconds(30))
        val parsed = parseRetryAfter(httpDate)
        assertTrue(parsed != null && parsed in 25L..35L)
    }
}
