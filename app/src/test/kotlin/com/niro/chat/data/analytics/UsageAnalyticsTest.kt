package com.niro.chat.data.analytics

import com.niro.chat.data.usage.ModelPricing
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UsageAnalyticsTest {

    private val zone = ZoneId.of("UTC")
    private val now = Instant.parse("2026-11-29T12:00:00Z").toEpochMilli()
    private val pricing = ModelPricing(inputPerMillionUsd = 1.0, outputPerMillionUsd = 2.0)

    private val records = listOf(
        UsageRecord(now - 2 * 86_400_000L, 1_000, 500, "openai", "gpt"),
        UsageRecord(now, 2_000, 0, "openai", "gpt"),
        UsageRecord(now, 10, 10, null, null),
        // Outside the 14 day window: must not reach any total.
        UsageRecord(now - 30 * 86_400_000L, 900_000, 900_000, "openai", "gpt"),
    )

    @Test
    fun `totals come only from the window and split priced from unpriced`() {
        val snapshot = UsageAnalytics.aggregate(
            records = records,
            priceOf = { provider, model -> if (provider == "openai" && model == "gpt") pricing else null },
            room = RoomFacts(conversations = 3, messages = 40, toolCalls = 7, toolFailures = 1),
            nowEpochMs = now,
            windowDays = 14,
            zone = zone,
        )
        assertEquals(3, snapshot.total.requests)
        assertEquals(3_010, snapshot.total.inputTokens)
        assertEquals(510, snapshot.total.outputTokens)
        assertEquals(3_520, snapshot.total.totalTokens)
        assertEquals(2, snapshot.total.pricedRequests)
        assertEquals(1, snapshot.total.unpricedRequests)
        assertEquals(1, snapshot.total.unattributedRequests)
        assertNotNull(snapshot.total.costUsd)
        assertEquals(0.004, snapshot.total.costUsd!!, 1e-12)
        assertEquals(3, snapshot.room.conversations)
        assertEquals(1, snapshot.room.toolFailures)
    }

    @Test
    fun `days are a complete ordered window including empty days`() {
        val snapshot = UsageAnalytics.aggregate(
            records = records,
            priceOf = { _, _ -> pricing },
            room = RoomFacts(),
            nowEpochMs = now,
            windowDays = 14,
            zone = zone,
        )
        assertEquals(14, snapshot.byDay.size)
        assertEquals("2026-11-16", snapshot.byDay.first().label)
        assertEquals("2026-11-29", snapshot.byDay.last().label)
        assertEquals(2_010, snapshot.byDay.last().totals.inputTokens)
        assertEquals(0, snapshot.byDay[5].totals.requests)
    }

    @Test
    fun `no price means no cost, never zero`() {
        val snapshot = UsageAnalytics.aggregate(
            records = records,
            priceOf = { _, _ -> null },
            room = RoomFacts(),
            nowEpochMs = now,
            zone = zone,
        )
        assertNull(snapshot.total.costUsd)
        assertEquals(3, snapshot.total.unpricedRequests)
    }

    @Test
    fun `records without attribution are grouped as unattributed`() {
        val snapshot = UsageAnalytics.aggregate(
            records = records,
            priceOf = { _, _ -> pricing },
            room = RoomFacts(),
            nowEpochMs = now,
            zone = zone,
        )
        assertTrue(snapshot.byProviderModel.any { it.label == UsageAnalytics.UNATTRIBUTED })
        assertTrue(snapshot.byProviderModel.any { it.label == "openai / gpt" })
    }

    @Test
    fun `an empty history is empty, not an error`() {
        val snapshot = UsageAnalytics.aggregate(emptyList(), { _, _ -> null }, RoomFacts(), now, zone = zone)
        assertEquals(0, snapshot.total.requests)
        assertNull(snapshot.total.costUsd)
        assertEquals(14, snapshot.byDay.size)
        assertTrue(!snapshot.hasUsage)
    }
}
