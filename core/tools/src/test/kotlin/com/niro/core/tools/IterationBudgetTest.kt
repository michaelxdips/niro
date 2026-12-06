package com.niro.core.tools

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IterationBudgetTest {

    @Test
    fun `the default turn gets twenty four steps and a subagent gets eight`() {
        assertEquals(24, IterationBudget().limit)
        assertEquals(24, IterationBudget.DEFAULT_STEPS)
        assertEquals(8, IterationBudget.forSubagent().limit)
        assertEquals(8, IterationBudget.SUBAGENT_STEPS)
    }

    @Test
    fun `a step is claimed exactly once and the budget reports exhaustion`() {
        val budget = IterationBudget(2)

        assertTrue(budget.tryConsume())
        assertTrue(budget.tryConsume())
        assertFalse("the third step is over budget", budget.tryConsume())
        assertTrue(budget.exhausted)
        assertEquals(2, budget.steps)
        assertEquals(0, budget.remaining)
        assertEquals(IterationBudget.Snapshot(steps = 2, limit = 2, remaining = 0), budget.snapshot())
    }

    @Test
    fun `continue extends the same budget instead of starting a new run`() {
        val budget = IterationBudget(1)
        budget.tryConsume()
        assertTrue(budget.exhausted)

        assertEquals(9, budget.extend())
        assertFalse(budget.exhausted)
        assertEquals("already used steps are not refunded", 8, budget.remaining)
        assertTrue(budget.tryConsume())
        assertEquals(7, budget.remaining)
    }

    @Test
    fun `parallel claims never exceed the limit`() {
        val budget = IterationBudget(5)
        val granted = AtomicInteger(0)
        val threads = 4
        val start = CountDownLatch(1)
        val done = CountDownLatch(threads)
        val pool = Executors.newFixedThreadPool(threads)
        repeat(threads) {
            pool.execute {
                start.await()
                repeat(10) { if (budget.tryConsume()) granted.incrementAndGet() }
                done.countDown()
            }
        }
        start.countDown()
        assertTrue(done.await(10, TimeUnit.SECONDS))
        pool.shutdownNow()

        assertEquals(5, granted.get())
        assertEquals(5, budget.steps)
    }

    @Test
    fun `a budget must have at least one step`() {
        try {
            IterationBudget(0)
            throw AssertionError("zero steps cannot be a budget")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }
}
