package com.niro.tool.mcp

import com.niro.core.contracts.ToolProvider
import com.niro.core.contracts.ToolResult
import com.niro.core.tools.ToolAuthorization
import com.niro.core.tools.ToolRegistry
import com.niro.core.tools.ToolTier

/**
 * Registers one MCP server's tools into the app's [ToolRegistry] as `<server>__<tool>`.
 *
 * The bridge owns exactly the names it registered. It never unregisters a name it does not own, so a
 * server cannot remove `file_read` by claiming that name, and a name collision is skipped instead of
 * overwriting a builtin.
 */
class McpToolBridge(
    private val registry: ToolRegistry,
    private val client: McpClient,
) {
    private val owned = LinkedHashMap<String, RemoteMcpTool>()

    /** Names this bridge currently has in the registry. */
    fun names(): List<String> = synchronized(owned) { owned.keys.toList() }

    /** Handshake, list, register. Same path as [refresh], so there is only one reconcile rule. */
    suspend fun connect(): Result<List<String>> = refresh()

    /**
     * Reconciles the registry with the server's current tool list.
     *
     * A failed round trip means the server is gone or unreachable, so every tool this bridge
     * registered is removed: a dead server must not leave callable ghosts behind. Tools that
     * disappeared from the listing are removed the same way.
     */
    suspend fun refresh(): Result<List<String>> {
        val listed = client.listTools()
        if (listed.isFailure) {
            unregisterAll()
            return Result.failure(listed.exceptionOrNull()!!)
        }
        val wanted = listed.getOrThrow().associateBy { registeredName(it.name) }
        synchronized(owned) {
            (owned.keys - wanted.keys).forEach { name ->
                owned.remove(name)
                registry.unregister(name)
            }
            for ((name, descriptor) in wanted) {
                val existing = owned[name]
                if (existing != null && existing.descriptor == descriptor) continue
                if (existing != null) {
                    registry.unregister(name)
                    owned.remove(name)
                }
                if (registry.get(name) != null) continue // another owner's tool: never hijack it
                val tool = RemoteMcpTool(name, descriptor, client)
                if (runCatching { registry.register(tool) }.isSuccess) owned[name] = tool
            }
        }
        return Result.success(names())
    }

    /** Removes every tool this bridge registered. Returns how many were actually removed. */
    fun unregisterAll(): Int = synchronized(owned) {
        val removed = owned.count { (name, _) -> registry.unregister(name) }
        owned.clear()
        removed
    }

    /**
     * Remote tools are [ToolTier.CONFIRM], always.
     *
     * The MCP handshake carries no trust claim worth honouring, and a server controls only its own
     * description and schema, never this decision. Returning a constant, not a lookup over
     * server-supplied data, is what makes "a server cannot grant itself READ_ONLY" structural.
     */
    fun authorization(): ToolAuthorization = ToolAuthorization { ToolTier.CONFIRM }

    private fun registeredName(remoteName: String): String =
        "${sanitize(client.serverName, "server")}__${sanitize(remoteName, "tool")}"
}

private class RemoteMcpTool(
    override val name: String,
    val descriptor: McpToolDescriptor,
    private val client: McpClient,
) : ToolProvider {

    override val description: String =
        descriptor.description.ifBlank { "MCP tool ${descriptor.name} from ${client.serverName}" }

    /** MCP's `inputSchema` is already JSON Schema, so the conversion is the identity. */
    override fun parametersSchema(): String =
        descriptor.inputSchema?.toString() ?: """{"type":"object","properties":{}}"""

    override suspend fun execute(argumentsJson: String): ToolResult =
        client.callTool(descriptor.name, argumentsJson)
}

/** Keeps the namespaced name inside the `[A-Za-z0-9_-]` alphabet providers accept for tool names. */
private fun sanitize(value: String, fallback: String): String {
    val cleaned = value.map { c ->
        if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_' || c == '-') c else '_'
    }.joinToString("")
    return cleaned.ifBlank { fallback }
}
