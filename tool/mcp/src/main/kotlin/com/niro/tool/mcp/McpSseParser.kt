package com.niro.tool.mcp

/** One complete Server-Sent Event. [event] is the optional `event:` field name. */
internal data class McpSseFrame(val event: String?, val data: String)

/**
 * SSE framing for MCP's `event: message` / `data:` responses.
 *
 * The framing rules are copied from `provider/cloud`'s `SseEventAccumulator` on purpose: the only
 * alternative was a dependency from this tool module onto the provider adapters, which would invert
 * the layering for sixteen lines of line splitting. Rules kept identical: `\r\n` and `\n` both end a
 * line, blank line dispatches, multiple `data:` lines join with `\n`, `id:`/`retry:`/comments are
 * ignored, and [finish] flushes an unterminated event at end of body.
 */
internal class McpSseParser {
    private val buffer = StringBuilder()
    private val dataLines = mutableListOf<String>()
    private var eventName: String? = null

    fun feed(chunk: String): List<McpSseFrame> {
        val frames = mutableListOf<McpSseFrame>()
        buffer.append(chunk)
        while (true) {
            val newlineIndex = buffer.indexOf('\n')
            if (newlineIndex < 0) break
            var line = buffer.substring(0, newlineIndex)
            buffer.delete(0, newlineIndex + 1)
            if (line.endsWith('\r')) line = line.dropLast(1)
            processLine(line, frames)
        }
        return frames
    }

    /** Flushes an unterminated event at end of body. */
    fun finish(): List<McpSseFrame> {
        val frames = mutableListOf<McpSseFrame>()
        if (buffer.isNotEmpty()) {
            val tail = buffer.toString().trimEnd('\r', '\n')
            buffer.clear()
            processLine(tail, frames)
        }
        processLine("", frames)
        return frames
    }

    private fun processLine(line: String, frames: MutableList<McpSseFrame>) {
        if (line.isEmpty()) {
            if (dataLines.isNotEmpty()) {
                frames += McpSseFrame(eventName, dataLines.joinToString("\n"))
                dataLines.clear()
            }
            eventName = null
            return
        }
        when {
            line.startsWith("data:") -> dataLines += line.removePrefix("data:").removePrefix(" ")
            line.startsWith("event:") -> eventName = line.removePrefix("event:").removePrefix(" ").trim()
            // id:, retry:, and ':' comments are ignored; MCP needs none of them for a response.
        }
    }
}
