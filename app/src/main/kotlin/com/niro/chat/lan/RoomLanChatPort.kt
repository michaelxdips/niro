package com.niro.chat.lan

import com.niro.chat.data.ChatRepository
import java.util.UUID
import kotlinx.coroutines.runBlocking

/**
 * The real [LanChatPort]: reads through [ChatRepository], sends through [LanSendBridge].
 *
 * Calls block because the HTTP worker thread is not the main thread and Room already refuses a main
 * thread query. Reading is a straight projection of stored rows; sending is delegated so a browser
 * post goes through the same engine and policy as a tap on Send.
 */
class RoomLanChatPort(
    private val chat: ChatRepository,
    private val bridge: LanSendBridge,
    private val clock: () -> Long = System::currentTimeMillis,
) : LanChatPort {

    override fun conversations(limit: Int): List<LanConversation> = runBlocking {
        chat.conversationsOnce().take(limit).map(::toConversation)
    }

    override fun transcript(conversationId: String, limit: Int): LanTranscript? = runBlocking {
        val conversation = chat.conversation(conversationId) ?: return@runBlocking null
        val messages = chat.messagesOnce(conversationId)
            .takeLast(limit)
            .map { message ->
                LanMessage(
                    role = message.role,
                    text = message.content,
                    atEpochMs = message.createdAtEpochMs,
                )
            }
        LanTranscript(toConversation(conversation), messages)
    }

    override fun send(conversationId: String, text: String): LanSendResult =
        bridge.send(conversationId, text)

    override fun createConversation(): LanConversation? = runBlocking {
        val now = clock()
        val id = UUID.randomUUID().toString()
        runCatching { chat.createConversation(id, title = null, nowEpochMs = now) }
            .getOrNull()
            ?.let(::toConversation)
    }

    private fun toConversation(entity: com.niro.data.database.ConversationEntity): LanConversation =
        LanConversation(
            id = entity.id,
            title = entity.title?.trim()?.takeIf { it.isNotEmpty() } ?: UNTITLED,
            updatedAtEpochMs = entity.updatedAtEpochMs,
        )

    companion object {
        const val UNTITLED = "Untitled chat"
    }
}
