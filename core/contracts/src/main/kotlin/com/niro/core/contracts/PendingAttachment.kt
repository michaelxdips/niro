package com.niro.core.contracts

/**
 * An attachment before admission.
 *
 * The caller cannot know the user message id yet - the engine mints it when the turn is accepted -
 * so attachments travel as pending and are bound to that id inside the admission step. Passing a
 * [GenerationAttachment] with a guessed message id would either attach the payload to the wrong turn
 * or force every caller to create a message id it does not own.
 */
data class PendingAttachment(
    /** Opaque handle from the attachment store; never a path. */
    val token: String,
    val mimeType: String,
    /** Wire-ready bytes, already validated and encoded by the caller. */
    val base64: String,
    /** For the UI and for the model's own reference; not sent on the wire. */
    val displayName: String? = null,
)
