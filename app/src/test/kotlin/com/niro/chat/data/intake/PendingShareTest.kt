package com.niro.chat.data.intake

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Share intake rules that used to be nobody's job: exactly once, replay-proof, rotation-safe.
 *
 * Every case here is the pure part of [PendingShare]; the Intent overload only extracts the same
 * primitives and is covered by the Activity patch, not by this test.
 */
class PendingShareTest {

    private fun share() = PendingShare()

    private fun incoming(
        action: String?,
        text: String? = null,
        uris: List<String> = emptyList(),
        processText: String? = null,
        readOnly: Boolean = false,
    ) = IncomingIntent(
        action = action,
        mimeType = null,
        streamUris = uris,
        text = text,
        processText = processText,
        processTextReadOnly = readOnly,
    )

    @Test
    fun sharedTextLandsInTheDraftExactlyOnce() {
        val share = share()
        assertTrue(share.offer(incoming(ShareIntake.ACTION_SEND, text = "look at this")))

        val taken = share.take()
        assertEquals("look at this", taken!!.text)
        assertNull("a second collector must receive nothing", share.take())
        assertFalse(share.hasPending)
    }

    @Test
    fun moreThanTheCeilingKeepsTenAndSaysHowManyWereDropped() {
        val share = share()
        val uris = (1..12).map { "content://share/$it" }
        assertTrue(share.offer(incoming(ShareIntake.ACTION_SEND_MULTIPLE, uris = uris)))

        val taken = share.take()!!
        assertEquals(ShareIntake.MAX_ATTACHMENTS, taken.uris.size)
        assertEquals(1, taken.notices.size)
        assertTrue(taken.notices.single().contains("2 files were not added"))
    }

    @Test
    fun anEditableProcessTextReplacesTheDraftAndAReadOnlyOneAppends() {
        val editable = share()
        editable.offer(incoming(ShareIntake.ACTION_PROCESS_TEXT, processText = "translate me"))
        assertTrue(editable.take()!!.replaceDraft)

        val readOnly = share()
        readOnly.offer(incoming(ShareIntake.ACTION_PROCESS_TEXT, processText = "quote me", readOnly = true))
        assertFalse(readOnly.take()!!.replaceDraft)
    }

    @Test
    fun theSameIntentReplayedByARecreatedActivityIsIgnored() {
        val share = share()
        val intentional = incoming(ShareIntake.ACTION_SEND, text = "once")
        assertTrue(share.offer(intentional))
        share.take()

        assertFalse("rotation replays the original intent, it is not a second share", share.offer(intentional))
        assertNull(share.take())

        assertTrue(share.offer(incoming(ShareIntake.ACTION_SEND, text = "a new share")))
    }

    @Test
    fun anUnconsumedShareSurvivesRotationThroughEncodeAndRestore() {
        val share = share()
        share.offer(incoming(ShareIntake.ACTION_SEND, text = "keep me", uris = listOf("content://share/1")))

        val restored = share().apply { restore(share.encode()) }

        val taken = restored.take()!!
        assertEquals("keep me", taken.text)
        assertEquals(listOf("content://share/1"), taken.uris)
    }

    @Test
    fun theHandledFingerprintSurvivesProcessDeathSoNothingIsStagedTwice() {
        val share = share()
        val intentional = incoming(ShareIntake.ACTION_SEND, text = "already staged")
        share.offer(intentional)
        share.take()

        val restored = share().apply { restore(share.encode()) }

        assertFalse(restored.offer(intentional))
        assertNull(restored.take())
    }

    @Test
    fun aLauncherIntentIsNotAShareAndSaysNothing() {
        val share = share()
        assertFalse(share.offer(incoming(ShareIntake.ACTION_MAIN)))
        assertFalse(share.offer(incoming(null)))
        assertFalse(share.hasPending)
    }

    @Test
    fun anEmptySelectionIsReportedInsteadOfSilentlyDropped() {
        val share = share()
        assertTrue(share.offer(incoming(ShareIntake.ACTION_PROCESS_TEXT, processText = "   ")))

        val taken = share.take()!!
        assertNull(taken.text)
        assertEquals(1, taken.notices.size)
    }

    @Test
    fun aCorruptSavedStateIsIgnoredRatherThanCrashing() {
        val share = share()
        share.restore("not json at all")
        assertFalse(share.hasPending)
    }
}
