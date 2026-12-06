package com.niro.provider.cloud

import com.niro.core.contracts.ProviderCredential
import com.niro.core.contracts.StreamEvent
import com.niro.core.model.ProviderId
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * End-to-end wire proof: a real adapter, the real [OkHttpSseTransport], and a loopback HTTP server.
 * Each test asserts the exact method/path/auth header/body and writes the captured request to
 * `workspace/verification/provider_capture/<protocol>.json`.
 */
class WireCaptureTest {

    private val chatCredential = ProviderCredential("sk-chat-wire-secret")
    private val anthropicCredential = ProviderCredential("sk-ant-wire-secret")
    private val geminiCredential = ProviderCredential("g-wire-secret")

    // ---------------------------------------------------------------- openai chat-completions

    @Test
    fun `captures openai chat completions request on loopback wire`() = runBlocking {
        val server = RecordingHttpServer(
            sseBody = CHAT_SSE,
            modelsBody = OPENAI_MODELS,
        ).start()
        try {
            val provider = OpenAiCompatibleProvider(
                id = ProviderId("openai"),
                baseUrl = "${server.baseUrl}/v1",
            )
            val events = withTimeout(10_000) {
                provider.stream(
                    request(
                        model = "gpt-4.1-mini",
                        temperature = 0.2,
                        maxOutputTokens = 256,
                        systemPrompt = "You are Niro.",
                        thinking = true,
                    ),
                    chatCredential,
                ).toList()
            }
            assertEquals(
                listOf(
                    StreamEvent.TextDelta("Hello"),
                    StreamEvent.TextDelta(" from Niro"),
                    StreamEvent.Usage(11, 4),
                    StreamEvent.Completed("stop"),
                ),
                events,
            )
            val models = provider.listModels(chatCredential).getOrThrow()
            assertEquals(listOf("gpt-4.1-mini", "gpt-4o-mini"), models.map { it.modelId.value })

            val generate = server.requests.first { it.method == "POST" }
            assertEquals("/v1/chat/completions", generate.path)
            assertEquals("Bearer sk-chat-wire-secret", generate.headers["authorization"])
            val body = Json.parseToJsonElement(generate.body).jsonObject
            assertEquals("gpt-4.1-mini", body["model"]!!.jsonPrimitive.content)
            assertEquals("You are Niro.", body["messages"]!!.jsonArray[0].jsonObject["content"]!!.jsonPrimitive.content)
            assertEquals(0.2, body["temperature"]!!.jsonPrimitive.content.toDouble(), 0.0001)
            assertEquals(256, body["max_tokens"]!!.jsonPrimitive.content.toInt())
            assertEquals("medium", body["reasoning_effort"]!!.jsonPrimitive.content)
            assertFalse(generate.body.contains("sk-chat-wire-secret"))

            val discovery = server.requests.first { it.method == "GET" }
            assertEquals("/v1/models", discovery.path)
            assertEquals("Bearer sk-chat-wire-secret", discovery.headers["authorization"])

            ProviderCapture.record(
                protocol = "openai-chat-completions",
                adapter = "OpenAiCompatibleProvider",
                server = server,
                events = events,
                secret = chatCredential.secret,
            )
        } finally {
            server.close()
        }
        Unit
    }

    // ---------------------------------------------------------------- openai responses

    @Test
    fun `captures openai responses request on loopback wire`() = runBlocking {
        val server = RecordingHttpServer(sseBody = RESPONSES_SSE, modelsBody = OPENAI_MODELS).start()
        try {
            val provider = OpenAiResponsesProvider(
                id = ProviderId("openai-responses"),
                baseUrl = "${server.baseUrl}/v1",
            )
            val events = withTimeout(10_000) {
                provider.stream(
                    request(
                        model = "gpt-4.1",
                        temperature = 0.3,
                        maxOutputTokens = 800,
                        systemPrompt = "You are Niro.",
                        thinking = true,
                    ),
                    chatCredential,
                ).toList()
            }
            assertEquals(
                listOf(
                    StreamEvent.TextDelta("Hello"),
                    StreamEvent.TextDelta(" from Niro"),
                    StreamEvent.Usage(8, 3),
                    StreamEvent.Completed("completed"),
                ),
                events,
            )
            provider.listModels(chatCredential).getOrThrow()

            val generate = server.requests.first { it.method == "POST" }
            assertEquals("/v1/responses", generate.path)
            assertEquals("Bearer sk-chat-wire-secret", generate.headers["authorization"])
            val body = Json.parseToJsonElement(generate.body).jsonObject
            assertEquals("You are Niro.", body["instructions"]!!.jsonPrimitive.content)
            assertEquals(800, body["max_output_tokens"]!!.jsonPrimitive.content.toInt())
            assertEquals("medium", body["reasoning"]!!.jsonObject["effort"]!!.jsonPrimitive.content)
            assertEquals("/v1/models", server.requests.first { it.method == "GET" }.path)

            ProviderCapture.record(
                protocol = "openai-responses",
                adapter = "OpenAiResponsesProvider",
                server = server,
                events = events,
                secret = chatCredential.secret,
            )
        } finally {
            server.close()
        }
        Unit
    }

    // ---------------------------------------------------------------- anthropic messages

    @Test
    fun `captures anthropic messages request on loopback wire`() = runBlocking {
        val server = RecordingHttpServer(sseBody = ANTHROPIC_SSE, modelsBody = ANTHROPIC_MODELS).start()
        try {
            val provider = AnthropicProvider(
                id = ProviderId("anthropic"),
                baseUrl = "${server.baseUrl}/v1",
            )
            val events = withTimeout(10_000) {
                provider.stream(
                    request(
                        model = "claude-sonnet-4-5",
                        temperature = 0.4,
                        maxOutputTokens = 4096,
                        systemPrompt = "You are Niro.",
                    ),
                    anthropicCredential,
                ).toList()
            }
            assertEquals(
                listOf(
                    StreamEvent.TextDelta("Hello"),
                    StreamEvent.TextDelta(" from Niro"),
                    StreamEvent.Usage(14, 4),
                    StreamEvent.Completed("end_turn"),
                ),
                events,
            )
            val models = provider.listModels(anthropicCredential).getOrThrow()
            assertEquals(listOf("claude-sonnet-4-5"), models.map { it.modelId.value })
            assertEquals("Claude Sonnet 4.5", models.single().displayName)

            val generate = server.requests.first { it.method == "POST" }
            assertEquals("/v1/messages", generate.path)
            assertEquals("sk-ant-wire-secret", generate.headers["x-api-key"])
            assertEquals(AnthropicProvider.ANTHROPIC_VERSION, generate.headers["anthropic-version"])
            val body = Json.parseToJsonElement(generate.body).jsonObject
            assertEquals("You are Niro.", body["system"]!!.jsonPrimitive.content)
            assertEquals(4096, body["max_tokens"]!!.jsonPrimitive.content.toInt())

            val discovery = server.requests.first { it.method == "GET" }
            assertEquals("/v1/models", discovery.path)
            assertEquals("limit=1000", discovery.query)
            assertEquals(AnthropicProvider.ANTHROPIC_VERSION, discovery.headers["anthropic-version"])

            ProviderCapture.record(
                protocol = "anthropic-messages",
                adapter = "AnthropicProvider",
                server = server,
                events = events,
                secret = anthropicCredential.secret,
            )
        } finally {
            server.close()
        }
        Unit
    }

    // ---------------------------------------------------------------- gemini

    @Test
    fun `captures gemini streamGenerateContent request on loopback wire`() = runBlocking {
        val server = RecordingHttpServer(sseBody = GEMINI_SSE, modelsBody = GEMINI_MODELS).start()
        try {
            val provider = GeminiProvider(
                id = ProviderId("google"),
                baseUrl = server.baseUrl,
            )
            val events = withTimeout(10_000) {
                provider.stream(
                    request(
                        model = "models/gemini-2.5-flash",
                        temperature = 0.1,
                        maxOutputTokens = 512,
                        systemPrompt = "You are Niro.",
                        thinking = true,
                    ),
                    geminiCredential,
                ).toList()
            }
            assertTrue(events.contains(StreamEvent.Usage(12, 5)))
            assertEquals(StreamEvent.Completed("STOP"), events.last())
            val models = provider.listModels(geminiCredential).getOrThrow()
            assertEquals(listOf("gemini-2.5-flash"), models.map { it.modelId.value })

            val generate = server.requests.first { it.method == "POST" }
            assertEquals("/v1beta/models/gemini-2.5-flash:streamGenerateContent", generate.path)
            assertEquals("alt=sse", generate.query)
            assertEquals("g-wire-secret", generate.headers["x-goog-api-key"])
            val body = Json.parseToJsonElement(generate.body).jsonObject
            assertEquals("You are Niro.", body["systemInstruction"]!!.jsonObject["parts"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content)
            assertEquals(512, body["generationConfig"]!!.jsonObject["maxOutputTokens"]!!.jsonPrimitive.content.toInt())

            val discovery = server.requests.first { it.method == "GET" }
            assertEquals("/v1beta/models", discovery.path)
            assertEquals("pageSize=1000", discovery.query)

            ProviderCapture.record(
                protocol = "gemini",
                adapter = "GeminiProvider",
                server = server,
                events = events,
                secret = geminiCredential.secret,
            )
        } finally {
            server.close()
        }
        Unit
    }

    // ---------------------------------------------------------------- custom openai-compatible

    @Test
    fun `captures custom openai compatible request with explicit reasoning style`() = runBlocking {
        val server = RecordingHttpServer(sseBody = CHAT_SSE, modelsBody = CUSTOM_MODELS).start()
        try {
            val provider = OpenAiCompatibleProvider(
                id = ProviderId("custom"),
                baseUrl = "${server.baseUrl}/custom/v1",
                reasoningStyle = ReasoningStyle.QWEN_ENABLE_THINKING,
            )
            val events = withTimeout(10_000) {
                provider.stream(
                    request(
                        model = "qwen3-32b",
                        temperature = 0.6,
                        maxOutputTokens = 300,
                        systemPrompt = "You are Niro.",
                        thinking = true,
                    ),
                    chatCredential,
                ).toList()
            }
            assertEquals(StreamEvent.Completed("stop"), events.last())

            val generate = server.requests.first { it.method == "POST" }
            assertEquals("/custom/v1/chat/completions", generate.path)
            val body = Json.parseToJsonElement(generate.body).jsonObject
            assertEquals("true", body["enable_thinking"]!!.jsonPrimitive.content)
            assertTrue(body["reasoning_effort"] == null)

            ProviderCapture.record(
                protocol = "custom-openai-compatible",
                adapter = "OpenAiCompatibleProvider",
                server = server,
                events = events,
                secret = chatCredential.secret,
                extra = mapOf("reasoning_style" to "QWEN_ENABLE_THINKING"),
            )
        } finally {
            server.close()
        }
        Unit
    }

    companion object {
        const val CHAT_SSE = "data: {\"id\":\"chatcmpl-1\",\"object\":\"chat.completion.chunk\",\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"content\":\"Hello\"}}]}\n\n" +
            "data: {\"id\":\"chatcmpl-1\",\"choices\":[{\"index\":0,\"delta\":{\"content\":\" from Niro\"},\"finish_reason\":null}]}\n\n" +
            "data: {\"id\":\"chatcmpl-1\",\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}],\"usage\":{\"prompt_tokens\":11,\"completion_tokens\":4,\"total_tokens\":15}}\n\n" +
            "data: [DONE]\n\n"

        const val OPENAI_MODELS = "{\"object\":\"list\",\"data\":[" +
            "{\"id\":\"gpt-4.1-mini\",\"object\":\"model\",\"owned_by\":\"openai\"}," +
            "{\"id\":\"gpt-4o-mini\",\"object\":\"model\",\"owned_by\":\"openai\"}]}"

        const val CUSTOM_MODELS = "{\"object\":\"list\",\"data\":[" +
            "{\"id\":\"qwen3-32b\",\"object\":\"model\",\"owned_by\":\"custom\"}]}"

        const val RESPONSES_SSE = "event: response.created\ndata: {\"type\":\"response.created\",\"response\":{\"id\":\"resp_1\",\"status\":\"in_progress\"}}\n\n" +
            "event: response.output_text.delta\ndata: {\"type\":\"response.output_text.delta\",\"item_id\":\"msg_1\",\"delta\":\"Hello\"}\n\n" +
            "event: response.output_text.delta\ndata: {\"type\":\"response.output_text.delta\",\"item_id\":\"msg_1\",\"delta\":\" from Niro\"}\n\n" +
            "event: response.completed\ndata: {\"type\":\"response.completed\",\"response\":{\"id\":\"resp_1\",\"status\":\"completed\",\"stop_reason\":\"completed\",\"usage\":{\"input_tokens\":8,\"output_tokens\":3}}}\n\n"

        const val ANTHROPIC_SSE = "event: message_start\ndata: {\"type\":\"message_start\",\"message\":{\"id\":\"msg_1\",\"usage\":{\"input_tokens\":14,\"output_tokens\":1}}}\n\n" +
            "event: content_block_start\ndata: {\"type\":\"content_block_start\",\"index\":0,\"content_block\":{\"type\":\"text\",\"text\":\"\"}}\n\n" +
            "event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"text_delta\",\"text\":\"Hello\"}}\n\n" +
            "event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"text_delta\",\"text\":\" from Niro\"}}\n\n" +
            "event: message_delta\ndata: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"},\"usage\":{\"output_tokens\":4}}\n\n" +
            "event: message_stop\ndata: {\"type\":\"message_stop\"}\n\n"

        const val ANTHROPIC_MODELS = "{\"data\":[{\"type\":\"model\",\"id\":\"claude-sonnet-4-5\"," +
            "\"display_name\":\"Claude Sonnet 4.5\",\"created_at\":\"2025-09-29T00:00:00Z\"}]," +
            "\"has_more\":false,\"first_id\":\"claude-sonnet-4-5\",\"last_id\":\"claude-sonnet-4-5\"}"

        const val GEMINI_SSE = "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"Hello\"}],\"role\":\"model\"},\"index\":0}],\"usageMetadata\":{\"promptTokenCount\":12,\"candidatesTokenCount\":2,\"totalTokenCount\":14}}\n\n" +
            "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\" from Niro\"}],\"role\":\"model\"},\"finishReason\":\"STOP\",\"index\":0}],\"usageMetadata\":{\"promptTokenCount\":12,\"candidatesTokenCount\":5,\"totalTokenCount\":17}}\n\n"

        const val GEMINI_MODELS = "{\"models\":[" +
            "{\"name\":\"models/gemini-2.5-flash\",\"displayName\":\"Gemini 2.5 Flash\"," +
            "\"inputTokenLimit\":1048576,\"outputTokenLimit\":65536," +
            "\"supportedGenerationMethods\":[\"generateContent\",\"countTokens\"]}," +
            "{\"name\":\"models/text-embedding-004\",\"displayName\":\"Text Embedding 004\"," +
            "\"supportedGenerationMethods\":[\"embedContent\"]}]}"
    }
}
