package com.niro.chat.ui.settings

import com.niro.chat.data.rag.RagSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The RAG screen's contract is one sentence plus a save rule; both are pure. */
class RagSettingsScreenTest {

    private val valid = RagSettings(
        enabled = true,
        endpoint = "https://api.openai.com/v1/embeddings",
        model = "text-embedding-3-small",
        credentialId = "embeddings",
    )

    @Test
    fun `off never claims vectors exist`() {
        val line = ragStatusLine(RagSettings())
        assertTrue(line.contains("off"))
        assertTrue(line.contains("keyword"))
    }

    @Test
    fun `enabled and valid names the model and endpoint`() {
        val line = ragStatusLine(valid)
        assertTrue(line.contains("text-embedding-3-small"))
        assertTrue(line.contains("api.openai.com"))
        assertFalse(line.contains("not usable"))
    }

    @Test
    fun `enabled but broken says so instead of looking ready`() {
        val broken = valid.copy(endpoint = "http://example.com/embeddings")
        val line = ragStatusLine(broken)
        assertTrue(line.contains("not usable"))
        assertTrue(line.contains("loopback"))
    }

    @Test
    fun `an off config may be saved with any text, an on one must validate`() {
        val offBroken = RagSettings(enabled = false, endpoint = "not a url")
        assertTrue(canSaveRagSettings(offBroken))
        assertFalse(canSaveRagSettings(offBroken.copy(enabled = true)))
        assertTrue(canSaveRagSettings(valid))
    }

    @Test
    fun `blank fields are refused while enabled`() {
        assertFalse(canSaveRagSettings(valid.copy(model = "")))
        assertFalse(canSaveRagSettings(valid.copy(credentialId = "")))
        assertFalse(canSaveRagSettings(valid.copy(endpoint = "")))
    }

    @Test
    fun `plain http stays allowed only for loopback`() {
        assertTrue(canSaveRagSettings(valid.copy(endpoint = "http://127.0.0.1:8080/embeddings")))
        assertFalse(canSaveRagSettings(valid.copy(endpoint = "http://10.0.0.5/embeddings")))
    }

    @Test
    fun `rag editor isolates draft from saved and reports rejected writes honestly`() {
        val initial = RagSettings(enabled = false)
        var state = RagEditorState(initial)
        assertFalse(state.hasUnsavedChanges)

        state = state.edit(valid.copy(endpoint = "http://remote.invalid/embeddings"))
        assertTrue(state.hasUnsavedChanges)
        assertEquals(initial, state.saved)
        assertTrue(state.draftProblem != null)

        var saveCalled = false
        val afterInvalidSave = state.save {
            saveCalled = true
            true
        }
        assertFalse(saveCalled)
        assertEquals(initial, afterInvalidSave.saved)
        assertNull(afterInvalidSave.result)

        val validState = state.edit(valid)
        val rejected = validState.save { false }
        assertEquals(initial, rejected.saved)
        assertEquals(valid, rejected.draft)
        assertTrue(rejected.hasUnsavedChanges)
        assertEquals(RagSaveResult.REJECTED, rejected.result)

        val accepted = rejected.save { true }
        assertEquals(valid, accepted.saved)
        assertEquals(valid, accepted.draft)
        assertFalse(accepted.hasUnsavedChanges)
        assertEquals(RagSaveResult.SAVED, accepted.result)
    }
}
