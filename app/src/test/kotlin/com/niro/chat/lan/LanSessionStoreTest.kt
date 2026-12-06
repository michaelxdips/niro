package com.niro.chat.lan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LanSessionStoreTest {

    @Test
    fun `issued tokens are unique and valid until the clock passes the ttl`() {
        var now = 1_000L
        val store = LanSessionStore(clock = { now }, ttlMs = 60_000)
        val first = store.issue()
        val second = store.issue()
        assertNotEquals(first, second)
        assertTrue(store.isValid(first))
        assertTrue(store.isValid(second))
        now += 60_001
        assertFalse(store.isValid(first))
        assertFalse(store.isValid(second))
    }

    @Test
    fun `garbage tokens are refused without touching the map`() {
        val store = LanSessionStore()
        assertFalse(store.isValid(null))
        assertFalse(store.isValid(""))
        assertFalse(store.isValid("short"))
        assertFalse(store.isValid("x".repeat(200)))
        assertFalse(store.isValid("has space in the token"))
    }

    @Test
    fun `the session count is bounded and evicts the oldest`() {
        var now = 0L
        var counter = 0
        val store = LanSessionStore(
            clock = { now },
            ttlMs = 1_000_000,
            maxSessions = 2,
            tokenFactory = { "token-" + (counter++).toString().padStart(4, '0') + "-" + "a".repeat(20) },
        )
        val first = store.issue()
        now += 1
        val second = store.issue()
        now += 1
        val third = store.issue()
        assertEquals(2, store.activeCount())
        assertFalse(store.isValid(first))
        assertTrue(store.isValid(second))
        assertTrue(store.isValid(third))
    }

    @Test
    fun `revoke and revokeAll`() {
        val store = LanSessionStore()
        val token = store.issue()
        store.revoke(token)
        assertFalse(store.isValid(token))
        val other = store.issue()
        store.revokeAll()
        assertFalse(store.isValid(other))
        assertEquals(0, store.activeCount())
    }
}
