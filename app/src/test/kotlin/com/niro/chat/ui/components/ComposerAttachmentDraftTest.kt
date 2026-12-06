package com.niro.chat.ui.components

import com.niro.chat.data.attachment.AttachmentKind
import com.niro.chat.data.attachment.StagedAttachment
import com.niro.chat.data.media.MediaIntakeRoute
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class ComposerAttachmentDraftTest {
    @Test
    fun `replayed acknowledgment leaves newly staged attachments and picker untouched`() {
        val pick = PendingMediaPick(File("private.pdf"), MediaIntakeRoute.PDF_PAGES, "private.pdf")
        val submitted = ComposerAttachmentDraft().addStaged(listOf(image)).acknowledge(4L)
        val retained = submitted.addStaged(listOf(document)).enqueue(pick)

        assertEquals(emptyList<StagedAttachment>(), submitted.staged)
        assertSame(retained, retained.acknowledge(4L))
        assertSame(retained, retained.acknowledge(null))
        assertEquals(listOf(document), retained.staged)
        assertSame(pick, retained.pendingPick)
        val cleared = retained.acknowledge(5L)
        assertEquals(emptyList<StagedAttachment>(), cleared.staged)
        assertEquals(emptyList<StagedAttachment>(), cleared.promptAdditions)
        assertSame(pick, cleared.pendingPick)
    }

    @Test
    fun `a consumed document prompt is not appended again when the composer reattaches`() {
        val draft = ComposerAttachmentDraft().addStaged(listOf(document, image))
        assertEquals(listOf(document), draft.promptAdditions)
        val retained = draft.consumePromptAdditions().addStaged(listOf(document))

        assertEquals(listOf(document, image), retained.staged)
        assertEquals(emptyList<StagedAttachment>(), retained.promptAdditions)
    }

    @Test
    fun `late dismiss for a completed picker does not drop the next pick`() {
        val first = PendingMediaPick(File("first.pdf"), MediaIntakeRoute.PDF_PAGES, "first.pdf")
        val second = PendingMediaPick(File("second.mp4"), MediaIntakeRoute.VIDEO_FRAMES, "second.mp4")
        val pending = ComposerAttachmentDraft().enqueue(first).enqueue(second)

        assertSame(first, pending.pendingPick)
        val afterFirst = pending.dismiss(first)
        assertSame(second, afterFirst.pendingPick)
        assertSame(afterFirst, afterFirst.dismiss(first))
        assertNull(afterFirst.dismiss(second).pendingPick)
    }

    private val image = StagedAttachment(AttachmentKind.IMAGE, "image", "image/jpeg", 3, "image", "image.jpg", "photo.jpg")
    private val document = StagedAttachment(
        AttachmentKind.DOCUMENT, "doc", "text/plain", 5, "doc", "document.txt", "note.txt", "inbox/doc-note.txt",
    )
}
