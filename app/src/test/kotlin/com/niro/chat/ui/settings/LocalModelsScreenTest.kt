package com.niro.chat.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The linked module is off by default, and the picker must respect the runtime gate. */
class LocalModelsScreenTest {

    private val imported = listOf(
        LocalModelRow(id = "m1", displayName = "qwen.gguf", byteSize = 2L * 1024 * 1024, architecture = "qwen2"),
    )

    @Test
    fun `the linked module defaults to off with runtime unverified and no models`() {
        val state = LocalModelsState()
        assertTrue(state.moduleOnClasspath)
        assertFalse(state.enabled)
        assertEquals(LocalRuntimeAvailability.BUILT_RUNTIME_UNVERIFIED, state.runtime)
        assertEquals(emptyList<LocalModelRow>(), state.models)
        assertTrue(localModelsControlsAvailable(state))
    }

    @Test
    fun `a build without the module says so and offers no control`() {
        val unbuilt = LocalModelsState(moduleOnClasspath = false, runtime = LocalRuntimeAvailability.NOT_BUILT)
        val line = localModelsStatus(unbuilt)
        assertTrue(line.contains("not built into this app"))
        assertTrue(line.contains("libniro_llama.so"))
        assertFalse(localModelsControlsAvailable(unbuilt.copy(models = imported)))
    }

    @Test
    fun `a missing native runtime is named even when the module is present`() {
        val line = localModelsStatus(
            LocalModelsState(
                moduleOnClasspath = true,
                runtime = LocalRuntimeAvailability.BUILT_RUNTIME_ABSENT,
                models = imported,
            ),
        )
        assertTrue(line.contains("runtime library is missing"))
        assertTrue(line.contains("not offered to any model picker"))
    }

    @Test
    fun `an off switch keeps every imported model out of the picker`() {
        val off = LocalModelsState(
            moduleOnClasspath = true,
            runtime = LocalRuntimeAvailability.BUILT_RUNTIME_READY,
            models = imported,
            providerModels = listOf(com.niro.provider.local.LocalModel("m1", "qwen.gguf", "app-copy", 2048, "qwen2")),
        )
        assertEquals(emptyList<LocalModelRow>(), off.pickerModels)
        assertTrue(localModelsStatus(off).contains("off"))

        val on = off.copy(enabled = true)
        assertEquals(imported, on.pickerModels)
        assertTrue(localModelsStatus(on).contains("1 GGUF model"))
    }

    @Test
    fun `enabled with nothing imported is a distinct sentence`() {
        val on = LocalModelsState(
            moduleOnClasspath = true,
            enabled = true,
            runtime = LocalRuntimeAvailability.BUILT_RUNTIME_READY,
        )
        assertTrue(localModelsStatus(on).contains("no GGUF file has been imported"))
    }

    @Test
    fun `the module presence is what decides whether the controls exist`() {
        assertTrue(localModelsControlsAvailable(LocalModelsState(moduleOnClasspath = true)))
        assertFalse(localModelsControlsAvailable(LocalModelsState(moduleOnClasspath = false, enabled = true)))
    }

    @Test
    fun `a model row states size and architecture`() {
        assertEquals("2 MB, qwen2", localModelSummary(imported.single()))
        assertEquals(
            "1 MB, unknown architecture",
            localModelSummary(LocalModelRow("m2", "x.gguf", 1024L * 1024, architecture = null)),
        )
    }
}
