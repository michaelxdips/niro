package com.niro.chat.lan

/**
 * What the LAN surface needs from the chat layer.
 *
 * This is a port, not a repository: the HTTP handler has no database, no provider and no engine, so
 * the routes can be exercised with a fake and the real adapter is the one place where a browser
 * request meets stored conversations.
 */
interface LanChatPort {
    fun conversations(limit: Int = 50): List<LanConversation>
    fun transcript(conversationId: String, limit: Int = 100): LanTranscript?
    fun send(conversationId: String, text: String): LanSendResult
    fun createConversation(): LanConversation?
}

data class LanConversation(val id: String, val title: String, val updatedAtEpochMs: Long)

data class LanMessage(val role: String, val text: String, val atEpochMs: Long)

data class LanTranscript(val conversation: LanConversation, val messages: List<LanMessage>)

/**
 * Why a send did not happen is reported, not guessed at. [NOT_WIRED] is a real state: the LAN
 * surface can read the transcript while no in-app chat screen has registered a send path yet.
 */
sealed interface LanSendResult {
    data object Accepted : LanSendResult
    data object Busy : LanSendResult
    data object NoProvider : LanSendResult
    data object NotWired : LanSendResult
    data class Refused(val reason: String) : LanSendResult
}

/**
 * The one live send path into the running app.
 *
 * A browser post must go through the same engine as a tap on Send, or it would be a second, weaker
 * write path with its own rules. [handler] is installed by the chat screen when it exists; with no
 * handler the surface reports [LanSendResult.NotWired] instead of pretending the message was sent.
 */
class LanSendBridge {

    @Volatile
    private var handler: ((conversationId: String, text: String) -> Boolean)? = null

    fun install(handler: ((String, String) -> Boolean)?) {
        this.handler = handler
    }

    fun isWired(): Boolean = handler != null

    fun send(conversationId: String, text: String): LanSendResult {
        val current = handler ?: return LanSendResult.NotWired
        return if (runCatching { current(conversationId, text) }.getOrDefault(false)) {
            LanSendResult.Accepted
        } else {
            LanSendResult.Refused("the app refused this message; check the provider and the active run")
        }
    }
}
