package com.niro.chat.ui.chat

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.niro.chat.R
import java.util.Locale

@StringRes
internal fun knownChatErrorResource(message: String): Int? =
    chatErrorResource(message.lowercase(Locale.ROOT))

@Composable
internal fun localizedChatError(message: String?): String? {
    if (message == null) return null
    val resource = knownChatErrorResource(message)
    if (resource != null) return stringResource(resource)
    val provider = unavailableProviderId(message)
    return if (provider != null) {
        stringResource(R.string.niro_error_provider_unavailable, provider)
    } else {
        message
    }
}
