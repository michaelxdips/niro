package com.niro.tool.builtin

/** Output ceilings, matching the defaults a mature harness ships: clients rarely raise them. */
data class OutputLimits(
    val maxBytes: Int = 50_000,
    val maxLines: Int = 2_000,
    val maxLineLength: Int = 2_000,
)

/** One file as `file_list` reports it. */
data class FileEntry(val path: String, val bytes: Long, val isDirectory: Boolean)
