package com.niro.tool.builtin

import com.niro.core.contracts.ToolResult
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private fun serve(handler: (HttpExchange) -> Unit): HttpServer {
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

private fun HttpExchange.respond(status: Int, body: String, contentType: String = "text/html") {
    val bytes = body.toByteArray(Charsets.UTF_8)
    responseHeaders.add("Content-Type", contentType)
    sendResponseHeaders(status, bytes.size.toLong())
    responseBody.use { it.write(bytes) }
}

private fun fixture(name: String): String =
    checkNotNull(WebSearchTool::class.java.getResource("/fixtures/$name")) { "missing fixture: $name" }.readText()

/** Brave-style JSON over a loopback socket: mapping, failures and key handling without a network. */
class ApiKeySearchProviderTest {

    @Test
    fun `the api provider maps two results`() {
        val query = AtomicReference<String>()
        val key = AtomicReference<String>()
        val server = serve { exchange ->
            query.set(exchange.requestURI.rawQuery)
            key.set(exchange.requestHeaders.getFirst("X-Subscription-Token"))
            exchange.respond(
                200,
                """
                {"web":{"results":[
                  {"title":"Kotlin language","url":"https://example.com/kotlin","description":"A <strong>concise</strong> language."},
                  {"title":"Coroutines guide","url":"https://example.org/coroutines","description":"Structured concurrency."}
                ]}}
                """.trimIndent(),
                "application/json",
            )
        }
        try {
            val endpoint = "http://127.0.0.1:${server.address.port}/search"
            val result = runBlocking {
                WebSearchTool(ApiKeySearchProvider({ "test-key" }, endpoint))
                    .execute("""{"query":"kotlin","freshness":"pm"}""")
            }

            val success = result as ToolResult.Success
            assertTrue(success.content.startsWith("2 results for \"kotlin\""))
            assertTrue(success.content.contains("1. title: Kotlin language"))
            assertTrue(success.content.contains("url: https://example.com/kotlin"))
            assertTrue("markup is stripped from snippets", success.content.contains("snippet: A concise language."))
            assertTrue(success.content.contains("2. title: Coroutines guide"))
            assertTrue("default count is 5", query.get().contains("count=5"))
            assertTrue("freshness is forwarded", query.get().contains("freshness=pm"))
            assertEquals("the key rides in a header", "test-key", key.get())
            assertFalse("the key must never reach the URL", query.get().contains("test-key"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `a non-200 from the api is a failed tool result`() {
        val server = serve { exchange -> exchange.respond(503, "unavailable", "text/plain") }
        try {
            val endpoint = "http://127.0.0.1:${server.address.port}/search"
            val result = runBlocking {
                WebSearchTool(ApiKeySearchProvider({ "test-key" }, endpoint)).execute("""{"query":"x"}""")
            }

            assertTrue((result as ToolResult.Failure).message.contains("HTTP 503"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `a blank key fails clearly instead of searching anonymously`() {
        val result = runBlocking {
            ApiKeySearchProvider({ "  " }).search("x", 5, null)
        }

        assertTrue((result as SearchOutcome.Failed).message.contains("no search API key"))
    }
}

/** The keyless fallback: real sockets, a saved page, the production guard, and no redirects. */
class HtmlSearchProviderTest {

    @Test
    fun `the keyless fallback parses a saved html fixture`() {
        val page = fixture("search-results.html")
        val server = serve { exchange -> exchange.respond(200, page) }
        try {
            val endpoint = "http://127.0.0.1:${server.address.port}/search"
            val result = runBlocking {
                WebSearchTool(HtmlSearchProvider(endpoint, AllowAllTargets)).execute("""{"query":"kotlin"}""")
            }

            val success = result as ToolResult.Success
            assertTrue(success.content.startsWith("2 results for \"kotlin\""))
            assertTrue(success.content.contains("1. title: Kotlin language"))
            assertTrue(success.content.contains("url: https://example.com/kotlin"))
            assertTrue(success.content.contains("snippet: A concise, statically typed language for the JVM and Android."))
            assertTrue(success.content.contains("2. title: Coroutines guide"))
            assertTrue(success.content.contains("url: https://example.org/coroutines?ref=search&page=1"))
            assertTrue(success.content.contains("snippet: Structured concurrency without blocking threads."))
            assertFalse("navigation and footer links are not results", success.content.contains("example.net"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `the keyless fallback unwraps labelled result links`() {
        val page = fixture("search-results-labelled.html")
        val server = serve { exchange -> exchange.respond(200, page) }
        try {
            val endpoint = "http://127.0.0.1:${server.address.port}/search"
            val result = runBlocking {
                WebSearchTool(HtmlSearchProvider(endpoint, AllowAllTargets)).execute("""{"query":"coroutines"}""")
            }

            val success = result as ToolResult.Success
            assertTrue(success.content.contains("url: https://example.com/kotlin"))
            assertTrue(success.content.contains("url: https://example.org/coroutines"))
            assertFalse("the redirect wrapper is not shown to the model", success.content.contains("uddg"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `the keyless fallback does not follow a redirect`() {
        val reached = AtomicBoolean(false)
        val target = serve { exchange ->
            reached.set(true)
            exchange.respond(200, fixture("search-results.html"))
        }
        val redirect = serve { exchange ->
            exchange.responseHeaders.add("Location", "http://127.0.0.1:${target.address.port}/")
            exchange.sendResponseHeaders(302, -1)
        }
        try {
            val endpoint = "http://127.0.0.1:${redirect.address.port}/search"
            val result = runBlocking {
                WebSearchTool(HtmlSearchProvider(endpoint, AllowAllTargets)).execute("""{"query":"x"}""")
            }

            assertTrue((result as ToolResult.Failure).message.contains("redirected"))
            assertFalse("a redirect must not be followed", reached.get())
        } finally {
            redirect.stop(0)
            target.stop(0)
        }
    }

    @Test
    fun `the production policy refuses a loopback target`() {
        val reached = AtomicBoolean(false)
        val server = serve { exchange ->
            reached.set(true)
            exchange.respond(200, fixture("search-results.html"))
        }
        try {
            val endpoint = "http://127.0.0.1:${server.address.port}/search"
            val result = runBlocking {
                WebSearchTool(HtmlSearchProvider(endpoint, DnsTargetPolicy())).execute("""{"query":"x"}""")
            }

            val failure = result as ToolResult.Failure
            assertTrue(failure.message.contains("loopback"))
            assertFalse("the guard must refuse before opening a socket", reached.get())
        } finally {
            server.stop(0)
        }
    }
}

class WebSearchToolTest {

    @Test
    fun `an empty result set says so instead of a blank string`() {
        val server = serve { exchange ->
            exchange.respond(200, "<html><body><nav><a href=\"https://example.net/\">Home</a></nav><p>Nothing matched.</p></body></html>")
        }
        try {
            val endpoint = "http://127.0.0.1:${server.address.port}/search"
            val result = runBlocking {
                WebSearchTool(HtmlSearchProvider(endpoint, AllowAllTargets)).execute("""{"query":"zzz"}""")
            }

            val success = result as ToolResult.Success
            assertTrue(success.content.contains("no results"))
            assertTrue(success.content.contains("zzz"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `a missing query is refused`() {
        val result = runBlocking { WebSearchTool().execute("{}") }

        assertTrue((result as ToolResult.Failure).message.contains("missing required argument: query"))
    }

    @Test
    fun `count above the cap is clamped to ten`() {
        val links = (1..12).joinToString("") { index ->
            """<h2><a href="https://example.com/$index">Result $index</a></h2><p>Snippet $index</p>"""
        }
        val server = serve { exchange -> exchange.respond(200, "<html><body>$links</body></html>") }
        try {
            val endpoint = "http://127.0.0.1:${server.address.port}/search"
            val result = runBlocking {
                WebSearchTool(HtmlSearchProvider(endpoint, AllowAllTargets)).execute("""{"query":"x","count":99}""")
            }

            val success = result as ToolResult.Success
            assertTrue(success.content.startsWith("10 results"))
            assertTrue(success.content.contains("Result 10"))
            assertFalse(success.content.contains("Result 11"))
        } finally {
            server.stop(0)
        }
    }
}

class SearchProviderSelectionTest {

    @Test
    fun `a key selects the api provider and anything else selects the fallback`() {
        assertTrue(SearchProvider.from({ "k" }) is ApiKeySearchProvider)
        assertTrue(SearchProvider.from(null) is HtmlSearchProvider)
        assertTrue("a blank key is not a key", SearchProvider.from({ "   " }) is HtmlSearchProvider)
        assertTrue(
            "an unreadable key falls back instead of crashing construction",
            SearchProvider.from({ error("keystore unavailable") }) is HtmlSearchProvider,
        )
    }

    @Test
    fun `an unconfigured fallback says no provider is configured`() {
        val result = runBlocking { WebSearchTool(SearchProvider.from(null)).execute("""{"query":"x"}""") }

        val failure = result as ToolResult.Failure
        assertTrue(failure.message.contains("no search provider is configured"))
    }
}

/** Multi-search turns: hit numbers must never repeat across calls of one tool instance. */
class WebSearchNumberingTest {

    @Test
    fun `a second search continues the numbering instead of restarting at one`() {
        val body = """{"web":{"results":[
          {"title":"First","url":"https://example.com/first","description":"one"},
          {"title":"Second","url":"https://example.com/second","description":"two"}
        ]}}"""
        val server = serve { exchange -> exchange.respond(200, body, "application/json") }
        try {
            val endpoint = "http://127.0.0.1:${server.address.port}/search"
            val tool = WebSearchTool(ApiKeySearchProvider({ "test-key" }, endpoint))
            val first = runBlocking { tool.execute("""{"query":"one"}""") } as ToolResult.Success
            val second = runBlocking { tool.execute("""{"query":"two"}""") } as ToolResult.Success

            assertTrue(first.content.contains("1. title: First"))
            assertTrue(first.content.contains("2. title: Second"))
            assertTrue("the second search must not reuse marker 1", second.content.contains("3. title: First"))
            assertTrue(second.content.contains("4. title: Second"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `numbering survives concurrent calls without collisions`() = runBlocking {
        val body = """{"web":{"results":[{"title":"Hit","url":"https://example.com/hit","description":"d"}]}}"""
        val server = serve { exchange -> exchange.respond(200, body, "application/json") }
        try {
            val endpoint = "http://127.0.0.1:${server.address.port}/search"
            val tool = WebSearchTool(ApiKeySearchProvider({ "test-key" }, endpoint))
            val numbers = kotlinx.coroutines.coroutineScope {
                (1..4).map { index ->
                    async(Dispatchers.IO) {
                        val success = tool.execute("""{"query":"q$index"}""") as ToolResult.Success
                        Regex("""^(\d+)\. title:""", RegexOption.MULTILINE).find(success.content)!!.groupValues[1]
                    }
                }.map { it.await() }
            }

            assertEquals("every search got its own marker", 4, numbers.toSet().size)
        } finally {
            server.stop(0)
        }
    }
}
