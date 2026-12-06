package com.niro.core.presentation

import com.niro.core.contracts.PendingAttachment
import com.niro.core.contracts.GenerationError
import com.niro.core.contracts.GenerationRequest
import com.niro.core.contracts.LlmProvider
import com.niro.core.contracts.ModelDescriptor
import com.niro.core.contracts.ProviderCapabilities
import com.niro.core.contracts.ProviderCredential
import com.niro.core.contracts.StreamEvent
import com.niro.core.model.ConversationId
import com.niro.core.model.Message
import com.niro.core.model.MessageId
import com.niro.core.model.ModelId
import com.niro.core.model.ProviderId
import com.niro.core.model.Run
import com.niro.core.model.RunId
import com.niro.core.model.RunState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Attachment admission is a capability decision, not a stream error: an adapter that cannot serialise
 * attachments, or a model without vision, must refuse the send before a single network byte, never
 * silently drop the user's file.
 */
class AttachmentCapabilityTest {

    private class StubStore : RunStore {
        val messages = mutableListOf<Message>()
        var settledFailure: Pair<Run, GenerationError>? = null

        override suspend fun appendUserMessage(message: Message) {
            messages += message
        }

        override suspend fun beginRun(run: Run, assistantPlaceholder: Message) {
            messages += assistantPlaceholder
        }

        override suspend fun writeChunk(messageId: MessageId, runId: RunId, content: String, reasoning: String?): Boolean = true

        override suspend fun finalize(run: Run, content: String, reasoning: String?, atEpochMs: Long): Boolean = true

        override suspend fun settleFailure(run: Run, error: GenerationError, atEpochMs: Long) {
            settledFailure = run to error
        }

        override suspend fun cancelInterruptedRuns(atEpochMs: Long): Int = 0
    }

    private class CapabilityProvider(
        private val adapterSupportsAttachments: Boolean,
        private val modelSupportsVision: Boolean,
    ) : LlmProvider {
        override val id = ProviderId("capability-test")
        val requests = mutableListOf<GenerationRequest>()

        override fun knownModels() = listOf(
            ModelDescriptor(ModelId("vision-model"), "Vision", supportsVision = modelSupportsVision),
        )

        override fun capabilities() = ProviderCapabilities(attachments = adapterSupportsAttachments)

        override suspend fun listModels(credential: ProviderCredential) = Result.success(knownModels())

        override fun stream(request: GenerationRequest, credential: ProviderCredential): Flow<StreamEvent> = flow {
            requests += request
            emit(StreamEvent.TextDelta("ok"))
            emit(StreamEvent.Completed("stop"))
        }
    }

    /**
     * Pending, because the caller cannot know the user message id: the engine binds it at admission.
     * Passing a guessed id is the bug this type exists to prevent.
     */
    private fun pendingAttachment() = PendingAttachment(
        token = "att-1",
        mimeType = "image/png",
        base64 = "aGVsbG8=",
    )

    private fun engine(store: RunStore, testScope: kotlinx.coroutines.test.TestScope) = GenerationEngine(
        store,
        CoroutineScope(StandardTestDispatcher(testScope.testScheduler)),
        clock = { 1_000L },
        newId = object : () -> String {
            private var n = 0
            override fun invoke(): String = "id${n++}"
        },
    )

    private suspend fun send(engine: GenerationEngine, provider: LlmProvider) = engine.send(
        conversationId = ConversationId("c1"),
        text = "what is in this picture?",
        provider = provider,
        credential = ProviderCredential("k"),
        modelId = ModelId("vision-model"),
        pendingAttachments = listOf(pendingAttachment()),
    )

    @Test
    fun `adapter without a wire path refuses the send before any request`() = runTest {
        val store = StubStore()
        val provider = CapabilityProvider(adapterSupportsAttachments = false, modelSupportsVision = true)
        val engine = engine(store, this)

        send(engine, provider)
        advanceUntilIdle()

        assertTrue("the provider must never be called", provider.requests.isEmpty())
        val (run, error) = assertNotNullError(store)
        assertEquals(RunState.FAILED, run.state)
        assertTrue("expected BadRequest, got $error", error is GenerationError.BadRequest)
        assertTrue(engine.lastError.value is GenerationError.BadRequest)
    }

    @Test
    fun `model without vision refuses the send even when the adapter supports attachments`() = runTest {
        val store = StubStore()
        val provider = CapabilityProvider(adapterSupportsAttachments = true, modelSupportsVision = false)
        val engine = engine(store, this)

        send(engine, provider)
        advanceUntilIdle()

        assertTrue(provider.requests.isEmpty())
        val (_, error) = assertNotNullError(store)
        assertTrue(error is GenerationError.BadRequest)
    }

    @Test
    fun `capable adapter receives the attachment payload`() = runTest {
        val store = StubStore()
        val provider = CapabilityProvider(adapterSupportsAttachments = true, modelSupportsVision = true)
        val engine = engine(store, this)

        val result = send(engine, provider)
        advanceUntilIdle()

        assertTrue(result is SendResult.Accepted)
        assertEquals(1, provider.requests.size)
        val sent = provider.requests.single().attachments
        assertEquals(1, sent.size)
        assertEquals("image/png", sent.single().mimeType)
        assertEquals("aGVsbG8=", sent.single().base64)
        // The engine must bind the payload to the admitted user message, not to a caller guess.
        assertEquals((result as SendResult.Accepted).userMessageId, sent.single().messageId)
        assertEquals(null, store.settledFailure)
    }

    private fun assertNotNullError(store: StubStore): Pair<Run, GenerationError> {
        val settled = store.settledFailure
        assertNotNull("the run must be settled with a failure", settled)
        return settled!!
    }
}
