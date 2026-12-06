package com.niro.chat.data.modes

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GenerationModesTest {

    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun `fast mode adds no instruction at all`() {
        assertEquals("", modeInstructions(ModeSelection(ComposerMode.FAST.id, ThinkingEffort.HIGH.id)))
    }

    @Test
    fun `every other mode names its own behaviour and the effort`() {
        ComposerMode.entries.filter { it != ComposerMode.FAST }.forEach { mode ->
            val text = modeInstructions(ModeSelection(mode.id, ThinkingEffort.LOW.id))
            assertTrue(text.isNotBlank())
            assertTrue(text.contains("Reasoning effort: low"))
        }
        assertTrue(modeInstructions(ModeSelection(ComposerMode.RESEARCH.id, ThinkingEffort.LOW.id)).contains("cite"))
        assertTrue(modeInstructions(ModeSelection(ComposerMode.AGENT.id, ThinkingEffort.LOW.id)).contains("tools"))
    }

    @Test
    fun `unknown ids fall back instead of failing`() {
        assertEquals(ComposerMode.FAST, ComposerMode.fromId("nope"))
        assertEquals(ThinkingEffort.MEDIUM, ThinkingEffort.fromId(null))
        assertEquals(ThinkingEffort.MAX, ThinkingEffort.fromId("max"))
        assertEquals(4, ComposerMode.ordered.size)
        assertEquals(5, ThinkingEffort.ordered.size)
        assertTrue(modeInstructions(ModeSelection(ComposerMode.THINKING.id, ThinkingEffort.MAX.id)).contains("Reasoning effort: max"))
    }

    @Test
    fun `selection persists across store instances`() {
        val file = File(temporary.newFolder(), "modes.json")
        val store = GenerationModeStore(file)
        assertEquals(ModeSelection.DEFAULT, store.state.value)

        store.save(ModeSelection(ComposerMode.RESEARCH.id, ThinkingEffort.HIGH.id))
        val reopened = GenerationModeStore(file)
        assertEquals(ComposerMode.RESEARCH, reopened.state.value.composerMode)
        assertEquals(ThinkingEffort.HIGH, reopened.state.value.thinkingEffort)
    }

    @Test
    fun `a corrupted file falls back to the default`() {
        val folder = temporary.newFolder()
        val file = File(folder, "modes.json")
        file.writeText("{not json")
        assertEquals(ModeSelection.DEFAULT, GenerationModeStore(file).state.value)
    }
}
