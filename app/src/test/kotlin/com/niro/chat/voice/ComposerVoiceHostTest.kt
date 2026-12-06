package com.niro.chat.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Voice in the composer: where a transcript goes, when an answer is read aloud, and what a closed
 * panel leaves behind.
 *
 * The platform halves (`SpeechRecognizer`, `TextToSpeech`, the permission dialog) are not exercised
 * here; this file pins the decisions those calls feed.
 */
class ComposerVoiceHostTest {

    @Test
    fun aTranscriptIsAppendedToWhatTheUserAlreadyTyped() {
        val outcome = voiceTranscriptOutcome(VoiceHostSettings(handsFreeSend = false), "draft:", "hello")

        assertEquals(VoiceTranscriptOutcome.Insert("draft: hello"), outcome)
    }

    @Test
    fun aTranscriptIntoAnEmptyDraftKeepsNoLeadingSeparator() {
        assertEquals(
            VoiceTranscriptOutcome.Insert("hello"),
            voiceTranscriptOutcome(VoiceHostSettings(), "", "  hello  "),
        )
        assertEquals(
            VoiceTranscriptOutcome.Insert("draft:\nhello"),
            voiceTranscriptOutcome(VoiceHostSettings(), "draft:\n", "hello"),
        )
    }

    @Test
    fun handsFreeSendTakesTheTranscriptAsTheWholeMessage() {
        assertEquals(
            VoiceTranscriptOutcome.Send("summarise the file"),
            voiceTranscriptOutcome(VoiceHostSettings(handsFreeSend = true), "ignored draft", "summarise the file"),
        )
    }

    @Test
    fun aBlankTranscriptChangesNothing() {
        assertNull(voiceTranscriptOutcome(VoiceHostSettings(), "draft", "   "))
        assertNull(voiceTranscriptOutcome(VoiceHostSettings(handsFreeSend = true), "draft", ""))
    }

    @Test
    fun theAnswerIsReadOnlyWhenTheUserAskedAndAVoiceTurnIsWaiting() {
        val on = VoiceHostSettings(readAnswers = true)
        val off = VoiceHostSettings(readAnswers = false)

        assertEquals("the answer", answerToSpeak(on, awaitingAnswer = true, answer = " the answer "))
        assertNull("nothing is spoken for a typed turn", answerToSpeak(on, awaitingAnswer = false, answer = "text"))
        assertNull("the switch is the user's", answerToSpeak(off, awaitingAnswer = true, answer = "text"))
        assertNull("an empty answer has nothing to say", answerToSpeak(on, awaitingAnswer = true, answer = "  "))
    }

    @Test
    fun thePanelStartsIdleAndClosesCleanly() {
        val session = ComposerVoiceSession()

        assertFalse("nothing opens, and therefore nothing records, from composition", session.open)
        session.openPanel(startListening = true)
        assertTrue(session.open)
        assertTrue("a granted permission asks for the first capture", session.startListeningOnOpen)
        session.startRequestHandled()
        assertFalse(session.startListeningOnOpen)

        session.transcriptSent()
        assertTrue(session.awaitingAnswer)
        session.close()
        assertFalse(session.open)
        assertFalse("closing drops the pending read-aloud", session.awaitingAnswer)
    }

    @Test
    fun theTwoSwitchesAreIndependent() {
        val session = ComposerVoiceSession()
        session.handsFreeSend = true
        assertTrue(session.settings.handsFreeSend)
        assertTrue(session.settings.readAnswers)

        session.readAnswers = false
        assertFalse(session.settings.readAnswers)
    }
}
