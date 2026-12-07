package com.niro.tool.mcp

import java.security.MessageDigest
import java.util.Base64
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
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

class Wave4McpProtocolAndOAuthTest {

    @Test
    fun negotiatesSupportedRevisionsAndRejectsUnknownVersion() = runTest {
        val supported = listOf("2025-06-18", "2025-03-26", "2024-11-05")
        supported.forEach { serverVersion ->
            var offered: String? = null
            val client = McpClient(
                serverName = "multi",
                url = "https://mcp.example.com/rpc",
                offeredProtocolVersion = McpClient.LATEST_PROTOCOL_VERSION,
                transport = McpTransport { _, _, body ->
                    val req = Json.parseToJsonElement(body).jsonObject
                    val method = req["method"]?.jsonPrimitive?.content
                    if (method == "initialize") {
                        offered = req["params"]?.jsonObject?.get("protocolVersion")?.jsonPrimitive?.content
                        rpcResult(req["id"], buildJsonObject {
                            put("protocolVersion", serverVersion)
                            putJsonObject("serverInfo") {
                                put("name", "multi")
                                put("version", "1.0")
                            }
                        })
                    } else {
                        McpHttpResponse(202, "application/json", "")
                    }
                },
            )
            assertEquals("2025-06-18", McpClient.LATEST_PROTOCOL_VERSION)
            val info = client.initialize().getOrThrow()
            assertEquals("2025-06-18", offered)
            assertEquals(serverVersion, info.protocolVersion)
        }

        val badClient = McpClient(
            serverName = "bad",
            url = "https://mcp.example.com/rpc",
            offeredProtocolVersion = McpClient.LATEST_PROTOCOL_VERSION,
            transport = McpTransport { _, _, body ->
                val req = Json.parseToJsonElement(body).jsonObject
                rpcResult(req["id"], buildJsonObject {
                    put("protocolVersion", "2099-01-01")
                    putJsonObject("serverInfo") { put("name", "bad") }
                })
            },
        )
        val failure = badClient.initialize().exceptionOrNull()
        assertTrue("Expected McpUnsupportedVersionException, got $failure", failure is McpUnsupportedVersionException)
    }

    @Test
    fun paginatesToolsResourcesAndPromptsAndGuardsCursorCycles() = runTest {
        val client = McpClient(
            serverName = "paged",
            url = "https://mcp.example.com/rpc",
            offeredProtocolVersion = McpClient.LATEST_PROTOCOL_VERSION,
            transport = McpTransport { _, _, body ->
                val req = Json.parseToJsonElement(body).jsonObject
                val id = req["id"] ?: return@McpTransport McpHttpResponse(202, "application/json", "")
                val method = req["method"]?.jsonPrimitive?.content
                val cursor = req["params"]?.jsonObject?.get("cursor")?.jsonPrimitive?.content
                when (method) {
                    "initialize" -> rpcResult(id, buildJsonObject {
                        put("protocolVersion", "2025-06-18")
                        putJsonObject("serverInfo") { put("name", "paged"); put("version", "2.0") }
                    })
                    "tools/list" -> if (cursor == null) {
                        rpcResult(id, buildJsonObject {
                            putJsonArray("tools") {
                                addJsonObject { put("name", "t1"); put("description", "first") }
                            }
                            put("nextCursor", "c2")
                        })
                    } else {
                        rpcResult(id, buildJsonObject {
                            putJsonArray("tools") {
                                addJsonObject { put("name", "t2"); put("description", "second") }
                            }
                        })
                    }
                    "resources/list" -> if (cursor == null) {
                        rpcResult(id, buildJsonObject {
                            putJsonArray("resources") {
                                addJsonObject { put("uri", "file:///a.md"); put("name", "a"); put("mimeType", "text/markdown") }
                            }
                            put("nextCursor", "r2")
                        })
                    } else {
                        rpcResult(id, buildJsonObject {
                            putJsonArray("resources") {
                                addJsonObject { put("uri", "file:///b.md"); put("name", "b"); put("mimeType", "text/markdown") }
                            }
                        })
                    }
                    "resources/read" -> rpcResult(id, buildJsonObject {
                        putJsonArray("contents") {
                            addJsonObject {
                                put("uri", req["params"]?.jsonObject?.get("uri")?.jsonPrimitive?.content.orEmpty())
                                put("text", "resource body content")
                            }
                        }
                    })
                    "prompts/list" -> if (cursor == null) {
                        rpcResult(id, buildJsonObject {
                            putJsonArray("prompts") {
                                addJsonObject {
                                    put("name", "summarize")
                                    put("description", "Summarize text")
                                    putJsonArray("arguments") {
                                        addJsonObject { put("name", "topic"); put("required", true) }
                                    }
                                }
                            }
                            put("nextCursor", "p2")
                        })
                    } else {
                        rpcResult(id, buildJsonObject {
                            putJsonArray("prompts") {
                                addJsonObject { put("name", "review"); put("description", "Code review") }
                            }
                        })
                    }
                    "prompts/get" -> rpcResult(id, buildJsonObject {
                        putJsonArray("messages") {
                            addJsonObject {
                                put("role", "user")
                                putJsonObject("content") { put("type", "text"); put("text", "Prompt template output") }
                            }
                        }
                    })
                    else -> McpHttpResponse(404, "application/json", "")
                }
            },
        )

        val tools = client.listTools().getOrThrow()
        assertEquals(listOf("t1", "t2"), tools.map { it.name })

        val resources = client.listResources().getOrThrow()
        assertEquals(listOf("file:///a.md", "file:///b.md"), resources.map { it.uri })
        assertEquals("resource body content", client.readResource("file:///a.md").getOrThrow())

        val prompts = client.listPrompts().getOrThrow()
        assertEquals(listOf("summarize", "review"), prompts.map { it.name })
        assertTrue(prompts.first().arguments.first().required)
        assertTrue(client.getPrompt("summarize", mapOf("topic" to "niro")).getOrThrow().contains("Prompt template output"))

        // Cursor loop protection: repeated cursor must fail cleanly instead of looping forever.
        val cyclicClient = McpClient(
            serverName = "cyclic",
            url = "https://mcp.example.com/rpc",
            offeredProtocolVersion = McpClient.LATEST_PROTOCOL_VERSION,
            transport = McpTransport { _, _, body ->
                val req = Json.parseToJsonElement(body).jsonObject
                val id = req["id"] ?: return@McpTransport McpHttpResponse(202, "application/json", "")
                when (req["method"]?.jsonPrimitive?.content) {
                    "initialize" -> rpcResult(id, buildJsonObject {
                        put("protocolVersion", "2025-06-18")
                        putJsonObject("serverInfo") { put("name", "cyclic") }
                    })
                    else -> rpcResult(id, buildJsonObject {
                        putJsonArray("tools") { addJsonObject { put("name", "loop") } }
                        put("nextCursor", "stuck")
                    })
                }
            },
        )
        assertTrue(cyclicClient.listTools().isFailure)
    }

    @Test
    fun catalogFingerprintDetectsSchemaAndToolDrift() {
        val v1 = listOf(
            McpToolDescriptor("b", "desc", buildJsonObject { put("type", "object") }),
            McpToolDescriptor("a", "desc", buildJsonObject { put("type", "object") }),
        )
        val v1Reordered = listOf(v1[1], v1[0])
        val fp1 = McpToolCatalogFingerprint.compute(v1)
        assertEquals(fp1, McpToolCatalogFingerprint.compute(v1Reordered))
        assertFalse(McpToolCatalogFingerprint.hasDrifted(fp1, v1Reordered))

        val v2SchemaChanged = listOf(
            McpToolDescriptor("a", "desc", buildJsonObject { put("type", "object"); put("additionalProperties", false) }),
            v1[0],
        )
        assertTrue(McpToolCatalogFingerprint.hasDrifted(fp1, v2SchemaChanged))
    }

    @Test
    fun oauthDiscoveryPkceUrlExchangeRefreshAndRevokeWorkEndToEnd() = runTest {
        val pkce = PkceChallenge.generate()
        assertTrue(pkce.verifier.length in 43..128)
        assertEquals("S256", pkce.method)
        val expectedChallenge = Base64.getUrlEncoder().withoutPadding().encodeToString(
            MessageDigest.getInstance("SHA-256").digest(pkce.verifier.toByteArray(Charsets.US_ASCII)),
        )
        assertEquals(expectedChallenge, pkce.challenge)

        val prm = McpOAuthDiscovery.parseProtectedResourceMetadata(
            """
            {
              "resource": "https://mcp.example.com/rpc",
              "authorization_servers": ["https://auth.example.com"],
              "scopes_supported": ["tools:read", "tools:write"]
            }
            """.trimIndent(),
        ).getOrThrow()
        assertEquals("https://mcp.example.com/rpc", prm.resource)

        val asCimd = McpOAuthDiscovery.parseAuthServerMetadata(
            """
            {
              "issuer": "https://auth.example.com",
              "authorization_endpoint": "https://auth.example.com/authorize",
              "token_endpoint": "https://auth.example.com/token",
              "revocation_endpoint": "https://auth.example.com/revoke",
              "registration_endpoint": "https://auth.example.com/register",
              "client_id_metadata_document_supported": true,
              "code_challenge_methods_supported": ["S256"]
            }
            """.trimIndent(),
        ).getOrThrow()
        assertEquals(
            McpClientRegistrationMethod.PRE_REGISTERED,
            McpOAuthDiscovery.chooseRegistrationMethod(hasPreRegisteredClientId = true, metadata = asCimd),
        )
        assertEquals(
            McpClientRegistrationMethod.CIMD,
            McpOAuthDiscovery.chooseRegistrationMethod(hasPreRegisteredClientId = false, metadata = asCimd),
        )
        assertEquals(
            McpClientRegistrationMethod.DCR,
            McpOAuthDiscovery.chooseRegistrationMethod(
                hasPreRegisteredClientId = false,
                metadata = asCimd.copy(clientIdMetadataDocumentSupported = false),
            ),
        )

        val seenPosts = mutableListOf<Pair<String, Map<String, String>>>()
        val flow = McpOAuthFlow { url, form ->
            seenPosts += url to form
            when {
                url.endsWith("/token") && form["grant_type"] == "authorization_code" -> McpHttpResponse(
                    200,
                    "application/json",
                    """{"access_token":"tok-1","token_type":"Bearer","expires_in":3600,"refresh_token":"ref-1","scope":"tools:read"}""",
                )
                url.endsWith("/token") && form["grant_type"] == "refresh_token" -> McpHttpResponse(
                    200,
                    "application/json",
                    """{"access_token":"tok-2","token_type":"Bearer","expires_in":3600,"refresh_token":"ref-2"}""",
                )
                url.endsWith("/revoke") -> McpHttpResponse(200, "application/json", "")
                else -> McpHttpResponse(400, "application/json", """{"error":"invalid_request"}""")
            }
        }

        val authUrl = flow.buildAuthorizationUrl(
            metadata = asCimd,
            clientId = "niro-mobile",
            redirectUri = "niro://oauth/callback",
            scopes = listOf("tools:read"),
            state = "st-123",
            pkce = pkce,
            resource = prm.resource,
        )
        assertTrue(authUrl.contains("code_challenge=${pkce.challenge}"))
        assertTrue(authUrl.contains("code_challenge_method=S256"))
        assertTrue(authUrl.contains("resource=https%3A%2F%2Fmcp.example.com%2Frpc"))

        val exchanged = flow.exchangeCode(
            metadata = asCimd,
            clientId = "niro-mobile",
            redirectUri = "niro://oauth/callback",
            code = "auth-code-99",
            codeVerifier = pkce.verifier,
            resource = prm.resource,
        ).getOrThrow()
        assertEquals("tok-1", exchanged.accessToken)
        assertEquals("ref-1", exchanged.refreshToken)

        val refreshed = flow.refreshToken(asCimd, "niro-mobile", "ref-1", prm.resource).getOrThrow()
        assertEquals("tok-2", refreshed.accessToken)

        assertTrue(flow.revokeToken(asCimd, "niro-mobile", "tok-2").isSuccess)
        assertEquals(3, seenPosts.size)
    }

    private fun rpcResult(id: JsonElement?, result: JsonObject): McpHttpResponse =
        McpHttpResponse(
            status = 200,
            contentType = "application/json",
            body = buildJsonObject {
                put("jsonrpc", "2.0")
                id?.let { put("id", it) }
                put("result", result)
            }.toString(),
        )
}
