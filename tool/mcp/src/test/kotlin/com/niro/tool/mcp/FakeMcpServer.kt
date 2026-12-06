package com.niro.tool.mcp

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * Loopback MCP endpoint for tests. Records every decoded JSON-RPC request and answers whatever
 * [handler] returns, either as a plain JSON body or as an SSE frame.
 */
internal class FakeMcpServer(
    private val handler: (JsonObject, Map<String, String>) -> Reply,
) : AutoCloseable {

    constructor(simpleHandler: (JsonObject) -> Reply) : this({ request, _ -> simpleHandler(request) })

    data class Reply(
        val body: String = "",
        val sse: Boolean = false,
        val status: Int = 200,
        val headers: Map<String, String> = emptyMap(),
    )

    private val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    val requests = CopyOnWriteArrayList<JsonObject>()
    val requestHeaders = CopyOnWriteArrayList<Map<String, String>>()
    val url: String get() = "http://127.0.0.1:${server.address.port}"

    fun start(): FakeMcpServer {
        server.executor = Executors.newCachedThreadPool { runnable ->
            Thread(runnable, "fake-mcp").apply { isDaemon = true }
        }
        server.createContext("/") { exchange ->
            try {
                val raw = exchange.requestBody.readBytes().toString(Charsets.UTF_8)
                val request = Json.parseToJsonElement(raw).jsonObject
                val capturedHeaders = LinkedHashMap<String, String>()
                exchange.requestHeaders.forEach { (name, values) ->
                    val first = values.firstOrNull()
                    if (first != null) capturedHeaders[name.lowercase()] = first
                }
                requests += request
                requestHeaders += capturedHeaders
                val reply = handler(request, capturedHeaders)
                reply.headers.forEach { (name, value) ->
                    exchange.responseHeaders.add(name, value)
                }
                if (reply.body.isEmpty()) {
                    exchange.sendResponseHeaders(reply.status, -1)
                } else {
                    val payload = reply.body.toByteArray(Charsets.UTF_8)
                    exchange.responseHeaders.add(
                        "Content-Type",
                        if (reply.sse) "text/event-stream" else "application/json",
                    )
                    exchange.sendResponseHeaders(reply.status, payload.size.toLong())
                    exchange.responseBody.write(payload)
                    exchange.responseBody.flush()
                }
            } catch (_: Exception) {
                // Client cancelled or sent garbage: the test asserts on the client side.
            } finally {
                runCatching { exchange.close() }
            }
        }
        server.start()
        return this
    }

    override fun close() {
        server.stop(0)
    }
}

/** One complete SSE event. */
internal fun sseFrame(json: String, event: String? = "message"): String = buildString {
    if (event != null) append("event: ").append(event).append('\n')
    append("data: ").append(json).append("\n\n")
}
