package com.niro.chat.data.network

import com.niro.provider.cloud.ProviderProxy
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProviderNetworkStoreTest {

    @get:Rule
    val folder = TemporaryFolder()

    private class Secrets : SecretValueStore {
        val values = mutableMapOf<String, String>()
        override fun put(id: String, value: String) {
            values[id] = value
        }

        override fun read(id: String): String? = values[id]

        override fun remove(id: String) {
            values.remove(id)
        }
    }

    private fun store(): Triple<ProviderNetworkStore, File, Secrets> {
        val file = File(folder.newFolder("network"), "provider-network.json")
        val secrets = Secrets()
        return Triple(ProviderNetworkStore(file, secrets), file, secrets)
    }

    @Test
    fun `a header value lives only in the secret store`() {
        val (store, file, secrets) = store()
        assertNull(store.addHeader("openai", "X-Client", "value-that-must-not-leak"))
        assertTrue(file.readText().contains("X-Client"))
        assertFalse(file.readText().contains("value-that-must-not-leak"))
        assertEquals(1, secrets.values.size)
        assertEquals(
            "value-that-must-not-leak",
            secrets.values.values.single(),
        )
        assertEquals(
            "value-that-must-not-leak",
            store.resolved("openai").profile.extraHeaders["X-Client"],
        )
    }

    @Test
    fun `reserved and malformed header names are refused`() {
        val (store, _, secrets) = store()
        assertNotNull(store.addHeader("openai", "Authorization", "Bearer token"))
        assertNotNull(store.addHeader("openai", "Content-Type", "text/plain"))
        assertNotNull(store.addHeader("openai", "bad name", "x"))
        assertNotNull(store.addHeader("openai", "X-Test", "line\nbreak"))
        assertNotNull(store.addHeader("openai", "X-Test", ""))
        assertTrue(secrets.values.isEmpty())
    }

    @Test
    fun `re-adding a name replaces the reference and its secret`() {
        val (store, _, secrets) = store()
        store.addHeader("openai", "X-Client", "first")
        store.addHeader("openai", "x-client", "second")
        assertEquals(1, secrets.values.size)
        assertEquals("second", secrets.values.values.single())
        assertEquals(1, store.entry("openai").headers.size)
    }

    @Test
    fun `a missing secret is reported and the header is omitted`() {
        val (store, _, secrets) = store()
        store.addHeader("openai", "X-Client", "value")
        secrets.values.clear()
        val resolved = store.resolved("openai")
        assertTrue(resolved.profile.extraHeaders.isEmpty())
        assertEquals(listOf("X-Client"), resolved.missingSecrets)
    }

    @Test
    fun `proxy is validated and resolved`() {
        val (store, _, _) = store()
        assertNotNull(store.saveProxy("openai", ProxySpec("http", "", 8080)))
        assertNotNull(store.saveProxy("openai", ProxySpec("http", "proxy.local", 0)))
        assertNotNull(store.saveProxy("openai", ProxySpec("ftp", "proxy.local", 8080)))
        assertNull(store.saveProxy("openai", ProxySpec("socks", "proxy.local", 1080)))
        val proxy = store.resolved("openai").profile.proxy
        assertNotNull(proxy)
        assertEquals(ProviderProxy.Protocol.SOCKS, proxy!!.protocol)
        assertEquals(1080, proxy.port)
    }

    @Test
    fun `forgetting a provider removes its secrets`() {
        val (store, _, secrets) = store()
        store.addHeader("openai", "X-Client", "value")
        store.forgetProvider("openai")
        assertTrue(secrets.values.isEmpty())
        assertTrue(store.entry("openai").headers.isEmpty())
    }

    @Test
    fun `another provider's headers are not returned`() {
        val (store, _, _) = store()
        store.addHeader("openai", "X-Client", "value")
        assertTrue(store.resolved("qwen").profile.extraHeaders.isEmpty())
    }
}
