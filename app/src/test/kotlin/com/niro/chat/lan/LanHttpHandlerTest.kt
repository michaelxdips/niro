package com.niro.chat.lan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LanHttpHandlerTest {

    private val password = "correct horse battery".toCharArray()
    private val record = LanPassword.hashWithSalt(password, ByteArray(16) { 7 }, iterations = 1_000)

    private val vault = FakeVault(record)
    private val sessions = LanSessionStore(clock = { 1_000_000L })
    private val chat = FakeChat()
    private val handler = LanHttpHandler(vault, sessions, chat, LanLoginThrottle(clock = { 1_000_000L }), { 1_000_000L })

    @Test
    fun `unauthenticated root and chat redirect to login`() {
        assertEquals("/login", handler.handle(get("/")).header("Location"))
        assertEquals("/login", handler.handle(get("/chat")).header("Location"))
        assertEquals(303, handler.handle(get("/chat")).status)
    }

    @Test
    fun `login page refuses framing and caching`() {
        val response = handler.handle(get("/login"))
        assertEquals(200, response.status)
        assertEquals("text/html; charset=utf-8", response.contentType)
        assertEquals("DENY", response.header("X-Frame-Options"))
        assertEquals("no-store", response.header("Cache-Control"))
        assertTrue(response.body.contains("Unlock Niro"))
        assertNull(response.header("Set-Cookie"))
    }

    @Test
    fun `correct password issues a strict http only cookie`() {
        val response = login(password = "correct horse battery")
        assertEquals(303, response.status)
        assertEquals("/chat", response.header("Location"))
        val cookie = response.header("Set-Cookie")
        assertNotNull(cookie)
        assertTrue(cookie!!.contains("HttpOnly"))
        assertTrue(cookie.contains("Secure"))
        assertTrue(cookie.contains("SameSite=Strict"))
        assertTrue(cookie.contains("Path=/"))
        assertTrue(cookie.startsWith(LanHttpHandler.COOKIE_NAME + "="))
    }

    @Test
    fun `wrong password never sets a cookie`() {
        val response = login(password = "correct horse batterY")
        assertEquals(303, response.status)
        assertEquals("/login?e=1", response.header("Location"))
        assertNull(response.header("Set-Cookie"))
    }

    @Test
    fun `login is refused when no usable password exists`() {
        val empty = LanHttpHandler(FakeVault(null), LanSessionStore(), chat)
        assertEquals(503, empty.handle(loginRequest()).status)
        val broken = LanHttpHandler(FakeVault("plaintext"), LanSessionStore(), chat)
        assertEquals(503, broken.handle(loginRequest()).status)
    }

    @Test
    fun `chat page escapes stored text and lists conversations`() {
        val token = token()
        val response = handler.handle(get("/chat", headers = mapOf("cookie" to "${LanHttpHandler.COOKIE_NAME}=$token")))
        assertEquals(200, response.status)
        assertTrue(response.body.contains("&lt;script&gt;alert(1)&lt;/script&gt;"))
        assertFalse(response.body.contains("<script>alert(1)</script>"))
        assertTrue(response.body.contains("hello &lt;b&gt;there&lt;/b&gt;"))
    }

    @Test
    fun `sending a message goes through the port`() {
        val token = token()
        val response = handler.handle(
            post(
                "/message",
                body = "c=c1&text=" + LanHttpParser.encodeFormValue("ship it"),
                headers = cookies(token),
            ),
        )
        assertEquals(303, response.status)
        assertEquals("c1" to "ship it", chat.sent)
        assertTrue(response.header("Location")!!.startsWith("/chat?c=c1"))
    }

    @Test
    fun `an unwired send path is a visible refusal`() {
        chat.sendResult = LanSendResult.NotWired
        val response = handler.handle(
            post("/message", body = "c=c1&text=hello", headers = cookies(token())),
        )
        assertEquals(503, response.status)
        assertTrue(response.body.contains("Open the chat screen"))
    }

    @Test
    fun `cross origin post is refused before a write`() {
        val response = handler.handle(
            post(
                "/message",
                body = "c=c1&text=hello",
                headers = cookies(token()) + mapOf(
                    "origin" to "https://evil.example",
                    "host" to "192.168.1.5:8443",
                ),
            ),
        )
        assertEquals(400, response.status)
        assertNull(chat.sent)
    }

    @Test
    fun `same origin post is accepted`() {
        val response = handler.handle(
            post(
                "/message",
                body = "c=c1&text=hello",
                headers = cookies(token()) + mapOf(
                    "origin" to "https://192.168.1.5:8443",
                    "host" to "192.168.1.5:8443",
                    "sec-fetch-site" to "same-origin",
                ),
            ),
        )
        assertEquals(303, response.status)
    }

    @Test
    fun `five wrong passwords block the address for the window`() {
        repeat(5) {
            assertEquals(303, login(password = "nope nope nope").status)
        }
        val blocked = handler.handle(loginRequest())
        assertEquals(429, blocked.status)
        assertEquals("text/html; charset=utf-8", blocked.contentType)
        assertNotNull(blocked.header("Retry-After"))
    }

    @Test
    fun `logout revokes the session and expires the cookie`() {
        val token = token()
        val response = handler.handle(post("/logout", headers = cookies(token)))
        assertEquals(303, response.status)
        assertEquals("/login", response.header("Location"))
        assertTrue(response.header("Set-Cookie")!!.contains("Max-Age=0"))
        assertEquals("/login", handler.handle(get("/chat", headers = cookies(token))).header("Location"))
    }

    @Test
    fun `unknown path and unsupported method`() {
        assertEquals(404, handler.handle(get("/nope")).status)
        assertEquals(405, handler.handle(get("/message", headers = cookies(token()))).status)
        assertEquals(405, handler.handle(get("/new", headers = cookies(token()))).status)
    }

    @Test
    fun `new chat creates through the port`() {
        val response = handler.handle(post("/new", headers = cookies(token())))
        assertEquals(303, response.status)
        assertTrue(response.header("Location")!!.startsWith("/chat?c="))
        assertEquals("c2", chat.conversations.first().id)
    }

    @Test
    fun `parser reads the target, query and form body`() {
        val headerBlock = "POST /chat?c=abc&x=two+words HTTP/1.1\r\n" +
            "Host: 192.168.1.5:8443\r\n" +
            "Content-Type: application/x-www-form-urlencoded\r\n" +
            "Cookie: a=1; ${LanHttpHandler.COOKIE_NAME}=tokenvalue0123456789\r\n"
        val parsed = LanHttpParser.parse(headerBlock, "text=hello+world", "192.168.1.5")
        assertTrue(parsed is LanParseResult.Parsed)
        val request = (parsed as LanParseResult.Parsed).request
        assertEquals("POST", request.method)
        assertEquals("/chat", request.path)
        assertEquals("abc", request.queryValue("c"))
        assertEquals("two words", request.queryValue("x"))
        assertEquals("hello world", request.formValue("text"))
        assertEquals("tokenvalue0123456789", request.cookies()[LanHttpHandler.COOKIE_NAME])
        assertEquals("192.168.1.5", request.remoteAddress)
    }

    @Test
    fun `parser rejects oversized and malformed framing`() {
        val hugeHeader = "GET / HTTP/1.1\r\n" + "X: " + "a".repeat(LanHttpParser.MAX_HEADER_BYTES)
        assertTrue(LanHttpParser.parse(hugeHeader, "", "ip") is LanParseResult.Malformed)
        assertTrue(LanHttpParser.parse("NONSENSE", "", "ip") is LanParseResult.Malformed)
        assertTrue(LanHttpParser.parse("GET http://elsewhere/ HTTP/1.1", "", "ip") is LanParseResult.Malformed)
        assertTrue(
            LanHttpParser.parse("POST / HTTP/1.1\r\nContent-Length: 1\r\n", "x", "ip", bodyBytesOverLimit = true)
                is LanParseResult.Malformed,
        )
    }

    // ------------------------------------------------------------------------------------ helpers

    private fun get(path: String, headers: Map<String, String> = emptyMap()) =
        LanHttpRequest("GET", path, emptyMap(), headers.mapKeys { it.key.lowercase() }, "", REMOTE)

    private fun post(
        path: String,
        body: String = "",
        headers: Map<String, String> = emptyMap(),
        remote: String = REMOTE,
    ) = LanHttpRequest(
        "POST",
        path,
        emptyMap(),
        headers.mapKeys { it.key.lowercase() } + ("content-type" to "application/x-www-form-urlencoded"),
        body,
        remote,
    )

    private fun cookies(token: String) = mapOf("cookie" to "${LanHttpHandler.COOKIE_NAME}=$token")

    private fun login(password: String): LanHttpResponse = handler.handle(loginRequest(password))

    private fun loginRequest(password: String = "correct horse battery") = post(
        "/login",
        body = "password=" + LanHttpParser.encodeFormValue(password),
        headers = mapOf("host" to "192.168.1.5:8443"),
    )

    private fun token(): String {
        val response = handler.handle(
            post(
                "/login",
                body = "password=" + LanHttpParser.encodeFormValue("correct horse battery"),
                headers = mapOf("host" to "192.168.1.5:8443"),
                remote = "10.0.0.9",
            ),
        )
        val setCookie = response.header("Set-Cookie") ?: error("no cookie was issued")
        return setCookie.substringAfter("=").substringBefore(";")
    }

    private class FakeVault(var record: String?) : LanPasswordVault {
        override fun readHash(): String? = record
        override fun store(password: CharArray): PasswordProblem? = null
        override fun clear() {
            record = null
        }
    }

    private class FakeChat : LanChatPort {
        val conversations = mutableListOf(LanConversation("c1", "First <script>alert(1)</script>", 1_000))
        var sendResult: LanSendResult = LanSendResult.Accepted
        var sent: Pair<String, String>? = null

        override fun conversations(limit: Int): List<LanConversation> = conversations.take(limit)

        override fun transcript(conversationId: String, limit: Int): LanTranscript? {
            val conversation = conversations.firstOrNull { it.id == conversationId } ?: return null
            return LanTranscript(
                conversation,
                listOf(LanMessage("USER", "hello <b>there</b>", 1_000)),
            )
        }

        override fun send(conversationId: String, text: String): LanSendResult {
            sent = conversationId to text
            return sendResult
        }

        override fun createConversation(): LanConversation =
            LanConversation("c2", "New chat", 2_000).also { conversations.add(0, it) }
    }

    private companion object {
        const val REMOTE = "192.0.2.5"
    }
}
