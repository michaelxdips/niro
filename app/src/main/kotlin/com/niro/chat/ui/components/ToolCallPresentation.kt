package com.niro.chat.ui.components

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Presentation half of a persisted tool call.
 *
 * This file is pure Kotlin on purpose: no Room entity, no Compose runtime, so the transcript can be
 * rendered and the projection unit-tested on the JVM. The caller maps `ToolCallEntity` (or a live
 * overlay) onto [ToolCallInput]; nothing here invents data the store does not have.
 */
data class ToolCallInput(
    val toolName: String,
    val argumentsJson: String,
    val output: String,
    val isError: Boolean,
    val startedAtEpochMs: Long,
    val endedAtEpochMs: Long,
)

/** The three states a transcript card can show. `REQUESTED` is not a card: it has no call yet. */
enum class ToolCallStatus { RUNNING, DONE, FAILED }

/**
 * Everything the card renders, pre-formatted. `argumentsJson`/`output` are the *full* payloads (the
 * expanded body scrolls them); [argumentSummary] is the one-line collapsed form.
 */
data class ToolCallDisplayModel(
    val toolName: String,
    val argumentSummary: String,
    val status: ToolCallStatus,
    /**
     * The state the card is painted from. [status] is the coarse three-value view; this one tells a
     * live call apart from a closed row and a policy denial apart from a failure.
     */
    val state: ToolCardState,
    /** Null while the call is still running (or the timestamps are unusable). */
    val durationLabel: String?,
    val argumentsJson: String,
    val output: String,
)

private const val SUMMARY_MAX_CHARS = 80
private const val NO_ARGUMENTS = "No arguments"
private val whitespaceRun = Regex("\\s+")

/**
 * Projects one stored call into its display model.
 *
 * `endedAtEpochMs <= 0` is the persisted "no end recorded" marker, so that call is still running. A
 * duration is only shown for a closed call with a usable start stamp; an unknown duration is omitted
 * rather than guessed.
 */
fun ToolCallInput.toDisplayModel(): ToolCallDisplayModel {
    val running = endedAtEpochMs <= 0L
    val status = when {
        running -> ToolCallStatus.RUNNING
        isError -> ToolCallStatus.FAILED
        else -> ToolCallStatus.DONE
    }
    val duration = if (!running && startedAtEpochMs > 0L && endedAtEpochMs >= startedAtEpochMs) {
        formatToolCallDuration(endedAtEpochMs - startedAtEpochMs)
    } else {
        null
    }
    return ToolCallDisplayModel(
        toolName = toolName,
        argumentSummary = summarizeToolArguments(argumentsJson),
        status = status,
        state = toCardState(),
        durationLabel = duration,
        argumentsJson = argumentsJson,
        output = output,
    )
}

/**
 * One-line argument summary, at most [SUMMARY_MAX_CHARS] characters.
 *
 * A JSON object becomes `key=value, key=value` (string quotes dropped, nested values compacted).
 * Anything that does not parse, plain text, a truncated stream, an empty string, falls back to the
 * whitespace-collapsed raw text, because showing what was actually sent beats showing "(invalid)".
 */
fun summarizeToolArguments(argumentsJson: String): String {
    val raw = argumentsJson.trim()
    if (raw.isEmpty()) return NO_ARGUMENTS
    val parsed = runCatching { Json.parseToJsonElement(raw) }.getOrNull()
    val candidate = when (parsed) {
        is JsonObject -> parsed.entries.joinToString(", ") { (key, value) -> "$key=${value.render()}" }
        null -> raw
        else -> parsed.toString()
    }.ifEmpty { NO_ARGUMENTS }
    val line = candidate.replace(whitespaceRun, " ").trim().ifEmpty { NO_ARGUMENTS }
    return if (line.length <= SUMMARY_MAX_CHARS) line else line.take(SUMMARY_MAX_CHARS - 1).trimEnd() + "…"
}

private fun JsonElement.render(): String = if (this is JsonPrimitive && isString) content else toString()

/**
 * "0.4 s" / "12 s" / "1 m 05 s". Truncates rather than rounds so a call never appears longer than it
 * was and the sub-second band stays sub-second. Hours are deliberately not a separate unit yet:
 * a tool call that runs for an hour reads as "60 m 00 s".
 */
fun formatToolCallDuration(millis: Long): String {
    val safe = millis.coerceAtLeast(0L)
    if (safe < 1_000L) {
        val tenths = (safe / 100).toInt()
        return "${tenths / 10}.${tenths % 10} s"
    }
    val seconds = safe / 1_000L
    if (seconds < 60L) return "$seconds s"
    val minutes = seconds / 60L
    val remainder = seconds % 60L
    return "$minutes m ${remainder.toString().padStart(2, '0')} s"
}
