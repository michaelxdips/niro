package com.niro.chat.tools

import com.niro.chat.data.ResolvedSearchTarget
import com.niro.chat.data.SearchEndpointResolver
import com.niro.chat.data.SearchMode
import com.niro.chat.data.SearchProviderKind
import com.niro.chat.data.SearchSettings
import com.niro.chat.data.SearchTargetProblem
import com.niro.core.tools.ToolRegistry
import com.niro.tool.builtin.BuiltinTools
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchToolSyncTest {
    @Test
    fun `resolver validates mode, key, default endpoints, and urls consistently`() {
        assertEquals(
            ResolvedSearchTarget.Unavailable(SearchTargetProblem.OFF),
            SearchEndpointResolver.resolve(SearchSettings(mode = SearchMode.OFF), "sk-test"),
        )
        assertEquals(
            ResolvedSearchTarget.Unavailable(SearchTargetProblem.MISSING_API_KEY),
            SearchEndpointResolver.resolve(SearchSettings(mode = SearchMode.API_KEY, provider = SearchProviderKind.BRAVE), "   "),
        )
        assertEquals(
            ResolvedSearchTarget.ApiKey("https://api.search.brave.com/res/v1/web/search"),
            SearchEndpointResolver.resolve(
                SearchSettings(mode = SearchMode.API_KEY, provider = SearchProviderKind.BRAVE, endpoint = ""),
                "sk-brave",
            ),
        )
        assertEquals(
            ResolvedSearchTarget.Unavailable(SearchTargetProblem.MISSING_ENDPOINT),
            SearchEndpointResolver.resolve(
                SearchSettings(mode = SearchMode.API_KEY, provider = SearchProviderKind.TAVILY, endpoint = ""),
                "sk-tavily",
            ),
        )
        assertEquals(
            ResolvedSearchTarget.ApiKey("https://proxy.example/brave-shape"),
            SearchEndpointResolver.resolve(
                SearchSettings(mode = SearchMode.API_KEY, provider = SearchProviderKind.EXA, endpoint = "  https://proxy.example/brave-shape "),
                "sk-exa",
            ),
        )
        assertEquals(
            ResolvedSearchTarget.Unavailable(SearchTargetProblem.INVALID_ENDPOINT),
            SearchEndpointResolver.resolve(
                SearchSettings(mode = SearchMode.CUSTOM_HTML_ENDPOINT, endpoint = "ftp://invalid.local"),
                null,
            ),
        )
        assertEquals(
            ResolvedSearchTarget.CustomHtml("https://html.example/search"),
            SearchEndpointResolver.resolve(
                SearchSettings(mode = SearchMode.CUSTOM_HTML_ENDPOINT, endpoint = "https://html.example/search"),
                null,
            ),
        )
    }

    @Test
    fun `tool sync registers only when resolved target is valid and unregisters otherwise`() {
        val registry = ToolRegistry()
        val sync = SearchToolSync(registry)

        assertFalse(sync.apply(SearchSettings(mode = SearchMode.OFF), "sk-test"))
        assertNull(registry.get(BuiltinTools.WEB_SEARCH))

        assertTrue(sync.apply(SearchSettings(mode = SearchMode.API_KEY, provider = SearchProviderKind.BRAVE), "sk-brave"))
        assertTrue(registry.get(BuiltinTools.WEB_SEARCH) != null)

        // Switching straight to custom HTML while already registered replaces the tool cleanly.
        assertTrue(sync.apply(SearchSettings(mode = SearchMode.CUSTOM_HTML_ENDPOINT, endpoint = "https://html.example/search"), null))
        assertTrue(registry.get(BuiltinTools.WEB_SEARCH) != null)

        // Tavily with blank endpoint must not fall back to Brave and must unregister the tool.
        assertFalse(sync.apply(SearchSettings(mode = SearchMode.API_KEY, provider = SearchProviderKind.TAVILY, endpoint = ""), "sk-tavily"))
        assertNull(registry.get(BuiltinTools.WEB_SEARCH))

        assertTrue(sync.apply(SearchSettings(mode = SearchMode.CUSTOM_HTML_ENDPOINT, endpoint = "https://html.example/search"), null))
        assertTrue(registry.get(BuiltinTools.WEB_SEARCH) != null)

        assertFalse(sync.apply(SearchSettings(mode = SearchMode.CUSTOM_HTML_ENDPOINT, endpoint = "not-a-url"), null))
        assertNull(registry.get(BuiltinTools.WEB_SEARCH))
    }
}
