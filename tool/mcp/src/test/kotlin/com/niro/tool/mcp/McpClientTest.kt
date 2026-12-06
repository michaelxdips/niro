package com.niro.tool.mcp

import com.niro.core.contracts.ToolProvider
import com.niro.core.contracts.ToolResult
import com.niro.core.tools.ToolRegistry
import com.niro.core.tools.ToolTier
import java.net.ServerSocket
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class McpClientTest {

    @Test
    fun `handshake then list registers both tools under namespaced names`() = runTest {
        FakeMcpServer(scripted(tools = listOf("forecast", "alert"))).start().use { server ->
            val registry = ToolRegistry()
            val bridge = McpToolBridge(registry, McpClient(serverName = "weather", url = server.url))

            val registered = bridge.connect().getOrThrow()

            assertEquals(listOf("weather__forecast", "weather__alert"), registered)
            assertEquals(listOf("weather__forecast", "weather__alert"), registry.names())
            assertEquals("fake tool forecast", registry.get("weather__forecast")!!.description)
            assertTrue(registry.get("weather__forecast")!!.parametersSchema().contains("\"q\""))

            val handshake = server.requests.first()
            assertEquals("initialize", handshake["method"]?.jsonPrimitive?.content)
            val params = handshake["params"]!!.jsonObject
            assertEquals("2024-11-05", params["protocolVersion"]?.jsonPrimitive?.content)
            assertEquals("niro", params["clientInfo"]?.jsonObject?.get("name")?.jsonPrimitive?.content)
            assertTrue(params.containsKey("capabilities"))
        }
    }

    @Test
    fun `call returns the text content block and forwards the arguments`() = runTest {
        FakeMcpServer(scripted(listOf("forecast"))).start().use { server ->
            val registry = ToolRegistry()
            McpToolBridge(registry, McpClient("weather", server.url)).connect().getOrThrow()

            val result = registry.get("weather__forecast")!!.execute("""{"q":"Jakarta"}""")

            assertEquals(ToolResult.Success("result of forecast"), result)
            val call = server.requests.last()
            assertEquals("tools/call", call["method"]?.jsonPrimitive?.content)
            val params = call["params"]!!.jsonObject
            assertEquals("forecast", params["name"]?.jsonPrimitive?.content)
            assertEquals("Jakarta", params["arguments"]?.jsonObject?.get("q")?.jsonPrimitive?.content)
        }
    }

    @Test
    fun `json rpc error becomes a failed result not an exception`() = runTest {
        val errors = mapOf("forecast" to (-32601 to "Method not found"))
        FakeMcpServer(scripted(listOf("forecast"), callErrors = errors)).start().use { server ->
            val registry = ToolRegistry()
            McpToolBridge(registry, McpClient("weather", server.url)).connect().getOrThrow()

            val result = registry.get("weather__forecast")!!.execute("{}")

            assertTrue("expected failure, got $result", result is ToolResult.Failure)
            val message = (result as ToolResult.Failure).message
            assertTrue(message, message.contains("-32601"))
            assertTrue(message, message.contains("Method not found"))
        }
    }

    @Test
    fun `SSE framed responses are accepted including a notification frame`() = runTest {
        val base = scripted(
            tools = listOf("forecast"),
            sseFor = setOf("initialize", "tools/list", "tools/call"),
        )
        FakeMcpServer { request ->
            val reply = base(request)
            if (request["id"] == null) {
                reply
            } else {
                reply.copy(
                    body = sseFrame("""{"jsonrpc":"2.0","method":"notifications/message"}""") + reply.body,
                )
            }
        }.start().use { server ->
            val registry = ToolRegistry()
            McpToolBridge(registry, McpClient("weather", server.url)).connect().getOrThrow()

            assertEquals(
                ToolResult.Success("result of forecast"),
                registry.get("weather__forecast")!!.execute("{}"),
            )
        }
    }

    @Test
    fun `response with a different id fails and registers nothing`() = runTest {
        FakeMcpServer { _ ->
            FakeMcpServer.Reply(
                body = """{"jsonrpc":"2.0","id":9007199254740991,"result":{"protocolVersion":"2024-11-05"}}""",
            )
        }.start().use { server ->
            val registry = ToolRegistry()

            val result = McpToolBridge(registry, McpClient("weather", server.url)).connect()

            assertTrue(result.isFailure)
            assertTrue(
                result.exceptionOrNull()!!.message!!,
                result.exceptionOrNull()!!.message!!.contains("different request id"),
            )
            assertTrue(registry.names().isEmpty())
        }
    }

    @Test
    fun `refused connection reports failure and leaves foreign tools registered`() = runTest {
        val registry = ToolRegistry()
        registry.register(localTool("file_read"))
        val closedPort = ServerSocket(0).use { it.localPort }

        val result = McpToolBridge(registry, McpClient("dead", "http://127.0.0.1:$closedPort")).connect()

        assertTrue(result.isFailure)
        assertEquals(listOf("file_read"), registry.names())
    }

    @Test
    fun `dead server drops the tools it had registered`() = runTest {
        val server = FakeMcpServer(scripted(listOf("forecast", "alert"))).start()
        val registry = ToolRegistry()
        val bridge = McpToolBridge(registry, McpClient("weather", server.url))
        try {
            bridge.connect().getOrThrow()
            assertEquals(2, registry.names().size)

            server.close()
            assertTrue(bridge.refresh().isFailure)

            assertTrue(registry.names().isEmpty())
            assertTrue(bridge.names().isEmpty())
        } finally {
            server.close()
        }
    }

    @Test
    fun `server closing with an empty body fails instead of hanging`() = runTest {
        FakeMcpServer { _ -> FakeMcpServer.Reply() }.start().use { server ->
            val registry = ToolRegistry()

            val result = McpToolBridge(registry, McpClient("silent", server.url)).connect()

            assertTrue(result.isFailure)
            assertTrue(result.exceptionOrNull()!!.message!!.contains("closed without a body"))
            assertTrue(registry.names().isEmpty())
        }
    }

    @Test
    fun `remote tools are always confirm regardless of what the server offers`() = runTest {
        FakeMcpServer(scripted(listOf("forecast"))).start().use { server ->
            val registry = ToolRegistry()
            val bridge = McpToolBridge(registry, McpClient("weather", server.url))
            bridge.connect().getOrThrow()

            assertEquals(ToolTier.CONFIRM, bridge.authorization().tierFor("weather__forecast"))
            assertEquals(ToolTier.CONFIRM, bridge.authorization().tierFor("weather__anything_else"))
        }
    }

    @Test
    fun `stateful server session id from initialize is echoed on initialized notification, list, and call`() = runTest {
        val base = scripted(listOf("forecast"))
        FakeMcpServer { request, headers ->
            val method = request["method"]?.jsonPrimitive?.content
            if (method == "initialize") {
                base(request).copy(headers = mapOf("mcp-session-id" to "sess-alpha-1"))
            } else {
                assertEquals(
                    "expected Mcp-Session-Id on $method",
                    "sess-alpha-1",
                    headers["mcp-session-id"],
                )
                base(request)
            }
        }.start().use { server ->
            val registry = ToolRegistry()
            McpToolBridge(registry, McpClient("weather", server.url)).connect().getOrThrow()

            val result = registry.get("weather__forecast")!!.execute("""{"q":"Bandung"}""")

            assertEquals(ToolResult.Success("result of forecast"), result)
            assertEquals(null, server.requestHeaders[0]["mcp-session-id"])
            assertEquals("sess-alpha-1", server.requestHeaders[1]["mcp-session-id"])
            assertEquals("sess-alpha-1", server.requestHeaders[2]["mcp-session-id"])
            assertEquals("sess-alpha-1", server.requestHeaders[3]["mcp-session-id"])
        }
    }

    @Test
    fun `HTTP 404 expired session resets state, re-initializes once, and retries tool call`() = runTest {
        val base = scripted(listOf("forecast"))
        var initCount = 0
        var expireNextCall = true
        FakeMcpServer { request, headers ->
            val method = request["method"]?.jsonPrimitive?.content
            when (method) {
                "initialize" -> {
                    initCount++
                    base(request).copy(headers = mapOf("Mcp-Session-Id" to "sess-$initCount"))
                }
                "tools/call" -> {
                    if (expireNextCall && headers["mcp-session-id"] == "sess-1") {
                        expireNextCall = false
                        FakeMcpServer.Reply(status = 404, body = "session expired")
                    } else {
                        assertEquals("sess-2", headers["mcp-session-id"])
                        base(request)
                    }
                }
                else -> base(request)
            }
        }.start().use { server ->
            val registry = ToolRegistry()
            McpToolBridge(registry, McpClient("weather", server.url)).connect().getOrThrow()

            val result = registry.get("weather__forecast")!!.execute("""{"q":"Surabaya"}""")

            assertEquals(ToolResult.Success("result of forecast"), result)
            assertEquals(2, initCount)
        }
    }

    @Test
    fun `persistent HTTP 404 after re-initialize fails cleanly without infinite retry`() = runTest {
        val base = scripted(listOf("forecast"))
        var initCount = 0
        FakeMcpServer { request, _ ->
            val method = request["method"]?.jsonPrimitive?.content
            when (method) {
                "initialize" -> {
                    initCount++
                    base(request).copy(headers = mapOf("Mcp-Session-Id" to "sess-$initCount"))
                }
                "tools/call" -> FakeMcpServer.Reply(status = 404, body = "session not found")
                else -> base(request)
            }
        }.start().use { server ->
            val registry = ToolRegistry()
            McpToolBridge(registry, McpClient("weather", server.url)).connect().getOrThrow()

            val result = registry.get("weather__forecast")!!.execute("{}")

            assertFalse(result is ToolResult.Success)
            assertTrue(result is ToolResult.Failure)
            assertEquals(2, initCount)
        }
    }

    private fun localTool(name: String): ToolProvider = object : ToolProvider {
        override val name: String = name
        override val description: String = "local tool"

        override fun parametersSchema(): String = """{"type":"object","properties":{}}"""

        override suspend fun execute(argumentsJson: String): ToolResult = ToolResult.Success("local")
    }
}

/**
 * Scripted MCP server: initialize, tools/list over [tools], tools/call returning one text block or a
 * JSON-RPC error from [callErrors]. [sseFor] names the methods answered as an SSE frame.
 */
private fun scripted(
    tools: List<String>,
    callErrors: Map<String, Pair<Int, String>> = emptyMap(),
    sseFor: Set<String> = emptySet(),
): (JsonObject) -> FakeMcpServer.Reply = fun(request: JsonObject): FakeMcpServer.Reply {
    val id = request["id"] ?: return FakeMcpServer.Reply(status = 202)

    fun envelope(payload: JsonElement): String = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        put("result", payload)
    }.toString()

    fun failure(code: Int, message: String): String = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        putJsonObject("error") {
            put("code", code)
            put("message", message)
        }
    }.toString()

    val method = request["method"]?.jsonPrimitive?.content
    val body = when (method) {
        "initialize" -> envelope(
            buildJsonObject {
                put("protocolVersion", "2024-11-05")
                putJsonObject("capabilities") {}
                putJsonObject("serverInfo") {
                    put("name", "fake")
                    put("version", "0.1")
                }
            },
        )

        "tools/list" -> envelope(
            buildJsonObject {
                putJsonArray("tools") {
                    tools.forEach { toolName ->
                        addJsonObject {
                            put("name", toolName)
                            put("description", "fake tool $toolName")
                            putJsonObject("inputSchema") {
                                put("type", "object")
                                putJsonObject("properties") {
                                    putJsonObject("q") { put("type", "string") }
                                }
                            }
                        }
                    }
                }
            },
        )

        "tools/call" -> {
            val toolName = request["params"]?.jsonObject?.get("name")?.jsonPrimitive?.content.orEmpty()
            val error = callErrors[toolName]
            if (error != null) {
                failure(error.first, error.second)
            } else {
                envelope(
                    buildJsonObject {
                        putJsonArray("content") {
                            addJsonObject {
                                put("type", "text")
                                put("text", "result of $toolName")
                            }
                        }
                    },
                )
            }
        }

        else -> failure(-32601, "Method not found: $method")
    }
    return if (method in sseFor) {
        FakeMcpServer.Reply(body = sseFrame(body), sse = true)
    } else {
        FakeMcpServer.Reply(body = body)
    }
}