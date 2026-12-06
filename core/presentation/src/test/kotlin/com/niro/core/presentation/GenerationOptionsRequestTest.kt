package com.niro.core.presentation

import com.niro.core.contracts.GenerationError
import com.niro.core.contracts.GenerationOptions
import com.niro.core.contracts.GenerationRequest
import com.niro.core.contracts.LlmProvider
import com.niro.core.contracts.ModelDescriptor
import com.niro.core.contracts.ProviderCredential
import com.niro.core.contracts.StreamEvent
import com.niro.core.model.ConversationId
import com.niro.core.model.Message
import com.niro.core.model.MessageId
import com.niro.core.model.ModelId
import com.niro.core.model.ProviderId
import com.niro.core.model.Run
import com.niro.core.model.RunId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** PV-07: temperature / maxOutputTokens must survive the trip ViewModel -> engine -> provider. */
class GenerationOptionsRequestTest {

    private class Store : RunStore {
        val messages = mutableListOf<Message>()
        val runs = mutableListOf<Run>()

        override suspend fun appendUserMessage(message: Message) {
            if (messages.any { it.id == message.id }) return
            messages += message
        }

        override suspend fun beginRun(run: Run, assistantPlaceholder: Message) {
            runs += run
            messages += assistantPlaceholder
        }

        override suspend fun writeChunk(messageId: MessageId, runId: RunId, content: String, reasoning: String?): Boolean = true

        override suspend fun finalize(run: Run, content: String, reasoning: String?, atEpochMs: Long): Boolean {
            runs[runs.indexOfFirst { it.id == run.id }] = run
            return true
        }

        override suspend fun settleFailure(run: Run, error: GenerationError, atEpochMs: Long) {
            runs[runs.indexOfFirst { it.id == run.id }] = run
        }

        override suspend fun cancelInterruptedRuns(atEpochMs: Long): Int = 0

        override suspend fun findRun(runId: RunId): Run? = runs.firstOrNull { it.id == runId }

        override suspend fun findMessage(messageId: MessageId): Message? = messages.firstOrNull { it.id == messageId }
    }

    private class Recorder(private val supportsTools: Boolean = true) : LlmProvider {
        override val id = ProviderId("fake")
        val requests = mutableListOf<GenerationRequest>()

        override fun capabilities() = com.niro.core.contracts.ProviderCapabilities(tools = supportsTools)
        override fun knownModels() = listOf(ModelDescriptor(ModelId("m"), "M"))
        override suspend fun listModels(credential: ProviderCredential) = Result.success(emptyList<ModelDescriptor>())

        override fun stream(request: GenerationRequest, credential: ProviderCredential): Flow<StreamEvent> = flow {
            requests += request
            emit(StreamEvent.TextDelta("ok"))
            emit(StreamEvent.Completed("stop"))
        }
    }

    private fun engine(scope: CoroutineScope, store: RunStore) =
        GenerationEngine(store, scope, clock = { 1_000L }, newId = object : () -> String {
            private var n = 0
            override fun invoke(): String = "id${n++}"
        })

    @Test
    fun `configured sampling values reach the send request`() = runTest {
        val store = Store()
        val engine = engine(CoroutineScope(StandardTestDispatcher(testScheduler)), store)
        val provider = Recorder()
        val options = GenerationOptions(temperature = 0.3, maxOutputTokens = 256)

        engine.send(ConversationId("c"), "hi", provider, ProviderCredential("k"), ModelId("m"), options = options)
        advanceUntilIdle()

        assertEquals(0.3, provider.requests.single().temperature)
        assertEquals(256, provider.requests.single().maxOutputTokens)
    }

    @Test
    fun `tool schemas are sent only when the provider supports tools`() = runTest {
        val engine = engine(CoroutineScope(StandardTestDispatcher(testScheduler)), Store())
        val withoutTools = Recorder(supportsTools = false)
        val withTools = Recorder(supportsTools = true)
        val options = GenerationOptions(tools = mapOf("file_read" to "{}"))

        engine.send(ConversationId("local"), "hi", withoutTools, ProviderCredential(""), ModelId("m"), options = options)
        engine.send(ConversationId("cloud"), "hi", withTools, ProviderCredential(""), ModelId("m"), options = options)
        advanceUntilIdle()

        assertEquals(emptyMap<String, String>(), withoutTools.requests.single().tools)
        assertEquals(mapOf("file_read" to "{}"), withTools.requests.single().tools)
    }

    @Test
    fun `null settings stay null so the provider applies its own defaults`() = runTest {
        val store = Store()
        val engine = engine(CoroutineScope(StandardTestDispatcher(testScheduler)), store)
        val provider = Recorder()

        engine.send(
            ConversationId("c"),
            "hi",
            provider,
            ProviderCredential("k"),
            ModelId("m"),
            options = GenerationOptions(temperature = null, maxOutputTokens = null),
        )
        advanceUntilIdle()

        assertNull(provider.requests.single().temperature)
        assertNull(provider.requests.single().maxOutputTokens)
    }

    @Test
    fun `regenerate and retry forward the configured sampling values`() = runTest {
        val store = Store()
        val engine = engine(CoroutineScope(StandardTestDispatcher(testScheduler)), store)
        val provider = Recorder()
        val options = GenerationOptions(temperature = 0.9, maxOutputTokens = 1_024)

        val first = engine.send(
            ConversationId("c"),
            "hi",
            provider,
            ProviderCredential("k"),
            ModelId("m"),
            options = options,
        ) as SendResult.Accepted
        advanceUntilIdle()

        engine.regenerate(
            previousUserMessage = store.messages.first { it.id == first.userMessageId },
            provider = provider,
            credential = ProviderCredential("k"),
            modelId = ModelId("m"),
            history = store.messages,
            options = options,
        )
        advanceUntilIdle()

        engine.retry(first.runId, provider = provider, credential = ProviderCredential("k"), modelId = ModelId("m"), options = options)
        advanceUntilIdle()

        assertEquals(3, provider.requests.size)
        provider.requests.forEach { request ->
            assertEquals(0.9, request.temperature)
            assertEquals(1_024, request.maxOutputTokens)
        }
    }
}
