package com.niro.tool.builtin

import java.net.InetAddress
import java.net.URLDecoder
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Keyless fallback: fetches a search results page and reads the links and snippets out of the HTML.
 *
 * It is deliberately not claimed to be robust. Result markup differs per engine, changes without
 * notice, and a page can answer with a challenge instead of results. When no endpoint is configured
 * the provider says so instead of pretending a search ran; the app enables it only by naming an
 * endpoint. The target goes through [TargetPolicy] exactly like `web_fetch`, and redirects are never
 * followed, so a results page cannot steer the fetch at a loopback or metadata address.
 */
class HtmlSearchProvider(
    private val endpoint: String? = null,
    private val policy: TargetPolicy = DnsTargetPolicy(),
    private val clientFactory: (List<InetAddress>) -> OkHttpClient = { WebFetchTool.defaultClient(it) },
) : SearchProvider {

    override suspend fun search(query: String, count: Int, freshness: String?): SearchOutcome {
        val base = endpoint?.trim().orEmpty()
        if (base.isEmpty()) return SearchOutcome.Failed(NO_PROVIDER)
        val url = withQuery(base, query)

        val check = policy.check(url)
        if (check is TargetCheck.Refused) return SearchOutcome.Failed(check.reason)
        val allowed = check as TargetCheck.Allowed
        val client = clientFactory(allowed.addresses)

        return withContext(Dispatchers.IO) {
            try {
                val request = Request.Builder()
                    .url(url)
                    .header("User-Agent", "Niro/1")
                    .header("Accept", "text/html")
                    .build()
                client.newCall(request).execute().use { response ->
                    if (response.isRedirect) {
                        val location = response.header("Location").orEmpty()
                        return@use SearchOutcome.Failed("search page redirected to $location; redirects are not followed")
                    }
                    if (!response.isSuccessful) {
                        return@use SearchOutcome.Failed("search page returned HTTP ${response.code}")
                    }
                    val body = response.peekBody(MAX_HTML_BYTES).string()
                    if (body.isBlank()) {
                        return@use SearchOutcome.Failed("search page returned an empty body")
                    }
                    SearchOutcome.Hits(SearchHtml.results(body, count))
                }
            } catch (e: Exception) {
                SearchOutcome.Failed("search failed: ${e.message ?: e::class.simpleName}")
            }
        }
    }

    private fun withQuery(base: String, query: String): String {
        val separator = if (base.contains('?')) '&' else '?'
        return base + separator + "q=" + URLEncoder.encode(query, "UTF-8")
    }

    companion object {
        const val NO_PROVIDER: String =
            "no search provider is configured: supply a search API key or a keyless search endpoint"

        private const val MAX_HTML_BYTES = 1L * 1024 * 1024
    }
}

/**
 * A tolerant HTML result reader, not a parser for every document.
 *
 * Two passes, in order: result containers marked `result__a` / `result__snippet` (the shape several
 * engines share), then any absolute link whose container holds a paragraph. Links are unwrapped from
 * `uddg=` redirects so the model sees the real destination, which also means `web_fetch` re-checks the
 * real host instead of the search engine's.
 */
internal object SearchHtml {

    private val ANCHOR = Regex("<a\\b([^>]*)>(.*?)</a>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val HREF = Regex("href\\s*=\\s*[\"']([^\"']*)[\"']", RegexOption.IGNORE_CASE)
    private val CLASS = Regex("class\\s*=\\s*[\"']([^\"']*)[\"']", RegexOption.IGNORE_CASE)
    private val NOISE = Regex(
        "<(script|style|nav|header|footer|template)\\b.*?</\\1>|<!--.*?-->",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val BREAKING = Regex("<(?:br|/p|/div|/li|/h[1-6]|/tr)\\b[^>]*>", RegexOption.IGNORE_CASE)
    private val TAG = Regex("<[^>]*>")
    private val WHITESPACE = Regex("\\s+")
    private val PARAGRAPH = Regex("<p\\b[^>]*>(.*?)</p>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val ELEMENT = Regex(
        "<(p|div|span|a)\\b([^>]*)>(.*?)</\\1>",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val SNIPPET_HINT = Regex("snippet|description|summary|abstract", RegexOption.IGNORE_CASE)
    private val ENTITY = Regex("&(#x?[0-9a-fA-F]+|[a-zA-Z]+);")

    fun results(html: String, limit: Int): List<SearchHit> {
        if (limit <= 0) return emptyList()
        // Chrome, scripts and comments carry links that are not results.
        val page = NOISE.replace(html, " ")
        val anchors = anchors(page)

        val titled = anchors.filter { "result__a" in it.cssClass }
        if (titled.isNotEmpty()) {
            val snippets = anchors.filter { "result__snippet" in it.cssClass }
            return titled.mapIndexedNotNull { index, anchor ->
                val url = destination(anchor.href) ?: return@mapIndexedNotNull null
                hit(anchor.text, url, snippets.getOrNull(index)?.text.orEmpty())
            }.distinctBy { it.url }.take(limit)
        }

        val hits = mutableListOf<SearchHit>()
        val seen = mutableSetOf<String>()
        for ((index, anchor) in anchors.withIndex()) {
            if (hits.size >= limit) break
            if (anchor.text.length < 2) continue
            val url = destination(anchor.href) ?: continue
            if (!seen.add(url)) continue
            val regionEnd = anchors.getOrNull(index + 1)?.start ?: page.length
            val region = page.substring(anchor.end, minOf(regionEnd, anchor.end + MAX_REGION))
            hits += hit(anchor.text, url, snippetIn(region))
        }
        return hits
    }

    /** Text with tags and entities resolved, whitespace flattened. Titles come from HTML too. */
    fun plain(raw: String): String = unescape(BREAKING.replace(raw, " ").replace(TAG, " "))
        .replace(WHITESPACE, " ")
        .trim()

    private data class Anchor(val start: Int, val end: Int, val href: String?, val cssClass: String, val text: String)

    private fun anchors(html: String): List<Anchor> = ANCHOR.findAll(html).map { match ->
        val attributes = match.groupValues[1]
        Anchor(
            start = match.range.first,
            end = match.range.last + 1,
            href = HREF.find(attributes)?.groupValues?.get(1),
            cssClass = CLASS.find(attributes)?.groupValues?.get(1).orEmpty(),
            text = plain(match.groupValues[2]),
        )
    }.toList()

    private fun hit(title: String, url: String, snippet: String): SearchHit =
        SearchHit(title = title, url = url, snippet = snippet)

    private fun snippetIn(region: String): String {
        val paragraph = PARAGRAPH.find(region)
        if (paragraph != null) return plain(paragraph.groupValues[1])
        for (element in ELEMENT.findAll(region)) {
            if (SNIPPET_HINT.containsMatchIn(element.groupValues[2])) return plain(element.groupValues[3])
        }
        return ""
    }

    /** The real page behind a result link, or null when the link is not an absolute http(s) URL. */
    private fun destination(raw: String?): String? {
        var href = unescape(raw?.trim().orEmpty())
        if (href.isEmpty() || href.startsWith("#") || href.startsWith("javascript:")) return null
        if (href.startsWith("//")) href = "https:$href"
        val marker = href.indexOf("uddg=")
        if (marker >= 0) {
            val encoded = href.substring(marker + "uddg=".length).substringBefore('&')
            href = runCatching { URLDecoder.decode(encoded, "UTF-8") }.getOrDefault("")
        }
        if (!href.startsWith("http://") && !href.startsWith("https://")) return null
        return href.takeIf { it.length <= MAX_URL }
    }

    private fun unescape(text: String): String = ENTITY.replace(text) { match ->
        when (val name = match.groupValues[1].lowercase()) {
            "amp" -> "&"
            "lt" -> "<"
            "gt" -> ">"
            "quot" -> "\""
            "apos" -> "'"
            "nbsp" -> " "
            else -> if (name.startsWith("#")) codePoint(name) else match.value
        }
    }

    private fun codePoint(name: String): String {
        val code = if (name.startsWith("#x")) {
            name.drop(2).toIntOrNull(16)
        } else {
            name.drop(1).toIntOrNull()
        }
        return code?.takeIf { it in 1..0x10FFFF }?.let { String(Character.toChars(it)) }.orEmpty()
    }

    private const val MAX_REGION = 2_000
    private const val MAX_URL = 2_000
}
