package com.niro.provider.cloud

import com.niro.core.contracts.GenerationRequest
import com.niro.core.contracts.ProviderCredential
import com.niro.core.contracts.ReasoningEffort
import com.niro.core.contracts.StreamEvent
import com.niro.core.contracts.ToolRoundResult
import com.niro.core.model.BranchId
import com.niro.core.model.ConversationId
import com.niro.core.model.Message
import com.niro.core.model.MessageId
import com.niro.core.model.MessageRole
import com.niro.core.model.ModelId
import com.niro.core.model.ProviderId
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReasoningEffortAndDeepSeekWireTest {

    private val json = Json { ignoreUnknownKeys = true }

    private fun userMessage(id: String, text: String) = Message(
        id = MessageId(id),
        conversationId = ConversationId("conv-1"),
        parentMessageId = null,
        branchId = BranchId("main"),
        role = MessageRole.USER,
        content = text,
        createdAtEpochMs = 1L,
    )

    private fun assistantMessage(id: String, text: String, reasoning: String? = null) = Message(
        id = MessageId(id),
        conversationId = ConversationId("conv-1"),
        parentMessageId = null,
        branchId = BranchId("main"),
        role = MessageRole.ASSISTANT,
        content = text,
        reasoning = reasoning,
        createdAtEpochMs = 2L,
    )

    @Test
    fun `reasoning effort maps accurately across openai, openrouter, responses, anthropic, and gemini`() {
        val openaiLow = OpenAiCompatibleProvider(
            id = ProviderId("openai"),
            baseUrl = "https://api.openai.com/v1",
            reasoningStyle = ReasoningStyle.OPENAI_EFFORT,
        ).buildRequest(
            GenerationRequest(
                modelId = ModelId("o3-mini"),
                messages = listOf(userMessage("m1", "hi")),
                systemPrompt = null,
                temperature = null,
                maxOutputTokens = 4096,
                thinkingEnabled = true,
                reasoningEffort = ReasoningEffort.HIGH,
            ),
            ProviderCredential("sk-test"),
        )
        val openaiJson = json.parseToJsonElement(openaiLow.body).jsonObject
        assertEquals("high", openaiJson["reasoning_effort"]?.jsonPrimitive?.content)

        val openrouterReq = OpenAiCompatibleProvider(
            id = ProviderId("openrouter"),
            baseUrl = "https://openrouter.ai/api/v1",
            reasoningStyle = ReasoningStyle.OPENROUTER,
        ).buildRequest(
            GenerationRequest(
                modelId = ModelId("model-r"),
                messages = listOf(userMessage("m1", "hi")),
                systemPrompt = null,
                temperature = null,
                maxOutputTokens = 4096,
                thinkingEnabled = true,
                reasoningEffort = ReasoningEffort.MAX,
            ),
            ProviderCredential("sk-test"),
        )
        val openrouterJson = json.parseToJsonElement(openrouterReq.body).jsonObject
        assertEquals("max", openrouterJson["reasoning"]?.jsonObject?.get("effort")?.jsonPrimitive?.content)

        val responsesReq = OpenAiResponsesProvider(
            baseUrl = "https://api.openai.com/v1",
        ).buildRequest(
            GenerationRequest(
                modelId = ModelId("o3"),
                messages = listOf(userMessage("m1", "hi")),
                systemPrompt = null,
                temperature = null,
                maxOutputTokens = 4096,
                thinkingEnabled = true,
                reasoningEffort = ReasoningEffort.LOW,
            ),
            ProviderCredential("sk-test"),
        )
        val responsesJson = json.parseToJsonElement(responsesReq.body).jsonObject
        assertEquals("low", responsesJson["reasoning"]?.jsonObject?.get("effort")?.jsonPrimitive?.content)

        val anthropicReq = AnthropicProvider(
            baseUrl = "https://api.anthropic.com/v1",
        ).buildRequest(
            GenerationRequest(
                modelId = ModelId("claude-sonnet"),
                messages = listOf(userMessage("m1", "hi")),
                systemPrompt = null,
                temperature = null,
                maxOutputTokens = 16000,
                thinkingEnabled = true,
                reasoningEffort = ReasoningEffort.HIGH,
            ),
            ProviderCredential("sk-ant"),
        )
        val anthropicJson = json.parseToJsonElement(anthropicReq.body).jsonObject
        assertEquals(8192, anthropicJson["thinking"]?.jsonObject?.get("budget_tokens")?.jsonPrimitive?.content?.toInt())

        val geminiReq = GeminiProvider(
            baseUrl = "https://generativelanguage.googleapis.com/v1beta",
        ).buildRequest(
            GenerationRequest(
                modelId = ModelId("gemini-2.5-pro"),
                messages = listOf(userMessage("m1", "hi")),
                systemPrompt = null,
                temperature = null,
                maxOutputTokens = 8192,
                thinkingEnabled = true,
                reasoningEffort = ReasoningEffort.MINIMAL,
            ),
            ProviderCredential("gem-key"),
        )
        val geminiJson = json.parseToJsonElement(geminiReq.body).jsonObject
        assertEquals(
            512,
            geminiJson["generationConfig"]?.jsonObject?.get("thinkingConfig")?.jsonObject?.get("thinkingBudget")?.jsonPrimitive?.content?.toInt(),
        )
    }

    @Test
    fun `deepseek omits reasoning_content on non-tool history and replays it only inside active tool round`() {
        val provider = OpenAiCompatibleProvider(
            id = ProviderId("deepseek"),
            baseUrl = "https://api.deepseek.com/v1",
            reasoningStyle = ReasoningStyle.DEEPSEEK,
        )

        // Turn 2 after non-tool turn 1, with tools advertised: no reasoning_content anywhere on old turn.
        val nonToolTurnReq = provider.buildRequest(
            GenerationRequest(
                modelId = ModelId("deepseek-reasoner"),
                messages = listOf(
                    userMessage("u1", "first question"),
                    assistantMessage("a1", "first answer", reasoning = "old chain of thought"),
                    userMessage("u2", "second question"),
                ),
                systemPrompt = null,
                temperature = null,
                maxOutputTokens = 4096,
                tools = mapOf("file_read" to """{"type":"object","properties":{"path":{"type":"string"}}}"""),
                thinkingEnabled = true,
                reasoningEffort = ReasoningEffort.HIGH,
            ),
            ProviderCredential("ds-key"),
        )
        val nonToolJson = json.parseToJsonElement(nonToolTurnReq.body).jsonObject
        assertNull("DeepSeek must not send OpenAI reasoning_effort", nonToolJson["reasoning_effort"])
        val nonToolMessages = nonToolJson["messages"]!!.jsonArray
        val prevAssistant = nonToolMessages[1].jsonObject
        assertFalse(
            "previous completed turn without tool calls must not carry reasoning_content",
            prevAssistant.containsKey("reasoning_content"),
        )

        // Active tool-round continuation: assistant tool_calls message replays reasoning_content, while
        // previous completed user/assistant turns stay clean.
        val toolRoundReq = provider.buildRequest(
            GenerationRequest(
                modelId = ModelId("deepseek-reasoner"),
                messages = listOf(
                    userMessage("u1", "first question"),
                    assistantMessage("a1", "first answer", reasoning = "old chain of thought"),
                    userMessage("u2", "read foo.txt"),
                ),
                systemPrompt = null,
                temperature = null,
                maxOutputTokens = 4096,
                tools = mapOf("file_read" to """{"type":"object","properties":{"path":{"type":"string"}}}"""),
                thinkingEnabled = true,
                assistantReasoning = "thinking about foo.txt",
                toolResults = listOf(
                    ToolRoundResult(
                        callId = "call_1",
                        toolName = "file_read",
                        argumentsJson = """{"path":"foo.txt"}""",
                        output = "bar",
                    ),
                ),
            ),
            ProviderCredential("ds-key"),
        )
        val toolRoundJson = json.parseToJsonElement(toolRoundReq.body).jsonObject
        val roundMessages = toolRoundJson["messages"]!!.jsonArray
        assertFalse(roundMessages[1].jsonObject.containsKey("reasoning_content"))
        val replayAssistant = roundMessages.last { it.jsonObject["role"]?.jsonPrimitive?.content == "assistant" }.jsonObject
        assertEquals("thinking about foo.txt", replayAssistant["reasoning_content"]?.jsonPrimitive?.content)
        assertTrue(replayAssistant.containsKey("tool_calls"))
    }

    @Test
    fun `anthropic and gemini capture and replay thinking signature and thoughtSignature on tool rounds`() = runBlocking {
        val anthropicTransport = SseTransport {
            flowOf(
                SseFrame("content_block_delta", """{"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":"step 1"}}"""),
                SseFrame("content_block_delta", """{"type":"content_block_delta","index":0,"delta":{"type":"signature_delta","signature":"sig-abc"}}"""),
                SseFrame("content_block_start", """{"type":"content_block_start","index":1,"content_block":{"type":"tool_use","id":"tu_1","name":"file_read"}}"""),
                SseFrame("content_block_delta", """{"type":"content_block_delta","index":1,"delta":{"type":"input_json_delta","partial_json":"{\"path\":\"a.txt\"}"}}"""),
                SseFrame("content_block_stop", """{"type":"content_block_stop","index":1}"""),
                SseFrame("message_stop", """{"type":"message_stop"}"""),
            )
        }
        val anthropic = AnthropicProvider(transport = anthropicTransport)
        val antEvents = anthropic.stream(
            GenerationRequest(
                modelId = ModelId("claude-sonnet"),
                messages = listOf(userMessage("u1", "hi")),
                systemPrompt = null,
                temperature = null,
                maxOutputTokens = 4096,
                thinkingEnabled = true,
            ),
            ProviderCredential("sk-ant"),
        ).toList()
        val capturedSig = antEvents.filterIsInstance<StreamEvent.ReasoningSignature>().single().signature
        assertEquals("sig-abc", capturedSig)

        val antReplay = anthropic.buildRequest(
            GenerationRequest(
                modelId = ModelId("claude-sonnet"),
                messages = listOf(userMessage("u1", "hi")),
                systemPrompt = null,
                temperature = null,
                maxOutputTokens = 4096,
                thinkingEnabled = true,
                assistantReasoning = "step 1",
                reasoningSignature = capturedSig,
                toolResults = listOf(
                    ToolRoundResult("tu_1", "file_read", """{"path":"a.txt"}""", "content"),
                ),
            ),
            ProviderCredential("sk-ant"),
        )
        val antReplayJson = json.parseToJsonElement(antReplay.body).jsonObject
        val assistantContent = antReplayJson["messages"]!!.jsonArray
            .last { it.jsonObject["role"]?.jsonPrimitive?.content == "assistant" }
            .jsonObject["content"]!!.jsonArray
        assertEquals("thinking", assistantContent[0].jsonObject["type"]?.jsonPrimitive?.content)
        assertEquals("sig-abc", assistantContent[0].jsonObject["signature"]?.jsonPrimitive?.content)
        assertEquals("tool_use", assistantContent[1].jsonObject["type"]?.jsonPrimitive?.content)

        val geminiTransport = SseTransport {
            flowOf(
                SseFrame(
                    null,
                    """{"candidates":[{"content":{"parts":[{"functionCall":{"name":"file_read","args":{"path":"a.txt"}},"thoughtSignature":"tsig-xyz"}]},"finishReason":"STOP"}]}""",
                ),
            )
        }
        val gemini = GeminiProvider(transport = geminiTransport)
        val gemEvents = gemini.stream(
            GenerationRequest(
                modelId = ModelId("gemini-2.5-pro"),
                messages = listOf(userMessage("u1", "hi")),
                systemPrompt = null,
                temperature = null,
                maxOutputTokens = 4096,
                thinkingEnabled = true,
            ),
            ProviderCredential("gem-key"),
        ).toList()
        val callEvent = gemEvents.filterIsInstance<StreamEvent.ToolCallRequested>().single()
        assertEquals("tsig-xyz", callEvent.thoughtSignature)

        val gemReplay = gemini.buildRequest(
            GenerationRequest(
                modelId = ModelId("gemini-2.5-pro"),
                messages = listOf(userMessage("u1", "hi")),
                systemPrompt = null,
                temperature = null,
                maxOutputTokens = 4096,
                thinkingEnabled = true,
                toolResults = listOf(
                    ToolRoundResult(
                        callId = callEvent.callId,
                        toolName = callEvent.toolName,
                        argumentsJson = callEvent.argumentsJson,
                        output = "content",
                        thoughtSignature = callEvent.thoughtSignature,
                    ),
                ),
            ),
            ProviderCredential("gem-key"),
        )
        val gemReplayJson = json.parseToJsonElement(gemReplay.body).jsonObject
        val modelPart = gemReplayJson["contents"]!!.jsonArray
            .last { it.jsonObject["role"]?.jsonPrimitive?.content == "model" }
            .jsonObject["parts"]!!.jsonArray[0].jsonObject
        assertEquals("tsig-xyz", modelPart["thoughtSignature"]?.jsonPrimitive?.content)
    }
}
