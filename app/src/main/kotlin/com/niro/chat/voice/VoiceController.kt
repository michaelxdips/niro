package com.niro.chat.voice

import com.niro.chat.data.voice.AudioClipRecorder
import com.niro.chat.data.voice.AudioTranscriber
import com.niro.chat.data.voice.SpeechToText
import com.niro.chat.data.voice.TextSpeaker
import com.niro.chat.data.voice.VoiceError
import com.niro.chat.data.voice.VoiceMode
import com.niro.chat.data.voice.VoicePhase
import com.niro.chat.data.voice.VoiceSessionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * State holder for one voice surface.
 *
 * Rules it enforces, all testable through [VoiceSessionState]:
 * - capture starts only from [startListening]; constructing this class records nothing;
 * - a capture cannot be started twice, and a late partial from the platform cannot revive an idle
 *   state because [VoiceSessionState.partial] ignores it;
 * - the Whisper path is used only when [whisperActive] says the user configured and selected it;
 * - every failure becomes a [VoiceError] the overlay renders, never a silent no-op.
 *
 * Platform calls are expected on the main dispatcher: `SpeechRecognizer` and `TextToSpeech` both
 * require it. Heavy work (WAV finalize, HTTP, MediaPlayer stop) is dispatched to IO explicitly.
 */
class VoiceController(
    private val speech: SpeechToText,
    private val recorder: AudioClipRecorder,
    private val transcriber: AudioTranscriber,
    private val deviceSpeaker: TextSpeaker,
    private val cloudSpeaker: TextSpeaker?,
    private val whisperActive: () -> Boolean,
    private val cloudTtsActive: () -> Boolean,
    private val scope: CoroutineScope,
) {

    private val _state = MutableStateFlow(VoiceSessionState(mode = initialMode()))
    val state: StateFlow<VoiceSessionState> = _state.asStateFlow()

    private var finalCallback: ((String) -> Unit)? = null
    private var captureJob: Job? = null
    private var speakJob: Job? = null

    fun startListening(onFinalTranscript: (String) -> Unit) {
        val current = _state.value
        if (current.isListening || current.phase == VoicePhase.TRANSCRIBING) return
        finalCallback = onFinalTranscript

        if (whisperActive()) {
            _state.value = current.listening(VoiceMode.WHISPER_BYOK)
            recorder.start().onFailure { failure ->
                fail(VoiceError.Capture(failure.message ?: "the microphone could not start"))
            }
            return
        }

        _state.value = current.listening(VoiceMode.ON_DEVICE)
        speech.start(
            onPartial = { text -> _state.update { it.partial(text) } },
            onFinal = { text -> finishTranscript(text) },
            onFailure = { error -> if (_state.value.isListening) _state.update { it.failed(error) } },
        ).onFailure { failure -> fail(failure.toVoiceError()) }
    }

    fun stopListening() {
        when (_state.value.phase) {
            VoicePhase.RECORDING -> transcribeRecording()
            VoicePhase.LISTENING -> speech.stop()
            else -> Unit
        }
    }

    fun reportPermissionDenied() {
        _state.update { it.failed(VoiceError.MicrophonePermissionMissing) }
    }

    fun dismissError() {
        _state.update { it.dismissError() }
    }

    fun speak(text: String) {
        val spoken = text.trim().take(MAX_SPOKEN_CHARS)
        if (spoken.isEmpty()) return
        speakJob?.cancel()
        stopSpeaking()
        _state.update { it.speaking() }
        speakJob = scope.launch {
            val useCloud = cloudTtsActive()
            val speaker = if (useCloud) cloudSpeaker else deviceSpeaker
            if (speaker == null) {
                _state.update { it.failed(VoiceError.Playback("cloud text to speech is not configured")) }
                return@launch
            }
            speaker.speak(spoken).fold(
                onSuccess = { _state.update { it.idle() } },
                onFailure = { failure ->
                    _state.update {
                        it.failed(VoiceError.Playback(failure.message ?: "the reply could not be spoken"))
                    }
                },
            )
        }
    }

    fun stopSpeaking() {
        speakJob?.cancel()
        speakJob = null
        deviceSpeaker.stop()
        cloudSpeaker?.stop()
        _state.update { if (it.phase == VoicePhase.SPEAKING) it.idle() else it }
    }

    /** Releases engine handles. The owning screen calls this from `onDispose`. */
    fun release() {
        captureJob?.cancel()
        speakJob?.cancel()
        finalCallback = null
        runCatching { recorder.cancel() }
        runCatching { speech.cancel() }
        runCatching { speech.destroy() }
        runCatching { deviceSpeaker.release() }
        runCatching { cloudSpeaker?.release() }
        _state.value = VoiceSessionState(mode = initialMode())
    }

    private fun initialMode(): VoiceMode =
        if (runCatching { whisperActive() }.getOrDefault(false)) VoiceMode.WHISPER_BYOK else VoiceMode.ON_DEVICE

    private fun transcribeRecording() {
        _state.update { it.transcribing() }
        captureJob = scope.launch {
            val audio = withContext(Dispatchers.IO) { recorder.stop() }
            audio.fold(
                onSuccess = { wav ->
                    val transcript = withContext(Dispatchers.IO) { transcriber.transcribe(wav) }
                    transcript.fold(
                        onSuccess = { text -> finishTranscript(text) },
                        onFailure = { failure ->
                            _state.update {
                                it.failed(
                                    VoiceError.Transcription(failure.message ?: "the speech service refused"),
                                )
                            }
                        },
                    )
                },
                onFailure = { failure ->
                    _state.update { it.failed(VoiceError.Capture(failure.message ?: "no audio was recorded")) }
                },
            )
        }
    }

    private fun finishTranscript(text: String) {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) {
            _state.update { it.idle() }
            return
        }
        val callback = finalCallback
        finalCallback = null
        _state.update { it.heard(cleaned) }
        callback?.invoke(cleaned)
    }

    private fun fail(error: VoiceError) {
        _state.update { it.failed(error) }
    }

    private fun Throwable.toVoiceError(): VoiceError {
        val message = message.orEmpty()
        return when (message) {
            VoiceError.MicrophonePermissionMissing.message -> VoiceError.MicrophonePermissionMissing
            VoiceError.RecognizerUnavailable.message -> VoiceError.RecognizerUnavailable
            else -> VoiceError.Transcription(message.ifBlank { "speech recognition could not start" })
        }
    }

    private companion object {
        const val MAX_SPOKEN_CHARS = 8_000
    }
}
