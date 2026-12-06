package com.niro.tool.builtin

import java.io.File

/** Verdict for a script before any engine sees it. */
sealed interface ScriptVerdict {
    data class Allowed(val script: String) : ScriptVerdict

    data class Refused(val reason: String) : ScriptVerdict
}

/**
 * Wall clock and heap ceiling for one `execute_code` call.
 *
 * The output cap is not repeated here: it is [OutputLimits.maxBytes], the same ceiling every other
 * tool already respects.
 */
data class ScriptLimits(
    val timeoutMs: Long = 5_000,
    val heapLimitBytes: Long = 64L * 1024 * 1024,
) {

    /** A model-supplied deadline never shortens the wall below noise or stretches it past 30 s. */
    fun clampTimeout(requestedMs: Long): Long = requestedMs.coerceIn(MIN_TIMEOUT_MS, MAX_TIMEOUT_MS)

    /** A host that asks for less than 8 MB gets a runtime that cannot start; it gets the floor. */
    fun clampHeap(): Long = heapLimitBytes.coerceIn(MIN_HEAP_BYTES, MAX_HEAP_BYTES)

    companion object {
        const val MIN_TIMEOUT_MS: Long = 100
        const val MAX_TIMEOUT_MS: Long = 30_000
        const val MIN_HEAP_BYTES: Long = 8L * 1024 * 1024
        const val MAX_HEAP_BYTES: Long = 256L * 1024 * 1024
    }
}

/**
 * The walls that do not depend on which engine is installed.
 *
 * An engine that exposes no filesystem and no sockets is the real boundary; this is the second
 * one, applied before execution so an escape attempt is a refusal with a readable reason rather
 * than a script that fails halfway through or, worse, succeeds. Four questions, in order:
 *
 * 1. Is the source present and small enough to be a snippet rather than a payload?
 * 2. Does it name an absolute path? Any string literal rooted at `/` or `C:\` is refused, so the
 *    engine cannot be asked to read outside the sandbox even if it one day gains a file API.
 * 3. Does it traverse with `..`? Only `../`, `..\`, `/..` and `\..` are refused, so JavaScript
 *    spread (`...args`) keeps working.
 * 4. Does it name a network host or a host bridge? URL schemes and the browser network APIs are
 *    refused, as are the JVM/Android interop names a careless engine might expose.
 *
 * Refusal is by name, not by rewrite: what was refused is not sanitised into something that runs.
 */
class ScriptPolicy(private val sandbox: Sandbox) {

    /**
     * The only directory an engine should treat as its working root. It sits inside `tool-sandbox`,
     * which is itself app-private, so a relative write that escapes the script area still lands in
     * the sandbox rather than on the device.
     */
    val workingDirectory: File = File(sandbox.root, "scripts").apply { mkdirs() }

    fun screen(source: String): ScriptVerdict {
        if (source.isBlank()) return ScriptVerdict.Refused("script is blank")
        if (CONTROL_CHARS.containsMatchIn(source)) {
            return ScriptVerdict.Refused("script contains a control character")
        }
        val bytes = source.toByteArray(Charsets.UTF_8).size
        if (bytes > MAX_SCRIPT_BYTES) {
            return ScriptVerdict.Refused("script is larger than $MAX_SCRIPT_BYTES bytes")
        }
        ABSOLUTE_PATH.find(source)?.let { match ->
            return ScriptVerdict.Refused(
                "absolute paths are not allowed in a script: ${match.value.trim('\'', '"')}",
            )
        }
        TRAVERSAL.find(source)?.let {
            return ScriptVerdict.Refused("path traversal is not allowed in a script: ${it.value}")
        }
        URL_SCHEME.find(source)?.let {
            return ScriptVerdict.Refused("network access is not allowed in a script: ${it.value}")
        }
        NETWORK_API.find(source)?.let {
            return ScriptVerdict.Refused("network access is not allowed in a script: ${it.value.trim()}")
        }
        HOST_INTEROP.find(source)?.let {
            return ScriptVerdict.Refused("host interop is not allowed in a script: ${it.value.trim()}")
        }
        return ScriptVerdict.Allowed(source)
    }

    private companion object {
        const val MAX_SCRIPT_BYTES: Int = 64 * 1024

        /** Same class of characters [Sandbox] refuses in a path: they forge line-delimited output. */
        val CONTROL_CHARS = Regex("[\\x00-\\x08\\x0b\\x0c\\x0e-\\x1f\\x7f\\u0085\\u2028\\u2029]")

        /** A quoted literal that starts at a filesystem root, POSIX or Windows. */
        val ABSOLUTE_PATH = Regex("""['"](?:/[^'"\n]*|[A-Za-z]:[\\/][^'"\n]*)['"]""")

        /**
         * `..` as a path segment. The look-around keeps `...spread` and ranges like `1..5` legal
         * while still refusing the sequence that walks out of a directory.
         */
        val TRAVERSAL = Regex("""\.\.[\\/]|[\\/]\.\.(?![.])""")

        /** Any URL scheme an engine could hand to a fetcher, including `file:` and `data:`. */
        val URL_SCHEME = Regex("""(?i)\b(?:https?|wss?|ftp|file|content|jar|data):""")

        /** Browser network APIs. Absent from a sandboxed runtime, refused anyway. */
        val NETWORK_API = Regex("""\b(?:fetch|XMLHttpRequest|WebSocket|EventSource|sendBeacon)\s*\(""")

        /** The bridge names that would turn a JavaScript engine into a full runtime. */
        val HOST_INTEROP = Regex(
            """\b(?:require|import)\s*\(|\b(?:java|javax|android|dalvik|Packages)\s*\.""" +
                """|\bgetRuntime\b|\bProcessBuilder\b|\bClass\s*\.\s*forName\b""",
        )
    }
}
