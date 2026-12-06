package com.niro.chat.ui

import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.niro.chat.R
import com.niro.chat.data.prompts.PromptTemplate
import com.niro.chat.ui.components.AttachmentMessages
import com.niro.chat.ui.components.localizedComposerError
import com.niro.chat.ui.drawer.formatDrawerRelativeTime
import com.niro.chat.ui.modes.SlashAction
import com.niro.chat.ui.modes.SlashCommand
import com.niro.chat.ui.modes.SlashCommands
import com.niro.chat.ui.modes.applySlashSelection
import com.niro.chat.ui.modes.localizedSlashDescription
import com.niro.chat.ui.modes.slashStateFor
import com.niro.chat.ui.settings.brainDestinationSupportingResource
import com.niro.chat.ui.settings.brainDestinationTitleResource
import com.niro.chat.ui.settings.brainSectionTitleResource
import com.niro.chat.ui.shell.AgentBrainDestination
import com.niro.chat.ui.shell.AgentBrainSection
import com.niro.chat.voice.MICROPHONE_DENIED_MESSAGE
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ComposerNavigationLocaleDeviceTest {
    private fun contextFor(tag: String): Context {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val config = Configuration(app.resources.configuration).apply {
            setLocales(LocaleList.forLanguageTags(tag))
        }
        return app.createConfigurationContext(config)
    }

    @Test
    fun navigationAndComposerLabelsUseTheChosenLanguage() {
        val en = contextFor("en")
        val id = contextFor("id")
        val cases = listOf(
            Triple(R.string.niro_nav_quick_switch, "Quick switch", "Pindah cepat"),
            Triple(R.string.niro_nav_go_to, "Go to", "Buka"),
            Triple(R.string.niro_nav_expand_navigation, "Expand navigation", "Perluas navigasi"),
            Triple(R.string.niro_nav_collapse_navigation, "Collapse navigation", "Ciutkan navigasi"),
            Triple(R.string.niro_nav_here, "Here", "Di sini"),
            Triple(R.string.niro_nav_active, "Active", "Aktif"),
            Triple(R.string.niro_nav_expanded, "Expanded", "Diperluas"),
            Triple(R.string.niro_nav_collapsed, "Collapsed", "Diciutkan"),
            Triple(R.string.niro_composer_voice_input, "Voice input", "Masukan suara"),
            Triple(R.string.niro_cancel, "Cancel", "Batal"),
        )
        cases.forEach { (resource, english, indonesian) ->
            assertEquals(english, en.getString(resource))
            assertEquals(indonesian, id.getString(resource))
        }
    }

    @Test
    fun agentBrainGroupsAndDestinationsUseBothLanguages() {
        val en = contextFor("en")
        val id = contextFor("id")
        val sections = listOf(
            Triple(AgentBrainSection.INSTRUCTIONS, "Memory and instructions", "Memori dan instruksi"),
            Triple(AgentBrainSection.SERVERS, "Tools and servers", "Alat dan server"),
            Triple(AgentBrainSection.MODELS, "Models and knowledge", "Model dan pengetahuan"),
        )
        assertEquals(AgentBrainSection.entries.toSet(), sections.map { it.first }.toSet())
        sections.forEach { (section, english, indonesian) ->
            assertEquals(english, en.getString(brainSectionTitleResource(section)))
            assertEquals(indonesian, id.getString(brainSectionTitleResource(section)))
        }
        val cases = listOf(
            BrainCase(AgentBrainDestination.MEMORY, "Memory", "Memori", "What the model remembers about you and the work", "Hal yang diingat model tentang Anda dan pekerjaan"),
            BrainCase(AgentBrainDestination.SKILLS, "Skills", "Keterampilan", "Instruction packs the model can open on demand", "Paket instruksi yang dapat dibuka model saat diperlukan"),
            BrainCase(AgentBrainDestination.PROMPT_TEMPLATES, "Prompt templates", "Templat prompt", "Reusable instructions you insert into a turn", "Instruksi yang dapat digunakan kembali dalam pesan"),
            BrainCase(AgentBrainDestination.PERSONAS, "Personas", "Persona", "A voice and standing instructions per character", "Suara dan instruksi tetap untuk setiap karakter"),
            BrainCase(AgentBrainDestination.MCP_SERVERS, "MCP servers", "Server MCP", "Connect remote tools the model may call", "Hubungkan alat jarak jauh yang dapat dipanggil model"),
            BrainCase(AgentBrainDestination.TOOLS, "Tools and permissions", "Alat dan izin", "Autonomy, deny rules, and granted approvals", "Otonomi, aturan penolakan, dan persetujuan yang diberikan"),
            BrainCase(AgentBrainDestination.MODEL_ROUTING, "Smart model routing", "Perutean model otomatis", "Rules that pick a provider and model per prompt", "Aturan yang memilih penyedia dan model untuk setiap prompt"),
            BrainCase(AgentBrainDestination.PROJECT_RAG, "Project RAG", "RAG proyek", "Embedder endpoint and the keyword-only fallback", "Endpoint embedding dan cadangan pencarian kata kunci"),
            BrainCase(AgentBrainDestination.LOCAL_MODELS, "Local models", "Model lokal", "GGUF files on this device, off by default", "File GGUF di perangkat ini, nonaktif secara bawaan"),
        )
        assertEquals(AgentBrainDestination.entries.toSet(), cases.map { it.destination }.toSet())
        cases.forEach { case ->
            assertEquals(case.englishTitle, en.getString(brainDestinationTitleResource(case.destination)))
            assertEquals(case.indonesianTitle, id.getString(brainDestinationTitleResource(case.destination)))
            assertEquals(case.englishSupporting, en.getString(brainDestinationSupportingResource(case.destination)))
            assertEquals(case.indonesianSupporting, id.getString(brainDestinationSupportingResource(case.destination)))
        }
        assertEquals("Agent Brain", en.getString(R.string.niro_pillar_agent_brain))
        assertEquals("Otak Agen", id.getString(R.string.niro_pillar_agent_brain))
    }

    private data class BrainCase(
        val destination: AgentBrainDestination,
        val englishTitle: String,
        val indonesianTitle: String,
        val englishSupporting: String,
        val indonesianSupporting: String,
    )

    @Test
    fun slashDescriptionsAreLocalizedWithoutChangingCommandsOrTemplates() {
        val en = contextFor("en")
        val id = contextFor("id")
        val descriptions = mapOf(
            SlashAction.NEW_CHAT to "Mulai percakapan baru",
            SlashAction.CLEAR_DRAFT to "Hapus draf",
            SlashAction.OPEN_MODEL_PICKER to "Pilih model",
            SlashAction.ATTACH_FILE to "Lampirkan file",
            SlashAction.REWIND_LAST to "Hapus jawaban setelah pertanyaan terakhir",
            SlashAction.FORK_CONVERSATION to "Salin percakapan ini ke percakapan baru",
            SlashAction.OPEN_PERSONAS to "Ganti persona",
            SlashAction.OPEN_TEMPLATES to "Kelola templat prompt",
            SlashAction.OPEN_SETTINGS to "Buka pengaturan",
        )
        assertEquals(SlashAction.entries.toSet(), descriptions.keys)
        SlashCommands.builtIn.forEach { command ->
            assertEquals(command.description, localizedSlashDescription(en, command))
            assertEquals(descriptions[command.action], localizedSlashDescription(id, command))
        }
        val template = PromptTemplate(id = "t1", name = "Laporan 50% 中文", body = "Isi {{project}}")
        val command = SlashCommands.withTemplates(listOf(template)).last()
        assertEquals("Insert template: Laporan 50% 中文", localizedSlashDescription(en, command))
        assertEquals("Sisipkan templat: Laporan 50% 中文", localizedSlashDescription(id, command))
        val state = slashStateFor(command.token, command.token.length, listOf(command))
        val applied = applySlashSelection(state, command.token, mapOf("t1" to "Isi Niro"))!!
        assertEquals("Isi Niro", applied.text)
        assertEquals(command, applied.command)
        val custom = SlashCommand("new", "new", "Custom description", SlashAction.NEW_CHAT)
        assertEquals("Custom description", localizedSlashDescription(id, custom))
        val unknownTemplate = SlashCommand("other", "custom", "Custom template description", templateId = "t1")
        assertEquals(unknownTemplate.description, localizedSlashDescription(id, unknownTemplate))
        val impostor = SlashCommand("template-t1", "manual", "Insert template: Custom name", templateId = "t1")
        assertEquals(impostor.description, localizedSlashDescription(id, impostor))
        val spaced = template.copy(name = "  Laporan 50% 中文  ")
        val spacedCommand = SlashCommands.withTemplates(listOf(spaced)).last()
        assertEquals("Sisipkan templat:   Laporan 50% 中文  ", localizedSlashDescription(id, spacedCommand))
    }

    @Test
    fun voiceOptionsUseBothLanguages() {
        val en = contextFor("en")
        val id = contextFor("id")
        assertEquals("Send when I finish", en.getString(R.string.niro_voice_send_when_finished))
        assertEquals("Kirim setelah saya selesai", id.getString(R.string.niro_voice_send_when_finished))
        assertEquals("Read answers aloud", en.getString(R.string.niro_voice_read_answers))
        assertEquals("Bacakan jawaban", id.getString(R.string.niro_voice_read_answers))
    }

    @Test
    fun documentToolsRequiredMessageUsesBothLanguages() {
        assertEquals("This model cannot read attached documents without tools.", contextFor("en").getString(R.string.niro_error_document_tools_required))
        assertEquals("Model ini tidak dapat membaca dokumen terlampir tanpa alat.", contextFor("id").getString(R.string.niro_error_document_tools_required))
    }

    @Test
    fun localModelIntegrationMessagesResolveInBothLanguages() {
        val en = contextFor("en")
        val id = contextFor("id")
        val cases = listOf(
            Triple(R.string.niro_local_use, "Use for chat", "Gunakan untuk chat"),
            Triple(R.string.niro_local_capabilities, "Local models do not support tools, web search, or attachments.", "Model lokal tidak mendukung alat, pencarian web, atau lampiran."),
            Triple(R.string.niro_local_selection_unavailable, "This local model is no longer available.", "Model lokal ini tidak lagi tersedia."),
            Triple(R.string.niro_local_selected, "Local model selected for chat.", "Model lokal dipilih untuk chat."),
        )
        cases.forEach { (resource, english, indonesian) ->
            assertEquals(english, en.getString(resource))
            assertEquals(indonesian, id.getString(resource))
        }
    }

    @Test
    fun knownComposerRejectionsAreLocalizedWithoutDiscardingUnknownReasons() {
        val en = contextFor("en")
        val id = contextFor("id")
        val cases = listOf(
            Triple(AttachmentMessages.humanize(null), "This attachment could not be added.", "Lampiran ini tidak dapat ditambahkan."),
            Triple(AttachmentMessages.humanize("unsupported attachment type: example"), "This file type cannot be attached.", "Jenis file ini tidak dapat dilampirkan."),
            Triple(AttachmentMessages.humanize("attachment is larger than limit"), "This file is too large to attach.", "File ini terlalu besar untuk dilampirkan."),
            Triple(AttachmentMessages.humanize("attachment is empty"), "This file is empty.", "File ini kosong."),
            Triple(AttachmentMessages.humanize("file could not be opened"), "This file could not be opened.", "File ini tidak dapat dibuka."),
            Triple(AttachmentMessages.humanize("image could not be downscaled"), "This image could not be prepared.", "Gambar ini tidak dapat disiapkan."),
            Triple(AttachmentMessages.humanize("file could not be stored"), "This file could not be saved on the device.", "File ini tidak dapat disimpan di perangkat."),
            Triple(AttachmentMessages.humanize("image has no stored copy"), "This attachment is missing from the device.", "Lampiran ini tidak ditemukan di perangkat."),
            Triple("Camera permission is required to take a photo", "Camera permission is required to take a photo", "Izin kamera diperlukan untuk mengambil foto"),
            Triple(MICROPHONE_DENIED_MESSAGE, "Microphone permission is off, so voice input cannot start. The draft is unchanged.", "Izin mikrofon tidak aktif, jadi masukan suara tidak dapat dimulai. Draf tidak berubah."),
        )
        cases.forEach { (message, english, indonesian) ->
            assertEquals(english, localizedComposerError(en, message))
            assertEquals(indonesian, localizedComposerError(id, message))
        }
        val unknown = "sandbox refused inbox/example.pdf"
        assertEquals(unknown, localizedComposerError(id, unknown))
    }

    @Test
    fun conversationAgesUseTheAppLocaleAtBucketBoundaries() {
        val en = contextFor("en")
        val id = contextFor("id")
        val now = 1_700_000_000_000L
        val minute = 60_000L
        val hour = 60 * minute
        val day = 24 * hour
        assertEquals("now", formatDrawerRelativeTime(en, now + day, now))
        assertEquals("sekarang", formatDrawerRelativeTime(id, now - 59_000, now))
        assertEquals("1m ago", formatDrawerRelativeTime(en, now - minute, now))
        assertEquals("59 mnt lalu", formatDrawerRelativeTime(id, now - 59 * minute, now))
        assertEquals("1 jam lalu", formatDrawerRelativeTime(id, now - hour, now))
        assertEquals("1d ago", formatDrawerRelativeTime(en, now - day, now))
        assertEquals("6 hari lalu", formatDrawerRelativeTime(id, now - 6 * day, now))
        val old = now - 30 * day
        val expected = SimpleDateFormat("d MMM", Locale.forLanguageTag("id")).format(Date(old))
        assertEquals(expected, formatDrawerRelativeTime(id, old, now))
    }
}
