package com.niro.provider.cloud

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Loopback HTTP recorder for wire evidence. Binds an ephemeral port, records method/query/headers/
 * body of every request, and answers either a scripted SSE stream (POST) or a scripted model list
 * (GET). [holdOpenMillis] leaves the socket open after the body was flushed, which is how the
 * keep-alive termination tests prove the adapters do not wait for EOF.
 */
internal class RecordingHttpServer(
    private val sseBody: String,
    private val modelsBody: String = """{"data":[]}""",
    private val modelsStatus: Int = 200,
    private val sseStatus: Int = 200,
    private val sseHeaders: Map<String, String> = emptyMap(),
    private val holdOpenMillis: Long = 0,
) : AutoCloseable {

    data class RequestRecord(
        val method: String,
        val path: String,
        val query: String?,
        val headers: Map<String, String>,
        val body: String,
    ) {
        val fullPath: String get() = if (query.isNullOrEmpty()) path else "$path?$query"
    }

    private val closed = AtomicBoolean(false)
    private val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    val requests = CopyOnWriteArrayList<RequestRecord>()
    val baseUrl: String get() = "http://127.0.0.1:${server.address.port}"

    fun start(): RecordingHttpServer {
        server.executor = Executors.newCachedThreadPool { runnable ->
            Thread(runnable, "niro-capture").apply { isDaemon = true }
        }
        server.createContext("/") { exchange ->
            try {
                val headers = exchange.requestHeaders.entries.associate { (name, values) ->
                    name.lowercase() to values.firstOrNull().orEmpty()
                }
                val body = exchange.requestBody.readBytes().toString(Charsets.UTF_8)
                requests += RequestRecord(
                    method = exchange.requestMethod,
                    path = exchange.requestURI.path,
                    query = exchange.requestURI.rawQuery,
                    headers = headers,
                    body = body,
                )
                val isModelList = exchange.requestMethod == "GET"
                val status = if (isModelList) modelsStatus else sseStatus
                val payload = (if (isModelList) modelsBody else sseBody).toByteArray(Charsets.UTF_8)
                exchange.responseHeaders.add(
                    "Content-Type",
                    if (isModelList) "application/json" else "text/event-stream",
                )
                sseHeaders.forEach { (name, value) -> exchange.responseHeaders.add(name, value) }
                exchange.sendResponseHeaders(status, 0)
                exchange.responseBody.write(payload)
                exchange.responseBody.flush()
                if (holdOpenMillis > 0) {
                    val deadline = System.currentTimeMillis() + holdOpenMillis
                    while (!closed.get() && System.currentTimeMillis() < deadline) Thread.sleep(10)
                }
            } catch (_: Exception) {
                // Client cancelled: nothing to do.
            } finally {
                runCatching { exchange.close() }
            }
        }
        server.start()
        return this
    }

    override fun close() {
        closed.set(true)
        server.stop(0)
    }
}
