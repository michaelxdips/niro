package com.niro.tool.mcp

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** One MCP HTTP exchange. Headers are deliberately not echoed back: they may carry credentials. */
data class McpHttpResponse(
    val status: Int,
    val contentType: String?,
    val body: String,
    val sessionId: String? = null,
)

/**
 * Transport boundary, one POST per JSON-RPC message. Tests substitute a scripted implementation, so
 * every codec and lifecycle assertion runs without a socket.
 *
 * Implementations must not log the request headers; that is where an MCP server's token lives.
 */
fun interface McpTransport {
    suspend fun post(url: String, headers: Map<String, String>, body: String): McpHttpResponse
}

/** Default transport: one JSON POST, response read to completion, either JSON or an SSE body. */
class OkHttpMcpTransport(
    private val client: OkHttpClient = defaultMcpHttpClient(),
) : McpTransport {

    override suspend fun post(
        url: String,
        headers: Map<String, String>,
        body: String,
    ): McpHttpResponse = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(url)
            .apply { headers.forEach { (name, value) -> header(name, value) } }
            .post(body.toRequestBody(JSON_MEDIA))
            .build()
        client.newCall(request).execute().use { response ->
            McpHttpResponse(
                status = response.code,
                contentType = response.header("Content-Type"),
                body = response.body.string(),
                sessionId = response.header("Mcp-Session-Id")?.trim()?.takeIf { it.isNotEmpty() },
            )
        }
    }

    private companion object {
        val JSON_MEDIA = "application/json".toMediaType()
    }
}

/**
 * A request/response MCP server is never a long-lived stream for this client: the body arrives and
 * the exchange ends, so a read timeout is safe and a hung server cannot pin a tool call forever.
 */
fun defaultMcpHttpClient(): OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(30, TimeUnit.SECONDS)
    .readTimeout(60, TimeUnit.SECONDS)
    .build()
