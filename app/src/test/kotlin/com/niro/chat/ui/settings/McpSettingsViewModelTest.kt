package com.niro.chat.ui.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.niro.chat.data.McpAuthHeader
import com.niro.chat.data.McpSecretStore
import com.niro.chat.data.McpServerConfig
import com.niro.chat.data.McpServerStore
import com.niro.tool.mcp.McpClient
import com.niro.tool.mcp.McpHttpResponse
import com.niro.tool.mcp.McpTransport
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class McpSettingsViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private class InMemoryPreferences : DataStore<Preferences> {
        private val state = MutableStateFlow<Preferences>(emptyPreferences())
        override val data: Flow<Preferences> = state

        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
            val next = transform(state.value)
            state.value = next
            return next
        }
    }

    private class MemorySecrets : McpSecretStore {
        private val values = mutableMapOf<String, String>()
        override fun put(credentialId: String, secret: String) { values[credentialId] = secret }
        override fun contains(credentialId: String): Boolean = credentialId in values
        override fun read(credentialId: String): String? = values[credentialId]
        override fun remove(credentialId: String) { values.remove(credentialId) }
    }

    private class PendingTransport : McpTransport {
        data class Call(val url: String, val body: String, val continuation: Continuation<McpHttpResponse>)
        val calls = mutableListOf<Call>()

        override suspend fun post(url: String, headers: Map<String, String>, body: String): McpHttpResponse {
            if (body.contains("\"notifications/initialized\"")) {
                return McpHttpResponse(status = 202, contentType = null, body = "")
            }
            return suspendCoroutine { cont -> calls += Call(url, body, cont) }
        }

        fun replyInit(index: Int, name: String) {
            calls[index].continuation.resume(
                McpHttpResponse(
                    status = 200,
                    contentType = "application/json",
                    body = """{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-03-26","serverInfo":{"name":"$name","version":"1.0"}}}""",
                ),
            )
        }

        fun replyTools(index: Int, toolName: String) {
            calls[index].continuation.resume(
                McpHttpResponse(
                    status = 200,
                    contentType = "application/json",
                    body = """{"jsonrpc":"2.0","id":2,"result":{"tools":[{"name":"$toolName","description":"desc"}]}}""",
                ),
            )
        }
    }

    @Test
    fun `tests are tracked independently per server and invalidated on edit or token change`() = runTest(dispatcher) {
        val store = McpServerStore(InMemoryPreferences(), MemorySecrets())
        store.add(McpServerConfig(id = "s1", name = "One", url = "https://one.test/mcp"))
        store.add(McpServerConfig(id = "s2", name = "Two", url = "https://two.test/mcp"))

        val transport = PendingTransport()
        val viewModel = McpSettingsViewModel(
            store = store,
            clientFactory = { config, headers -> McpClient(config.name, config.url, headers, transport) },
        )
        advanceUntilIdle()
        assertEquals(2, viewModel.state.value.servers.size)

        viewModel.testConnection("s1")
        viewModel.testConnection("s2")
        // Duplicate test click while s1 is running must be ignored.
        viewModel.testConnection("s1")
        advanceUntilIdle()

        assertTrue(viewModel.state.value.tests["s1"] is McpTestStatus.Running)
        assertTrue(viewModel.state.value.tests["s2"] is McpTestStatus.Running)
        assertEquals(2, transport.calls.size)

        // Complete s1 initialize + tools/list while s2 stays running.
        transport.replyInit(0, "One")
        advanceUntilIdle()
        assertEquals(3, transport.calls.size)
        transport.replyTools(2, "alpha_tool")
        advanceUntilIdle()

        val s1Done = viewModel.state.value.tests["s1"] as McpTestStatus.Finished
        assertTrue(s1Done.outcome.ok)
        assertEquals(listOf("alpha_tool"), s1Done.outcome.tools)
        assertTrue(viewModel.state.value.tests["s2"] is McpTestStatus.Running)

        // Editing s1 invalidates its cached test while leaving s2 running.
        viewModel.startEdit("s1")
        viewModel.updateDraft { it.copy(url = "https://one-v2.test/mcp") }
        viewModel.saveDraft()
        advanceUntilIdle()

        assertNull(viewModel.state.value.tests["s1"])
        assertTrue(viewModel.state.value.tests["s2"] is McpTestStatus.Running)

        // Finish s2 after edit of s1; s2 completes cleanly.
        transport.replyInit(1, "Two")
        advanceUntilIdle()
        transport.replyTools(3, "beta_tool")
        advanceUntilIdle()
        val s2Done = viewModel.state.value.tests["s2"] as McpTestStatus.Finished
        assertTrue(s2Done.outcome.ok)
        assertEquals(listOf("beta_tool"), s2Done.outcome.tools)

        // Removing s2 clears its test entry as well.
        viewModel.remove("s2")
        advanceUntilIdle()
        assertNull(viewModel.state.value.tests["s2"])
        assertFalse(viewModel.state.value.servers.any { it.id == "s2" })
    }

    @Test
    fun `forgetting token invalidates in-flight test for that server`() = runTest(dispatcher) {
        val secrets = MemorySecrets()
        val store = McpServerStore(InMemoryPreferences(), secrets)
        store.storeSecret("mcp.s1.authorization", "secret")
        store.add(
            McpServerConfig(
                id = "s1",
                name = "One",
                url = "https://one.test/mcp",
                authHeaders = listOf(McpAuthHeader("Authorization", "mcp.s1.authorization")),
            ),
        )

        val transport = PendingTransport()
        val viewModel = McpSettingsViewModel(
            store = store,
            clientFactory = { config, headers -> McpClient(config.name, config.url, headers, transport) },
        )
        advanceUntilIdle()

        viewModel.testConnection("s1")
        advanceUntilIdle()
        assertTrue(viewModel.state.value.tests["s1"] is McpTestStatus.Running)

        viewModel.forgetToken("s1")
        advanceUntilIdle()
        assertNull(viewModel.state.value.tests["s1"])

        transport.replyInit(0, "One")
        advanceUntilIdle()
        transport.replyTools(1, "alpha_tool")
        advanceUntilIdle()
        // Stale test result against the old auth header must be discarded.
        assertNull(viewModel.state.value.tests["s1"])
    }
}
