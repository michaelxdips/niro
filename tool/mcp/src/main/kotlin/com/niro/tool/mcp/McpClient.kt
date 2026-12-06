package com.niro.tool.mcp

import com.niro.core.contracts.ToolResult
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** What `initialize` told us about the server. */
data class McpServerInfo(
    val name: String,
    val version: String,
    val protocolVersion: String,
)

/** One entry of `tools/list`, inputSchema kept as the JSON Schema object the wire carried. */
data class McpToolDescriptor(
    val name: String,
    val description: String,
    val inputSchema: JsonObject?,
)

/**
 * JSON-RPC client for one MCP server at [url].
 *
 * Lifecycle is `initialize` -> `tools/list` -> `tools/call`, performed on demand: [listTools] and
 * [callTool] both complete the handshake first, so a caller cannot skip it by accident. Nothing here
 * throws out of a public method, every failure is a [Result] or a failed [ToolResult], because an
 * unreachable server must not crash a generation.
 */
class McpClient(
    val serverName: String,
    val url: String,
    private val headers: Map<String, String> = emptyMap(),
    private val transport: McpTransport = OkHttpMcpTransport(),
) {
    private val nextId = AtomicLong()
    private val handshakeLock = Mutex()

    @Volatile
    private var info: McpServerInfo? = null

    @Volatile
    private var sessionId: String? = null

    private class SessionExpiredException(message: String) : Exception(message)

    suspend fun initialize(): Result<McpServerInfo> {
        info?.let { return Result.success(it) }
        return handshakeLock.withLock {
            val ready = info
            if (ready != null) {
                Result.success(ready)
            } else {
                attempt { handshake() }.onSuccess { info = it }
            }
        }
    }

    suspend fun listTools(): Result<List<McpToolDescriptor>> {
        val ready = initialize()
        if (ready.isFailure) return Result.failure(ready.exceptionOrNull()!!)
        return attempt {
            val result = rpcWithSessionRecovery("tools/list", JsonObject(emptyMap()))
            (result["tools"] as? JsonArray).orEmpty().mapNotNull { element ->
                val obj = element as? JsonObject ?: return@mapNotNull null
                val name = obj["name"].textOrNull() ?: return@mapNotNull null
                McpToolDescriptor(
                    name = name,
                    description = obj["description"].textOrNull().orEmpty(),
                    inputSchema = obj["inputSchema"] as? JsonObject,
                )
            }
        }
    }

    /** Calls [remoteName] with an already-rendered JSON object of arguments. Never throws. */
    suspend fun callTool(remoteName: String, argumentsJson: String): ToolResult {
        val arguments = parseArguments(argumentsJson)
            ?: return ToolResult.Failure("invalid arguments JSON for $remoteName: expected an object")
        val ready = initialize()
        if (ready.isFailure) {
            return ToolResult.Failure(
                "MCP server $serverName unavailable: ${ready.exceptionOrNull()?.message}",
            )
        }
        val params = buildJsonObject {
            put("name", remoteName)
            put("arguments", arguments)
        }
        val outcome = attempt { rpcWithSessionRecovery("tools/call", params) }
        return outcome.fold(
            onSuccess = { result ->
                val text = renderContent(result)
                if (result["isError"].flagOrNull() == true) ToolResult.Failure(text) else ToolResult.Success(text)
            },
            onFailure = { error ->
                ToolResult.Failure("MCP tool $remoteName on $serverName failed: ${error.message}")
            },
        )
    }

    private suspend fun handshake(): McpServerInfo {
        sessionId = null
        val params = buildJsonObject {
            put("protocolVersion", PROTOCOL_VERSION)
            putJsonObject("clientInfo") {
                put("name", CLIENT_NAME)
                put("version", CLIENT_VERSION)
            }
            // No sampling, roots, or elicitation: this client only calls tools.
            putJsonObject("capabilities") {}
        }
        val result = rpcRaw("initialize", params, includeSession = false)
        // The spec requires this notification before any request after the handshake. A server that
        // answers 202 with no body is normal, so its outcome cannot fail the handshake.
        notify("notifications/initialized")
        return McpServerInfo(
            name = (result["serverInfo"] as? JsonObject)?.get("name").textOrNull() ?: serverName,
            version = (result["serverInfo"] as? JsonObject)?.get("version").textOrNull().orEmpty(),
            protocolVersion = result["protocolVersion"].textOrNull() ?: PROTOCOL_VERSION,
        )
    }

    private fun headersForRequest(includeSession: Boolean): Map<String, String> {
        val merged = LinkedHashMap<String, String>(headers.size + 1)
        headers.forEach { (name, value) ->
            if (!name.equals(SESSION_HEADER, ignoreCase = true)) {
                merged[name] = value
            }
        }
        if (includeSession) {
            sessionId?.takeIf { it.isNotBlank() }?.let { merged[SESSION_HEADER] = it }
        }
        return merged
    }

    private suspend fun rpcWithSessionRecovery(method: String, params: JsonObject? = null): JsonObject {
        val usedSession = sessionId
        return try {
            rpcRaw(method, params, includeSession = true)
        } catch (_: SessionExpiredException) {
            handshakeLock.withLock {
                if (sessionId == usedSession) {
                    info = null
                    sessionId = null
                    val fresh = handshake()
                    info = fresh
                }
            }
            rpcRaw(method, params, includeSession = true)
        }
    }

    private suspend fun rpcRaw(
        method: String,
        params: JsonObject? = null,
        includeSession: Boolean = true,
    ): JsonObject {
        val id = nextId.incrementAndGet()
        val response = transport.post(
            url = url,
            headers = headersForRequest(includeSession),
            body = requestEnvelope(id, method, params).toString(),
        )
        if (response.status == 404 && method != "initialize") {
            throw SessionExpiredException("HTTP 404 MCP session expired")
        }
        response.sessionId?.trim()?.takeIf { it.isNotEmpty() }?.let { sessionId = it }
        return resultFor(messagesOf(response), id)
    }

    private suspend fun notify(method: String) {
        try {
            transport.post(url, headersForRequest(includeSession = true), notificationEnvelope(method).toString())
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // A rejected notification leaves a usable session; the next request proves it either way.
        }
    }

    private fun messagesOf(response: McpHttpResponse): List<JsonElement> {
        val prefix = if (response.status in 200..299) "" else "HTTP ${response.status} "
        if (response.body.isBlank()) {
            throw McpException(JSONRPC_INTERNAL_ERROR, "${prefix}server closed without a body")
        }
        if (response.contentType?.contains("text/event-stream", ignoreCase = true) == true) {
            val parser = McpSseParser()
            return (parser.feed(response.body) + parser.finish())
                .filter { it.event == null || it.event == "message" }
                .flatMap { frame -> decodeBody(prefix, frame.data) }
        }
        return decodeBody(prefix, response.body)
    }

    private fun decodeBody(prefix: String, text: String): List<JsonElement> =
        try {
            decodeMessages(text)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            throw McpException(JSONRPC_PARSE_ERROR, "${prefix}body was not JSON: ${text.take(120)}")
        }

    /**
     * Text blocks are joined in order. A non-text block (image, resource, audio) is rendered as its
     * compact JSON rather than dropped, so the model still sees that the server returned something.
     */
    private fun renderContent(result: JsonObject): String {
        val content = result["content"] as? JsonArray ?: return result.toString()
        if (content.isEmpty()) return result.toString()
        return content.joinToString("\n") { block ->
            val obj = block as? JsonObject
            val text = obj?.get("text").textOrNull()
            if (obj?.get("type").textOrNull() == "text" && text != null) text else block.toString()
        }
    }

    private fun parseArguments(argumentsJson: String): JsonObject? = try {
        if (argumentsJson.isBlank()) JsonObject(emptyMap()) else decodeMessages(argumentsJson).firstOrNull() as? JsonObject
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    companion object {
        /** Client protocol version sent in `initialize`; servers may answer with their own. */
        const val PROTOCOL_VERSION: String = "2024-11-05"
        const val CLIENT_NAME: String = "niro"
        const val CLIENT_VERSION: String = "1.0"
        const val SESSION_HEADER: String = "Mcp-Session-Id"
    }
}

private suspend fun <T> attempt(block: suspend () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }
