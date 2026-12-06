package com.niro.chat.tools

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.niro.tool.builtin.QuickJsScriptEngine
import com.niro.tool.builtin.ScriptOutcome
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * `execute_code` on the real device, not on a JVM stub: the QuickJS AAR carries one `.so` per ABI,
 * so only this run proves the arm64 library loads and that both the computation and the timeout
 * wall behave on Android 17.
 */
@RunWith(AndroidJUnit4::class)
class QuickJsEngineDeviceTest {

    private val heapLimit = 8L * 1024 * 1024

    @Test
    fun aComputationReturnsItsResult() = runBlocking {
        val outcome = QuickJsScriptEngine().run("print(6 * 7);", 5_000L, heapLimit)

        assertEquals(ScriptOutcome.Success("42"), outcome)
    }

    @Test
    fun aRunawayLoopIsStoppedByTheTimeout() = runBlocking {
        val started = System.currentTimeMillis()

        val outcome = QuickJsScriptEngine().run("while (true) {}", 500L, heapLimit)
        val elapsed = System.currentTimeMillis() - started

        assertEquals(ScriptOutcome.Timeout(500L), outcome)
        assertTrue("the 500ms wall took ${elapsed}ms", elapsed < 15_000L)
    }
}
