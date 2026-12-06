package com.niro.provider.cloud

import com.niro.core.contracts.GenerationAttachment
import com.niro.core.model.ProviderId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * One exact wire shape per protocol. These are the tests that justify
 * `ProviderCapabilities.attachments = true`: if a protocol's shape changes, the flag must go back to
 * false rather than the file being dropped in silence.
 */
class AttachmentWireTest {

    private val credential = com.niro.core.contracts.ProviderCredential("secret-value")
    private val image = imageAttachment(base64 = "iVBORw0KGgo=", mimeType = "image/png")
    private val requestWithImage = request(
        messages = listOf(userMessage("what is this?")),
        attachments = listOf(image),
    )

    private fun json(text: String): JsonElement = Json.parseToJsonElement(text)

    @Test
    fun `chat completions sends image_url data url next to the text part`() {
        val provider = OpenAiCompatibleProvider(
            id = ProviderId("openai"),
            baseUrl = "https://api.example.test/v1",
            transport = RecordingTransport(),
        )
        val body = jsonBody(provider.buildRequest(requestWithImage, credential))
        val message = body["messages"]!!.jsonArray.first { it.jsonObject["role"].toString().contains("user") }

        assertEquals(
            json(
                """[
                    {"type":"text","text":"what is this?"},
                    {"type":"image_url","image_url":{"url":"data:image/png;base64,iVBORw0KGgo="}}
                ]""",
            ),
            message.jsonObject["content"],
        )
        assertTrue(provider.capabilities().attachments)
    }

    @Test
    fun `responses sends input_image with a data url string`() {
        val provider = OpenAiResponsesProvider(
            id = ProviderId("openai-responses"),
            baseUrl = "https://api.example.test/v1",
            transport = RecordingTransport(),
        )
        val body = jsonBody(provider.buildRequest(requestWithImage, credential))
        val item = body["input"]!!.jsonArray.single().jsonObject

        assertEquals("user", item["role"]!!.toString().trim('"'))
        assertEquals(
            json(
                """[
                    {"type":"input_text","text":"what is this?"},
                    {"type":"input_image","image_url":"data:image/png;base64,iVBORw0KGgo="}
                ]""",
            ),
            item["content"],
        )
        assertTrue(provider.capabilities().attachments)
    }

    @Test
    fun `anthropic sends a base64 image source block`() {
        val provider = AnthropicProvider(
            id = ProviderId("anthropic"),
            baseUrl = "https://api.anthropic.test/v1",
            transport = RecordingTransport(),
        )
        val body = jsonBody(provider.buildRequest(requestWithImage, credential))
        val message = body["messages"]!!.jsonArray.single().jsonObject

        assertEquals("user", message["role"]!!.toString().trim('"'))
        assertEquals(
            json(
                """[
                    {"type":"text","text":"what is this?"},
                    {"type":"image","source":{"type":"base64","media_type":"image/png","data":"iVBORw0KGgo="}}
                ]""",
            ),
            message["content"],
        )
        assertTrue(provider.capabilities().attachments)
    }

    @Test
    fun `gemini sends inline_data with mime type and base64`() {
        val provider = GeminiProvider(
            id = ProviderId("google"),
            baseUrl = "https://generativelanguage.test",
            transport = RecordingTransport(),
        )
        val body = jsonBody(provider.buildRequest(requestWithImage, credential))
        val content = body["contents"]!!.jsonArray.single().jsonObject

        assertEquals("user", content["role"]!!.toString().trim('"'))
        assertEquals(
            json(
                """[
                    {"text":"what is this?"},
                    {"inline_data":{"mime_type":"image/png","data":"iVBORw0KGgo="}}
                ]""",
            ),
            content["parts"],
        )
        assertTrue(provider.capabilities().attachments)
    }

    @Test
    fun `text only messages keep the plain string content every protocol already used`() {
        val plain = request(messages = listOf(userMessage("hi")))
        val chat = jsonBody(
            OpenAiCompatibleProvider(
                id = ProviderId("openai"),
                baseUrl = "https://api.example.test/v1",
                transport = RecordingTransport(),
            ).buildRequest(plain, credential),
        )
        val response = jsonBody(
            OpenAiResponsesProvider(
                id = ProviderId("openai-responses"),
                baseUrl = "https://api.example.test/v1",
                transport = RecordingTransport(),
            ).buildRequest(plain, credential),
        )

        assertEquals(json("\"hi\""), chat["messages"]!!.jsonArray.last().jsonObject["content"])
        assertEquals(json("\"hi\""), response["input"]!!.jsonArray.single().jsonObject["content"])
    }

    @Test
    fun `a document attachment is refused instead of being dropped`() {
        val provider = OpenAiCompatibleProvider(
            id = ProviderId("openai"),
            baseUrl = "https://api.example.test/v1",
            transport = RecordingTransport(),
        )
        val attachment = GenerationAttachment(
            messageId = image.messageId,
            token = "doc-1",
            mimeType = "application/pdf",
            base64 = "JVBERi0=",
        )

        try {
            provider.buildRequest(requestWithImage.copy(attachments = listOf(attachment)), credential)
            fail("a non-image attachment must not be serialised")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("only images travel on the wire"))
        }
    }

    @Test
    fun `an attachment bound to a message outside the request is refused`() {
        val provider = AnthropicProvider(
            id = ProviderId("anthropic"),
            baseUrl = "https://api.anthropic.test/v1",
            transport = RecordingTransport(),
        )
        val orphan = imageAttachment(messageId = "gone")

        try {
            provider.buildRequest(requestWithImage.copy(attachments = listOf(orphan)), credential)
            fail("an unattached attachment must not be silently skipped")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("not in the request"))
        }
    }

    @Test
    fun `the secret never appears in an attachment body`() {
        val provider = OpenAiCompatibleProvider(
            id = ProviderId("openai"),
            baseUrl = "https://api.example.test/v1",
            transport = RecordingTransport(),
        )
        val wire = provider.buildRequest(requestWithImage, credential)

        assertFalse(wire.body.contains("secret-value"))
        assertTrue(wire.body.contains("data:image/png;base64,iVBORw0KGgo="))
    }
}
