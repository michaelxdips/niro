package com.niro.chat.data.analytics

import com.niro.chat.data.ChatRepository
import com.niro.chat.data.usage.ModelPricingStore
import kotlinx.coroutines.flow.first

/**
 * Builds one analytics snapshot from the two real sources that exist:
 *
 * - Room: conversations, messages and tool calls, read through the same repository the UI uses;
 * - the usage history file: token counts the provider actually reported.
 *
 * There is no usage table in the schema and this milestone does not add one to the database module,
 * so the series is the file. Everything derived is recomputed per call; nothing is cached.
 */
class AnalyticsRepository(
    private val chat: ChatRepository,
    private val history: UsageHistoryStore,
    private val pricing: ModelPricingStore,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    suspend fun snapshot(windowDays: Int = 14): AnalyticsSnapshot {
        val conversations = runCatching { chat.conversationsOnce() }.getOrDefault(emptyList())
        var messages = 0
        var toolCalls = 0
        var toolFailures = 0
        conversations.forEach { conversation ->
            messages += runCatching { chat.messagesOnce(conversation.id).size }.getOrDefault(0)
            val calls = runCatching { chat.toolCalls(conversation.id).first() }.getOrDefault(emptyList())
            toolCalls += calls.size
            toolFailures += calls.count { it.isError }
        }
        val prices = runCatching { pricing.all() }.getOrDefault(emptyMap())
        return UsageAnalytics.aggregate(
            records = history.records(),
            priceOf = { providerId, modelId -> prices["$providerId|$modelId"] },
            room = RoomFacts(
                conversations = conversations.size,
                messages = messages,
                toolCalls = toolCalls,
                toolFailures = toolFailures,
            ),
            nowEpochMs = clock(),
            windowDays = windowDays,
        )
    }
}
