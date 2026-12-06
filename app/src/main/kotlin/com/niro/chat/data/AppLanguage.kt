package com.niro.chat.data

import java.util.Locale

/** Stored preferences use `in`; Android language tags use the current BCP 47 code `id`. */
object AppLanguage {
    const val SYSTEM = "system"
    const val ENGLISH = "en"
    const val INDONESIAN = "in"

    val all = listOf(SYSTEM, ENGLISH, INDONESIAN)

    fun normalize(value: String?): String = when (value?.trim()?.lowercase(Locale.ROOT)) {
        ENGLISH -> ENGLISH
        INDONESIAN, "id" -> INDONESIAN
        else -> SYSTEM
    }

    /** A null tag means that the application should inherit the complete system locale list. */
    fun languageTag(value: String?): String? = when (normalize(value)) {
        ENGLISH -> "en"
        INDONESIAN -> "id"
        else -> null
    }

    fun resolve(value: String?, systemLocale: Locale): Locale =
        languageTag(value)?.let { Locale.forLanguageTag(it) } ?: systemLocale
}
