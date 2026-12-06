package com.niro.chat.data.usage

import com.niro.core.contracts.StreamEvent
import java.util.Locale
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable

/**
 * Token counts exactly as the provider reported them.
 *
 * Nothing here estimates: [inputTokens] and [outputTokens] are copied from a received
 * [StreamEvent.Usage]. A HUD that has no snapshot shows nothing rather than a guess.
 */
data class TokenUsage(val inputTokens: Int, val outputTokens: Int) {
    val totalTokens: Int get() = inputTokens + outputTokens
}

/** Per-request view plus the running total for one Run. */
data class UsageSnapshot(
    val lastRequest: TokenUsage,
    val runInputTokens: Int,
    val runOutputTokens: Int,
    val requests: Int,
) {
    val runTotalTokens: Int get() = runInputTokens + runOutputTokens
}

/**
 * Collects the provider's usage events per Run so concurrent streams, routed models, queued turns,
 * regenerations, and scheduled cron jobs never cross-contaminate HUD snapshots or history records.
 *
 * [history] is optional and append-only: every received event is persisted synchronously with the
 * run's bound provider, model, and run identity.
 */
class UsageLedger(
    private val clock: () -> Long = System::currentTimeMillis,
    private val history: com.niro.chat.data.analytics.UsageHistorySink? = null,
) {
    private data class RunEntry(
        val runId: String,
        val conversationId: String?,
        val providerId: String?,
        val modelId: String?,
        val snapshot: UsageSnapshot? = null,
    )

    private val lock = Any()
    private val entries = LinkedHashMap<String, RunEntry>()
    private val latestByConversation = mutableMapOf<String, String>()

    private val _runSnapshots = MutableStateFlow<Map<String, UsageSnapshot?>>(emptyMap())
    private val _conversationRuns = MutableStateFlow<Map<String, String>>(emptyMap())

    private val current = MutableStateFlow<UsageSnapshot?>(null)
    val state: StateFlow<UsageSnapshot?> = current.asStateFlow()

    @Volatile
    private var attributionProvider: String? = null

    @Volatile
    private var attributionModel: String? = null

    /** Starts an unkeyed single-stream ledger session for legacy callers. */
    fun beginRun(providerId: String? = null, modelId: String? = null) {
        attributionProvider = providerId
        attributionModel = modelId
        current.value = null
    }

    /**
     * Binds [runId] (and its owning [conversationId] + effective [providerId]/[modelId]) before any
     * usage event arrives. Does not erase snapshots belonging to any other active or past Run.
     */
    fun beginRun(
        runId: String,
        conversationId: String? = null,
        providerId: String? = null,
        modelId: String? = null,
    ) {
        synchronized(lock) {
            val existing = entries[runId]
            val entry = if (existing == null) {
                RunEntry(
                    runId = runId,
                    conversationId = conversationId,
                    providerId = providerId,
                    modelId = modelId,
                    snapshot = null,
                )
            } else {
                existing.copy(
                    conversationId = existing.conversationId ?: conversationId,
                    providerId = existing.providerId ?: providerId,
                    modelId = existing.modelId ?: modelId,
                )
            }
            entries[runId] = entry
            if (conversationId != null) {
                latestByConversation[conversationId] = runId
            }
            trimLocked()
            publishLocked()
        }
    }

    fun record(usage: StreamEvent.Usage) {
        record(usage, attributionProvider, attributionModel)
    }

    /** Records one provider report on the legacy single-stream snapshot and appends to history. */
    fun record(usage: StreamEvent.Usage, providerId: String?, modelId: String?) {
        val request = TokenUsage(usage.inputTokens, usage.outputTokens)
        current.update { previous ->
            UsageSnapshot(
                lastRequest = request,
                runInputTokens = (previous?.runInputTokens ?: 0) + usage.inputTokens,
                runOutputTokens = (previous?.runOutputTokens ?: 0) + usage.outputTokens,
                requests = (previous?.requests ?: 0) + 1,
            )
        }
        history?.record(usage.inputTokens, usage.outputTokens, clock(), providerId, modelId)
    }

    /**
     * Attributes [usage] strictly to [runId] and appends it to history under the run's bound
     * provider and model (or optional overrides if unbound), without affecting other runs.
     */
    fun recordForRun(
        runId: String,
        usage: StreamEvent.Usage,
        providerId: String? = null,
        modelId: String? = null,
    ) {
        val resolvedProvider: String?
        val resolvedModel: String?
        synchronized(lock) {
            val existing = entries[runId] ?: RunEntry(
                runId = runId,
                conversationId = null,
                providerId = providerId,
                modelId = modelId,
            )
            resolvedProvider = existing.providerId ?: providerId
            resolvedModel = existing.modelId ?: modelId
            val previous = existing.snapshot
            val request = TokenUsage(usage.inputTokens, usage.outputTokens)
            val nextSnapshot = UsageSnapshot(
                lastRequest = request,
                runInputTokens = (previous?.runInputTokens ?: 0) + usage.inputTokens,
                runOutputTokens = (previous?.runOutputTokens ?: 0) + usage.outputTokens,
                requests = (previous?.requests ?: 0) + 1,
            )
            entries[runId] = existing.copy(
                providerId = resolvedProvider,
                modelId = resolvedModel,
                snapshot = nextSnapshot,
            )
            trimLocked()
            publishLocked()
        }
        history?.recordForRun(
            runId = runId,
            inputTokens = usage.inputTokens,
            outputTokens = usage.outputTokens,
            atEpochMs = clock(),
            providerId = resolvedProvider,
            modelId = resolvedModel,
        )
    }

    fun snapshotForRun(runId: String): UsageSnapshot? = _runSnapshots.value[runId]

    fun observeRun(runId: String): Flow<UsageSnapshot?> =
        _runSnapshots.map { it[runId] }.distinctUntilChanged()

    fun observeConversation(conversationId: String): Flow<UsageSnapshot?> =
        combine(_conversationRuns, _runSnapshots) { convRuns, runSnaps ->
            convRuns[conversationId]?.let { runSnaps[it] }
        }.distinctUntilChanged()

    fun forgetConversation(conversationId: String) {
        synchronized(lock) {
            val latest = latestByConversation.remove(conversationId)
            val toDrop = entries.values
                .filter { it.conversationId == conversationId || it.runId == latest }
                .map { it.runId }
            toDrop.forEach { entries.remove(it) }
            publishLocked()
        }
    }

    fun reset() {
        current.value = null
        attributionProvider = null
        attributionModel = null
        synchronized(lock) {
            entries.clear()
            latestByConversation.clear()
            publishLocked()
        }
    }

    private fun trimLocked() {
        if (entries.size <= MAX_RETAINED_RUNS) return
        val protected = latestByConversation.values.toSet()
        val iterator = entries.entries.iterator()
        while (entries.size > MAX_RETAINED_RUNS && iterator.hasNext()) {
            val item = iterator.next()
            if (item.key !in protected) iterator.remove()
        }
    }

    private fun publishLocked() {
        _runSnapshots.value = entries.mapValues { it.value.snapshot }
        _conversationRuns.value = latestByConversation.toMap()
    }

    private companion object {
        const val MAX_RETAINED_RUNS = 256
    }
}

/** What the user pays per million tokens for one provider model. Always supplied by the user. */
@Serializable
data class ModelPricing(
    val inputPerMillionUsd: Double,
    val outputPerMillionUsd: Double,
) {
    val isValid: Boolean
        get() = inputPerMillionUsd >= 0.0 && outputPerMillionUsd >= 0.0 &&
            inputPerMillionUsd < 10_000.0 && outputPerMillionUsd < 10_000.0
}

/**
 * Cost of a *received* usage against configured prices. Returns null when either side is missing, so
 * a caller cannot render a cost from an invented token count or a guessed rate.
 */
fun costUsd(usage: TokenUsage?, pricing: ModelPricing?): Double? {
    if (usage == null || pricing == null || !pricing.isValid) return null
    return (usage.inputTokens / 1_000_000.0) * pricing.inputPerMillionUsd +
        (usage.outputTokens / 1_000_000.0) * pricing.outputPerMillionUsd
}

/**
 * "$0.00" / "<$0.0001" / "$0.0123" / "$1.23".
 *
 * Four decimals under a dollar because a single cheap request really is that small; reporting it as
 * "$0.00" would look like a missing value.
 */
fun formatCostUsd(value: Double): String = when {
    value <= 0.0 -> "$0.00"
    value < 0.0001 -> "<$0.0001"
    value < 1.0 -> String.format(Locale.US, "$%.4f", value)
    else -> String.format(Locale.US, "$%.2f", value)
}

/**
 * Context occupancy derived from real usage and a known window.
 *
 * [fraction] is null when either input is missing; the bar renders an empty track with an explicit
 * label in that case. [fraction] clamps at 1.0 because a provider may report more input than the
 * configured window (a window the user typed is a configuration, not a measurement).
 */
data class ContextOccupancy(
    val usedTokens: Int,
    val windowTokens: Int?,
    val fraction: Float?,
    val known: Boolean,
) {
    val percent: Int? get() = fraction?.let { Math.round(it * 100) }
}

fun contextOccupancy(usage: TokenUsage?, windowTokens: Int?): ContextOccupancy {
    val window = windowTokens?.takeIf { it > 0 }
    val used = usage?.inputTokens ?: 0
    val fraction = if (window == null || usage == null) null else (used.toFloat() / window).coerceIn(0f, 1f)
    return ContextOccupancy(
        usedTokens = used,
        windowTokens = window,
        fraction = fraction,
        known = usage != null && window != null,
    )
}
