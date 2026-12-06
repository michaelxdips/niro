package com.niro.chat.lan

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The LAN pages, rendered as one self-contained HTML document.
 *
 * Deliberately no script and no external asset: the Content-Security-Policy for every response is
 * `default-src 'none'`, so a page cannot phone home, load a font or execute anything the templates
 * did not write. Every value that comes from a conversation is escaped by [escape].
 */
object LanViews {

    private val timeFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.US)

    /** Locales whose script is right to left. Used only to set the document direction. */
    private val rtlLanguages = setOf("ar", "fa", "he", "iw", "ur", "yi")

    fun escape(value: String): String {
        val out = StringBuilder(value.length + 16)
        value.forEach { char ->
            when (char) {
                '&' -> out.append("&amp;")
                '<' -> out.append("&lt;")
                '>' -> out.append("&gt;")
                '"' -> out.append("&quot;")
                '\'' -> out.append("&#39;")
                else -> out.append(char)
            }
        }
        return out.toString()
    }

    fun login(error: String?): String {
        val body = buildString {
            append("<main class=\"narrow\"><h1>Unlock Niro</h1>")
            append("<p class=\"muted\">This server is on your local network and asks for the password you set on the phone.</p>")
            if (error != null) append("<p class=\"error\">").append(escape(error)).append("</p>")
            append("<form method=\"post\" action=\"/login\">")
            append("<label for=\"password\">Password</label>")
            append("<input id=\"password\" name=\"password\" type=\"password\" autocomplete=\"current-password\" required autofocus>")
            append("<button type=\"submit\">Unlock</button>")
            append("</form></main>")
        }
        return page(title = "Unlock Niro", body = body)
    }

    fun chat(
        conversations: List<LanConversation>,
        active: LanTranscript?,
        notice: String?,
        zone: ZoneId = ZoneId.systemDefault(),
    ): String {
        val body = buildString {
            append("<header><span class=\"brand\">Niro</span>")
            append("<form method=\"post\" action=\"/logout\"><button class=\"link\" type=\"submit\">Lock</button></form></header>")
            append("<main class=\"split\">")
            append("<nav><form method=\"post\" action=\"/new\"><button type=\"submit\">New chat</button></form>")
            if (conversations.isEmpty()) {
                append("<p class=\"muted\">No conversations yet.</p>")
            } else {
                append("<ul class=\"conversations\">")
                conversations.forEach { conversation ->
                    val selected = if (active?.conversation?.id == conversation.id) " class=\"selected\"" else ""
                    append("<li").append(selected).append("><a href=\"/chat?c=")
                    append(escape(conversation.id)).append("\">")
                    append(escape(conversation.title)).append("</a><small>")
                    append(escape(formatTime(conversation.updatedAtEpochMs, zone))).append("</small></li>")
                }
                append("</ul>")
            }
            append("</nav>")
            append("<section class=\"transcript\">")
            if (notice != null) append("<p class=\"error\">").append(escape(notice)).append("</p>")
            if (active == null) {
                append("<p class=\"muted\">Pick a conversation or start a new one.</p>")
            } else {
                append("<h1>").append(escape(active.conversation.title)).append("</h1>")
                if (active.messages.isEmpty()) {
                    append("<p class=\"muted\">Nothing here yet.</p>")
                }
                active.messages.forEach { message ->
                    append("<article class=\"msg ").append(escape(message.role.lowercase())).append("\">")
                    append("<div class=\"meta\">").append(escape(message.role))
                    append(" <time>").append(escape(formatTime(message.atEpochMs, zone))).append("</time></div>")
                    append("<pre>").append(escape(message.text)).append("</pre>")
                    append("</article>")
                }
                append("<form class=\"composer\" method=\"post\" action=\"/message\">")
                append("<input type=\"hidden\" name=\"c\" value=\"").append(escape(active.conversation.id)).append("\">")
                append("<label for=\"text\">Message</label>")
                append("<textarea id=\"text\" name=\"text\" rows=\"3\" maxlength=\"8000\" required></textarea>")
                append("<button type=\"submit\">Send</button>")
                append("</form>")
            }
            append("</section></main>")
            append("<footer class=\"muted\">Served over TLS on your local network. Closing the notification on the phone stops it.</footer>")
        }
        return page(title = active?.conversation?.title ?: "Niro", body = body)
    }

    private fun formatTime(epochMs: Long, zone: ZoneId): String =
        timeFormat.format(Instant.ofEpochMilli(epochMs).atZone(zone))

    private fun page(title: String, body: String): String {
        val language = Locale.getDefault().language.ifBlank { "en" }
        val lang = escape(language)
        // The document direction follows the locale, not the content: a right-to-left browser session
        // gets mirrored layout from the same markup, because every rule uses logical padding.
        val direction = if (language.lowercase(Locale.US) in rtlLanguages) "rtl" else "ltr"
        return buildString {
            append("<!doctype html><html lang=\"").append(lang).append("\" dir=\"").append(direction).append("\"><head>")
            append("<meta charset=\"utf-8\">")
            append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
            append("<meta name=\"referrer\" content=\"no-referrer\">")
            append("<title>").append(escape(title)).append("</title>")
            append("<style>").append(css).append("</style>")
            append("</head><body>")
            append(body)
            append("</body></html>")
        }
    }

    /**
     * One stylesheet, system fonts, no images. Colours are neutral so the page reads on a desktop or
     * a phone browser without shipping a brand asset.
     */
    private val css = """
        :root { color-scheme: light dark; --fg: #121c16; --bg: #f6faf4; --surface: #edf3ea; --muted: #415449; --line: #5c7567; --accent: #1f5d45; --on-accent: #ffffff; --selected-bg: #1f5d45; --selected-fg: #ffffff; --hover-bg: rgba(31, 93, 69, 0.12); --error: #a12b21; }
        @media (prefers-color-scheme: dark) { :root { --fg: #f3f6f2; --bg: #101510; --surface: #18211b; --muted: #b7c4bc; --line: #6a8777; --accent: #7fd3ae; --on-accent: #0f1a15; --selected-bg: #7fd3ae; --selected-fg: #0f1a15; --hover-bg: rgba(127, 211, 174, 0.16); --error: #ff8a80; } }
        body { margin: 0; font-family: system-ui, -apple-system, "Segoe UI", Roboto, sans-serif; background: var(--bg); color: var(--fg); line-height: 1.5; }
        header { display: flex; align-items: center; justify-content: space-between; padding: 12px 20px; border-bottom: 1px solid var(--line); }
        .brand { font-weight: 600; }
        main.split { display: grid; grid-template-columns: minmax(200px, 260px) 1fr; gap: 24px; padding: 20px; }
        main.narrow { max-width: 380px; margin: 12vh auto; padding: 20px; }
        nav ul { list-style: none; margin: 12px 0; padding: 0; display: grid; gap: 6px; }
        nav li { padding: 6px 10px; border-radius: 10px; border: 1px solid transparent; transition: background-color 0.15s ease; }
        nav li:not(.selected):hover { background: var(--hover-bg); border-color: var(--line); }
        nav li.selected { background: var(--selected-bg); color: var(--selected-fg); }
        nav li.selected small { color: var(--selected-fg); opacity: 0.9; }
        nav a { color: inherit; text-decoration: none; display: flex; align-items: center; min-height: 44px; font-weight: 500; }
        small { color: var(--muted); }
        .msg { border: 1px solid var(--line); background: var(--surface); border-radius: 12px; padding: 12px 14px; margin: 0 0 12px; }
        .msg .meta { font-size: 12px; font-weight: 600; color: var(--muted); }
        pre { white-space: pre-wrap; overflow-wrap: anywhere; font-family: inherit; margin: 6px 0 0; }
        form.composer, main.narrow form { display: grid; gap: 10px; margin-top: 16px; }
        input, textarea, button { font: inherit; padding: 10px 12px; border-radius: 10px; border: 1px solid var(--line); background: transparent; color: inherit; min-height: 44px; box-sizing: border-box; }
        button { background: var(--accent); color: var(--on-accent); border: 1px solid var(--accent); font-weight: 600; cursor: pointer; }
        button:hover { filter: brightness(0.92); }
        button:active { transform: scale(0.98); }
        button.link { background: transparent; color: var(--accent); border-color: var(--line); padding: 8px 14px; min-height: 44px; }
        button.link:hover { background: var(--hover-bg); filter: none; }
        a:focus-visible, button:focus-visible, input:focus-visible, textarea:focus-visible { outline: 2px solid var(--accent); outline-offset: 2px; }
        .muted { color: var(--muted); font-size: 14px; }
        .error { color: var(--error); border: 1px solid var(--error); border-radius: 10px; padding: 10px 12px; }
        footer { padding: 12px 20px 28px; font-size: 12px; }
        @media (max-width: 720px) { main.split { grid-template-columns: 1fr; } }
    """.trimIndent()
}
