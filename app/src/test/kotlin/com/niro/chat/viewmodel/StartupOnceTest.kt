package com.niro.chat.viewmodel

import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * DEF-02: `ChatViewModel.start()` is reached again by `LaunchedEffect(Unit)` on configuration
 * recreation while the ViewModel survives. It must repair/select exactly once per ViewModel, and a
 * new ViewModel or process must start normally.
 */
class StartupOnceTest {

    @Test
    fun `repeated start admits only the first call`() {
        val once = StartupOnce()

        assertTrue(once.tryBegin())
        assertFalse(once.tryBegin())
        assertFalse(once.tryBegin())
        assertTrue(once.hasBegun)
    }

    @Test
    fun `a new ViewModel or process starts again`() {
        val first = StartupOnce()
        assertTrue(first.tryBegin())
        assertFalse(first.tryBegin())

        // A fresh instance is what a new ViewModel (or a new process) gets: recovery must run again.
        val next = StartupOnce()
        assertTrue(next.tryBegin())
    }

    @Test
    fun `racing starts admit exactly one caller`() {
        val once = StartupOnce()
        val admitted = AtomicInteger(0)
        val ready = CountDownLatch(1)
        val workers = 16

        val threads = (1..workers).map {
            thread {
                ready.await()
                if (once.tryBegin()) admitted.incrementAndGet()
            }
        }
        ready.countDown()
        threads.forEach { it.join() }

        assertEquals(1, admitted.get())
    }
}
