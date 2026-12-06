package com.niro.chat.tools

import com.niro.chat.data.ResolvedSearchTarget
import com.niro.chat.data.SearchEndpointResolver
import com.niro.chat.data.SearchSettings
import com.niro.core.tools.ToolRegistry
import com.niro.tool.builtin.ApiKeySearchProvider
import com.niro.tool.builtin.BuiltinTools
import com.niro.tool.builtin.OutputLimits
import com.niro.tool.builtin.SearchProvider
import com.niro.tool.builtin.TargetPolicy
import com.niro.tool.builtin.WebSearchTool

/**
 * Keeps `web_search` in step with the search settings.
 *
 * Off means *absent*, not "present and failing": a tool the model can see is a tool it will call, and
 * an unconfigured search would then spend a round to learn what the settings screen already knows.
 *
 * `ponytail:` one registry, one tool. If a second keyed provider shape ever lands, [SearchProvider]
 * already is the seam and only this method changes.
 */
class SearchToolSync(
    private val registry: ToolRegistry,
    private val limits: OutputLimits = OutputLimits(),
    private val policy: TargetPolicy = com.niro.tool.builtin.DnsTargetPolicy(),
) {

    /**
     * Registers the tool when [settings] can actually search, and unregisters it otherwise.
     *
     * Returns whether the tool is now available. An `api_key` mode with no readable key is reported as
     * unavailable rather than silently downgraded to the keyless scraper: the user asked for their
     * key, and a different backend is not what they configured.
     */
    fun apply(settings: SearchSettings, apiKey: String?): Boolean {
        val resolvedKey = apiKey?.trim().orEmpty()
        registry.unregister(BuiltinTools.WEB_SEARCH)
        return when (val target = SearchEndpointResolver.resolve(settings, resolvedKey)) {
            is ResolvedSearchTarget.Unavailable -> false
            is ResolvedSearchTarget.ApiKey -> {
                registry.register(
                    WebSearchTool(
                        SearchProvider.from(
                            apiKey = { resolvedKey },
                            apiEndpoint = target.endpoint,
                        ),
                        limits,
                    ),
                )
                true
            }
            is ResolvedSearchTarget.CustomHtml -> {
                registry.register(
                    WebSearchTool(
                        SearchProvider.from(
                            apiKey = null,
                            keylessEndpoint = target.endpoint,
                            policy = policy,
                        ),
                        limits,
                    ),
                )
                true
            }
        }
    }
}
