package com.niro.provider.cloud

import com.niro.core.contracts.ProviderCredential
import com.niro.core.contracts.StreamEvent
import com.niro.core.model.ProviderId
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Every protocol must terminate on its own semantic marker, not on socket EOF. Each server here
 * flushes a valid terminal event and then keeps the connection open for ten seconds, so a passing
 * test proves the adapter stopped reading on purpose.
 */
class TerminalDetectionTest {

    private val credential = ProviderCredential("sk-terminal-secret")

    @Test
    fun `chat completions terminates on finish_reason while the socket stays open`() = runBlocking {
        val server = RecordingHttpServer(
            sseBody = "data: {\"choices\":[{\"index\":0,\"delta\":{\"content\":\"x\"},\"finish_reason\":\"stop\"}]}\n\n",
            holdOpenMillis = 10_000,
        ).start()
        try {
            val provider = OpenAiCompatibleProvider(id = ProviderId("openai"), baseUrl = "${server.baseUrl}/v1")
            val events = withTimeout(4_000) { provider.stream(request(), credential).toList() }

            assertEquals(StreamEvent.Completed("stop"), events.last())
        } finally {
            server.close()
        }
    }

    @Test
    fun `chat completions terminates on DONE while the socket stays open`() = runBlocking {
        val server = RecordingHttpServer(
            sseBody = "data: {\"choices\":[{\"index\":0,\"delta\":{\"content\":\"x\"}}]}\n\ndata: [DONE]\n\n",
            holdOpenMillis = 10_000,
        ).start()
        try {
            val provider = OpenAiCompatibleProvider(id = ProviderId("custom"), baseUrl = "${server.baseUrl}/v1")
            val events = withTimeout(4_000) { provider.stream(request(), credential).toList() }

            assertEquals(StreamEvent.Completed("done"), events.last())
        } finally {
            server.close()
        }
    }

    @Test
    fun `responses terminates on response completed while the socket stays open`() = runBlocking {
        val server = RecordingHttpServer(
            sseBody = "event: response.output_text.delta\ndata: {\"type\":\"response.output_text.delta\",\"delta\":\"x\"}\n\n" +
                "event: response.completed\ndata: {\"type\":\"response.completed\",\"response\":{\"status\":\"completed\",\"stop_reason\":\"completed\"}}\n\n",
            holdOpenMillis = 10_000,
        ).start()
        try {
            val provider = OpenAiResponsesProvider(id = ProviderId("openai"), baseUrl = "${server.baseUrl}/v1")
            val events = withTimeout(4_000) { provider.stream(request(), credential).toList() }

            assertEquals(StreamEvent.Completed("completed"), events.last())
        } finally {
            server.close()
        }
    }

    @Test
    fun `anthropic terminates on message_stop while the socket stays open`() = runBlocking {
        val server = RecordingHttpServer(
            sseBody = "event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"text_delta\",\"text\":\"x\"}}\n\n" +
                "event: message_stop\ndata: {\"type\":\"message_stop\"}\n\n",
            holdOpenMillis = 10_000,
        ).start()
        try {
            val provider = AnthropicProvider(id = ProviderId("anthropic"), baseUrl = "${server.baseUrl}/v1")
            val events = withTimeout(4_000) { provider.stream(request(), credential).toList() }

            assertEquals(StreamEvent.Completed(null), events.last())
        } finally {
            server.close()
        }
    }

    @Test
    fun `gemini terminates on finishReason while the socket stays open`() = runBlocking {
        val server = RecordingHttpServer(
            sseBody = "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"x\"}]},\"finishReason\":\"STOP\"}]}\n\n",
            holdOpenMillis = 10_000,
        ).start()
        try {
            val provider = GeminiProvider(id = ProviderId("google"), baseUrl = server.baseUrl)
            val events = withTimeout(4_000) { provider.stream(request(), credential).toList() }

            assertEquals(StreamEvent.Completed("STOP"), events.last())
        } finally {
            server.close()
        }
    }
}
