package com.niro.chat.data.analytics

import com.niro.chat.data.usage.ModelPricing
import com.niro.chat.data.usage.costUsd
import com.niro.chat.data.usage.TokenUsage
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Counting facts read from the existing Room tables. No new table, no derived cache. */
data class RoomFacts(
    val conversations: Int = 0,
    val messages: Int = 0,
    val toolCalls: Int = 0,
    val toolFailures: Int = 0,
)

/**
 * Totals for one slice.
 *
 * [costUsd] is null until at least one request has both a stored price and an attribution, so the
 * screen can say "not computable" instead of rendering $0.00 next to real tokens.
 */
data class UsageTotals(
    val inputTokens: Int = 0,
    val outputTokens: Int = 0,
    val requests: Int = 0,
    val pricedRequests: Int = 0,
    val unpricedRequests: Int = 0,
    val unattributedRequests: Int = 0,
    val costUsd: Double? = null,
) {
    val totalTokens: Int get() = inputTokens + outputTokens

    operator fun plus(other: UsageTotals): UsageTotals = UsageTotals(
        inputTokens = inputTokens + other.inputTokens,
        outputTokens = outputTokens + other.outputTokens,
        requests = requests + other.requests,
        pricedRequests = pricedRequests + other.pricedRequests,
        unpricedRequests = unpricedRequests + other.unpricedRequests,
        unattributedRequests = unattributedRequests + other.unattributedRequests,
        costUsd = when {
            costUsd == null -> other.costUsd
            other.costUsd == null -> costUsd
            else -> costUsd + other.costUsd
        },
    )
}

/** A labelled group, for example one day or one provider/model pair. */
data class UsageBreakdown(val label: String, val totals: UsageTotals)

data class AnalyticsSnapshot(
    val generatedAtEpochMs: Long,
    val total: UsageTotals,
    val byDay: List<UsageBreakdown>,
    val byProviderModel: List<UsageBreakdown>,
    val room: RoomFacts,
    val windowDays: Int,
) {
    val hasUsage: Boolean get() = total.requests > 0
}

/**
 * Turns stored usage events into the dashboard's numbers.
 *
 * Pure on purpose: the same records and prices always produce the same snapshot, which is what the
 * test asserts. A price is looked up per record, never assumed, and an unattributed record is
 * counted as unattributed instead of being silently folded into a model.
 */
object UsageAnalytics {

    fun aggregate(
        records: List<UsageRecord>,
        priceOf: (providerId: String, modelId: String) -> ModelPricing?,
        room: RoomFacts,
        nowEpochMs: Long,
        windowDays: Int = 14,
        zone: ZoneId = ZoneId.systemDefault(),
    ): AnalyticsSnapshot {
        val window = windowDays.coerceIn(1, 365)
        val today = Instant.ofEpochMilli(nowEpochMs).atZone(zone).toLocalDate()
        val firstDay = today.minusDays((window - 1).toLong())

        val totals = mutableMapOf<LocalDate, UsageTotals>()
        var index = 0
        while (index < window) {
            totals[firstDay.plusDays(index.toLong())] = UsageTotals()
            index++
        }

        val byProvider = linkedMapOf<String, UsageTotals>()
        var total = UsageTotals()

        records.forEach { record ->
            val date = Instant.ofEpochMilli(record.atEpochMs).atZone(zone).toLocalDate()
            if (date < firstDay || date > today) return@forEach
            val pricing = if (record.providerId != null && record.modelId != null) {
                priceOf(record.providerId, record.modelId)
            } else {
                null
            }
            val cost = costUsd(TokenUsage(record.inputTokens, record.outputTokens), pricing)
            val attributed = record.providerId != null && record.modelId != null
            val slice = UsageTotals(
                inputTokens = record.inputTokens,
                outputTokens = record.outputTokens,
                requests = 1,
                pricedRequests = if (cost != null) 1 else 0,
                unpricedRequests = if (cost == null) 1 else 0,
                unattributedRequests = if (attributed) 0 else 1,
                costUsd = cost,
            )
            total += slice
            totals[date] = (totals[date] ?: UsageTotals()) + slice
            val key = if (attributed) {
                "${record.providerId} / ${record.modelId}"
            } else {
                UNATTRIBUTED
            }
            byProvider[key] = (byProvider[key] ?: UsageTotals()) + slice
        }

        return AnalyticsSnapshot(
            generatedAtEpochMs = nowEpochMs,
            total = total,
            byDay = totals.entries
                .sortedBy { it.key }
                .map { (date, slice) -> UsageBreakdown(date.toString(), slice) },
            byProviderModel = byProvider.entries
                .sortedWith(compareByDescending<Map.Entry<String, UsageTotals>> { it.value.totalTokens }.thenBy { it.key })
                .map { (label, slice) -> UsageBreakdown(label, slice) },
            room = room,
            windowDays = window,
        )
    }

    const val UNATTRIBUTED = "Unattributed"
}
