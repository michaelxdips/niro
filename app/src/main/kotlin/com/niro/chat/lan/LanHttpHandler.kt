package com.niro.chat.lan

import java.net.URI

/**
 * The entire LAN HTTP surface as a pure function: request in, response out.
 *
 * No socket, no Android type, no database. That is what lets `LanHttpHandlerTest` drive login,
 * session, transcript and refusal paths without binding a port, while the socket layer stays a thin
 * frame reader.
 *
 * Security posture, in one place:
 * - every route except `/login` requires a valid session token cookie;
 * - login is throttled per remote address and uses PBKDF2 with a constant-time compare;
 * - POST routes require a same-origin `Origin`/`Sec-Fetch-Site` when the browser sends one;
 * - responses carry `default-src 'none'` CSP, `nosniff`, `no-store`, and a `DENY` frame policy;
 * - nothing that is not a fixed literal is echoed unescaped.
 */
class LanHttpHandler(
    private val vault: LanPasswordVault,
    private val sessions: LanSessionStore,
    private val chat: LanChatPort,
    private val throttle: LanLoginThrottle = LanLoginThrottle(),
    private val clock: () -> Long = System::currentTimeMillis,
) {

    fun handle(request: LanHttpRequest): LanHttpResponse {
        val response = route(request)
        val missing = SECURITY_HEADERS.filterNot { (name, _) ->
            response.headers.any { it.first.equals(name, ignoreCase = true) }
        }
        return if (missing.isEmpty()) response else response.copy(headers = response.headers + missing)
    }

    private fun route(request: LanHttpRequest): LanHttpResponse {
        if (request.method !in setOf("GET", "POST")) return error(405, "Method not allowed")
        return when (request.path) {
            "/" -> if (isAuthenticated(request)) redirect("/chat") else redirect("/login")
            "/login" -> if (request.method == "GET") loginPage(request) else login(request)
            "/logout" -> if (request.method == "POST") logout(request) else error(405, "Method not allowed")
            "/chat" -> if (request.method == "GET") chatPage(request) else error(405, "Method not allowed")
            "/message" -> if (request.method == "POST") message(request) else error(405, "Method not allowed")
            "/new" -> if (request.method == "POST") newConversation(request) else error(405, "Method not allowed")
            "/favicon.ico" -> LanHttpResponse(204, contentType = "image/x-icon", body = "")
            else -> error(404, "Not found")
        }
    }

    // ------------------------------------------------------------------------------------- login

    private fun loginPage(request: LanHttpRequest): LanHttpResponse {
        if (isAuthenticated(request)) return redirect("/chat")
        val message = when (request.queryValue("e")) {
            "1" -> "Wrong password."
            "2" -> "Too many attempts. Wait a minute and try again."
            else -> null
        }
        return LanHttpResponse(200, contentType = "text/html; charset=utf-8", body = LanViews.login(message))
    }

    private fun login(request: LanHttpRequest): LanHttpResponse {
        if (!isFormRequest(request) || !isSameOrigin(request)) return error(400, "Request refused")
        if (request.body.toByteArray(Charsets.UTF_8).size > 4 * 1024) return error(413, "Request body too large")
        val key = request.remoteAddress
        if (throttle.isBlocked(key)) {
            return LanHttpResponse(
                status = 429,
                headers = listOf("Retry-After" to throttle.retryAfterSeconds(key).toString()),
                contentType = "text/html; charset=utf-8",
                body = LanViews.login("Too many attempts. Wait a minute and try again."),
            )
        }
        val record = vault.readHash()
        if (!LanPassword.isUsableRecord(record)) {
            // Deliberately not "no password configured": an unauthenticated client does not get to
            // learn whether this server is ready.
            return error(503, "Server is not ready")
        }
        val password = request.formValue("password")
        if (password.isNullOrEmpty()) return redirect("/login?e=1")
        val chars = password.toCharArray()
        val valid = try {
            LanPassword.verify(chars, record)
        } finally {
            chars.fill('\u0000')
        }
        if (!valid) {
            throttle.recordFailure(key)
            return redirect("/login?e=1")
        }
        throttle.recordSuccess(key)
        val token = sessions.issue()
        return LanHttpResponse(
            status = 303,
            headers = listOf(
                "Location" to "/chat",
                "Set-Cookie" to sessionCookie(token),
            ),
            contentType = "text/plain; charset=utf-8",
            body = "Signed in",
        )
    }

    private fun logout(request: LanHttpRequest): LanHttpResponse {
        if (!isSameOrigin(request)) return error(400, "Request refused")
        sessions.revoke(request.cookies()[COOKIE_NAME])
        return LanHttpResponse(
            status = 303,
            headers = listOf(
                "Location" to "/login",
                "Set-Cookie" to "$COOKIE_NAME=; Path=/; HttpOnly; Secure; SameSite=Strict; Max-Age=0",
            ),
            contentType = "text/plain; charset=utf-8",
            body = "Signed out",
        )
    }

    // ------------------------------------------------------------------------------- transcript

    private fun chatPage(request: LanHttpRequest): LanHttpResponse {
        if (!isAuthenticated(request)) return redirect("/login")
        val conversations = chat.conversations()
        val requested = request.queryValue("c")
        val activeId = requested ?: conversations.firstOrNull()?.id
        val transcript = activeId?.let { id -> runCatching { chat.transcript(id) }.getOrNull() }
        val notice = when {
            requested == null -> null
            transcript == null -> "That conversation is no longer available."
            else -> request.queryValue("sent")?.let { "Message accepted." }
        }
        return LanHttpResponse(
            status = 200,
            contentType = "text/html; charset=utf-8",
            body = LanViews.chat(conversations, transcript, notice),
        )
    }

    private fun message(request: LanHttpRequest): LanHttpResponse {
        if (!isAuthenticated(request)) return redirect("/login")
        if (!isFormRequest(request) || !isSameOrigin(request)) return error(400, "Request refused")
        val conversationId = request.formValue("c")
        val text = request.formValue("text")?.trim()
        if (conversationId.isNullOrBlank() || conversationId.length > 128) return error(400, "Missing conversation")
        if (text.isNullOrEmpty()) return error(400, "Message is empty")
        if (text.length > MAX_MESSAGE_CHARS) return error(413, "Message is too long")
        return when (val result = chat.send(conversationId, text)) {
            LanSendResult.Accepted -> redirect("/chat?c=" + LanHttpParser.encodeFormValue(conversationId) + "&sent=1")
            LanSendResult.Busy -> renderWithNotice(409, conversationId, "A run is already in progress. Stop it on the phone first.")
            LanSendResult.NoProvider -> renderWithNotice(409, conversationId, "No provider is configured on the phone.")
            LanSendResult.NotWired -> renderWithNotice(503, conversationId, "Open the chat screen on the phone once, then send again.")
            is LanSendResult.Refused -> renderWithNotice(409, conversationId, result.reason)
        }
    }

    private fun renderWithNotice(status: Int, conversationId: String, notice: String): LanHttpResponse {
        val conversations = chat.conversations()
        val transcript = runCatching { chat.transcript(conversationId) }.getOrNull()
        return LanHttpResponse(
            status = status,
            contentType = "text/html; charset=utf-8",
            body = LanViews.chat(conversations, transcript, notice),
        )
    }

    private fun newConversation(request: LanHttpRequest): LanHttpResponse {
        if (!isAuthenticated(request)) return redirect("/login")
        if (!isSameOrigin(request)) return error(400, "Request refused")
        val created = chat.createConversation() ?: return error(503, "The app cannot create a conversation right now")
        return redirect("/chat?c=" + LanHttpParser.encodeFormValue(created.id))
    }

    // ---------------------------------------------------------------------------------- helpers

    private fun isAuthenticated(request: LanHttpRequest): Boolean {
        val token = request.cookies()[COOKIE_NAME] ?: return false
        return sessions.isValid(token)
    }

    private fun isFormRequest(request: LanHttpRequest): Boolean =
        request.header("content-type")?.startsWith("application/x-www-form-urlencoded") == true

    /**
     * A POST from a browser carries `Origin` and `Sec-Fetch-Site`. Either one disagrees with the
     * request's own Host means this is not the page we served, so the write is refused. A client that
     * sends neither (curl) is allowed through because the session cookie still has to be valid.
     */
    private fun isSameOrigin(request: LanHttpRequest): Boolean {
        val fetchSite = request.header("sec-fetch-site")
        if (fetchSite != null && fetchSite !in setOf("same-origin", "none")) return false
        val origin = request.header("origin") ?: return true
        val hostHeader = request.header("host") ?: return false
        val uri = runCatching { URI(origin) }.getOrNull() ?: return false
        if (uri.scheme !in setOf("http", "https")) return false
        val originHost = uri.host ?: return false
        val originPort = if (uri.port > 0) uri.port else if (uri.scheme == "https") 443 else 80
        val (hostName, hostPort) = splitHost(hostHeader) ?: return false
        return hostName.equals(originHost, ignoreCase = true) && hostPort == originPort
    }

    /** `[::1]:8443` and `192.168.1.4:8443` both resolve; a bare host defaults to https. */
    private fun splitHost(hostHeader: String): Pair<String, Int>? {
        val trimmed = hostHeader.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith('[')) {
            val end = trimmed.indexOf(']')
            if (end <= 0) return null
            val name = trimmed.substring(0, end + 1)
            val port = trimmed.substring(end + 1).removePrefix(":").toIntOrNull() ?: 443
            return name to port
        }
        val colon = trimmed.lastIndexOf(':')
        return if (colon > 0 && trimmed.indexOf(':') == colon) {
            val port = trimmed.substring(colon + 1).toIntOrNull() ?: return null
            trimmed.substring(0, colon) to port
        } else {
            trimmed to 443
        }
    }

    private fun sessionCookie(token: String): String =
        "$COOKIE_NAME=$token; Path=/; HttpOnly; Secure; SameSite=Strict; " +
            "Max-Age=${LanSessionStore.DEFAULT_TTL_MS / 1_000}"

    private fun redirect(location: String): LanHttpResponse = LanHttpResponse(
        status = 303,
        headers = listOf("Location" to location),
        contentType = "text/plain; charset=utf-8",
        body = "",
    )

    private fun error(status: Int, message: String): LanHttpResponse = LanHttpResponse(
        status = status,
        contentType = "text/plain; charset=utf-8",
        body = message,
    )

    companion object {
        const val COOKIE_NAME = "niro_lan_session"
        const val MAX_MESSAGE_CHARS = 8_000

        /**
         * Applied to every response by the socket layer, so a new route cannot forget them. `style-src
         * 'unsafe-inline'` is required for the one inline stylesheet; `script-src` is absent because
         * `default-src 'none'` already forbids scripts.
         */
        val SECURITY_HEADERS: List<Pair<String, String>> = listOf(
            "Content-Security-Policy" to
                "default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; base-uri 'none'; frame-ancestors 'none'",
            "X-Content-Type-Options" to "nosniff",
            "X-Frame-Options" to "DENY",
            "Referrer-Policy" to "no-referrer",
            "Cache-Control" to "no-store",
            "Pragma" to "no-cache",
        )
    }
}
