package com.niro.provider.local

import com.niro.core.contracts.GenerationError
import com.niro.core.contracts.GenerationRequest
import com.niro.core.contracts.ProviderCredential
import com.niro.core.contracts.StreamEvent
import com.niro.core.model.ModelId
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Provider half proven with a fake bridge: no JNI is needed to check the Kotlin contract. */
class LocalGgufProviderTest {

    private val settings = LocalModelSettings(enabled = true, models = listOf(model("a")), threadCount = 2)
    private val credential = ProviderCredential("")

    private fun request(tools: Map<String, String> = emptyMap()) = GenerationRequest(
        modelId = ModelId("a"),
        messages = emptyList(),
        systemPrompt = null,
        temperature = null,
        maxOutputTokens = 32,
        tools = tools,
    )

    @Test
    fun `streams bridge tokens and completes before freeing the model`() = runTest {
        val bridge = FakeBridge(tokens = listOf("Hel", "lo"))
        val runner = FakeRunner()
        val provider = LocalGgufProvider(settings, bridge, LocalModelLifecycle(runner))

        val events = provider.stream(request(), credential).toList()

        assertEquals(
            listOf(
                StreamEvent.TextDelta("Hel"),
                StreamEvent.TextDelta("lo"),
                StreamEvent.Completed("stop"),
            ),
            events,
        )
        assertEquals(1, bridge.generateCalls)
        assertEquals(32, bridge.lastMaxOutputTokens)
        assertEquals(listOf(1L), bridge.cancelled)
        assertEquals(listOf("load:a", "unload:1"), runner.transitions)
        assertTrue(bridge.lastPrompt!!.endsWith("assistant:"))
    }

    @Test
    fun `a disabled snapshot refuses before any native call`() = runTest {
        val bridge = FakeBridge(tokens = listOf("nope"))
        val runner = FakeRunner()
        val provider = LocalGgufProvider(
            LocalModelSettings(models = listOf(model("a"))),
            bridge,
            LocalModelLifecycle(runner),
        )

        val events = provider.stream(request(), credential).toList()

        val failure = events.single() as StreamEvent.Failed
        assertTrue(failure.error is GenerationError.BadRequest)
        assertEquals("local inference is disabled in Settings", failure.error.message)
        assertEquals(0, bridge.generateCalls)
        assertTrue(runner.transitions.isEmpty())
    }

    @Test
    fun `an unknown model fails without loading anything`() = runTest {
        val bridge = FakeBridge()
        val runner = FakeRunner()
        val provider = LocalGgufProvider(settings, bridge, LocalModelLifecycle(runner))

        val events = provider.stream(request().copy(modelId = ModelId("missing")), credential).toList()

        val failure = events.single() as StreamEvent.Failed
        assertEquals("model missing is not imported", failure.error.message)
        assertTrue(runner.transitions.isEmpty())
    }

    @Test
    fun `tool requests fail instead of silently dropping the tools`() = runTest {
        val provider = LocalGgufProvider(settings, FakeBridge(), LocalModelLifecycle(FakeRunner()))

        val events = provider.stream(request(tools = mapOf("file_read" to "{}")), credential).toList()

        val failure = events.single() as StreamEvent.Failed
        assertEquals("local models do not support tool calls yet", failure.error.message)
    }

    @Test
    fun `a negative native return surfaces as a failure and still frees the model`() = runTest {
        val bridge = FakeBridge(tokens = listOf("partial"), failureCode = -3)
        val runner = FakeRunner()
        val provider = LocalGgufProvider(settings, bridge, LocalModelLifecycle(runner))

        val events = provider.stream(request(), credential).toList()

        assertEquals(StreamEvent.TextDelta("partial"), events.first())
        val failure = events.last() as StreamEvent.Failed
        assertEquals("native generation failed with code -3", failure.error.message)
        assertEquals(listOf("load:a", "unload:1"), runner.transitions)
    }

    @Test
    fun `listModels offers exactly the imported local models`() = runTest {
        val provider = LocalGgufProvider(settings, FakeBridge(), LocalModelLifecycle(FakeRunner()))

        val models = provider.listModels(credential).getOrThrow()

        assertEquals(listOf("a"), models.map { it.modelId.value })
        assertEquals(false, provider.capabilities().tools)
        assertEquals(false, provider.capabilities().attachments)
    }
}
