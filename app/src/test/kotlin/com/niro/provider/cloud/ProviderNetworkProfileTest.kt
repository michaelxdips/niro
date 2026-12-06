package com.niro.provider.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderNetworkProfileTest {

    private val request = SseRequest(
        url = "https://api.example.test/v1/chat/completions",
        headers = mapOf(
            "Authorization" to "Bearer provider-key",
            "x-request-id" to "adapter",
        ),
        body = "{}",
    )

    @Test
    fun `extra headers are merged without overriding provider headers`() {
        val profile = ProviderNetworkProfile(
            extraHeaders = mapOf(
                "X-Client" to "niro",
                "authorization" to "Bearer user-entry",
                "X-Request-Id" to "user-entry",
            ),
        )
        val merged = request.withNetworkProfile(profile)
        assertEquals("Bearer provider-key", merged.headers["Authorization"] ?: merged.headers["authorization"])
        assertEquals(3, merged.headers.size)
        assertEquals(1, merged.headers.keys.count { it.equals("x-request-id", ignoreCase = true) })
        assertEquals("adapter", merged.headers.entries.first { it.key.equals("x-request-id", true) }.value)
    }

    @Test
    fun `reserved and malformed header names are dropped`() {
        val profile = ProviderNetworkProfile(
            extraHeaders = mapOf(
                "Host" to "evil.example",
                "Content-Length" to "1",
                "Bad Name" to "x",
                "X-Line\nInjected" to "x",
                "X-Ok" to "yes",
            ),
        )
        val headers = profile.headersForWire()
        assertEquals(setOf("X-Ok"), headers.keys)
        assertFalse(headers.containsKey("Host"))
    }

    @Test
    fun `an empty profile changes nothing`() {
        assertEquals(request, request.withNetworkProfile(ProviderNetworkProfile()))
    }

    @Test
    fun `proxy validation rejects schemes paths and bad ports`() {
        assertNotNull(ProviderProxy(ProviderProxy.Protocol.HTTP, "", 8080).validationError())
        assertNotNull(ProviderProxy(ProviderProxy.Protocol.HTTP, "http://proxy.local", 8080).validationError())
        assertNotNull(ProviderProxy(ProviderProxy.Protocol.HTTP, "proxy.local:8080", 8080).validationError())
        assertNotNull(ProviderProxy(ProviderProxy.Protocol.HTTP, "proxy.local", 0).validationError())
        assertNotNull(ProviderProxy(ProviderProxy.Protocol.HTTP, "proxy.local", 70000).validationError())
        assertNull(ProviderProxy(ProviderProxy.Protocol.HTTP, "proxy.local", 8080).validationError())
        assertNotNull(ProviderProxy(ProviderProxy.Protocol.HTTP, "proxy.local", 8080).toJavaProxy())
        assertNull(ProviderProxy(ProviderProxy.Protocol.HTTP, "", 8080).toJavaProxy())
    }

    @Test
    fun `protocol ids are parsed case insensitively`() {
        assertEquals(ProviderProxy.Protocol.SOCKS, ProviderProxy.Protocol.fromId("SOCKS"))
        assertEquals(ProviderProxy.Protocol.HTTP, ProviderProxy.Protocol.fromId("http"))
        assertNull(ProviderProxy.Protocol.fromId("ftp"))
    }

    @Test
    fun `a duplicate original header collapses to one value, last wins`() {
        val mixed = request.copy(headers = mapOf("X-Test" to "one", "x-test" to "two"))
        val merged = mixed.withNetworkProfile(ProviderNetworkProfile(extraHeaders = mapOf("X-Test" to "extra")))
        assertEquals(1, merged.headers.size)
        assertEquals("two", merged.headers.values.single())
    }
}
