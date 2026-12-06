package com.niro.provider.cloud

import com.niro.core.contracts.GenerationError
import com.niro.core.contracts.StreamEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/** Bounded retry settings. [maxAttempts] counts the first try, so `3` = one try plus two retries. */
data class RetryPolicy(
    val maxAttempts: Int = 3,
    val initialDelayMs: Long = 500,
    val maxDelayMs: Long = 8_000,
) {
    init {
        require(maxAttempts >= 1) { "maxAttempts must be at least 1" }
        require(initialDelayMs >= 0) { "initialDelayMs must not be negative" }
        require(maxDelayMs >= initialDelayMs) { "maxDelayMs must not be below initialDelayMs" }
    }
}

/**
 * Re-runs a cold provider stream only when nothing has reached the caller yet.
 *
 * Safety rules encoded here, each proven by a named test:
 * - a failure is retried only when [GenerationError.retryable] is true (408/429/5xx/timeout);
 * - once any event has been emitted (text, reasoning, tool call, usage) the stream is **not**
 *   retried: replaying it would duplicate content and double-count usage;
 * - `Retry-After` from the provider wins over exponential backoff, capped by [RetryPolicy.maxDelayMs];
 * - cancellation always propagates and is never retried.
 */
fun Flow<StreamEvent>.retryProviderStream(
    policy: RetryPolicy = RetryPolicy(),
    sleep: suspend (millis: Long) -> Unit = { delay(it) },
): Flow<StreamEvent> = flow {
    var attempt = 1
    while (true) {
        var emittedAny = false
        var retryDelayMs: Long? = null
        try {
            collect { event ->
                if (retryDelayMs != null) return@collect
                when (event) {
                    is StreamEvent.Completed -> {
                        emit(event)
                        retryDelayMs = NO_RETRY
                    }
                    is StreamEvent.Failed -> {
                        val error = event.error
                        if (emittedAny || !error.retryable || attempt >= policy.maxAttempts) {
                            emit(event)
                            retryDelayMs = NO_RETRY
                        } else {
                            retryDelayMs = delayFor(error, policy, attempt)
                        }
                    }
                    else -> {
                        emittedAny = true
                        emit(event)
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        }
        val wait = retryDelayMs
        if (wait == null || wait == NO_RETRY) return@flow
        sleep(wait)
        attempt += 1
    }
}

private const val NO_RETRY = -1L

private fun delayFor(error: GenerationError, policy: RetryPolicy, attempt: Int): Long {
    val hinted = when (error) {
        is GenerationError.RateLimited -> error.retryAfterSeconds
        is GenerationError.ServerError -> error.retryAfterSeconds
        else -> null
    }?.times(1_000)
    val backoff = policy.initialDelayMs shl (attempt - 1)
    return (hinted ?: backoff).coerceAtMost(policy.maxDelayMs)
}
