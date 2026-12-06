package com.niro.chat.ui.components

/**
 * "512 B" / "1.4 KB" / "3.2 MB": file sizes in the explorer and the project reference list. One
 * decimal at most, because a precise byte count is noise in a list.
 */
fun formatFileSize(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = listOf("KB", "MB", "GB", "TB")
    var value = bytes / 1024.0
    var unit = 0
    while (value >= 1024 && unit < units.lastIndex) {
        value /= 1024
        unit++
    }
    val rounded = Math.round(value * 10) / 10.0
    val text = if (rounded % 1.0 == 0.0) rounded.toInt().toString() else rounded.toString()
    return "$text ${units[unit]}"
}
