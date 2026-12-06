package com.niro.core.tools

/**
 * UTF-8 byte clamping shared by the executor and by tools that page their own output.
 *
 * Cutting on a byte offset would split a multi-byte sequence and reach the model as U+FFFD, which
 * reads as corrupted data. The cut therefore backs up to a code-point boundary.
 */
fun clampUtf8(text: String, maxBytes: Int): String {
    val bytes = text.toByteArray(Charsets.UTF_8)
    if (bytes.size <= maxBytes) return text
    var cut = maxBytes
    while (cut > 0 && (bytes[cut].toInt() and 0xC0) == 0x80) cut--
    return String(bytes, 0, cut, Charsets.UTF_8) + "\n…[truncated ${bytes.size - cut} bytes]"
}
