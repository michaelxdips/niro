package com.niro.chat.connectors

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.CalendarContract

sealed interface IntentDraftSpec {
    data class CalendarEvent(
        val title: String,
        val startEpochMs: Long,
        val endEpochMs: Long,
        val description: String = "",
        val location: String = "",
    ) : IntentDraftSpec

    data class EmailDraft(
        val to: List<String>,
        val subject: String,
        val body: String,
    ) : IntentDraftSpec

    data class MapLocation(
        val query: String,
    ) : IntentDraftSpec
}

object IntentDraftValidator {

    fun validate(spec: IntentDraftSpec): String? = when (spec) {
        is IntentDraftSpec.CalendarEvent -> when {
            spec.title.isBlank() -> "Calendar draft requires a non-blank title."
            spec.startEpochMs <= 0L -> "Calendar draft requires a valid start time."
            spec.endEpochMs < spec.startEpochMs -> "Calendar end time must be after start time."
            else -> null
        }
        is IntentDraftSpec.EmailDraft -> when {
            spec.to.isEmpty() || spec.to.any { it.isBlank() } -> "Email draft requires at least one recipient."
            spec.subject.isBlank() -> "Email draft requires a non-blank subject."
            else -> null
        }
        is IntentDraftSpec.MapLocation -> when {
            spec.query.isBlank() -> "Map lookup requires a non-blank location query."
            else -> null
        }
    }
}

/**
 * Hands off validated draft intents (Calendar, Email, Maps) to the user's chosen owner app.
 * Never submits silently; the user reviews and confirms inside the target app.
 */
class IntentDraftLauncher(private val context: Context) {

    fun buildIntent(spec: IntentDraftSpec): Result<Intent> {
        IntentDraftValidator.validate(spec)?.let { reason ->
            return Result.failure(ConnectorError.InvalidInput(reason))
        }
        val intent = when (spec) {
            is IntentDraftSpec.CalendarEvent -> Intent(Intent.ACTION_INSERT).apply {
                data = CalendarContract.Events.CONTENT_URI
                putExtra(CalendarContract.Events.TITLE, spec.title.trim())
                putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, spec.startEpochMs)
                putExtra(CalendarContract.EXTRA_EVENT_END_TIME, spec.endEpochMs)
                if (spec.description.isNotBlank()) putExtra(CalendarContract.Events.DESCRIPTION, spec.description)
                if (spec.location.isNotBlank()) putExtra(CalendarContract.Events.EVENT_LOCATION, spec.location)
            }
            is IntentDraftSpec.EmailDraft -> Intent(Intent.ACTION_SENDTO).apply {
                data = Uri.parse("mailto:")
                putExtra(Intent.EXTRA_EMAIL, spec.to.map { it.trim() }.toTypedArray())
                putExtra(Intent.EXTRA_SUBJECT, spec.subject.trim())
                putExtra(Intent.EXTRA_TEXT, spec.body)
            }
            is IntentDraftSpec.MapLocation -> Intent(
                Intent.ACTION_VIEW,
                Uri.parse("geo:0,0?q=${Uri.encode(spec.query.trim())}"),
            )
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return Result.success(intent)
    }

    fun openDraft(spec: IntentDraftSpec): Result<String> {
        val intent = buildIntent(spec).getOrElse { return Result.failure(it) }
        val resolved = context.packageManager.resolveActivity(intent, 0)
            ?: return Result.failure(ConnectorError.TransportFailure("No installed Android app can handle this draft."))
        return runCatching {
            context.startActivity(intent)
            "Opened draft in ${resolved.activityInfo.packageName}"
        }.recoverCatching { failure ->
            throw ConnectorError.TransportFailure(failure.message ?: "Failed to launch draft handler")
        }
    }
}
