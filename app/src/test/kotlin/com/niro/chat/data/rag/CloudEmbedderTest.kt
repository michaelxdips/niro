package com.niro.chat.data.rag

import com.niro.data.database.security.CredentialRead
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Cloud embedder: request shape, parser and every failure path that must reach the user as a named
 * fallback. The secret is checked for absence in every message this class can produce.
 */
class CloudEmbedderTest {

    private companion object {
        const val SECRET = "sk-embed-topsecret-123"
    }

    private class RecordingTransport(
        private val response: EmbeddingHttpResponse,
    ) : EmbeddingHttpTransport {
        val requests = mutableListOf<EmbeddingHttpRequest>()
        var throwOnPost: Throwable? = null

        override fun post(request: EmbeddingHttpRequest): EmbeddingHttpResponse {
            requests += request
            throwOnPost?.let { throw it }
            return response
        }
    }

    private fun config(endpoint: String = "https://api.example.test/v1/embeddings") = EmbedderConfig(
        endpoint = endpoint,
        model = "embed-small",
        credentialId = "embeddings",
    )

    private fun readable(): EmbedderCredentialReader = EmbedderCredentialReader { CredentialRead.Readable(SECRET) }

    private fun successBody(values: String = "0.1,0.2,-0.3") =
        """{"data":[{"embedding":[$values]}],"model":"embed-small"}"""

    @Test
    fun `one post carries the bearer token, the model and the text`() = runTest {
        val transport = RecordingTransport(EmbeddingHttpResponse(200, successBody()))
        val embedder = CloudEmbedder(config(), readable(), transport)

        val result = embedder.embed("quarterly budget")

        assertTrue(result.isSuccess)
        assertEquals(listOf(0.1f, 0.2f, -0.3f), result.getOrThrow().toList())
        val request = transport.requests.single()
        assertEquals("https://api.example.test/v1/embeddings", request.url)
        assertEquals("Bearer $SECRET", request.headers["Authorization"])
        assertTrue(request.body.contains("\"model\":\"embed-small\""))
        assertTrue(request.body.contains("quarterly budget"))
    }

    @Test
    fun `a non-2xx answer is a failure that never repeats the key`() = runTest {
        val transport = RecordingTransport(EmbeddingHttpResponse(401, """{"error":"bad key $SECRET"}"""))
        val embedder = CloudEmbedder(config(), readable(), transport)

        val failure = embedder.embed("quarterly budget").exceptionOrNull()

        assertTrue(failure is EmbeddingUnavailable)
        assertTrue(failure!!.message!!.contains("401"))
        assertFalse("the key must not reach a message", failure.message!!.contains(SECRET))
    }

    @Test
    fun `a missing key fails before any network byte`() = runTest {
        val transport = RecordingTransport(EmbeddingHttpResponse(200, successBody()))
        val embedder = CloudEmbedder(config(), { CredentialRead.Absent }, transport)

        val failure = embedder.embed("quarterly budget").exceptionOrNull()

        assertTrue(failure is EmbeddingUnavailable)
        assertTrue(failure!!.message!!.contains("No embedder key"))
        assertTrue(transport.requests.isEmpty())
    }

    @Test
    fun `an unreadable key fails and names the reason, not the record`() = runTest {
        val transport = RecordingTransport(EmbeddingHttpResponse(200, successBody()))
        val embedder = CloudEmbedder(
            config(),
            { CredentialRead.Unreadable(CredentialRead.Reason.UNDECRYPTABLE) },
            transport,
        )

        val failure = embedder.embed("quarterly budget").exceptionOrNull()

        assertTrue(failure!!.message!!.contains("UNDECRYPTABLE"))
        assertTrue(transport.requests.isEmpty())
    }

    @Test
    fun `blank text is refused without a request`() = runTest {
        val transport = RecordingTransport(EmbeddingHttpResponse(200, successBody()))

        val failure = CloudEmbedder(config(), readable(), transport).embed("   ").exceptionOrNull()

        assertTrue(failure is EmbeddingUnavailable)
        assertTrue(transport.requests.isEmpty())
    }

    @Test
    fun `an incomplete configuration is refused`() = runTest {
        val transport = RecordingTransport(EmbeddingHttpResponse(200, successBody()))
        val embedder = CloudEmbedder(config(endpoint = ""), readable(), transport)

        val failure = embedder.embed("text").exceptionOrNull()

        assertTrue(failure!!.message!!.contains("required"))
        assertTrue(transport.requests.isEmpty())
    }

    @Test
    fun `a body with no data array is refused`() = runTest {
        val transport = RecordingTransport(EmbeddingHttpResponse(200, """{"ok":true}"""))

        val failure = CloudEmbedder(config(), readable(), transport).embed("text").exceptionOrNull()

        assertTrue(failure!!.message!!.contains("no data array"))
    }

    @Test
    fun `a non-numeric component is refused instead of shrinking the vector`() = runTest {
        val transport = RecordingTransport(EmbeddingHttpResponse(200, successBody("0.1,\"nope\",0.3")))

        val failure = CloudEmbedder(config(), readable(), transport).embed("text").exceptionOrNull()

        assertTrue(failure!!.message!!.contains("non-numeric"))
    }

    @Test
    fun `an empty vector is refused`() = runTest {
        val transport = RecordingTransport(EmbeddingHttpResponse(200, successBody("")))

        val failure = CloudEmbedder(config(), readable(), transport).embed("text").exceptionOrNull()

        assertTrue(failure!!.message!!.contains("empty vector"))
    }

    @Test
    fun `a transport exception becomes a named failure`() = runTest {
        val transport = RecordingTransport(EmbeddingHttpResponse(200, successBody())).apply {
            throwOnPost = IllegalStateException("connection reset")
        }

        val failure = CloudEmbedder(config(), readable(), transport).embed("text").exceptionOrNull()

        assertTrue(failure is EmbeddingUnavailable)
        assertTrue(failure!!.message!!.contains("IllegalStateException"))
        assertFalse(failure.message!!.contains(SECRET))
    }
}
