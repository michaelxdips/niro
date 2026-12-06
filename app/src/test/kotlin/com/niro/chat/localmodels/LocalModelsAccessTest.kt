package com.niro.chat.localmodels

import com.niro.core.contracts.GenerationRequest
import com.niro.core.contracts.ProviderCredential
import com.niro.core.contracts.StreamEvent
import com.niro.core.model.ModelId
import com.niro.provider.local.LlamaBridgeApi
import com.niro.provider.local.LocalProviderFactory
import com.niro.provider.local.ModelSource
import com.niro.provider.local.NativeLibraryLoader
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalModelsAccessTest {
    @get:Rule val temporary = TemporaryFolder()

    private val header = byteArrayOf(
        0x47, 0x47, 0x55, 0x46, 3, 0, 0, 0,
        0, 0, 0, 0, 0, 0, 0, 0,
        0, 0, 0, 0, 0, 0, 0, 0,
    )

    private class Bridge : LlamaBridgeApi {
        var loads = 0
        override fun load(modelPath: String, contextLength: Int, threadCount: Int): Long {
            loads++
            return 1L
        }
        override fun generate(handle: Long, prompt: String, maxOutputTokens: Int, temperature: Float, sink: (String) -> Boolean): Int {
            sink("local answer")
            return 1
        }
        override fun cancel(handle: Long) = Unit
        override fun free(handle: Long) = Unit
    }

    @Test fun `local choices stay hidden while off or runtime is missing, and active provider rechecks before starting`() = runTest {
        val repository = LocalModelsRepository(
            File(temporary.root, "models"), LocalModelsSettingsStore(File(temporary.root, "settings.properties")),
        )
        val source = object : ModelSource {
            override fun takePersistableRead(uri: String) = Unit
            override fun open(uri: String): InputStream = ByteArrayInputStream(header)
        }
        val imported = repository.import("content://models/document/1", "sample.gguf", source) as LocalModelImportResult.Imported
        val bridge = Bridge()
        var loads = 0
        var runtimeAvailable = false
        val loader = NativeLibraryLoader { loads++; runtimeAvailable }
        val settings = localOptInTestStore(temporary.root, backgroundScope)
        val access = LocalModelsAccess(
            repository,
            LocalRuntimeDetector({ runtimeAvailable }, loader),
            LocalModelsPicker(LocalProviderFactory(loader = loader, bridge = bridge)),
            settingsStore = settings,
        )

        assertNull(access.provider())
        assertEquals(0, loads)
        settings.setLocalModelsEnabled(true)
        assertNull(access.provider())
        runtimeAvailable = true
        val provider = requireNotNull(access.provider())
        assertEquals(listOf(imported.model.id), provider.knownModels().map { it.modelId.value })
        val request = GenerationRequest(ModelId(imported.model.id), emptyList(), null, null, 32)
        assertEquals(listOf(StreamEvent.TextDelta("local answer"), StreamEvent.Completed("stop")),
            provider.stream(request, ProviderCredential("")).toList())
        assertEquals(1, bridge.loads)
        val documentMessage = com.niro.core.model.Message(
            id = com.niro.core.model.MessageId("u1"),
            conversationId = com.niro.core.model.ConversationId("c1"),
            parentMessageId = null,
            branchId = com.niro.core.model.BranchId("main"),
            role = com.niro.core.model.MessageRole.USER,
            content = "Summarise\nAttachment: inbox/abc-report.pdf (use pdf_extract_text on this path)",
            createdAtEpochMs = 0,
        )
        val refused = provider.stream(request.copy(messages = listOf(documentMessage)), ProviderCredential("")).toList()
        assertTrue(refused.single() is StreamEvent.Failed)
        assertEquals(1, bridge.loads)

        settings.setLocalModelsEnabled(false)
        val loadsBeforeDisabledRequest = loads
        val events = provider.stream(request, ProviderCredential("")).toList()
        assertTrue(events.single() is StreamEvent.Failed)
        assertEquals(1, bridge.loads)
        assertEquals(loadsBeforeDisabledRequest, loads)
        assertNull(access.provider())
        assertFalse(repository.settings().enabled)
    }
}
