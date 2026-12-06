package com.niro.chat.data.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The voice surface must open idle, and no late callback may claim a capture that is not running. */
class VoiceSessionStateTest {

    @Test
    fun `a fresh state is idle and records nothing`() {
        val state = VoiceSessionState()

        assertEquals(VoicePhase.IDLE, state.phase)
        assertFalse(state.isListening)
        assertNull(state.error)
        assertEquals("", state.partialTranscript)
        assertEquals("", state.lastTranscript)
    }

    @Test
    fun `the on-device path listens and the whisper path records`() {
        val onDevice = VoiceSessionState().listening(VoiceMode.ON_DEVICE)
        assertEquals(VoicePhase.LISTENING, onDevice.phase)
        assertTrue(onDevice.isListening)

        val whisper = VoiceSessionState().listening(VoiceMode.WHISPER_BYOK)
        assertEquals(VoicePhase.RECORDING, whisper.phase)
        assertTrue(whisper.isListening)
        assertEquals(VoiceMode.WHISPER_BYOK, whisper.mode)
    }

    @Test
    fun `a partial from an idle surface is ignored`() {
        val idle = VoiceSessionState()

        assertEquals(idle, idle.partial("late result"))
    }

    @Test
    fun `partials are kept only while listening and are capped`() {
        val listening = VoiceSessionState().listening(VoiceMode.ON_DEVICE)
        val partial = listening.partial("hello")

        assertEquals("hello", partial.partialTranscript)
        val capped = listening.partial("x".repeat(VoiceSessionState.MAX_TRANSCRIPT + 50))
        assertEquals(VoiceSessionState.MAX_TRANSCRIPT, capped.partialTranscript.length)
    }

    @Test
    fun `a final transcript returns to idle, trims, and clears the partial`() {
        val heard = VoiceSessionState()
            .listening(VoiceMode.ON_DEVICE)
            .partial("hel")
            .heard("  hello world  ")

        assertEquals(VoicePhase.IDLE, heard.phase)
        assertEquals("hello world", heard.lastTranscript)
        assertEquals("", heard.partialTranscript)
        assertNull(heard.error)
    }

    @Test
    fun `transcribing clears partials and speaking returns to idle`() {
        val transcribing = VoiceSessionState().listening(VoiceMode.WHISPER_BYOK).partial("x").transcribing()

        assertEquals(VoicePhase.TRANSCRIBING, transcribing.phase)
        assertEquals("", transcribing.partialTranscript)
        assertEquals(VoicePhase.SPEAKING, transcribing.speaking().phase)
        assertEquals(VoicePhase.IDLE, transcribing.speaking().idle().phase)
    }

    @Test
    fun `a failure is visible with copy and dismissal returns to idle`() {
        val failed = VoiceSessionState().failed(VoiceError.MicrophonePermissionMissing)

        assertEquals(VoicePhase.ERROR, failed.phase)
        assertEquals("Microphone permission is required", failed.error?.message)

        val dismissed = failed.dismissError()
        assertEquals(VoicePhase.IDLE, dismissed.phase)
        assertNull(dismissed.error)
    }

    @Test
    fun `every error type carries a non blank message`() {
        val errors = listOf(
            VoiceError.MicrophonePermissionMissing,
            VoiceError.RecognizerUnavailable,
            VoiceError.SpeechUnavailable,
            VoiceError.Transcription("timeout"),
            VoiceError.Capture("no audio"),
            VoiceError.Playback("decoder"),
        )

        assertTrue(errors.all { it.message.isNotBlank() })
        assertTrue(errors.map { it.message }.toSet().size == errors.size)
    }
}
