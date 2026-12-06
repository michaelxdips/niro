package com.niro.chat.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.niro.chat.R
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/**
 * Display formatting helpers. Pure Kotlin so they are JVM-unit-testable: see FormatTest.
 */
private const val MINUTE_MS = 60_000L
private const val HOUR_MS = 60 * MINUTE_MS
private const val DAY_MS = 24 * HOUR_MS
private const val WEEK_MS = 7 * DAY_MS

/** "now" / "5m ago" / "3h ago" / "2d ago" / "12 Mar" for older items. */
fun formatRelativeTime(epochMs: Long, nowEpochMs: Long): String {
    val delta = nowEpochMs - epochMs
    return when {
        delta < MINUTE_MS -> "now"
        delta < HOUR_MS -> "${delta / MINUTE_MS}m ago"
        delta < DAY_MS -> "${delta / HOUR_MS}h ago"
        delta < WEEK_MS -> "${delta / DAY_MS}d ago"
        else -> SimpleDateFormat("d MMM", Locale.getDefault()).format(Date(epochMs))
    }
}

/** "14:05", used on message headers where a relative time would be ambiguous. */
fun formatClockTime(epochMs: Long): String = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(epochMs))

/** The Compose display equivalent of [formatRelativeTime], using the current app locale. */
@Composable
fun localizedRelativeTime(epochMs: Long, nowEpochMs: Long = System.currentTimeMillis()): String {
    val delta = nowEpochMs - epochMs
    return when {
        delta < MINUTE_MS -> stringResource(R.string.niro_time_now)
        delta < HOUR_MS -> (delta / MINUTE_MS).toInt().let {
            pluralStringResource(R.plurals.niro_time_minutes_ago, it, it)
        }
        delta < DAY_MS -> (delta / HOUR_MS).toInt().let {
            pluralStringResource(R.plurals.niro_time_hours_ago, it, it)
        }
        delta < WEEK_MS -> (delta / DAY_MS).toInt().let {
            pluralStringResource(R.plurals.niro_time_days_ago, it, it)
        }
        else -> {
            val locale = LocalConfiguration.current.locales[0] ?: Locale.getDefault()
            val pattern = android.text.format.DateFormat.getBestDateTimePattern(locale, "MMMd")
            SimpleDateFormat(pattern, locale).format(Date(epochMs))
        }
    }
}

/** The Compose display equivalent of [formatDuration]. */
@Composable
internal fun localizedDuration(millis: Long): String = when {
    millis < 1_000 -> stringResource(R.string.niro_time_duration_ms, millis)
    millis < MINUTE_MS -> {
        val locale = LocalConfiguration.current.locales[0] ?: Locale.getDefault()
        val seconds = NumberFormat.getNumberInstance(locale).apply { maximumFractionDigits = 1 }
        val rounded = Math.round(millis / 100.0) / 10.0
        stringResource(R.string.niro_time_duration_seconds, seconds.format(rounded))
    }
    else -> stringResource(R.string.niro_time_duration_minutes, millis / MINUTE_MS, millis % MINUTE_MS / 1000)
}

/**
 * Model chip label. The chip must never be blank and must never imply a model that is not selected.
 */
fun modelChipLabel(providerId: String?, modelId: String?, displayName: String? = null): String {
    val provider = providerId?.takeIf { it.isNotBlank() }
    val model = modelId?.takeIf { it.isNotBlank() }
    return when {
        provider == null -> "No model selected"
        model == null -> "$provider · no model"
        !displayName.isNullOrBlank() -> displayName
        else -> model
    }
}

/** "950" / "1.2k" / "128k" / "1.2M", usage badges stay short. */
fun formatTokenCount(tokens: Int): String {
    val absolute = abs(tokens)
    return when {
        absolute < 1_000 -> tokens.toString()
        absolute < 10_000 -> "${trimOne(tokens / 1_000.0)}k"
        absolute < 1_000_000 -> "${tokens / 1_000}k"
        else -> "${trimOne(tokens / 1_000_000.0)}M"
    }
}

private fun trimOne(value: Double): String {
    val rounded = Math.round(value * 10) / 10.0
    return if (rounded % 1.0 == 0.0) rounded.toInt().toString() else rounded.toString()
}

/** "12k / 128k" or "," when the window is unknown (never invent a denominator). */
fun usageLabel(usedTokens: Int, contextWindowTokens: Int): String =
    if (contextWindowTokens <= 0) "," else "${formatTokenCount(usedTokens)} / ${formatTokenCount(contextWindowTokens)}"

/** "840ms" / "4.2s" / "1m 05s", used for thinking durations. */
fun formatDuration(millis: Long): String {
    if (millis < 1_000) return "${millis}ms"
    if (millis < MINUTE_MS) return "${trimOne(millis / 1000.0)}s"
    val minutes = millis / MINUTE_MS
    val seconds = (millis % MINUTE_MS) / 1000
    return "${minutes}m ${seconds.toString().padStart(2, '0')}s"
}
