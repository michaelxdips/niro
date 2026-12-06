package com.niro.core.presentation

import com.niro.core.model.MessageId
import com.niro.core.model.RunId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** One durable snapshot of a still-streaming assistant message. */
data class StreamingCheckpoint(
    val messageId: MessageId,
    val runId: RunId,
    val content: String,
    val reasoning: String? = null,
)

/**
 * Serialises durable streaming checkpoints behind a single writer, with a flush barrier.
 *
 * Contract, all of it covered by `StreamingCheckpointWriterTest`:
 *
 * - **Coalesced, not one row per delta.** A delta only needs the *latest* snapshot of its message, so
 *   [enqueue] replaces any snapshot for the same [StreamingCheckpoint.messageId] the writer has not
 *   picked up yet. Writing every delta would be O(n²) bytes of durable writes per answer.
 * - **Serialised.** Exactly one [persist] runs at a time, so a later snapshot can never be overwritten
 *   by an earlier one.
 * - **Flush barrier.** [flush] returns true only once a snapshot at least as new as the one it was
 *   given is durable for that message; it returns false when the snapshot was rejected, a write failed
 *   or the writer was closed, never optimistically true.
 * - **Fail closed.** After the first failure [enqueue] returns null, so the caller learns that further
 *   snapshots will not be persisted instead of writing into a dead writer.
 * - **Cancellation safe.** Closing or cancelling mid-write completes a waiting [flush] with false and
 *   [cancelAndJoin] always returns.
 *
 * Persistence is injected; the writer never touches Room itself.
 */
class StreamingCheckpointWriter(
    scope: CoroutineScope,
    private val persist: suspend (StreamingCheckpoint) -> Boolean,
    private val onFailure: (Throwable) -> Unit = {},
) {
    private data class Queued(val sequence: Long, val checkpoint: StreamingCheckpoint)

    private data class State(
        /** Highest sequence durably written per message id. */
        val completed: Map<String, Long> = emptyMap(),
        /** Snapshot currently durable per message id, so an identical flush is not rewritten. */
        val settled: Map<String, StreamingCheckpoint> = emptyMap(),
        val failure: Throwable? = null,
        val closed: Boolean = false,
    )

    private val lock = Any()
    private val pending = LinkedHashMap<String, Queued>()
    private val signal = Channel<Unit>(Channel.CONFLATED)
    private val state = MutableStateFlow(State())
    private var sequence = 0L
    private var failureReported = false
    private var deliberateClose = false

    private val job: Job = scope.launch { drain() }

    init {
        job.invokeOnCompletion { cause ->
            synchronized(lock) { state.value = state.value.copy(closed = true) }
            // A dead writer (cancelled scope) must release flush waiters. Our own cancelAndJoin is not
            // a persistence failure, so it must not reach onFailure.
            if (cause != null && !isDeliberateClose()) recordFailure(cause)
        }
    }

    val isClosed: Boolean get() = state.value.closed || state.value.failure != null

    /** Sequence of the accepted snapshot, or null when this writer refuses further work. */
    fun enqueue(checkpoint: StreamingCheckpoint): Long? = synchronized(lock) {
        val current = state.value
        val key = checkpoint.messageId.value
        if (current.closed || current.failure != null) return null
        // Already durable and nothing newer is pending: rewriting the same bytes buys nothing.
        val settled = current.settled[key]
        if (settled == checkpoint && pending[key] == null) return current.completed[key] ?: 0L
        val queued = Queued(++sequence, checkpoint)
        pending[key] = queued
        signal.trySend(Unit)
        queued.sequence
    }

    /**
     * Enqueues [checkpoint] and waits until a snapshot at least that new is durable for its message.
     * This is the barrier the engine crosses before writing a terminal state, so a crash during that
     * terminal write can lose the state marker but never the answer text.
     */
    suspend fun flush(checkpoint: StreamingCheckpoint): Boolean {
        val key = checkpoint.messageId.value
        val target = enqueue(checkpoint) ?: return false
        val settled = state.first { it.failure != null || it.closed || (it.completed[key] ?: 0L) >= target }
        return settled.failure == null && !settled.closed && (settled.completed[key] ?: 0L) >= target
    }

    /** Drops snapshots a terminal write supersedes and stops the writer. Always returns. */
    suspend fun cancelAndJoin() {
        synchronized(lock) {
            deliberateClose = true
            pending.clear()
            state.value = state.value.copy(closed = true)
        }
        signal.trySend(Unit)
        job.cancel()
        job.join()
    }

    private suspend fun drain() {
        while (true) {
            val next = takeNext() ?: return
            val persisted = try {
                persist(next.checkpoint)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                recordFailure(error)
                false
            }
            if (persisted) markCompleted(next) else recordFailure(RefusedCheckpoint(next.checkpoint))
        }
    }

    private suspend fun takeNext(): Queued? {
        while (true) {
            synchronized(lock) {
                val entry = pending.entries.firstOrNull()
                if (entry != null) {
                    pending.remove(entry.key)
                    return entry.value
                }
                if (state.value.closed) return null
            }
            signal.receive()
        }
    }

    private fun markCompleted(queued: Queued) {
        val key = queued.checkpoint.messageId.value
        synchronized(lock) {
            val current = state.value
            state.value = current.copy(
                completed = current.completed + (key to maxOf(current.completed[key] ?: 0L, queued.sequence)),
                settled = current.settled + (key to queued.checkpoint),
            )
        }
    }

    private fun isDeliberateClose(): Boolean = synchronized(lock) { deliberateClose }

    private fun recordFailure(error: Throwable) {
        synchronized(lock) {
            if (state.value.failure == null) state.value = state.value.copy(failure = error)
            if (failureReported) return
            failureReported = true
        }
        onFailure(error)
    }

    /** Raised when the injected persistence refused a snapshot it was handed. */
    internal class RefusedCheckpoint(checkpoint: StreamingCheckpoint) :
        IllegalStateException("checkpoint refused for ${checkpoint.messageId.value}")
}
