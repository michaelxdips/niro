package com.niro.chat.lan

import java.net.InetAddress
import java.net.URL
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * One real socket test.
 *
 * The HTTP semantics are covered without a network in `LanHttpHandlerTest`; this test proves the
 * other half, that the accept loop frames a real TLS request and writes a response a client can
 * parse. It binds an ephemeral port on loopback only.
 */
class LanHttpsServerTest {

    @Test
    fun `the listener answers a real https request`() {
        val record = LanPassword.hashWithSalt(
            "correct horse battery".toCharArray(),
            ByteArray(16) { 3 },
            iterations = 1_000,
        )
        val handler = LanHttpHandler(FakeVault(record), LanSessionStore(), EmptyChat)
        val server = LanHttpsServer(
            handler = handler,
            port = 0,
            bindAddress = InetAddress.getByName("127.0.0.1"),
        )
        val port = server.start()
        assertTrue(port > 0)
        try {
            val connection = URL("https://127.0.0.1:$port/login").openConnection() as HttpsURLConnection
            connection.sslSocketFactory = trustAllContext().socketFactory
            connection.hostnameVerifier = HostnameVerifier { _, _ -> true }
            connection.connectTimeout = 10_000
            connection.readTimeout = 10_000
            connection.requestMethod = "GET"
            assertEquals(200, connection.responseCode)
            assertEquals("nosniff", connection.getHeaderField("X-Content-Type-Options"))
            assertTrue(connection.getHeaderField("Content-Security-Policy").contains("default-src 'none'"))
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            assertTrue(body.contains("Unlock Niro"))
            assertTrue(body.contains("action=\"/login\""))
        } finally {
            server.stop()
        }
    }

    private fun trustAllContext(): SSLContext {
        val manager = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        return SSLContext.getInstance("TLS").apply { init(null, arrayOf(manager), SecureRandom()) }
    }

    private class FakeVault(private val record: String?) : LanPasswordVault {
        override fun readHash(): String? = record
        override fun store(password: CharArray): PasswordProblem? = null
        override fun clear() = Unit
    }

    private object EmptyChat : LanChatPort {
        override fun conversations(limit: Int): List<LanConversation> = emptyList()
        override fun transcript(conversationId: String, limit: Int): LanTranscript? = null
        override fun send(conversationId: String, text: String): LanSendResult = LanSendResult.NotWired
        override fun createConversation(): LanConversation? = null
    }
}
