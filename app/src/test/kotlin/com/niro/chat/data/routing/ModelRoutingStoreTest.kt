package com.niro.chat.data.routing

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Routing persistence: a valid policy round trips, an invalid one never replaces a working file, and
 * a corrupt file degrades to "no rules" instead of crashing the send path.
 */
class ModelRoutingStoreTest {

    @get:Rule
    val temporary = TemporaryFolder()

    private fun store(): Pair<ModelRoutingStore, File> {
        val file = File(temporary.root, "routing/rules.json")
        return ModelRoutingStore(file) to file
    }

    private fun policy() = RoutingPolicy(
        rules = listOf(
            RoutingRule(
                id = "long",
                title = "Long prompts",
                route = ModelRoute("openai", "gpt-large"),
                minPromptChars = 2000,
                priority = 10,
            ),
            RoutingRule(
                id = "summary",
                title = "Summaries",
                route = ModelRoute("groq", "llama-small"),
                keywords = listOf("summary", "ringkas"),
                priority = 5,
            ),
        ),
        defaultRoute = ModelRoute("deepseek", "chat"),
    )

    @Test
    fun `a saved policy round trips and still routes the same way`() {
        val (store, _) = store()
        val saved = policy()

        assertTrue(store.save(saved))
        val loaded = store.load()

        assertEquals(saved, loaded)
        assertEquals(
            "openai/gpt-large",
            ModelRouter.decide("a".repeat(2000), loaded)!!.route.label,
        )
        assertEquals(
            "groq/llama-small",
            ModelRouter.decide("please RINGKAS this", loaded)!!.route.label,
        )
        assertEquals("deepseek/chat", ModelRouter.decide("hello", loaded)!!.route.label)
    }

    @Test
    fun `an unwritten store loads an empty policy`() {
        val (store, _) = store()

        assertTrue(store.load().rules.isEmpty())
        assertEquals(null, store.load().defaultRoute)
    }

    @Test
    fun `an invalid policy is refused and the previous file is untouched`() {
        val (store, file) = store()
        assertTrue(store.save(policy()))
        val before = file.readText()

        val invalid = RoutingPolicy(
            rules = listOf(
                RoutingRule(id = "x", title = "no condition", route = ModelRoute("a", "b")),
            ),
        )

        assertFalse(store.save(invalid))
        assertEquals(before, file.readText())
    }

    @Test
    fun `a corrupt file loads an empty policy instead of throwing`() {
        val (store, file) = store()
        file.parentFile.mkdirs()
        file.writeText("[ not the shape ]")

        assertTrue(store.load().rules.isEmpty())
        assertEquals(null, store.load().defaultRoute)
    }

    @Test
    fun `clear removes the document`() {
        val (store, file) = store()
        assertTrue(store.save(policy()))

        assertTrue(store.clear())

        assertFalse(file.exists())
        assertTrue(store.load().rules.isEmpty())
    }
}
