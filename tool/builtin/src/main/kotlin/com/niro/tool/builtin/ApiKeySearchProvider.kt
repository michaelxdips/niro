package com.niro.tool.builtin

import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Keyed search against a Brave-style JSON endpoint.
 *
 * The key arrives through a function, not a constructor string, so it can be read from the secure
 * store per call and rotated without rebuilding the tool. It travels in a header, never the URL, so
 * it cannot end up in a captured request line or an error message.
 */
class ApiKeySearchProvider(
    private val apiKey: () -> String?,
    private val endpoint: String = DEFAULT_ENDPOINT,
    private val client: OkHttpClient = defaultClient(),
) : SearchProvider {

    override suspend fun search(query: String, count: Int, freshness: String?): SearchOutcome {
        val key = apiKey()?.trim()
        if (key.isNullOrEmpty()) return SearchOutcome.Failed("no search API key is configured")
        if (endpoint.isBlank()) return SearchOutcome.Failed("no search API endpoint is configured")

        val url = buildString {
            append(endpoint)
            append(if (endpoint.contains('?')) '&' else '?')
            append("q=").append(URLEncoder.encode(query, "UTF-8"))
            append("&count=").append(count)
            if (!freshness.isNullOrBlank()) {
                append("&freshness=").append(URLEncoder.encode(freshness, "UTF-8"))
            }
        }

        return withContext(Dispatchers.IO) {
            try {
                val request = Request.Builder()
                    .url(url)
                    .header("Accept", "application/json")
                    .header("X-Subscription-Token", key)
                    .build()
                client.newCall(request).execute().use { response ->
                    if (response.isRedirect) {
                        return@use SearchOutcome.Failed("search API redirected; redirects are not followed")
                    }
                    if (!response.isSuccessful) {
                        return@use SearchOutcome.Failed("search API returned HTTP ${response.code}")
                    }
                    val body = response.body.string()
                    if (body.isBlank()) {
                        return@use SearchOutcome.Failed("search API returned an empty body")
                    }
                    parse(body, count)
                }
            } catch (e: Exception) {
                SearchOutcome.Failed("search failed: ${e.message ?: e::class.simpleName}")
            }
        }
    }

    /** Brave's shape: `web.results[]` with title, url and an HTML-tagged description. */
    private fun parse(body: String, count: Int): SearchOutcome {
        val root = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrElse {
            return SearchOutcome.Failed("search API returned invalid JSON")
        }
        val results = (root["web"] as? JsonObject)?.get("results") as? JsonArray
            ?: return SearchOutcome.Hits(emptyList())
        val hits = results.mapNotNull { element ->
            val item = element as? JsonObject ?: return@mapNotNull null
            val url = item.text("url")?.trim().orEmpty()
            if (url.isEmpty()) return@mapNotNull null
            SearchHit(
                title = SearchHtml.plain(item.text("title").orEmpty()),
                url = url,
                snippet = SearchHtml.plain(item.text("description").orEmpty()),
            )
        }.take(count)
        return SearchOutcome.Hits(hits)
    }

    companion object {
        const val DEFAULT_ENDPOINT: String = "https://api.search.brave.com/res/v1/web/search"

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }
}
