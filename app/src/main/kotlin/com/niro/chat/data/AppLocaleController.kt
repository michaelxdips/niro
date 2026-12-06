package com.niro.chat.data

import android.annotation.TargetApi
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import java.util.Locale

/** Applies platform overrides or creates an isolated configuration for older Android versions. */
object AppLocaleController {
    /** Call only after the persisted setting has loaded. The platform recreates activities if needed. */
    fun applyPlatformLanguage(context: Context, language: String): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        return Api33.apply(context, language)
    }

    @TargetApi(Build.VERSION_CODES.TIRAMISU)
    private object Api33 {
        fun apply(context: Context, language: String): Boolean {
            val manager = requireNotNull(context.getSystemService(LocaleManager::class.java))
            val desired = AppLanguage.languageTag(language)?.let { LocaleList.forLanguageTags(it) }
                ?: LocaleList.getEmptyLocaleList()
            if (manager.applicationLocales == desired) return false
            manager.applicationLocales = desired
            return true
        }
    }

    /** Pass the unwrapped activity context each time, including when restoring the system language. */
    fun legacyLocalizedContext(base: Context, language: String): Context {
        val tag = AppLanguage.languageTag(language) ?: return base
        val locale = Locale.forLanguageTag(tag)
        val configuration = Configuration(base.resources.configuration).apply {
            setLocales(LocaleList.forLanguageTags(tag))
            setLayoutDirection(locale)
        }
        return base.createConfigurationContext(configuration)
    }
}
