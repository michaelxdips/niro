package com.niro.chat.localmodels

import com.niro.chat.ui.settings.LocalModelsState
import com.niro.chat.ui.settings.LocalRuntimeAvailability
import com.niro.provider.local.LocalProviderFactory
import com.niro.provider.local.LocalProviderStart
import com.niro.provider.local.ModelSource
import com.niro.provider.local.NativeLibraryLoader
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalModelsRepositoryTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun repository(ids: () -> String = { java.util.UUID.randomUUID().toString() }): LocalModelsRepository =
        LocalModelsRepository(
            modelsDir = File(temporary.root, "models"),
            store = LocalModelsSettingsStore(File(temporary.root, "settings.properties")),
            newId = ids,
        )

    private val validHeader = byteArrayOf(
        0x47, 0x47, 0x55, 0x46, 3, 0, 0, 0,
        0, 0, 0, 0, 0, 0, 0, 0,
        0, 0, 0, 0, 0, 0, 0, 0,
    )

    private class Source(private val bytes: ByteArray) : ModelSource {
        var calls = 0
        override fun takePersistableRead(uri: String) { calls++ }
        override fun open(uri: String): InputStream {
            calls++
            return ByteArrayInputStream(bytes)
        }
    }

    @Test fun `default is off and saved settings survive a new store`() {
        val repo = repository()
        assertFalse(repo.settings().enabled)
        assertTrue(repo.settings().models.isEmpty())
        assertTrue(repo.setEnabled(true))
        assertTrue(repository().settings().enabled)
    }

    @Test fun `valid GGUF import persists a safe app owned file and its list entry`() {
        val repo = repository()
        val result = repo.import("content://models/document/1", "../../sample.gguf", Source(validHeader))
        assertTrue(result is LocalModelImportResult.Imported)
        val model = (result as LocalModelImportResult.Imported).model
        assertFalse(model.displayName.contains('/'))
        assertEquals(validHeader.size.toLong(), model.byteSize)
        assertEquals(listOf(model), repository().settings().models)
        assertTrue(File(temporary.root, "models/${model.id}.gguf").isFile)
    }

    @Test fun `invalid and cancelled imports preserve existing model and clean partial files`() {
        val repo = repository()
        val first = repo.import("content://models/document/1", "ok.gguf", Source(validHeader)) as LocalModelImportResult.Imported
        val target = File(temporary.root, "models/${first.model.id}.gguf")
        val source = Source("bad".toByteArray())
        assertEquals(LocalModelImportResult.Cancelled, repo.import(null, null, source))
        assertEquals(0, source.calls)
        assertTrue(repo.import("content://models/document/2", "bad.gguf", source) is LocalModelImportResult.Failed)
        assertTrue(target.isFile)
        assertTrue(target.readBytes().contentEquals(validHeader))
        assertEquals(listOf(first.model), repository().settings().models)
        assertFalse(File(temporary.root, "models").listFiles()!!.any { it.name.endsWith(".part") })
    }

    @Test fun `unsafe URI is refused before the source is opened`() {
        val source = Source(validHeader)
        assertTrue(repository().import("file:///outside.gguf", "outside.gguf", source) is LocalModelImportResult.Failed)
        assertEquals(0, source.calls)
    }

    @Test fun `an id collision never replaces a prior model`() {
        val id1 = "a6eb7828-38d7-4dd8-8457-c7dc134340e1"
        val id2 = "d6eb7828-38d7-4dd8-8457-c7dc134340e2"
        val ids = listOf(id1, id1, id2).iterator()
        val repo = repository { ids.next() }
        assertTrue(repo.import("content://models/document/1", "first.gguf", Source(validHeader)) is LocalModelImportResult.Imported)
        val first = File(temporary.root, "models/$id1.gguf")
        assertTrue(repo.import("content://models/document/2", "second.gguf", Source(validHeader)) is LocalModelImportResult.Imported)
        assertTrue(first.readBytes().contentEquals(validHeader))
        assertEquals(setOf(id1, id2), repo.settings().models.map { it.id }.toSet())
    }

    @Test fun `an unregistered existing target is never replaced`() {
        val occupied = "a6eb7828-38d7-4dd8-8457-c7dc134340e1"
        val free = "d6eb7828-38d7-4dd8-8457-c7dc134340e2"
        val directory = File(temporary.root, "models").apply { mkdirs() }
        val existing = File(directory, "$occupied.gguf").apply { writeText("do not replace") }
        val ids = listOf(occupied, free).iterator()
        val result = repository { ids.next() }.import("content://models/document/2", "new.gguf", Source(validHeader))
        assertTrue(result is LocalModelImportResult.Imported)
        assertEquals("do not replace", existing.readText())
        assertEquals(free, (result as LocalModelImportResult.Imported).model.id)
    }

    @Test fun `a truncated GGUF header is rejected without a saved model`() {
        val repo = repository()
        val result = repo.import("content://models/document/2", "bad.gguf", Source(validHeader.copyOf(10)))
        assertTrue(result is LocalModelImportResult.Failed)
        assertTrue(repo.settings().models.isEmpty())
        assertTrue(File(temporary.root, "models").listFiles()!!.isEmpty())
    }

    @Test fun `remove only acts on a recorded app owned model`() {
        val repo = repository()
        val imported = repo.import("content://models/document/1", "ok.gguf", Source(validHeader)) as LocalModelImportResult.Imported
        val unrelated = File(temporary.root, "unrelated.gguf").apply { writeText("keep") }
        assertFalse(repo.removeModel("../unrelated"))
        assertEquals("keep", unrelated.readText())
        assertTrue(repo.removeModel(imported.model.id))
        assertTrue(repo.settings().models.isEmpty())
        assertFalse(File(temporary.root, "models/${imported.model.id}.gguf").exists())
    }

    @Test fun `picker gate only exposes provider known models when on and verified`() {
        val repo = repository()
        val imported = repo.import("content://models/document/1", "ok.gguf", Source(validHeader)) as LocalModelImportResult.Imported
        val settings = repo.settings()
        var loads = 0
        val picker = LocalModelsPicker(LocalProviderFactory(loader = NativeLibraryLoader { loads++; true }))
        val model = imported.model
        val state = LocalModelsState(
            enabled = true,
            runtime = LocalRuntimeAvailability.BUILT_RUNTIME_READY,
            models = listOf(com.niro.chat.ui.settings.LocalModelRow(model.id, model.displayName, model.byteSize, model.architecture)),
            providerModels = repo.providerModels(settings),
        )
        assertEquals(LocalProviderStart.Disabled, picker.start(state.copy(enabled = false)))
        assertEquals(LocalProviderStart.Disabled, picker.start(state.copy(runtime = LocalRuntimeAvailability.BUILT_RUNTIME_ABSENT)))
        assertEquals(LocalProviderStart.Disabled, picker.start(state.copy(runtime = LocalRuntimeAvailability.BUILT_RUNTIME_UNVERIFIED)))
        assertEquals(LocalProviderStart.Disabled, picker.start(state.copy(moduleOnClasspath = false)))
        assertEquals(LocalProviderStart.Disabled, picker.start(state.copy(busy = true)))
        assertEquals(0, loads)
        val missing = LocalModelsPicker(LocalProviderFactory(loader = NativeLibraryLoader { false }))
        assertEquals(LocalProviderStart.NativeRuntimeMissing, missing.start(state))
        val ready = picker.start(state) as LocalProviderStart.Ready
        assertEquals(listOf(model.id), ready.provider.knownModels().map { it.modelId.value })
        assertEquals(1, loads)
    }

    @Test fun `runtime is never loaded while off and picker is gated by actual readiness`() {
        var loads = 0
        val missing = LocalRuntimeDetector({ false }, NativeLibraryLoader { loads++; false })
        assertEquals(LocalRuntimeAvailability.BUILT_RUNTIME_ABSENT, missing.detect(false))
        assertEquals(0, loads)
        assertEquals(LocalRuntimeAvailability.BUILT_RUNTIME_ABSENT, missing.detect(true))
        assertEquals(1, loads)
        val present = LocalRuntimeDetector({ true }, NativeLibraryLoader { loads++; true })
        assertEquals(LocalRuntimeAvailability.BUILT_RUNTIME_UNVERIFIED, present.detect(false))
        assertEquals(1, loads)
        assertEquals(LocalRuntimeAvailability.BUILT_RUNTIME_READY, present.detect(true))
        val model = com.niro.chat.ui.settings.LocalModelRow("x", "model.gguf", 24, null)
        val providerModel = com.niro.provider.local.LocalModel("x", "model.gguf", "app-copy", 2048, null)
        val state = LocalModelsState(models = listOf(model), providerModels = listOf(providerModel))
        assertTrue(state.copy(enabled = true, runtime = LocalRuntimeAvailability.BUILT_RUNTIME_ABSENT).pickerModels.isEmpty())
        assertTrue(state.copy(enabled = false, runtime = LocalRuntimeAvailability.BUILT_RUNTIME_READY).pickerModels.isEmpty())
        assertEquals(listOf(model), state.copy(enabled = true, runtime = LocalRuntimeAvailability.BUILT_RUNTIME_READY).pickerModels)
        assertTrue(state.copy(enabled = true, runtime = LocalRuntimeAvailability.BUILT_RUNTIME_READY, providerModels = emptyList()).pickerModels.isEmpty())
    }
}
