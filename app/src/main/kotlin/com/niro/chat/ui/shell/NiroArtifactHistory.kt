package com.niro.chat.ui.shell

import com.niro.chat.data.ChatRepository
import com.niro.chat.data.artifact.Artifact
import com.niro.chat.data.artifact.ArtifactCall
import com.niro.chat.data.artifact.ArtifactSandbox
import com.niro.chat.data.artifact.projectArtifacts
import com.niro.data.database.ToolCallEntity

suspend fun latestArtifactInHistory(
    repository: ChatRepository,
    sandbox: ArtifactSandbox,
    conversationId: String,
    callsByMessage: Map<String, List<ToolCallEntity>>,
): Artifact? {
    return latestArtifactAcrossPages(
        loadNewest = { repository.newestMessagePage(conversationId) },
        loadBefore = { message -> repository.messagesPage(conversationId, message.seq) },
        artifactOf = { message ->
            if (message.role != "ASSISTANT") {
                null
            } else {
                val calls = callsByMessage[message.id].orEmpty().map { call ->
                    ArtifactCall(call.toolName, call.output, call.arguments, call.isError)
                }
                projectArtifacts(calls, sandbox, message.content).lastOrNull()?.copy(sourceMessageId = message.id)
            }
        },
    )
}

internal suspend fun <T> latestArtifactAcrossPages(
    loadNewest: suspend () -> List<T>,
    loadBefore: suspend (T) -> List<T>,
    artifactOf: (T) -> Artifact?,
): Artifact? {
    var page = loadNewest()
    while (page.isNotEmpty()) {
        for (message in page.asReversed()) {
            val artifact = artifactOf(message)
            if (artifact != null) return artifact
        }
        page = loadBefore(page.first())
    }
    return null
}
