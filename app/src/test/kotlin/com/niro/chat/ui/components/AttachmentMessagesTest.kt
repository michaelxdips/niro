package com.niro.chat.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The composer shows a rejection in the user's words, not the store's.
 *
 * The strings on the left are the ones the attachment store and stager actually produce; each one
 * reaching the composer unchanged reads like a stack trace.
 */
class AttachmentMessagesTest {

    @Test
    fun anUnsupportedTypeSaysWhatItMeans() {
        val message = AttachmentMessages.humanize("unsupported attachment type: application/x-nonsense")
        assertEquals("This file type cannot be attached.", message)
    }

    @Test
    fun aSizeCeilingAndAnEmptyFileSaySoInPlainWords() {
        assertEquals("This file is too large to attach.", AttachmentMessages.humanize("attachment is larger than 20971520 bytes"))
        assertEquals("This file is empty.", AttachmentMessages.humanize("attachment is empty"))
    }

    @Test
    fun anUnreadableProviderAndAFailedImagePrepareAreNamed() {
        assertEquals("This file could not be opened.", AttachmentMessages.humanize("the selected file could not be opened"))
        assertEquals("This image could not be prepared.", AttachmentMessages.humanize("image could not be downscaled"))
    }

    @Test
    fun aMissingStoredCopyIsReportedAsMissing() {
        val message = AttachmentMessages.humanize("image attachment has no stored copy")
        assertEquals("This attachment is missing from the device.", message)
    }

    @Test
    fun anUnknownReasonIsPassedThroughRatherThanFlattened() {
        val reason = "the sandbox refused inbox/x.pdf"
        assertEquals(reason, AttachmentMessages.humanize(reason))
    }

    @Test
    fun nothingIsEverSilentlySwallowed() {
        assertEquals(AttachmentMessages.FALLBACK, AttachmentMessages.humanize(null))
        assertEquals(AttachmentMessages.FALLBACK, AttachmentMessages.humanize("   "))
        assertFalse(AttachmentMessages.FALLBACK.isBlank())
    }
}
