package com.niro.chat.lan

import java.net.URLDecoder
import java.net.URLEncoder

/**
 * One parsed HTTP request, independent of the socket that carried it.
 *
 * The socket layer only frames bytes into `headerBlock` plus `body`; everything a route can observe
 * is in this value, which is why the whole HTTP surface is testable without opening a port.
 */
data class LanHttpRequest(
    val method: String,
    val path: String,
    val query: Map<String, String>,
    /** Header names are lowercased; values keep their original case. */
    val headers: Map<String, String>,
    val body: String,
    val remoteAddress: String,
) {
    fun header(name: String): String? = headers[name.lowercase()]

    /** Boolean headers are presence flags, so `?1` and `?0` must not be confused with absence. */
    fun hasHeader(name: String): Boolean = headers.containsKey(name.lowercase())

    fun queryValue(name: String): String? = query[name]

    /** A form field from [body]. Returns null when the body is not a form or the field is absent. */
    fun formValue(name: String): String? {
        if (body.isEmpty()) return null
        return LanHttpParser.parseForm(body)[name]
    }

    fun cookies(): Map<String, String> {
        val raw = header("cookie") ?: return emptyMap()
        val result = mutableMapOf<String, String>()
        raw.split(';').forEach { part ->
            val index = part.indexOf('=')
            if (index <= 0) return@forEach
            val name = part.substring(0, index).trim()
            val value = part.substring(index + 1).trim()
            if (name.isNotEmpty() && name.length <= 64 && value.length <= 512) result[name] = value
        }
        return result
    }
}

/**
 * One response to write. [body] is UTF-8; the socket layer adds the length. [contentType] is a field
 * rather than a header a caller has to remember, so a route cannot return an untyped body.
 */
data class LanHttpResponse(
    val status: Int,
    val contentType: String = "text/plain; charset=utf-8",
    val headers: List<Pair<String, String>> = emptyList(),
    val body: String = "",
) {
    fun header(name: String): String? = headers.firstOrNull { it.first.equals(name, ignoreCase = true) }?.second
}

/** Framing failures that the socket layer can turn into a status without a route. */
sealed interface LanParseResult {
    data class Parsed(val request: LanHttpRequest) : LanParseResult
    data class Malformed(val status: Int, val reason: String) : LanParseResult
}

object LanHttpParser {

    const val MAX_HEADER_BYTES = 16 * 1024
    const val MAX_BODY_BYTES = 64 * 1024
    const val MAX_HEADERS = 64

    private val methodPattern = Regex("^[A-Z]{3,8}$")

    /**
     * Parses `METHOD /target HTTP/1.x` plus header lines. The body is already read by the caller up
     * to [MAX_BODY_BYTES]; a longer body is a 413 before a route sees it.
     */
    fun parse(
        headerBlock: String,
        body: String,
        remoteAddress: String,
        bodyBytesOverLimit: Boolean = false,
    ): LanParseResult {
        if (headerBlock.length > MAX_HEADER_BYTES) return LanParseResult.Malformed(431, "Header block too large")
        if (bodyBytesOverLimit || body.toByteArray(Charsets.UTF_8).size > MAX_BODY_BYTES) {
            return LanParseResult.Malformed(413, "Request body too large")
        }
        val lines = headerBlock.split("\r\n")
        val requestLine = lines.firstOrNull().orEmpty()
        val parts = requestLine.split(' ')
        if (parts.size != 3) return LanParseResult.Malformed(400, "Malformed request line")
        val method = parts[0]
        val target = parts[1]
        if (!methodPattern.matches(method)) return LanParseResult.Malformed(400, "Unsupported method")
        if (!parts[2].startsWith("HTTP/1.")) return LanParseResult.Malformed(505, "Unsupported HTTP version")
        if (!target.startsWith('/') || target.length > 2048) {
            return LanParseResult.Malformed(400, "Unsupported target")
        }
        if (lines.size > MAX_HEADERS) return LanParseResult.Malformed(431, "Too many headers")

        val headers = mutableMapOf<String, String>()
        for (line in lines.drop(1)) {
            if (line.isEmpty()) continue
            val index = line.indexOf(':')
            if (index <= 0) return LanParseResult.Malformed(400, "Malformed header")
            val name = line.substring(0, index).trim().lowercase()
            val value = line.substring(index + 1).trim()
            if (name.isEmpty() || name.any { it <= ' ' } || value.length > 4096) {
                return LanParseResult.Malformed(400, "Malformed header")
            }
            // Repeated headers: keep the first for Cookie/Host, otherwise join with a comma so a
            // duplicate cannot silently win over the one the route reads.
            headers[name] = headers[name]?.let { existing ->
                if (name == "cookie") "$existing; $value" else "$existing, $value"
            } ?: value
        }

        val questionIndex = target.indexOf('?')
        val path = if (questionIndex < 0) target else target.substring(0, questionIndex)
        val query = if (questionIndex < 0) emptyMap() else parseForm(target.substring(questionIndex + 1))
        return LanParseResult.Parsed(
            LanHttpRequest(
                method = method,
                path = path,
                query = query,
                headers = headers,
                body = body,
                remoteAddress = remoteAddress,
            ),
        )
    }

    fun parseForm(raw: String): Map<String, String> {
        if (raw.isEmpty()) return emptyMap()
        val result = mutableMapOf<String, String>()
        raw.split('&').forEach { pair ->
            if (pair.isEmpty()) return@forEach
            val index = pair.indexOf('=')
            val name = decode(if (index < 0) pair else pair.substring(0, index))
            val value = if (index < 0) "" else decode(pair.substring(index + 1))
            if (name.isNotEmpty()) result[name] = value
        }
        return result
    }

    /** Decoding failures return the raw text: a route never sees an exception from malformed input. */
    private fun decode(value: String): String = runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)

    fun encodeFormValue(value: String): String = URLEncoder.encode(value, "UTF-8")
}
