package com.niro.tool.builtin

import com.niro.core.contracts.ToolEffect
import com.niro.core.contracts.ToolResult
import com.niro.core.tools.ToolRegistry
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Wave7DailyUtilityToolTest {

    @Test
    fun dailyUtilityEvaluatesMathConvertsUnitsAndTimezonesDeterministically() = runBlocking {
        val tempRoot = createTempDirectory("niro-daily-util-test").toFile()
        try {
            val sandbox = Sandbox.under(tempRoot)
            val registry = ToolRegistry()
            OfficeAndDataTools.register(registry, sandbox)
            val tool = registry.get("daily_utility")!!
            assertEquals(ToolEffect.READ_ONLY, tool.effect)

            val mathRes = tool.execute("""{"operation":"math","expression":"(12 + 8) * 3 / 4"}""")
            assertTrue(mathRes is ToolResult.Success)
            assertEquals("15.0", (mathRes as ToolResult.Success).content.trim())

            val tempRes = tool.execute("""{"operation":"unit","value":100,"from":"C","to":"F"}""")
            assertTrue(tempRes is ToolResult.Success)
            assertEquals(212.0, (tempRes as ToolResult.Success).content.trim().toDouble(), 1e-4)

            val distRes = tool.execute("""{"operation":"unit","value":5,"from":"km","to":"mi"}""")
            assertTrue(distRes is ToolResult.Success)
            assertEquals(3.106855, (distRes as ToolResult.Success).content.trim().toDouble(), 1e-4)

            val tzRes = tool.execute("""{"operation":"timezone","iso":"2026-12-07T10:00:00Z","target_zone":"Asia/Jakarta"}""")
            assertTrue(tzRes is ToolResult.Success)
            assertTrue((tzRes as ToolResult.Success).content.contains("17:00"))
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}
