package com.niro.provider.cloud

import com.niro.core.contracts.GenerationAttachment
import com.niro.core.contracts.GenerationRequest
import com.niro.core.contracts.ModelDescriptor
import com.niro.core.contracts.ProviderCredential
import com.niro.core.contracts.StreamEvent
import com.niro.core.contracts.StructuredOutputSchema
import com.niro.core.contracts.ToolRoundResult
import com.niro.core.model.BranchId
import com.niro.core.model.ConversationId
import com.niro.core.model.Message
import com.niro.core.model.MessageId
import com.niro.core.model.MessageRole
import com.niro.core.model.ModelId
import com.niro.core.model.ProviderId
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Wave6ProvidersAndStructuredOutputTest {

    @Test
    fun minimaxPresetStreamsThinkTagsAndReplaysToolRoundsCleanly() = runBlocking {
        val frames = listOf(
            SseFrame(event = null, data = """{"choices":[{"delta":{"content":"<think>check file</think>Calling tool"},"finish_reason":null}]}"""),
            SseFrame(event = null, data = """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_mm_1","function":{"name":"file_read","arguments":"{\"path\":\"notes.txt\"}"}}]},"finish_reason":"tool_calls"}]}"""),
            SseFrame(event = null, data = "[DONE]"),
        )
        val provider = OpenAiCompatibleProvider(
            id = ProviderId("minimax"),
            baseUrl = "https://api.minimax.io/v1",
            reasoningStyle = ReasoningStyle.MINIMAX,
            transport = SseTransport { flow { frames.forEach { emit(it) } } },
        )

        val request = GenerationRequest(
            modelId = ModelId("MiniMax-M1"),
            messages = listOf(
                Message(
                    id = MessageId("m1"),
                    conversationId = ConversationId("c1"),
                    parentMessageId = null,
                    branchId = BranchId("main"),
                    role = MessageRole.USER,
                    content = "Read notes.txt",
                    createdAtEpochMs = 1L,
                ),
            ),
            systemPrompt = null,
            temperature = null,
            maxOutputTokens = null,
            thinkingEnabled = true,
            tools = mapOf("file_read" to """{"type":"object","properties":{"path":{"type":"string"}}}"""),
            toolResults = listOf(
                ToolRoundResult(
                    callId = "call_prev",
                    toolName = "file_read",
                    argumentsJson = """{"path":"a.txt"}""",
                    output = "alpha",
                ),
            ),
            assistantReasoning = "Prior minimax reasoning trace",
        )

        val wire = provider.buildRequest(request, ProviderCredential("sk-mm"))
        val body = Json.parseToJsonElement(wire.body).jsonObject
        val assistantMsg = body["messages"]!!.toString()
        assertTrue(assistantMsg.contains("Prior minimax reasoning trace"))

        val events = provider.stream(request, ProviderCredential("sk-mm")).toList()
        assertTrue(events.any { it is StreamEvent.ReasoningDelta && it.text.contains("check file") })
        assertTrue(events.any { it is StreamEvent.ToolCallRequested && it.toolName == "file_read" })
    }

    @Test
    fun modelCapabilityMatrixDistinguishesKnownAndUnknownAndRejectsUnsupportedBeforeUpload() {
        val gpt4o = ModelCapabilityMatrix.enrich(ModelDescriptor(ModelId("gpt-4o"), "GPT-4o"))
        assertEquals(true, gpt4o.supportsVision)
        assertEquals(true, gpt4o.supportsTools)
        assertEquals(true, gpt4o.supportsStructuredOutput)

        val minimaxM1 = ModelCapabilityMatrix.enrich(ModelDescriptor(ModelId("MiniMax-M1"), "MiniMax M1"))
        assertEquals(true, minimaxM1.supportsTools)
        assertEquals(true, minimaxM1.supportsReasoning)

        val custom = ModelCapabilityMatrix.enrich(ModelDescriptor(ModelId("custom-local-7b"), "Custom 7B"))
        assertNull(custom.supportsReasoning)
        assertNull(custom.supportsStructuredOutput)

        val noVisionModel = ModelDescriptor(
            modelId = ModelId("deepseek-chat"),
            displayName = "DeepSeek Chat",
            supportsVision = false,
            supportsStructuredOutput = false,
        )
        val imageReq = GenerationRequest(
            modelId = noVisionModel.modelId,
            messages = emptyList(),
            systemPrompt = null,
            temperature = null,
            maxOutputTokens = null,
            attachments = listOf(
                GenerationAttachment(MessageId("u1"), "tok1", "image/png", "AA=="),
            ),
        )
        assertTrue(ModelCapabilityMatrix.validateRequest(noVisionModel, imageReq).isFailure)

        val schemaReq = GenerationRequest(
            modelId = noVisionModel.modelId,
            messages = emptyList(),
            systemPrompt = null,
            temperature = null,
            maxOutputTokens = null,
            responseSchema = StructuredOutputSchema("s", """{"type":"object"}"""),
        )
        assertTrue(ModelCapabilityMatrix.validateRequest(noVisionModel, schemaReq).isFailure)
    }

    @Test
    fun structuredOutputsSerializeOnWireForOpenAiResponsesAndGemini() {
        val schema = StructuredOutputSchema(
            name = "invoice_summary",
            schemaJson = """{"type":"object","properties":{"total":{"type":"number"},"vendor":{"type":"string"}},"required":["total","vendor"]}""",
            strict = true,
        )
        val req = GenerationRequest(
            modelId = ModelId("gpt-4o"),
            messages = listOf(
                Message(
                    id = MessageId("m1"),
                    conversationId = ConversationId("c1"),
                    parentMessageId = null,
                    branchId = BranchId("main"),
                    role = MessageRole.USER,
                    content = "Summarize invoice",
                    createdAtEpochMs = 1L,
                ),
            ),
            systemPrompt = null,
            temperature = null,
            maxOutputTokens = null,
            responseSchema = schema,
        )

        val compat = OpenAiCompatibleProvider(ProviderId("openai"), "https://api.openai.com/v1")
        assertTrue(compat.capabilities().structuredOutput)
        val compatJson = Json.parseToJsonElement(compat.buildRequest(req, ProviderCredential("k")).body).jsonObject
        val rf = compatJson["response_format"]!!.jsonObject
        assertEquals("json_schema", rf["type"]!!.jsonPrimitive.content)
        assertEquals("invoice_summary", rf["json_schema"]!!.jsonObject["name"]!!.jsonPrimitive.content)

        val responses = OpenAiResponsesProvider(ProviderId("openai"), "https://api.openai.com/v1")
        assertTrue(responses.capabilities().structuredOutput)
        val respJson = Json.parseToJsonElement(responses.buildRequest(req, ProviderCredential("k")).body).jsonObject
        val fmt = respJson["text"]!!.jsonObject["format"]!!.jsonObject
        assertEquals("json_schema", fmt["type"]!!.jsonPrimitive.content)
        assertEquals("invoice_summary", fmt["name"]!!.jsonPrimitive.content)

        val gemini = GeminiProvider()
        assertTrue(gemini.capabilities().structuredOutput)
        val gemJson = Json.parseToJsonElement(
            gemini.buildRequest(req.copy(modelId = ModelId("gemini-2.5-pro")), ProviderCredential("k")).body,
        ).jsonObject
        val gc = gemJson["generationConfig"]!!.jsonObject
        assertEquals("application/json", gc["responseMimeType"]!!.jsonPrimitive.content)
        assertTrue(gc["responseSchema"] != null)
    }
}
