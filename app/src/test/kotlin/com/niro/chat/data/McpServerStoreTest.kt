package com.niro.chat.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import com.niro.chat.tools.McpToolSync
import com.niro.core.tools.ToolRegistry
import com.niro.tool.mcp.McpClient
import com.niro.tool.mcp.McpHttpResponse
import com.niro.tool.mcp.McpTransport
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The store against a real Preferences DataStore file: order, CRUD, the enabled flag, and, the one
 * that matters most, that a token never reaches the bytes on disk.
 */
class McpServerStoreTest {

    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var scope: CoroutineScope
    private lateinit var dataStore: DataStore<Preferences>
    private lateinit var secrets: FakeSecrets
    private lateinit var store: McpServerStore

    @Before
    fun setUp() {
        scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        dataStore = PreferenceDataStoreFactory.create(
            scope = scope,
            produceFile = { File(folder.root, "mcp_servers.preferences_pb") },
        )
        secrets = FakeSecrets()
        store = McpServerStore(dataStore, secrets)
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun `add appends in insertion order and replaces an id in place`() = runBlocking {
        store.add(server("a", "Alpha"))
        store.add(server("b", "Beta"))
        store.add(server("c", "Gamma"))

        assertEquals(listOf("a", "b", "c"), store.servers().first().map { it.id })

        store.add(server("b", "Beta renamed"))

        assertEquals(listOf("a", "b", "c"), store.servers().first().map { it.id })
        assertEquals("Beta renamed", store.servers().first().first { it.id == "b" }.name)
        assertEquals(3, store.servers().first().size)
    }

    @Test
    fun `update keeps position and reports an unknown id`() = runBlocking {
        store.add(server("a", "Alpha"))
        store.add(server("b", "Beta"))
        store.add(server("c", "Gamma"))

        assertTrue(store.update(server("b", "Bee")))
        assertEquals(listOf("a", "b", "c"), store.servers().first().map { it.id })
        assertEquals("Bee", store.servers().first().first { it.id == "b" }.name)

        assertFalse(store.update(server("missing", "Nope")))
        assertEquals(3, store.servers().first().size)
    }

    @Test
    fun `setEnabled flips one server and ignores an unknown id`() = runBlocking {
        store.add(server("a", "Alpha"))
        store.add(server("b", "Beta"))

        assertTrue(store.setEnabled("b", false))

        val byId = store.servers().first().associateBy { it.id }
        assertTrue(byId.getValue("a").enabled)
        assertFalse(byId.getValue("b").enabled)
        assertFalse(store.setEnabled("missing", false))
    }

    @Test
    fun `remove deletes the server and the credentials only it used`() = runBlocking {
        val credentialA = store.credentialIdFor("a", "Authorization")
        val credentialB = store.credentialIdFor("b", "Authorization")
        store.add(server("a", "Alpha").copy(authHeaders = listOf(McpAuthHeader("Authorization", credentialA))))
        store.add(server("b", "Beta").copy(authHeaders = listOf(McpAuthHeader("Authorization", credentialB))))
        store.storeSecret(credentialA, "token-a")
        store.storeSecret(credentialB, "token-b")

        assertTrue(store.remove("a"))

        assertEquals(listOf("b"), store.servers().first().map { it.id })
        assertNull(secrets.values[credentialA])
        assertEquals("token-b", secrets.values[credentialB])
        assertFalse(store.remove("a"))
    }

    @Test
    fun `a saved server carries a credential reference and never the token`() = runBlocking {
        val token = "sk-live-9f8e7d6c5b4a"
        val credentialId = store.credentialIdFor("srv-1", "Authorization")
        val config = server("srv-1", "Alpha")
            .copy(authHeaders = listOf(McpAuthHeader("Authorization", credentialId)))

        store.add(config)
        store.storeSecret(credentialId, token)

        val saved = store.servers().first().single()
        assertFalse(saved.toString().contains(token))
        assertEquals(credentialId, saved.authHeaders.single().credentialId)
        assertFalse(saved.authHeaders.single().name.contains(token))

        // Headers resolve at call time, from the secret store, never from the persisted config.
        assertEquals(mapOf("Authorization" to token), store.headers(saved))
        assertEquals(token, secrets.values[credentialId])

        // The DataStore file itself must not contain the token either.
        val onDisk = File(folder.root, "mcp_servers.preferences_pb").readText(Charsets.ISO_8859_1)
        assertFalse(onDisk.contains(token))
        assertTrue(onDisk.contains("srv-1"))
    }

    @Test
    fun `a header without a readable secret sends no header`() = runBlocking {
        val config = server("a", "Alpha")
            .copy(authHeaders = listOf(McpAuthHeader("Authorization", "never-stored")))
        store.add(config)

        assertEquals(emptyMap<String, String>(), store.headers(store.servers().first().single()))
    }

    @Test
    fun `only absolute http urls are usable`() {
        assertTrue(isValidMcpServerUrl("https://example.test/mcp"))
        assertTrue(isValidMcpServerUrl("http://10.0.2.2:8080/mcp"))
        assertFalse(isValidMcpServerUrl(""))
        assertFalse(isValidMcpServerUrl("example.test/mcp"))
        assertFalse(isValidMcpServerUrl("ftp://example.test/mcp"))
        assertFalse(isValidMcpServerUrl("https://"))
    }

    private fun server(id: String, name: String) = McpServerConfig(
        id = id,
        name = name,
        url = "https://$id.test/mcp",
    )
}

/** Records what the store hands to the Keystore; the token must never arrive here as anything else. */
private class FakeSecrets : McpSecretStore {
    val values = mutableMapOf<String, String>()

    override fun put(credentialId: String, secret: String) {
        values[credentialId] = secret
    }

    override fun contains(credentialId: String): Boolean = credentialId in values

    override fun read(credentialId: String): String? = values[credentialId]

    override fun remove(credentialId: String) {
        values.remove(credentialId)
    }
}

/**
 * Sync tolerance: a dead server loses exactly its own tools, a healthy one keeps its own, and nothing
 * escapes as an exception.
 */
class McpToolSyncTest {

    @Test
    fun `enabled servers register and a disabled one is unregistered`() = runBlocking {
        val registry = ToolRegistry()
        val alpha = ScriptedServer("alpha")
        val beta = ScriptedServer("beta")
        val sync = syncWith(registry, alpha, beta)
        val servers = listOf(config("alpha"), config("beta"))

        val report = sync.sync(servers)

        assertTrue(report.ok)
        assertEquals(listOf("alpha__echo"), report.connected["alpha"])
        assertTrue("alpha__echo" in registry.names())
        assertTrue("beta__echo" in registry.names())

        sync.sync(servers.map { if (it.id == "alpha") it.copy(enabled = false) else it })

        assertEquals(listOf("beta__echo"), registry.names())
    }

    @Test
    fun `a failing refresh removes only that server's tools and never throws`() = runBlocking {
        val registry = ToolRegistry()
        val alpha = ScriptedServer("alpha")
        val beta = ScriptedServer("beta")
        val sync = syncWith(registry, alpha, beta)

        sync.sync(listOf(config("alpha"), config("beta")))
        assertEquals(setOf("alpha__echo", "beta__echo"), registry.names().toSet())

        beta.dead = true
        val report = sync.sync(listOf(config("alpha"), config("beta")))

        assertFalse(report.ok)
        assertTrue(report.failed.containsKey("beta"))
        assertFalse(report.failed.containsKey("alpha"))
        assertEquals(listOf("alpha__echo"), registry.names())
    }

    @Test
    fun `a server that was never reachable registers nothing`() = runBlocking {
        val registry = ToolRegistry()
        val alpha = ScriptedServer("alpha").apply { dead = true }
        val sync = syncWith(registry, alpha)

        val report = sync.sync(listOf(config("alpha")))

        assertFalse(report.ok)
        assertTrue(report.connected.isEmpty())
        assertTrue(registry.names().isEmpty())
    }

    private fun syncWith(registry: ToolRegistry, vararg servers: ScriptedServer): McpToolSync {
        val byUrl = servers.associateBy { "https://${it.name}.test/mcp" }
        return McpToolSync(registry) { config, headers ->
            McpClient(config.name, config.url, headers, byUrl.getValue(config.url))
        }
    }

    private fun config(id: String) = McpServerConfig(
        id = id,
        name = id,
        url = "https://$id.test/mcp",
    )
}

/** Minimal JSON-RPC endpoint: initialize and tools/list, or a refused connection when [dead]. */
private class ScriptedServer(val name: String) : McpTransport {

    @Volatile
    var dead: Boolean = false

    override suspend fun post(
        url: String,
        headers: Map<String, String>,
        body: String,
    ): McpHttpResponse {
        if (dead) throw IOException("connection refused")
        val request = Json.parseToJsonElement(body).jsonObject
        val id = request["id"]?.jsonPrimitive?.content
        return when (request["method"]?.jsonPrimitive?.content) {
            "initialize" -> reply(
                id,
                """{"protocolVersion":"2024-11-05","serverInfo":{"name":"$name","version":"1.0"}}""",
            )
            "tools/list" -> reply(
                id,
                """{"tools":[{"name":"echo","description":"echoes","inputSchema":{"type":"object"}}]}""",
            )
            else -> McpHttpResponse(202, null, "")
        }
    }

    private fun reply(id: String?, result: String): McpHttpResponse = McpHttpResponse(
        status = 200,
        contentType = "application/json",
        body = """{"jsonrpc":"2.0","id":$id,"result":$result}""",
    )
}
