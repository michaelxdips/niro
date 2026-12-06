package com.niro.core.tools

/** Small helper so a toolset can declare its tiers without repeating the wrapper class. */
object TieredToolset {
    fun of(tiers: Map<String, ToolTier>, fallback: ToolTier = ToolTier.CONFIRM): ToolAuthorization =
        StaticToolAuthorization(tiers = tiers, fallback = fallback)
}
