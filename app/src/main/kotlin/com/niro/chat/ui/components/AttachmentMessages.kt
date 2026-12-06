package com.niro.chat.ui.components

import android.content.Context
import com.niro.chat.R
import com.niro.chat.voice.MICROPHONE_DENIED_MESSAGE

/**
 * One place that turns a storage rejection into a sentence a person can act on.
 *
 * The store and the stager speak in precise, technical terms ("unsupported attachment type:
 * application/x-foo") because a log needs the detail. The composer shows the same event to the user,
 * where that phrasing reads like a stack trace. Unknown reasons are passed through unchanged rather
 * than flattened into "something went wrong", because a reason the user can read is better than none.
 */
object AttachmentMessages {

    const val FALLBACK: String = "This attachment could not be added."

    fun humanize(reason: String?): String {
        val text = reason.orEmpty().trim()
        if (text.isEmpty()) return FALLBACK
        return when {
            text.startsWith("unsupported attachment type") -> "This file type cannot be attached."
            text.contains("larger than") -> "This file is too large to attach."
            text.endsWith("is empty") || text == "attachment is empty" -> "This file is empty."
            text.contains("could not be opened") -> "This file could not be opened."
            text.contains("could not be downscaled") -> "This image could not be prepared."
            text.contains("could not be stored") || text.contains("could not store") ->
                "This file could not be saved on the device."
            text.contains("no stored copy") -> "This attachment is missing from the device."
            else -> text
        }
    }
}

internal fun localizedComposerError(context: Context, message: String): String {
    val resource = when (message) {
        AttachmentMessages.FALLBACK -> R.string.niro_composer_error_attachment
        "This file type cannot be attached." -> R.string.niro_composer_error_file_type
        "This file is too large to attach." -> R.string.niro_composer_error_file_large
        "This file is empty." -> R.string.niro_composer_error_file_empty
        "This file could not be opened." -> R.string.niro_composer_error_file_open
        "This image could not be prepared." -> R.string.niro_composer_error_image_prepare
        "This file could not be saved on the device." -> R.string.niro_composer_error_file_save
        "This attachment is missing from the device." -> R.string.niro_composer_error_attachment_missing
        "Camera permission is required to take a photo" -> R.string.niro_composer_error_camera
        MICROPHONE_DENIED_MESSAGE -> R.string.niro_composer_error_microphone
        else -> null
    }
    return if (resource != null) context.getString(resource) else message
}
