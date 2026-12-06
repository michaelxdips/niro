package com.niro.chat.viewmodel

import com.niro.chat.data.KnownModel
import java.io.IOException
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ProviderModelSelectionTest {
    @Test
    fun `late catalog lookup cannot replace the newly opened provider models`() = runTest {
        val lookup = PendingModels()
        val selection = selection(load = lookup::request)
        selection.open("a")
        runCurrent()
        selection.open("b")
        runCurrent()
        lookup.finish(1, "b", "b-model")
        runCurrent()
        lookup.finish(0, "a", "a-model")
        runCurrent()

        assertEquals("b", selection.state.value?.providerId)
        assertEquals(listOf(model("b", "b-model")), selection.state.value?.models)
        assertNull(selection.state.value?.notice)
    }

    @Test
    fun `switching providers drops stale discovery success and leaves new discovery busy`() = runTest {
        val discovery = PendingModels()
        val saved = mutableListOf<Pair<String, List<KnownModel>>>()
        val selection = selection(fetch = discovery::request, saved = saved)
        selection.open("a")
        selection.discover("a")
        runCurrent()
        selection.open("b")
        runCurrent()
        assertFalse(selection.state.value!!.discovering)
        selection.discover("b")
        runCurrent()
        discovery.finish(0, "a", "old")
        runCurrent()

        assertTrue(saved.isEmpty())
        assertTrue(selection.state.value!!.discovering)
        assertNull(selection.state.value?.notice)
        assertEquals("b", selection.state.value?.providerId)

        discovery.finish(1, "b", "new")
        runCurrent()
        assertEquals(listOf("b" to listOf(model("b", "new"))), saved)
        assertEquals(listOf(model("b", "new")), selection.state.value?.models)
        assertFalse(selection.state.value!!.discovering)
    }

    @Test
    fun `same provider request token drops older failure and preserves the latest result`() = runTest {
        val discovery = PendingModels()
        val selection = selection(fetch = discovery::request)
        selection.open("a")
        selection.discover("a")
        runCurrent()
        selection.discover("a")
        runCurrent()
        discovery.fail(0)
        runCurrent()

        assertTrue(selection.state.value!!.discovering)
        assertNull(selection.state.value?.notice)

        discovery.finish(1, "a", "new")
        runCurrent()
        assertEquals(listOf(model("a", "new")), selection.state.value?.models)
        assertEquals(ProviderDetailNotice.Kind.DISCOVERED, selection.state.value?.notice?.kind)
        assertFalse(selection.state.value!!.discovering)
    }

    @Test
    fun `reopening the same provider does not revive a closed request`() = runTest {
        val discovery = PendingModels()
        val saved = mutableListOf<Pair<String, List<KnownModel>>>()
        val selection = selection(fetch = discovery::request, saved = saved)
        selection.open("a")
        selection.discover("a")
        runCurrent()
        selection.close("a")
        selection.open("a")
        runCurrent()
        discovery.finish(0, "a", "closed-request")
        runCurrent()

        assertTrue(saved.isEmpty())
        assertTrue(selection.state.value!!.models.isEmpty())
        assertNull(selection.state.value?.notice)
        assertFalse(selection.state.value!!.discovering)
    }

    @Test
    fun `an error from the current discovery clears busy and reports only its kind`() = runTest {
        val selection = selection(fetch = { throw IOException("sensitive diagnostic") })
        selection.open("a")
        selection.discover("a")
        runCurrent()

        assertEquals(ProviderDetailNotice.Kind.DISCOVERY_FAILED, selection.state.value?.notice?.kind)
        assertFalse(selection.state.value!!.discovering)
    }

    @Test
    fun `discovery unavailable clears busy without saving`() = runTest {
        val saved = mutableListOf<Pair<String, List<KnownModel>>>()
        val selection = selection(fetch = { null }, saved = saved)
        selection.open("a")
        selection.discover("a")
        runCurrent()

        assertTrue(saved.isEmpty())
        assertFalse(selection.state.value!!.discovering)
        assertEquals(ProviderDetailNotice.Kind.DISCOVERY_UNAVAILABLE, selection.state.value?.notice?.kind)
    }

    @Test
    fun `switching providers drops stale model edit and preserves active provider notices`() = runTest {
        val loader = PendingModels()
        val saved = mutableListOf<Pair<String, List<KnownModel>>>()
        val selection = selection(load = loader::request, saved = saved)

        selection.open("a")
        runCurrent()
        loader.finish(0, "a", "base-a")
        runCurrent()

        selection.editModels("a") { existing ->
            ModelEdit(existing + model("a", "stale-add"), ProviderDetailNotice(ProviderDetailNotice.Kind.MODEL_ADDED, "stale-add"))
        }
        runCurrent()

        selection.open("b")
        runCurrent()
        loader.finish(2, "b", "base-b")
        runCurrent()

        // Complete the stale edit lookup for "a"; it must not write or show notice on "b".
        loader.finish(1, "a", "base-a")
        runCurrent()
        assertTrue(saved.isEmpty())
        assertEquals("b", selection.state.value?.providerId)
        assertNull(selection.state.value?.notice)

        // Duplicate model on active provider reports MODEL_ALREADY_LISTED without writing.
        selection.editModels("b") { existing ->
            if (existing.any { it.modelId == "base-b" }) {
                ModelEdit(notice = ProviderDetailNotice(ProviderDetailNotice.Kind.MODEL_ALREADY_LISTED))
            } else {
                ModelEdit(existing + model("b", "base-b"))
            }
        }
        runCurrent()
        loader.finish(3, "b", "base-b")
        runCurrent()
        assertTrue(saved.isEmpty())
        assertEquals(ProviderDetailNotice.Kind.MODEL_ALREADY_LISTED, selection.state.value?.notice?.kind)

        // Adding a new model persists and reports MODEL_ADDED.
        selection.editModels("b") { existing ->
            ModelEdit(
                models = existing + model("b", "extra-b"),
                notice = ProviderDetailNotice(ProviderDetailNotice.Kind.MODEL_ADDED, modelId = "extra-b"),
            )
        }
        runCurrent()
        loader.finish(4, "b", "base-b")
        runCurrent()
        assertEquals(1, saved.size)
        assertEquals(listOf("base-b", "extra-b"), selection.state.value?.models?.map { it.modelId })
        assertEquals(ProviderDetailNotice.Kind.MODEL_ADDED, selection.state.value?.notice?.kind)
        assertEquals("extra-b", selection.state.value?.notice?.modelId)
    }

    private fun TestScope.selection(
        load: suspend (String) -> List<KnownModel> = { emptyList() },
        fetch: suspend (String) -> List<KnownModel>? = { emptyList() },
        saved: MutableList<Pair<String, List<KnownModel>>> = mutableListOf(),
    ) = ProviderModelSelection(
        scope = this,
        loadModels = load,
        fetchModels = fetch,
        saveModels = { id, models -> saved += id to models },
        onModelsSaved = {},
    )

    private class PendingModels {
        // An adapter may deliver a callback after cancellation.
        private val requests = mutableListOf<Continuation<List<KnownModel>>>()

        suspend fun request(@Suppress("UNUSED_PARAMETER") providerId: String): List<KnownModel> =
            suspendCoroutine { requests += it }

        fun finish(index: Int, providerId: String, id: String) = requests[index].resume(listOf(model(providerId, id)))

        fun fail(index: Int) = requests[index].resumeWithException(IOException("sensitive diagnostic"))
    }

    companion object {
        private fun model(providerId: String, id: String) = KnownModel(providerId, id, id)
    }
}
