package com.niro.chat.data

import android.content.res.Configuration
import android.os.LocaleList
import android.util.LayoutDirection
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

@RunWith(AndroidJUnit4::class)
class AppLocaleControllerDeviceTest {
    @Test
    fun legacyOverrideAndResetPreserveSystemLocaleListAndDirection() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val systemConfiguration = Configuration(app.resources.configuration).apply {
            setLocales(LocaleList.forLanguageTags("ar-EG,en-US"))
            setLayoutDirection(Locale.forLanguageTag("ar-EG"))
        }
        val base = app.createConfigurationContext(systemConfiguration)
        val indonesian = AppLocaleController.legacyLocalizedContext(base, "in")

        assertEquals("id", indonesian.resources.configuration.locales[0].toLanguageTag())
        assertEquals(LayoutDirection.LTR, indonesian.resources.configuration.layoutDirection)
        assertEquals("ar-EG,en-US", base.resources.configuration.locales.toLanguageTags())
        assertEquals(LayoutDirection.RTL, base.resources.configuration.layoutDirection)
        assertSame(base, AppLocaleController.legacyLocalizedContext(base, "system"))
        assertSame(base, AppLocaleController.legacyLocalizedContext(base, "unrecognized"))
    }

    @Test
    fun legacyOverrideUsesTheLatestConfigurationAfterRotation() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val landscape = Configuration(app.resources.configuration).apply {
            orientation = Configuration.ORIENTATION_LANDSCAPE
        }
        val rotatedBase = app.createConfigurationContext(landscape)
        val localized = AppLocaleController.legacyLocalizedContext(rotatedBase, "en")

        assertEquals(Configuration.ORIENTATION_LANDSCAPE, localized.resources.configuration.orientation)
        assertEquals("en", localized.resources.configuration.locales[0].language)
        assertSame(rotatedBase, AppLocaleController.legacyLocalizedContext(rotatedBase, "system"))
    }
}
