package com.niro.provider.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The off switch is structural: it is checked before the loader, before the bridge, and before any
 * provider object exists. Default settings must therefore produce zero models and zero library loads.
 */
class LocalProviderDefaultOffTest {

    private class CountingLoader(private val result: Boolean) : NativeLibraryLoader {
        var loads = 0
            private set

        override fun load(): Boolean {
            loads += 1
            return result
        }
    }

    @Test
    fun `default settings expose zero local models even when a file is recorded`() {
        val settings = LocalModelSettings(models = listOf(model("a")))

        assertTrue(settings.pickerModels().isEmpty())
    }

    @Test
    fun `default settings load no library and construct no provider`() {
        val loader = CountingLoader(result = true)
        val bridge = FakeBridge(tokens = listOf("should never run"))
        val factory = LocalProviderFactory(loader, bridge)

        val start = factory.start(LocalModelSettings(models = listOf(model("a"))))

        assertEquals(LocalProviderStart.Disabled, start)
        assertEquals(0, loader.loads)
        assertEquals(0, bridge.loadCalls)
        assertEquals(0, bridge.generateCalls)
    }

    @Test
    fun `enabled settings load the library once and expose the imported model`() {
        val loader = CountingLoader(result = true)
        val factory = LocalProviderFactory(loader, FakeBridge())

        val start = factory.start(LocalModelSettings(enabled = true, models = listOf(model("a"))))

        assertTrue(start is LocalProviderStart.Ready)
        val descriptors = (start as LocalProviderStart.Ready).provider.knownModels()
        assertEquals(1, loader.loads)
        assertEquals(listOf("a"), descriptors.map { it.modelId.value })
        assertEquals(4096, descriptors.single().contextWindowTokens)
    }

    @Test
    fun `enabled settings without the native runtime report the missing library`() {
        val loader = CountingLoader(result = false)

        val start = LocalProviderFactory(loader, FakeBridge())
            .start(LocalModelSettings(enabled = true, models = listOf(model("a"))))

        assertEquals(LocalProviderStart.NativeRuntimeMissing, start)
        assertEquals(1, loader.loads)
    }
}
