package com.niro.chat.viewmodel

import com.niro.chat.data.attachment.AttachmentKind
import com.niro.chat.data.attachment.StagedAttachment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for Fix 1 (§14.3.5): single authoritative per-conversation draft & attachment
 * chip state shared across adaptive layouts, chat switches, rejected/accepted sends, and removal.
 */
class ChatDraftStoreTest {

    private fun imageAttachment(token: String, name: String = "photo.png") = StagedAttachment(
        kind = AttachmentKind.IMAGE,
        token = token,
        mimeType = "image/png",
        byteSize = 128L,
        sha256 = token,
        storedName = "$token.png",
        displayName = name,
        sandboxPath = null,
    )

    private fun documentAttachment(token: String, name: String = "notes.txt") = StagedAttachment(
        kind = AttachmentKind.DOCUMENT,
        token = token,
        mimeType = "text/plain",
        byteSize = 64L,
        sha256 = token,
        storedName = "$token.txt",
        displayName = name,
        sandboxPath = "inbox/${token.take(12)}-$name",
    )

    @Test
    fun `draft text and single attachment survive layout switches and deduplicate same token`() {
        val store = ChatDraftStore()
        val img = imageAttachment("sha-a1", "fixture.png")

        // 360dp compact: type initial draft and pick one file.
        store.updateText("conv-a", "Draf A 360")
        store.addStaged("conv-a", listOf(img))
        assertEquals("Draf A 360", store.draftFor("conv-a").text)
        assertEquals(listOf(img), store.draftFor("conv-a").staged)

        // 660dp rail: edit text; adding the same blob again keeps one chip.
        store.updateText("conv-a", "Draf A 360 edit 660")
        store.addStaged("conv-a", listOf(img))

        // Reading back at 1280dp and back at 360dp resolves the exact same store state.
        val snap = store.draftFor("conv-a")
        assertEquals("Draf A 360 edit 660", snap.text)
        assertEquals(1, snap.staged.size)
        assertEquals("fixture.png", snap.staged.single().displayName)
    }

    @Test
    fun `chat A and chat B drafts and attachments remain isolated across switches`() {
        val store = ChatDraftStore()
        val imgA = imageAttachment("sha-a", "a.png")
        val docB = documentAttachment("sha-b", "b.txt")

        store.updateText("conv-a", "Draft A")
        store.addStaged("conv-a", listOf(imgA))
        store.updateText("conv-b", "Draft B")
        store.addStaged("conv-b", listOf(docB))

        assertEquals("Draft A", store.draftFor("conv-a").text)
        assertEquals(listOf(imgA), store.draftFor("conv-a").staged)
        assertEquals("Draft B", store.draftFor("conv-b").text)
        assertEquals(listOf(docB), store.draftFor("conv-b").staged)
        assertEquals(listOf(docB), store.draftFor("conv-b").promptAdditions)

        // Acknowledging A leaves B intact.
        store.acknowledge("conv-a", token = 11L)
        assertEquals("", store.draftFor("conv-a").text)
        assertTrue(store.draftFor("conv-a").staged.isEmpty())
        assertEquals("Draft B", store.draftFor("conv-b").text)
        assertEquals(listOf(docB), store.draftFor("conv-b").staged)
    }

    @Test
    fun `new chat draft migrates on creation and rejected send preserves text and chip`() {
        val store = ChatDraftStore()
        val img = imageAttachment("sha-new", "capture.png")

        store.updateText(null, "Unsent question")
        store.addStaged(null, listOf(img))

        // Lazy conversation creation on first send moves the draft cleanly without dropping chips.
        store.migrateNewChatDraft("conv-created")
        assertEquals("", store.draftFor(null).text)
        assertEquals("Unsent question", store.draftFor("conv-created").text)
        assertEquals(listOf(img), store.draftFor("conv-created").staged)

        // Rejected send calls no acknowledge: draft and chip stay intact until admitted.
        assertEquals("Unsent question", store.draftFor("conv-created").text)
        assertEquals(1, store.draftFor("conv-created").staged.size)

        // Removing chip drops only that chip; accepting clears the conversation draft.
        store.removeStaged("conv-created", img)
        assertTrue(store.draftFor("conv-created").staged.isEmpty())

        store.addStaged("conv-created", listOf(img))
        store.acknowledge("conv-created", token = 42L)
        assertEquals("", store.draftFor("conv-created").text)
        assertTrue(store.draftFor("conv-created").staged.isEmpty())
    }
}
