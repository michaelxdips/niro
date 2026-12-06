package com.niro.core.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A registered name is unique, because a second tool claiming it would inherit its privileges. */
class ToolRegistryTest {

    @Test
    fun `duplicate registration is refused instead of overwriting`() {
        val registry = ToolRegistry()
        registry.register(FakeTool("read_file"))

        val thrown = runCatching { registry.register(FakeTool("read_file")) }.exceptionOrNull()

        assertTrue("expected IllegalArgumentException, got $thrown", thrown is IllegalArgumentException)
        assertTrue(thrown!!.message!!.contains("read_file"))
    }

    @Test
    fun `lookup returns the registered tool and null for an unknown name`() {
        val registry = ToolRegistry()
        val tool = FakeTool("web_fetch")
        registry.register(tool)

        assertEquals(tool, registry.get("web_fetch"))
        assertNull(registry.get("web_fetchh"))
    }

    @Test
    fun `schemas expose every registered tool in registration order`() {
        val registry = ToolRegistry()
        registry.register(FakeTool("a"))
        registry.register(FakeTool("b"))

        assertEquals(listOf("a", "b"), registry.schemas().keys.toList())
        assertEquals("""{"type":"object","properties":{}}""", registry.schemas()["a"])
    }

    @Test
    fun `unregister makes the tool unresolvable and frees its name`() {
        val registry = ToolRegistry()
        registry.register(FakeTool("memory_write"))

        assertTrue(registry.unregister("memory_write"))
        assertNull(registry.get("memory_write"))
        assertEquals(emptyList<String>(), registry.names())

        // The name is reusable only after an explicit removal, never by accident.
        registry.register(FakeTool("memory_write"))
        assertEquals(listOf("memory_write"), registry.names())
    }
}
