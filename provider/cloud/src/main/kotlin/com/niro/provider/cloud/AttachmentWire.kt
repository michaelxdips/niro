package com.niro.provider.cloud

import com.niro.core.contracts.GenerationAttachment
import com.niro.core.contracts.GenerationRequest
import com.niro.core.model.MessageId

/**
 * Attachment rules shared by every protocol adapter.
 *
 * Only images travel inside a request body: documents are staged into the tool sandbox and named in
 * the prompt so a read tool can open them. An attachment that names no message in the request, or a
 * non-image that reached an adapter, is a caller bug, refusing it here is the difference between a
 * visible error and a silently dropped file.
 */
internal fun GenerationRequest.requireWirableAttachments() {
    attachments.forEach { attachment ->
        require(attachment.mimeType.lowercase().startsWith("image/")) {
            "attachment ${attachment.token} is ${attachment.mimeType}; only images travel on the wire, " +
                "documents must be staged for a read tool"
        }
        require(attachment.base64.isNotBlank()) { "attachment ${attachment.token} carries no bytes" }
        require(messages.any { it.id == attachment.messageId }) {
            "attachment ${attachment.token} names message ${attachment.messageId.value}, which is not in the request"
        }
    }
}

internal fun GenerationRequest.attachmentsFor(messageId: MessageId): List<GenerationAttachment> =
    if (attachments.isEmpty()) emptyList() else attachments.filter { it.messageId == messageId }

/** `data:<mime>;base64,<bytes>`, the inline form every image-bearing protocol accepts. */
internal fun GenerationAttachment.dataUrl(): String = "data:$mimeType;base64,$base64"
