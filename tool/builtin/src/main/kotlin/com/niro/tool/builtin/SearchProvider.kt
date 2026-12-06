package com.niro.tool.builtin

/** One search hit, already plain text: no markup and no tracking redirect. */
data class SearchHit(val title: String, val url: String, val snippet: String)

/** Failures are values, so the tool can tell the model why a search did not run. */
sealed interface SearchOutcome {
    data class Hits(val hits: List<SearchHit>) : SearchOutcome
    data class Failed(val message: String) : SearchOutcome
}

/**
 * The one seam [WebSearchTool] needs. A provider turns a query into ranked links; it never decides
 * what the model is allowed to reach, so the fallback keeps its own [TargetPolicy] check.
 */
interface SearchProvider {

    suspend fun search(query: String, count: Int, freshness: String?): SearchOutcome

    companion object {

        /**
         * Chooses the provider once, at construction: a supplied API key wins, otherwise the keyless
         * page scraper. There is no global provider, so two tools in one process cannot silently
         * share credentials, and a test can hand in exactly what it means to test.
         */
        fun from(
            apiKey: (() -> String?)? = null,
            apiEndpoint: String = ApiKeySearchProvider.DEFAULT_ENDPOINT,
            keylessEndpoint: String? = null,
            policy: TargetPolicy = DnsTargetPolicy(),
        ): SearchProvider {
            val key = apiKey?.let { supplier -> runCatching { supplier() }.getOrNull() }
            return if (apiKey != null && !key.isNullOrBlank()) {
                ApiKeySearchProvider(apiKey, apiEndpoint)
            } else {
                HtmlSearchProvider(keylessEndpoint, policy)
            }
        }
    }
}
