package com.niro.chat.data.prompts

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.serialization.Serializable

/** A reusable prompt the user can insert from the composer. Body is plain text with placeholders. */
@Serializable
data class PromptTemplate(
    val id: String,
    val name: String,
    val body: String,
    val createdAtEpochMs: Long = 0L,
)

/** Values substituted into a template. Strings because the placeholder is text, not a number. */
data class TemplateContext(
    val date: String,
    val project: String? = null,
    val clipboard: String? = null,
    val model: String? = null,
)

private val placeholderRegex = Regex("\\{\\{\\s*(date|project|clipboard|model)\\s*\\}\\}", RegexOption.IGNORE_CASE)

/**
 * Substitutes `{{date}}`, `{{project}}`, `{{clipboard}}` and `{{model}}`.
 *
 * A *known* placeholder with no value becomes an empty string: leaving `{{clipboard}}` in a prompt
 * the model reads would be noise the user cannot explain. An unknown placeholder is left untouched
 * so a typo is visible instead of silently swallowed.
 */
fun renderPromptTemplate(body: String, context: TemplateContext): String =
    placeholderRegex.replace(body) { match ->
        when (match.groupValues[1].lowercase(Locale.US)) {
            "date" -> context.date
            "project" -> context.project.orEmpty()
            "clipboard" -> context.clipboard.orEmpty()
            "model" -> context.model.orEmpty()
            else -> match.value
        }
    }

/** "12 Mar 2026". Timezone is explicit so a test can pin the wall clock. */
fun formatTemplateDate(
    epochMs: Long,
    zone: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
): String = DateTimeFormatter.ofPattern("d MMM yyyy", locale).withZone(zone).format(Instant.ofEpochMilli(epochMs))

const val MAX_TEMPLATE_BODY = 8_000
const val MAX_TEMPLATE_NAME = 60

/** Null when the draft is usable; otherwise the single problem to show above the field. */
fun promptTemplateProblem(name: String, body: String): String? = when {
    name.isBlank() -> "Name is required"
    name.trim().length > MAX_TEMPLATE_NAME -> "Name must be $MAX_TEMPLATE_NAME characters or fewer"
    body.isBlank() -> "Prompt body is required"
    body.length > MAX_TEMPLATE_BODY -> "Prompt body must be $MAX_TEMPLATE_BODY characters or fewer"
    else -> null
}
