package com.niro.chat.data.media

import com.niro.chat.data.attachment.AttachmentKind
import com.niro.chat.data.attachment.AttachmentStager
import com.niro.chat.data.attachment.AttachmentStore
import com.niro.chat.data.attachment.ImageDownscaler
import com.niro.tool.builtin.Sandbox
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Which picked file needs a picker before it can be staged, and what a picker's output does to the
 * existing attachment pipeline.
 */
class MediaIntakeTest {

    @get:Rule
    val temporary = TemporaryFolder()

    private fun stager(): AttachmentStager {
        val store = AttachmentStore(File(temporary.root, "attachments"))
        val sandbox = Sandbox.under(temporary.root)
        val identity: (ByteArray, String) -> Result<ImageDownscaler.Result> = { bytes, mime ->
            Result.success(ImageDownscaler.Result(bytes, mime))
        }
        return AttachmentStager(store, sandbox, identity)
    }

    @Test
    fun aPdfOpensThePagePickerByExtensionAndByDeclaredType() {
        assertEquals(MediaIntakeRoute.PDF_PAGES, MediaIntake.routeFor("Report.PDF", null))
        assertEquals(
            MediaIntakeRoute.PDF_PAGES,
            MediaIntake.routeFor("download", "application/pdf"),
        )
    }

    @Test
    fun aVideoOpensTheFrameSlicerByExtensionAndByDeclaredType() {
        assertEquals(MediaIntakeRoute.VIDEO_FRAMES, MediaIntake.routeFor("clip.mp4", null))
        assertEquals(MediaIntakeRoute.VIDEO_FRAMES, MediaIntake.routeFor("capture.mkv", "application/octet-stream"))
        assertEquals(MediaIntakeRoute.VIDEO_FRAMES, MediaIntake.routeFor("recording", "video/quicktime"))
    }

    @Test
    fun everythingElseGoesStraightToTheStager() {
        assertEquals(MediaIntakeRoute.DIRECT, MediaIntake.routeFor("photo.jpg", "image/jpeg"))
        assertEquals(MediaIntakeRoute.DIRECT, MediaIntake.routeFor("notes.md", null))
        assertEquals(MediaIntakeRoute.DIRECT, MediaIntake.routeFor(null, null))
    }

    @Test
    fun renderedPagesBecomeOrdinaryChipsThroughTheSameStore() {
        val staged = stagePreparedMedia(
            stager(),
            listOf(
                PreparedMedia("page-1".toByteArray(), "image/png", "Report p1.png"),
                PreparedMedia("page-2".toByteArray(), "image/png", "Report p2.png"),
            ),
        )

        assertEquals(2, staged.added)
        assertNull(staged.failure)
        assertTrue(staged.staged.all { it.kind == AttachmentKind.IMAGE })
        assertNotNull(staged.staged.first().storedName)
        assertEquals("Report p1.png", staged.staged.first().displayName)
    }

    @Test
    fun oneRefusedFrameDoesNotDiscardTheFramesThatWorked() {
        val staged = stagePreparedMedia(
            stager(),
            listOf(
                PreparedMedia("frame".toByteArray(), "image/png", "clip f1.png"),
                PreparedMedia("junk".toByteArray(), "application/x-nonsense", "unreadable.zzz"),
            ),
        )

        assertEquals(1, staged.added)
        assertNotNull("the refused entry must be reported", staged.failure)
        assertTrue(staged.failure!!.contains("unsupported attachment type"))
    }

    @Test
    fun noPreparedMediaStagesNothing() {
        val staged = stagePreparedMedia(stager(), emptyList())
        assertEquals(0, staged.added)
        assertNull(staged.failure)
    }
}
