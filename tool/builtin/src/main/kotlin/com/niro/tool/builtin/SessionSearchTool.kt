package com.niro.tool.builtin

import com.niro.core.contracts.SessionSearchMode
import com.niro.core.contracts.SessionSearchPort
import com.niro.core.contracts.SessionSearchQuery
import com.niro.core.contracts.SessionSearchResult
import com.niro.core.contracts.ToolEffect
import com.niro.core.contracts.ToolProvider
import com.niro.core.contracts.ToolResult
import com.niro.core.tools.clampUtf8
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

/**
 * Searches durable chat history across conversations.
 *
 * Five explicit modes instead of a filter bag: keyword (all words), phrase (exact spacing), tool name
 * (the call result), role filter, and date range. The SQL lives in `data:database`; this tool only
 * validates the request and formats hits, so a persistence change cannot silently alter the contract
 * the model sees.
 */
class SessionSearchTool(
    private val sessions: SessionSearchPort?,
    private val limits: OutputLimits = OutputLimits(),
) : ToolProvider {

    override val name: String = "session_search"
    override val effect: ToolEffect = ToolEffect.READ_ONLY

    override val description: String =
        "Search earlier conversations. Modes: keyword, phrase, tool_name, role, date_range."

    override fun parametersSchema(): String = """
        {"type":"object","properties":{
          "mode":{"type":"string","enum":["keyword","phrase","tool_name","role","date_range"],
            "description":"Search mode. Default keyword."},
          "text":{"type":"string","description":"Words (keyword), exact phrase, or role filter text."},
          "role":{"type":"string","enum":["user","assistant","tool","system"],
            "description":"Role filter for mode=role."},
          "tool":{"type":"string","description":"Tool name for mode=tool_name."},
          "from":{"type":"string","description":"Start date (YYYY-MM-DD) or epoch millis."},
          "to":{"type":"string","description":"End date (YYYY-MM-DD, inclusive) or epoch millis."},
          "conversation_id":{"type":"string","description":"Restrict to one conversation."},
          "limit":{"type":"integer","description":"Max hits, 1 to 100. Default 20."}
        },"required":["mode"]}
    """.trimIndent()

    override suspend fun execute(argumentsJson: String): ToolResult {
        val args = parseObject(argumentsJson) ?: return ToolResult.Failure("arguments are not a JSON object")
        val port = sessions
            ?: return ToolResult.Failure("session_search is unavailable: history search is not wired in this build")
        val mode = when (args.text("mode")?.lowercase() ?: "keyword") {
            "keyword" -> SessionSearchMode.KEYWORD
            "phrase" -> SessionSearchMode.PHRASE
            "tool_name" -> SessionSearchMode.TOOL_NAME
            "role" -> SessionSearchMode.ROLE
            "date_range" -> SessionSearchMode.DATE_RANGE
            else -> return ToolResult.Failure("mode must be keyword, phrase, tool_name, role or date_range")
        }
        val text = args.text("text")?.trim()?.takeIf { it.isNotEmpty() }
        val role = args.text("role")?.lowercase()
        val toolName = args.text("tool")?.trim()?.takeIf { it.isNotEmpty() }
        val from = when (val parsed = parseBound(args.text("from"), endOfDay = false)) {
            is Bound.Invalid -> return ToolResult.Failure("from is not a date or epoch millis: ${parsed.raw}")
            is Bound.Value -> parsed.epochMs
        }
        val to = when (val parsed = parseBound(args.text("to"), endOfDay = true)) {
            is Bound.Invalid -> return ToolResult.Failure("to is not a date or epoch millis: ${parsed.raw}")
            is Bound.Value -> parsed.epochMs
        }
        if (from != null && to != null && from > to) return ToolResult.Failure("from is after to")

        when (mode) {
            SessionSearchMode.KEYWORD, SessionSearchMode.PHRASE -> {
                if (text == null) return ToolResult.Failure("mode=$mode requires text")
                if (mode == SessionSearchMode.KEYWORD && text.split(Regex("\\s+")).size > MAX_KEYWORD_TERMS) {
                    return ToolResult.Failure("keyword search accepts at most $MAX_KEYWORD_TERMS words")
                }
            }
            SessionSearchMode.TOOL_NAME -> if (toolName == null) {
                return ToolResult.Failure("mode=tool_name requires tool")
            }
            SessionSearchMode.ROLE -> if (role == null || role !in ROLES) {
                return ToolResult.Failure("mode=role requires role to be one of ${ROLES.joinToString()}")
            }
            SessionSearchMode.DATE_RANGE -> if (from == null && to == null) {
                return ToolResult.Failure("mode=date_range requires from and/or to")
            }
        }

        val limit = (args.int("limit") ?: SessionSearchQuery.DEFAULT_SESSION_SEARCH_LIMIT)
            .coerceIn(1, SessionSearchQuery.MAX_SESSION_SEARCH_LIMIT)
        val query = SessionSearchQuery(
            mode = mode,
            text = text,
            role = role,
            toolName = toolName,
            fromEpochMs = from,
            toEpochMs = to,
            conversationId = args.text("conversation_id")?.trim()?.takeIf { it.isNotEmpty() },
            limit = limit,
        )
        val result = runCatching { port.search(query) }.getOrElse {
            return ToolResult.Failure("session_search failed: ${it.message ?: it::class.simpleName}")
        }
        return ToolResult.Success(clampUtf8(render(query, result), limits.maxBytes))
    }

    private fun render(query: SessionSearchQuery, result: SessionSearchResult): String {
        if (result.hits.isEmpty()) return "no matches for ${query.mode.name.lowercase()}"
        val stamp = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
        val body = result.hits.joinToString("\n") { hit ->
            val when_ = stamp.format(
                java.time.Instant.ofEpochMilli(hit.createdAtEpochMs).atZone(ZoneId.systemDefault()),
            )
            val tool = hit.toolName?.let { name -> " tool=$name${if (hit.isError) " (error)" else ""}" }.orEmpty()
            "$when_ conversation=${hit.conversationId} message=${hit.messageId} role=${hit.role}$tool\n" +
                "  ${oneLine(hit.snippet)}"
        }
        val note = if (result.truncated) "\n\n[more rows exist; narrow the query]" else ""
        return "${result.hits.size} hit(s) for ${query.mode.name.lowercase()}\n$body$note"
    }

    private fun oneLine(snippet: String): String =
        snippet.replace('\n', ' ').replace('\r', ' ').trim().take(limits.maxLineLength)

    private sealed interface Bound {
        data class Value(val epochMs: Long?) : Bound
        data class Invalid(val raw: String) : Bound
    }

    private fun parseBound(raw: String?, endOfDay: Boolean): Bound {
        val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return Bound.Value(null)
        value.toLongOrNull()?.let { return Bound.Value(it) }
        return try {
            val date = LocalDate.parse(value)
            val instant = if (endOfDay) {
                date.plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli() - 1
            } else {
                date.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
            }
            Bound.Value(instant)
        } catch (e: DateTimeParseException) {
            Bound.Invalid(value)
        }
    }

    private companion object {
        val ROLES: List<String> = listOf("user", "assistant", "tool", "system")
        const val MAX_KEYWORD_TERMS: Int = 4
    }
}
