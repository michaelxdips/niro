package com.niro.tool.builtin

import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The SSRF decisions, tested without a network: the resolver is injected. */
class NetworkTargetPolicyTest {

    private fun policy(vararg addresses: String): TargetPolicy = DnsTargetPolicy { host ->
        addresses.map { InetAddress.getByName(it) }
    }

    @Test
    fun `loopback is refused`() {
        val check = policy("127.0.0.1").check("http://localhost:8080/x")

        assertTrue(check is TargetCheck.Refused)
        assertTrue((check as TargetCheck.Refused).reason.contains("private, loopback or reserved"))
    }

    @Test
    fun `rfc1918 ranges are refused`() {
        for (address in listOf("10.0.0.5", "172.16.4.1", "192.168.1.1")) {
            assertTrue("$address must be refused", policy(address).check("http://intranet.local/") is TargetCheck.Refused)
        }
    }

    @Test
    fun `the cloud metadata address is refused`() {
        assertTrue(policy("169.254.169.254").check("http://metadata/") is TargetCheck.Refused)
    }

    @Test
    fun `cgnat and reserved ranges are refused`() {
        for (address in listOf("100.64.1.1", "198.18.0.1", "240.0.0.1", "192.0.0.1")) {
            assertTrue("$address must be refused", policy(address).check("http://x.example/") is TargetCheck.Refused)
        }
    }

    @Test
    fun `ipv6 loopback and unique-local are refused`() {
        assertTrue(policy("::1").check("http://[::1]/") is TargetCheck.Refused)
        assertTrue(policy("fc00::1").check("http://[fc00::1]/") is TargetCheck.Refused)
    }

    @Test
    fun `an ipv4-mapped address is judged as ipv4`() {
        assertTrue(policy("::ffff:127.0.0.1").check("http://x/") is TargetCheck.Refused)
    }

    @Test
    fun `one bad address in a mixed answer refuses the whole host`() {
        val check = policy("93.184.216.34", "127.0.0.1").check("http://cdn.example/")

        assertTrue("rebinding answer must be refused", check is TargetCheck.Refused)
    }

    @Test
    fun `a public address is allowed and keeps its resolved addresses`() {
        val check = policy("93.184.216.34").check("https://example.com/page")

        val allowed = check as TargetCheck.Allowed
        assertTrue(allowed.addresses.isNotEmpty())
        assertTrue(allowed.host == "example.com")
    }

    @Test
    fun `non-http schemes are refused`() {
        assertTrue(policy("8.8.8.8").check("file:///etc/passwd") is TargetCheck.Refused)
        assertTrue(policy("8.8.8.8").check("ftp://example.com/x") is TargetCheck.Refused)
    }

    @Test
    fun `a url without a host is refused`() {
        assertTrue(policy("8.8.8.8").check("http:///nohost") is TargetCheck.Refused)
    }

    @Test
    fun `a resolver failure becomes a refusal, not a crash`() {
        val check = DnsTargetPolicy { throw java.net.UnknownHostException("nope") }.check("http://ghost.example/")

        assertTrue(check is TargetCheck.Refused)
        assertTrue((check as TargetCheck.Refused).reason.contains("could not resolve"))
    }
}

/** Behaviour against a real socket, with the guard either bypassed or in force. */
class WebFetchToolTest {

    private fun serve(handler: (com.sun.net.httpserver.HttpExchange) -> Unit): HttpServer {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = Executors.newCachedThreadPool { Thread(it).apply { isDaemon = true } }
        server.createContext("/") { exchange ->
            try {
                handler(exchange)
            } finally {
                runCatching { exchange.close() }
            }
        }
        server.start()
        return server
    }

    @Test
    fun `a 200 body is returned with its content type`() {
        val server = serve { exchange ->
            val body = "hello from the server".toByteArray()
            exchange.responseHeaders.add("Content-Type", "text/plain")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        try {
            val url = "http://127.0.0.1:${server.address.port}/x"
            val result = runBlocking { WebFetchTool(AllowAllTargets).execute("""{"url":"$url"}""") }

            val success = result as com.niro.core.contracts.ToolResult.Success
            assertTrue(success.content.contains("text/plain"))
            assertTrue(success.content.contains("hello from the server"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `a redirect is reported instead of followed`() {
        val server = serve { exchange ->
            exchange.responseHeaders.add("Location", "http://169.254.169.254/latest/meta-data")
            exchange.sendResponseHeaders(302, -1)
        }
        try {
            val url = "http://127.0.0.1:${server.address.port}/go"
            val result = runBlocking { WebFetchTool(AllowAllTargets).execute("""{"url":"$url"}""") }

            val failure = result as com.niro.core.contracts.ToolResult.Failure
            assertTrue(failure.message.contains("redirected"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `a 404 becomes a failure with its status`() {
        val server = serve { exchange -> exchange.sendResponseHeaders(404, -1) }
        try {
            val url = "http://127.0.0.1:${server.address.port}/missing"
            val result = runBlocking { WebFetchTool(AllowAllTargets).execute("""{"url":"$url"}""") }

            assertTrue((result as com.niro.core.contracts.ToolResult.Failure).message.contains("HTTP 404"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `the real policy refuses a loopback url before any request`() {
        var reached = false
        val server = serve { exchange ->
            reached = true
            exchange.sendResponseHeaders(200, -1)
        }
        try {
            val url = "http://127.0.0.1:${server.address.port}/private"
            val result = runBlocking { WebFetchTool(DnsTargetPolicy()).execute("""{"url":"$url"}""") }

            assertTrue(result is com.niro.core.contracts.ToolResult.Failure)
            assertFalse("the guard must refuse before opening a socket", reached)
        } finally {
            server.stop(0)
        }
    }
}
