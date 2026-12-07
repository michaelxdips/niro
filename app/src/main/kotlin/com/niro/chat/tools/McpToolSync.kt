package com.niro.chat.tools

import com.niro.chat.data.McpServerConfig
import com.niro.chat.data.McpServerStore
import com.niro.core.tools.ToolRegistry
import com.niro.tool.mcp.McpClient
import com.niro.tool.mcp.McpToolBridge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What one reconcile did. [failed] is per server, so one dead endpoint never hides the healthy ones. */
data class McpSyncReport(
    val connected: Map<String, List<String>> = emptyMap(),
    val failed: Map<String, String> = emptyMap(),
) {
    val ok: Boolean get() = failed.isEmpty()
}

/**
 * Keeps the registry in step with the enabled MCP servers.
 *
 * One [McpToolBridge] per server, each owning only its own names: a failing server has *its* tools
 * unregistered and its error recorded, and the loop carries on. Nothing here throws out of [sync] ,
 * an unreachable server at startup must not stop the app from starting.
 */
class McpToolSync(
    private val registry: ToolRegistry,
    private val clientFactory: (McpServerConfig, Map<String, String>) -> McpClient = { config, headers ->
        McpClient(
            serverName = config.name,
            url = config.url,
            headers = headers,
            offeredProtocolVersion = McpClient.LATEST_PROTOCOL_VERSION,
        )
    },
) {

    private class Link(val bridge: McpToolBridge, val signature: String)

    private val links = LinkedHashMap<String, Link>()
    private val lock = Mutex()

    /** Reconciles against the stored servers. The container calls this once at startup and on change. */
    suspend fun syncFrom(store: McpServerStore): McpSyncReport =
        sync(store.servers().first(), store::headers)

    /** Reconciles against [servers]; disabled or missing ones lose their tools, enabled ones refresh. */
    suspend fun sync(
        servers: List<McpServerConfig>,
        headers: (McpServerConfig) -> Map<String, String> = { emptyMap() },
    ): McpSyncReport = lock.withLock {
        val wanted = servers.filter { it.enabled }.associateBy { it.id }
        (links.keys - wanted.keys).toList().forEach(::drop)
        val connected = LinkedHashMap<String, List<String>>()
        val failed = LinkedHashMap<String, String>()
        for (config in wanted.values) {
            try {
                val resolved = headers(config)
                // The signature decides whether the live client is still valid. Values are hashed so
                // a token never sits in a long-lived string just to detect a change.
                val signature = listOf(
                    config.url,
                    config.name,
                    resolved.toSortedMap().entries.joinToString { (name, value) -> "$name=${value.hashCode()}" },
                ).joinToString("\u0000")
                val bridge = links[config.id]?.takeIf { it.signature == signature }?.bridge
                    ?: run {
                        drop(config.id)
                        McpToolBridge(registry, clientFactory(config, resolved))
                            .also { links[config.id] = Link(it, signature) }
                    }
                bridge.refresh().fold(
                    onSuccess = { connected[config.id] = it },
                    onFailure = { error ->
                        drop(config.id)
                        failed[config.id] = error.message ?: error::class.simpleName ?: "unreachable"
                    },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                drop(config.id)
                failed[config.id] = e.message ?: e::class.simpleName ?: "unreachable"
            }
        }
        McpSyncReport(connected.toMap(), failed.toMap())
    }

    /** Unregisters every remote tool; safe to call when the tool surface is torn down. */
    fun clear() {
        synchronized(links) {
            links.values.forEach { it.bridge.unregisterAll() }
            links.clear()
        }
    }

    private fun drop(id: String) {
        synchronized(links) { links.remove(id) }?.bridge?.unregisterAll()
    }
}
