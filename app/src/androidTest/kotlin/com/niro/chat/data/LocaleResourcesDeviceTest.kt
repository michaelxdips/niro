package com.niro.chat.data

import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.niro.chat.R
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

@RunWith(AndroidJUnit4::class)
class LocaleResourcesDeviceTest {
    private fun contextFor(tag: String): Context {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val config = Configuration(app.resources.configuration).apply {
            setLocales(LocaleList.forLanguageTags(tag))
            setLayoutDirection(Locale.forLanguageTag(tag))
        }
        return app.createConfigurationContext(config)
    }

    @Test
    fun englishAndIndonesianCoverSettingsComposerAndRefusal() {
        val en = contextFor("en")
        val id = contextFor("id")
        assertEquals("Language", en.getString(R.string.niro_language_title))
        assertEquals("Bahasa", id.getString(R.string.niro_language_title))
        assertEquals("System", en.getString(R.string.niro_language_system))
        assertEquals("Sistem", id.getString(R.string.niro_language_system))
        assertEquals("Chats", en.getString(R.string.niro_pillar_chats))
        assertEquals("Obrolan", id.getString(R.string.niro_pillar_chats))
        assertEquals("Send message", en.getString(R.string.niro_composer_send))
        assertEquals("Kirim pesan", id.getString(R.string.niro_composer_send))
        assertEquals("No provider configured", en.getString(R.string.niro_error_no_provider))
        assertEquals("Belum ada penyedia yang dikonfigurasi", id.getString(R.string.niro_error_no_provider))
        assertEquals("3 queued", en.getString(R.string.niro_composer_queued, 3))
        assertEquals("3 dalam antrean", id.getString(R.string.niro_composer_queued, 3))
    }
}
