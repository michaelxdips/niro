package com.niro.core.tools

import com.niro.core.contracts.ToolProvider

/**
 * Name -> tool map, the single source of the schemas sent to a provider.
 *
 * Registration is strict on purpose: a silent overwrite would let a later-registered tool shadow an
 * existing one, so an MCP server claiming a builtin's name would inherit its privileges. Callers that
 * legitimately replace a tool unregister it first, explicitly.
 */
class ToolRegistry {

    private val tools = LinkedHashMap<String, ToolProvider>()

    @Synchronized
    fun register(tool: ToolProvider) {
        require(tools.putIfAbsent(tool.name, tool) == null) {
            "tool name already registered: ${tool.name}"
        }
    }

    @Synchronized
    fun unregister(name: String): Boolean = tools.remove(name) != null

    @Synchronized
    fun get(name: String): ToolProvider? = tools[name]

    /** JSON Schema per tool name, exactly the shape `GenerationRequest.tools` expects. */
    @Synchronized
    fun schemas(): Map<String, String> = tools.mapValues { (_, tool) -> tool.parametersSchema() }

    @Synchronized
    fun names(): List<String> = tools.keys.toList()
}
