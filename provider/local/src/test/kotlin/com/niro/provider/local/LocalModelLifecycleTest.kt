package com.niro.provider.local

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LocalModelLifecycleTest {

    @Test
    fun `load publishes Loading then Loaded and unload returns to Unloaded`() = runTest {
        val runner = FakeRunner()
        val lifecycle = LocalModelLifecycle(runner)
        val states = mutableListOf<LocalModelState>()
        val watcher = launch(UnconfinedTestDispatcher(testScheduler)) {
            lifecycle.state.collect { states += it }
        }

        val loaded = lifecycle.load(model("a")).getOrThrow()
        val wasLoaded = lifecycle.unload()
        watcher.cancel()

        assertEquals(1L, loaded.handle)
        assertTrue(wasLoaded)
        assertEquals(LocalModelState.Unloaded, lifecycle.state.value)
        assertEquals(LocalModelState.Loading("a"), states[1])
        assertEquals(LocalModelState.Loaded("a", 1L), states[2])
    }

    @Test
    fun `loading the same model twice reuses the native handle`() = runTest {
        val runner = FakeRunner()
        val lifecycle = LocalModelLifecycle(runner)

        val first = lifecycle.load(model("a")).getOrThrow()
        val second = lifecycle.load(model("a")).getOrThrow()

        assertEquals(first.handle, second.handle)
        assertEquals(listOf("load:a"), runner.transitions)
    }

    @Test
    fun `queued models load in call order and never overlap`() = runTest {
        val runner = FakeRunner()
        val lifecycle = LocalModelLifecycle(runner)

        listOf("a", "b", "c").map { id -> launch { lifecycle.load(model(id)) } }.joinAll()

        assertEquals(
            listOf("load:a", "unload:1", "load:b", "unload:2", "load:c"),
            runner.transitions,
        )
        assertEquals(LocalModelState.Loaded("c", 3L), lifecycle.state.value)
    }

    @Test
    fun `a failed load leaves the slot Failed and frees it on unload`() = runTest {
        val lifecycle = LocalModelLifecycle(FailingRunner("cannot map GGUF"))

        val result = lifecycle.load(model("a"))

        assertTrue(result.isFailure)
        assertEquals(LocalModelState.Failed("a", "cannot map GGUF"), lifecycle.state.value)
        assertFalse(lifecycle.unload())
        assertEquals(LocalModelState.Unloaded, lifecycle.state.value)
    }

    @Test
    fun `unload with nothing loaded is a no-op`() = runTest {
        val lifecycle = LocalModelLifecycle(FakeRunner())

        assertFalse(lifecycle.unload())
        assertEquals(LocalModelState.Unloaded, lifecycle.state.value)
    }
}
