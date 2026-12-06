package com.niro.core.tools

import org.junit.Assert.assertEquals
import org.junit.Test

/** Untrusted by default: an unnamed tool is CONFIRM, never READ_ONLY. */
class ToolAuthorizationTest {

    @Test
    fun `an unnamed tool requires confirmation`() {
        val authorization = StaticToolAuthorization()

        assertEquals(ToolTier.CONFIRM, authorization.tierFor("brand_new_tool"))
    }

    @Test
    fun `a named tier wins over the fallback`() {
        val authorization = StaticToolAuthorization(
            mapOf("list_files" to ToolTier.READ_ONLY, "shell" to ToolTier.DENIED),
        )

        assertEquals(ToolTier.READ_ONLY, authorization.tierFor("list_files"))
        assertEquals(ToolTier.DENIED, authorization.tierFor("shell"))
    }

    @Test
    fun `the fallback is configurable but still applies to everything unnamed`() {
        val authorization = StaticToolAuthorization(fallback = ToolTier.DENIED)

        assertEquals(ToolTier.DENIED, authorization.tierFor("anything"))
    }
}
