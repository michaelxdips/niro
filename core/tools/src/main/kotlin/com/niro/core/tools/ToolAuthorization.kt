package com.niro.core.tools

/** What the harness may do with one tool, decided before any argument is inspected. */
enum class ToolTier {
    /** Reads only; may run without asking. */
    READ_ONLY,

    /** Mutates state or leaves the device; must be confirmed by the user for every call. */
    CONFIRM,

    /** Never runs. Named rather than deleted so a policy can state what it forbids. */
    DENIED,
}

fun interface ToolAuthorization {
    fun tierFor(toolName: String): ToolTier
}

/**
 * Everything defaults to [ToolTier.CONFIRM]. A newly registered tool, a builtin added in a later
 * release, or an MCP server the user just connected, is untrusted until it is named otherwise.
 */
class StaticToolAuthorization(
    private val tiers: Map<String, ToolTier> = emptyMap(),
    private val fallback: ToolTier = ToolTier.CONFIRM,
) : ToolAuthorization {
    override fun tierFor(toolName: String): ToolTier = tiers[toolName] ?: fallback
}
