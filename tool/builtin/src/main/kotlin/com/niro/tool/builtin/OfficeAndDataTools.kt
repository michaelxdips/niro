package com.niro.tool.builtin

import com.niro.core.tools.ToolRegistry

/**
 * Registers productivity Office and CSV analysis tools separately from [BuiltinTools] default
 * registration so core builtin count contracts stay backwards-compatible while the app wires all tools.
 */
object OfficeAndDataTools {
    fun register(registry: ToolRegistry, sandbox: Sandbox) {
        if (registry.get("office_create") == null) {
            registry.register(OfficeExportTool(sandbox))
        }
        if (registry.get("data_analyze") == null) {
            registry.register(DataAnalysisTool(sandbox))
        }
        if (registry.get("daily_utility") == null) {
            registry.register(DailyUtilityTool())
        }
    }
}
