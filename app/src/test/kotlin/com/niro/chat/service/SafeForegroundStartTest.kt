package com.niro.chat.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The failover policy must recognise exactly the platform refusals, never a broken intent. */
class SafeForegroundStartTest {

    @Test
    fun `the foreground start not allowed exception triggers the fallback`() {
        assertTrue(ForegroundStartPolicy.shouldFallBack("android.app.ForegroundServiceStartNotAllowedException"))
        assertTrue(ForegroundStartPolicy.shouldFallBack("android.app.ServiceStartNotAllowedException"))
        assertFalse(ForegroundStartPolicy.shouldFallBack("java.lang.IllegalArgumentException"))
    }

    @Test
    fun `a refused start is delegated to the background fallback`() {
        val scheduled = mutableListOf<String>()
        val starter = SafeForegroundStart(
            startService = { throw FakeStartRefusal() },
            fallback = BackgroundRunFallback { runId ->
                scheduled += runId
                true
            },
            classify = { name -> name.contains("FakeStartRefusal") },
        )

        assertEquals(ForegroundStartOutcome.DELEGATED, starter.start("run-1"))
        assertEquals(listOf("run-1"), scheduled)
    }

    @Test
    fun `a refused start without a fallback is reported, not swallowed`() {
        val starter = SafeForegroundStart(
            startService = { throw FakeStartRefusal() },
            fallback = BackgroundRunFallback { false },
            classify = { name -> name.contains("FakeStartRefusal") },
        )

        assertEquals(ForegroundStartOutcome.REFUSED, starter.start("run-1"))
    }

    @Test
    fun `a successful start never touches the fallback`() {
        var called = false
        val starter = SafeForegroundStart(
            startService = {},
            fallback = BackgroundRunFallback {
                called = true
                true
            },
        )

        assertEquals(ForegroundStartOutcome.STARTED, starter.start("run-1"))
        assertFalse("a running service must not also be scheduled", called)
    }

    @Test
    fun `an unrelated runtime failure is rethrown so a bug is not hidden as a schedule`() {
        val starter = SafeForegroundStart(
            startService = { throw IllegalStateException("bad intent") },
            fallback = BackgroundRunFallback { true },
        )

        try {
            starter.start("run-1")
            throw AssertionError("an unrelated failure must escape")
        } catch (expected: IllegalStateException) {
            assertEquals("bad intent", expected.message)
        }
    }

    /** Named like the platform class so the policy sees the same string it would in production. */
    private class FakeStartRefusal : RuntimeException() {
        override val message: String get() = "background start not allowed"
    }
}
