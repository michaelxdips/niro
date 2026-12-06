package com.niro.chat.ui.components

import java.net.URI

/** Only web links get Android URI actions. Unsafe schemes and embedded credentials stay plain text. */
internal fun isSafeWebLink(value: String): Boolean {
    if (value.any { it.isWhitespace() || it.isISOControl() }) return false
    val uri = runCatching { URI(value) }.getOrNull() ?: return false
    return (uri.scheme.equals("https", true) || uri.scheme.equals("http", true)) &&
        !uri.host.isNullOrBlank() && uri.rawUserInfo == null
}
