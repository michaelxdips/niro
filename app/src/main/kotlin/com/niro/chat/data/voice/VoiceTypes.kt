package com.niro.chat.data.voice

/** Which capture path a turn used. ON_DEVICE is the platform recognizer; WHISPER is the BYOK path. */
enum class VoiceMode { ON_DEVICE, WHISPER_BYOK }

enum class VoicePhase { IDLE, LISTENING, RECORDING, TRANSCRIBING, SPEAKING, ERROR }

/** A reason a voice action did not happen, with copy the UI can show unchanged. */
sealed interface VoiceError {
    val message: String

    data object MicrophonePermissionMissing : VoiceError {
        override val message: String = "Microphone permission is required"
    }

    data object RecognizerUnavailable : VoiceError {
        override val message: String = "Speech recognition is not available on this device"
    }

    data object SpeechUnavailable : VoiceError {
        override val message: String = "Text to speech is not available on this device"
    }

    data class Transcription(val detail: String) : VoiceError {
        override val message: String = "Transcription failed: $detail"
    }

    data class Capture(val detail: String) : VoiceError {
        override val message: String = "Could not record audio: $detail"
    }

    data class Playback(val detail: String) : VoiceError {
        override val message: String = "Playback failed: $detail"
    }
}

/**
 * One voice turn, as a value. Transitions are pure so the overlay can be tested without a microphone:
 * nothing here starts a capture, and the initial value is always idle.
 */
data class VoiceSessionState(
    val phase: VoicePhase = VoicePhase.IDLE,
    val mode: VoiceMode = VoiceMode.ON_DEVICE,
    val partialTranscript: String = "",
    val lastTranscript: String = "",
    val error: VoiceError? = null,
) {
    val isListening: Boolean get() = phase == VoicePhase.LISTENING || phase == VoicePhase.RECORDING

    fun listening(mode: VoiceMode): VoiceSessionState = copy(
        phase = if (mode == VoiceMode.WHISPER_BYOK) VoicePhase.RECORDING else VoicePhase.LISTENING,
        mode = mode,
        partialTranscript = "",
        error = null,
    )

    /** Partials are ignored unless a capture is actually running; a late callback cannot revive state. */
    fun partial(text: String): VoiceSessionState =
        if (isListening) copy(partialTranscript = text.take(MAX_TRANSCRIPT)) else this

    fun heard(text: String): VoiceSessionState = copy(
        phase = VoicePhase.IDLE,
        partialTranscript = "",
        lastTranscript = text.trim().take(MAX_TRANSCRIPT),
        error = null,
    )

    fun transcribing(): VoiceSessionState = copy(
        phase = VoicePhase.TRANSCRIBING,
        partialTranscript = "",
        error = null,
    )

    fun speaking(): VoiceSessionState = copy(phase = VoicePhase.SPEAKING, partialTranscript = "")

    fun idle(): VoiceSessionState = copy(phase = VoicePhase.IDLE, partialTranscript = "")

    fun failed(error: VoiceError): VoiceSessionState = copy(
        phase = VoicePhase.ERROR,
        partialTranscript = "",
        error = error,
    )

    fun dismissError(): VoiceSessionState =
        if (phase == VoicePhase.ERROR) copy(phase = VoicePhase.IDLE, error = null) else this

    companion object {
        const val MAX_TRANSCRIPT: Int = 8_000
    }
}

/** Platform speech recognizer. Implementations must check RECORD_AUDIO before opening a session. */
interface SpeechToText {
    val available: Boolean

    fun start(
        onPartial: (String) -> Unit,
        onFinal: (String) -> Unit,
        onFailure: (VoiceError) -> Unit,
    ): Result<Unit>

    fun stop()

    fun cancel()

    fun destroy()
}

/** Speaker used for the hands-free reply. Suspend so a cloud round trip and a local utterance act alike. */
interface TextSpeaker {
    val name: String

    suspend fun speak(text: String): Result<Unit>

    fun stop()

    /** Frees the engine. Default is [stop]; a platform engine overrides this with `shutdown`. */
    fun release() = stop()
}

/** Mono PCM capture for the BYOK path. Start is always explicit; stop returns a complete WAV. */
interface AudioClipRecorder {
    fun start(): Result<Unit>

    fun stop(): Result<ByteArray>

    fun cancel()
}

/** Turns recorded WAV bytes into text. Implementations read their own credential per call. */
fun interface AudioTranscriber {
    fun transcribe(wav: ByteArray): Result<String>
}

/** Plays a synthesized audio clip and is cancellable. */
interface AudioClipPlayer {
    suspend fun play(bytes: ByteArray): Result<Unit>

    fun stop()
}
