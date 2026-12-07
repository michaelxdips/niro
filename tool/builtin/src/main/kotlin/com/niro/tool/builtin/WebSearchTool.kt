package com.niro.tool.builtin

import com.niro.core.contracts.ToolEffect
import com.niro.core.contracts.ToolProvider
import com.niro.core.contracts.ToolResult
import com.niro.core.tools.clampUtf8
import java.util.concurrent.atomic.AtomicInteger

/**
 * Searches the web through an injected [SearchProvider].
 *
 * Read-only by tier: it only asks a provider what is out there. Only the keyless fallback touches a
 * model-supplied string (the query) on the wire, and that provider checks its own endpoint through
 * [TargetPolicy]; the model never supplies a URL here, so there is nothing to smuggle into the socket.
 */
class WebSearchTool(
    private val provider: SearchProvider = SearchProvider.from(null),
    private val limits: OutputLimits = OutputLimits(),
) : ToolProvider {

    /** Results handed out so far; the next search starts at this count + 1. */
    private val nextIndex = AtomicInteger(0)

    override val name: String = "web_search"
    override val effect: ToolEffect = ToolEffect.READ_ONLY

    override val description: String =
        "Search the web and return titles, URLs and snippets. Use web_fetch to read a result."

    override fun parametersSchema(): String = """
        {"type":"object","properties":{
          "query":{"type":"string","description":"Search query."},
          "count":{"type":"integer","description":"How many results. Default 5, max 10."},
          "freshness":{"type":"string","description":"Optional recency filter: pd, pw, pm or py."}
        },"required":["query"]}
    """.trimIndent()

    override suspend fun execute(argumentsJson: String): ToolResult {
        val args = parseObject(argumentsJson) ?: return ToolResult.Failure("arguments are not a JSON object")
        val query = args.text("query")?.trim()
        if (query.isNullOrEmpty()) return ToolResult.Failure("missing required argument: query")
        val count = (args.int("count") ?: DEFAULT_COUNT).coerceIn(1, MAX_COUNT)
        val freshness = args.text("freshness")?.trim()?.takeIf { it.isNotEmpty() }

        return when (val outcome = provider.search(query, count, freshness)) {
            is SearchOutcome.Failed -> ToolResult.Failure(outcome.message)
            is SearchOutcome.Hits -> {
                // Numbers continue across calls so two searches in one turn cannot both print
                // "1." and make the answer marker ambiguous. The counter is atomic because
                // read-only calls may run in parallel; a reserved range is never handed out twice.
                val start = if (outcome.hits.isEmpty()) 0 else nextIndex.getAndAdd(outcome.hits.size)
                ToolResult.Success(clampUtf8(render(outcome.hits, query, start), limits.maxBytes))
            }
        }
    }

    /**
     * Numbered blocks, one field per line. Plain text beats JSON here: the model reads it directly
     * and the byte clamp can cut it without producing invalid JSON. [start] counts the hits already
     * handed out before this search, so numbering is unique per turn without any extra marker the
     * model would have to quote.
     */
    private fun render(hits: List<SearchHit>, query: String, start: Int): String {
        if (hits.isEmpty()) return "no results for \"${oneLine(query, MAX_QUERY)}\""
        return buildString {
            append(hits.size).append(if (hits.size == 1) " result" else " results")
            append(" for \"").append(oneLine(query, MAX_QUERY)).append("\"\n")
            hits.forEachIndexed { index, hit ->
                append(start + index + 1).append(". title: ").append(oneLine(hit.title, MAX_TITLE)).append('\n')
                append("   url: ").append(oneLine(hit.url, MAX_URL)).append('\n')
                append("   snippet: ").append(oneLine(hit.snippet, MAX_SNIPPET)).append('\n')
            }
        }.trimEnd()
    }

    private fun oneLine(text: String, max: Int): String {
        val flat = text.replace(Regex("\\s+"), " ").trim()
        return if (flat.length <= max) flat else flat.take(max - 1) + "…"
    }

    companion object {
        const val DEFAULT_COUNT = 5
        const val MAX_COUNT = 10

        private const val MAX_QUERY = 200
        private const val MAX_TITLE = 200
        private const val MAX_URL = 500
        private const val MAX_SNIPPET = 300
    }
}
