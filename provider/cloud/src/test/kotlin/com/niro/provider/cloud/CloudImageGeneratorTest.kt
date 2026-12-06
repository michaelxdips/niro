package com.niro.provider.cloud

import java.util.Base64
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudImageGeneratorTest {

    private val samplePng = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    private val sampleB64 = Base64.getEncoder().encodeToString(samplePng)

    @Test
    fun `openai image client posts to images generations, respects auth precedence, and decodes b64_json`() = runTest {
        var capturedUrl = ""
        var capturedHeaders: Map<String, String> = emptyMap()
        var capturedBody = ""
        val client = OpenAiImageClient(
            baseUrl = "https://api.openai.com/v1/",
            apiKey = "sk-real",
            profile = ProviderNetworkProfile(
                extraHeaders = mapOf("X-Custom" to "one", "Authorization" to "Bearer spoofed"),
            ),
            transport = { url, headers, body ->
                capturedUrl = url
                capturedHeaders = headers
                capturedBody = body
                ImageHttpResponse(
                    status = 200,
                    body = """{"data":[{"b64_json":"$sampleB64","revised_prompt":"refined prompt"}]}""",
                )
            },
        )

        val result = client.generate(prompt = "evergreen studio", size = "1024x1024", quality = "high")

        assertEquals("https://api.openai.com/v1/images/generations", capturedUrl)
        assertEquals("Bearer sk-real", capturedHeaders["Authorization"])
        assertEquals("one", capturedHeaders["X-Custom"])
        assertTrue(capturedBody.contains("\"model\":\"gpt-image-1\""))
        assertTrue(result is CloudImageResult.Success)
        val success = result as CloudImageResult.Success
        assertArrayEquals(samplePng, success.bytes)
        assertEquals("refined prompt", success.revisedPrompt)
    }

    @Test
    fun `gemini image client supports imagen predict and gemini generateContent endpoints`() = runTest {
        var predictUrl = ""
        val imagenClient = GeminiImageClient(
            baseUrl = "https://generativelanguage.googleapis.com/v1beta",
            apiKey = "AIza-key",
            transport = { url, headers, _ ->
                predictUrl = url
                assertEquals("AIza-key", headers["x-goog-api-key"])
                ImageHttpResponse(
                    status = 200,
                    body = """{"predictions":[{"bytesBase64Encoded":"$sampleB64","mimeType":"image/png"}]}""",
                )
            },
        )
        val imagenResult = imagenClient.generate(prompt = "botanical sketch")
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/imagen-3.0-generate-002:predict",
            predictUrl,
        )
        assertArrayEquals(samplePng, (imagenResult as CloudImageResult.Success).bytes)

        var multimodalUrl = ""
        val multimodalClient = GeminiImageClient(
            baseUrl = "https://generativelanguage.googleapis.com/v1beta",
            apiKey = "AIza-key",
            transport = { url, _, body ->
                multimodalUrl = url
                assertTrue(body.contains("IMAGE"))
                ImageHttpResponse(
                    status = 200,
                    body = """{"candidates":[{"content":{"parts":[{"text":"caption"},{"inlineData":{"mimeType":"image/png","data":"$sampleB64"}}]}}]}""",
                )
            },
        )
        val multimodalResult = multimodalClient.generate(
            prompt = "botanical sketch",
            model = "gemini-2.0-flash-preview-image-generation",
        )
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.0-flash-preview-image-generation:generateContent",
            multimodalUrl,
        )
        val success = multimodalResult as CloudImageResult.Success
        assertArrayEquals(samplePng, success.bytes)
        assertEquals("caption", success.revisedPrompt)
    }

    @Test
    fun `http error responses return CloudImageResult Failure`() = runTest {
        val client = OpenAiImageClient(
            baseUrl = "https://api.openai.com/v1",
            apiKey = "sk-bad",
            transport = { _, _, _ -> ImageHttpResponse(status = 401, body = """{"error":{"message":"invalid key"}}""") },
        )

        val result = client.generate(prompt = "hello")

        assertTrue(result is CloudImageResult.Failure)
        assertTrue((result as CloudImageResult.Failure).message.contains("HTTP 401"))
    }
}
