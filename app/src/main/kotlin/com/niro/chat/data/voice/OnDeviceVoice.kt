package com.niro.chat.data.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.content.ContextCompat
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

private fun Context.hasMicrophonePermission(): Boolean =
    ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

/**
 * Platform speech recognizer.
 *
 * `SpeechRecognizer` must be created and driven from the main thread, so callers invoke [start] and
 * [stop] from the UI main dispatcher. The permission is checked here as well as in the overlay: this
 * class refuses before it opens a session even if a caller forgot the UI gate.
 */
class SystemSpeechToText(private val context: Context) : SpeechToText {

    private var recognizer: SpeechRecognizer? = null

    override val available: Boolean get() = SpeechRecognizer.isRecognitionAvailable(context)

    override fun start(
        onPartial: (String) -> Unit,
        onFinal: (String) -> Unit,
        onFailure: (VoiceError) -> Unit,
    ): Result<Unit> {
        if (!context.hasMicrophonePermission()) {
            return Result.failure(IllegalStateException(VoiceError.MicrophonePermissionMissing.message))
        }
        if (!available) {
            return Result.failure(IllegalStateException(VoiceError.RecognizerUnavailable.message))
        }
        val engine = recognizer ?: SpeechRecognizer.createSpeechRecognizer(context).also { recognizer = it }
        engine.setRecognitionListener(
            object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) = Unit
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() = Unit

                override fun onError(error: Int) {
                    onFailure(errorFor(error))
                }

                override fun onResults(results: Bundle?) {
                    val text = results.bestResult()
                    if (text.isBlank()) onFailure(VoiceError.Transcription("no speech was recognised")) else onFinal(text)
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    partialResults.bestResult().takeIf { it.isNotBlank() }?.let(onPartial)
                }

                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            },
        )
        return runCatching {
            engine.startListening(
                Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
                },
            )
        }
    }

    override fun stop() {
        runCatching { recognizer?.stopListening() }
    }

    override fun cancel() {
        runCatching { recognizer?.cancel() }
    }

    override fun destroy() {
        runCatching { recognizer?.destroy() }
        recognizer = null
    }

    private fun Bundle?.bestResult(): String =
        this?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty().trim()

    private fun errorFor(code: Int): VoiceError = when (code) {
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> VoiceError.MicrophonePermissionMissing
        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
            VoiceError.RecognizerUnavailable
        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
            VoiceError.Transcription("no speech was recognised")
        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
            VoiceError.Transcription("the recognition service could not be reached")
        else -> VoiceError.Transcription("speech recognition error $code")
    }
}

/**
 * Platform text to speech. The engine initializes asynchronously; [speak] waits briefly and fails with
 * a readable message instead of silently doing nothing when the device has no engine or voice data.
 */
class SystemTextSpeaker(context: Context) : TextSpeaker {

    override val name: String = "device"

    private val initialized = CompletableDeferred<Boolean>()
    private val engine: TextToSpeech = TextToSpeech(context.applicationContext) { status ->
        initialized.complete(status == TextToSpeech.SUCCESS)
    }

    override suspend fun speak(text: String): Result<Unit> {
        val ready = withTimeoutOrNull(INIT_TIMEOUT_MS) { initialized.await() }
            ?: return Result.failure(IllegalStateException("text to speech did not initialise"))
        if (!ready) return Result.failure(IllegalStateException(VoiceError.SpeechUnavailable.message))
        val language = engine.setLanguage(Locale.getDefault())
        if (language == TextToSpeech.LANG_MISSING_DATA || language == TextToSpeech.LANG_NOT_SUPPORTED) {
            return Result.failure(IllegalStateException("this device has no voice for the current language"))
        }
        return suspendCancellableCoroutine { continuation ->
            val utteranceId = UUID.randomUUID().toString()
            engine.setOnUtteranceProgressListener(
                object : UtteranceProgressListener() {
                    override fun onStart(id: String?) = Unit

                    override fun onDone(id: String?) {
                        if (continuation.isActive) continuation.resume(Result.success(Unit))
                    }

                    @Deprecated("Deprecated by the platform, still called on older engines")
                    override fun onError(id: String?) {
                        if (continuation.isActive) {
                            continuation.resume(Result.failure(IllegalStateException("speech could not be played")))
                        }
                    }

                    override fun onError(id: String?, errorCode: Int) =
                        onError(id)

                    override fun onStop(id: String?, interrupted: Boolean) {
                        if (continuation.isActive) continuation.resume(Result.success(Unit))
                    }
                },
            )
            val queued = engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
            if (queued != TextToSpeech.SUCCESS && continuation.isActive) {
                continuation.resume(Result.failure(IllegalStateException("speech could not be started")))
            }
        }
    }

    override fun stop() {
        runCatching { engine.stop() }
    }

    override fun release() {
        runCatching { engine.stop() }
        runCatching { engine.shutdown() }
    }

    private companion object {
        const val INIT_TIMEOUT_MS = 6_000L
    }
}

/**
 * 16 kHz mono PCM16 capture for the Whisper path, written as a WAV on stop.
 *
 * Nothing starts until [start] is called, the permission is checked on every start, and the recording
 * is capped at two minutes. The read loop runs on its own thread; [stop] unblocks it by stopping the
 * recorder rather than waiting for a buffer to fill.
 */
class AudioRecordRecorder(private val context: Context) : AudioClipRecorder {

    private val pcm = ByteArrayOutputStream()
    private var record: AudioRecord? = null
    private var worker: Thread? = null

    @Volatile
    private var capturing = false

    @SuppressLint("MissingPermission")
    override fun start(): Result<Unit> {
        if (record != null || capturing) return Result.failure(IllegalStateException("a recording is already running"))
        if (!context.hasMicrophonePermission()) {
            return Result.failure(IllegalStateException(VoiceError.MicrophonePermissionMissing.message))
        }
        val minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE_HZ, CHANNEL, ENCODING)
        if (minBuffer <= 0) {
            return Result.failure(IllegalStateException("this device cannot record 16 kHz mono audio"))
        }
        val engine = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE_HZ,
                CHANNEL,
                ENCODING,
                maxOf(minBuffer * 2, BUFFER_BYTES),
            )
        }.getOrElse { return Result.failure(it) }
        if (engine.state != AudioRecord.STATE_INITIALIZED) {
            engine.release()
            return Result.failure(IllegalStateException("the microphone could not be opened"))
        }
        return runCatching {
            pcm.reset()
            engine.startRecording()
            if (engine.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                engine.release()
                error("the microphone did not start recording")
            }
            record = engine
            capturing = true
            worker = Thread(
                {
                    val buffer = ByteArray(BUFFER_BYTES)
                    while (capturing && pcm.size() < MAX_PCM_BYTES) {
                        val read = runCatching { engine.read(buffer, 0, buffer.size) }.getOrDefault(-1)
                        if (read <= 0) break
                        synchronized(pcm) { pcm.write(buffer, 0, read) }
                    }
                },
                "niro-voice-capture",
            ).apply {
                isDaemon = true
                start()
            }
        }
    }

    override fun stop(): Result<ByteArray> {
        val engine = record ?: return Result.failure(IllegalStateException("no recording is running"))
        capturing = false
        runCatching { engine.stop() }
        worker?.join(STOP_JOIN_MS)
        worker = null
        record = null
        val samples = synchronized(pcm) { pcm.toByteArray() }
        runCatching { engine.release() }
        if (samples.isEmpty()) return Result.failure(IllegalStateException("no audio was recorded"))
        return Result.success(wav(samples))
    }

    override fun cancel() {
        capturing = false
        record?.let { engine ->
            runCatching { engine.stop() }
            runCatching { engine.release() }
        }
        record = null
        worker?.join(STOP_JOIN_MS)
        worker = null
        synchronized(pcm) { pcm.reset() }
    }

    private fun wav(samples: ByteArray): ByteArray {
        val output = ByteArrayOutputStream(WAV_HEADER_BYTES + samples.size)
        output.write("RIFF".toByteArray(Charsets.US_ASCII))
        writeIntLe(output, 36 + samples.size)
        output.write("WAVE".toByteArray(Charsets.US_ASCII))
        output.write("fmt ".toByteArray(Charsets.US_ASCII))
        writeIntLe(output, 16)
        writeShortLe(output, 1)
        writeShortLe(output, 1)
        writeIntLe(output, SAMPLE_RATE_HZ)
        writeIntLe(output, SAMPLE_RATE_HZ * 2)
        writeShortLe(output, 2)
        writeShortLe(output, 16)
        output.write("data".toByteArray(Charsets.US_ASCII))
        writeIntLe(output, samples.size)
        output.write(samples)
        return output.toByteArray()
    }

    private fun writeIntLe(output: ByteArrayOutputStream, value: Int) {
        output.write(value and 0xff)
        output.write((value ushr 8) and 0xff)
        output.write((value ushr 16) and 0xff)
        output.write((value ushr 24) and 0xff)
    }

    private fun writeShortLe(output: ByteArrayOutputStream, value: Int) {
        output.write(value and 0xff)
        output.write((value ushr 8) and 0xff)
    }

    private companion object {
        const val SAMPLE_RATE_HZ = 16_000
        const val CHANNEL = AudioFormat.CHANNEL_IN_MONO
        const val ENCODING = AudioFormat.ENCODING_PCM_16BIT
        const val BUFFER_BYTES = 8_192
        const val MAX_PCM_BYTES = SAMPLE_RATE_HZ * 2 * 120
        const val WAV_HEADER_BYTES = 44
        const val STOP_JOIN_MS = 2_000L
    }
}

/** Plays an encoded clip from a private cache file and suspends until it finishes or fails. */
class MediaPlayerClipPlayer(private val cacheDir: File) : AudioClipPlayer {

    private var player: MediaPlayer? = null
    private var currentFile: File? = null

    override suspend fun play(bytes: ByteArray): Result<Unit> {
        if (bytes.isEmpty()) return Result.failure(IllegalStateException("no audio to play"))
        if (!cacheDir.isDirectory && !cacheDir.mkdirs()) {
            return Result.failure(IllegalStateException("the voice cache directory is not writable"))
        }
        val file = File(cacheDir, "voice-${UUID.randomUUID()}.mp3")
        return try {
            file.writeBytes(bytes)
            suspendCancellableCoroutine { continuation ->
                val finished = AtomicBoolean(false)
                fun finish(result: Result<Unit>) {
                    if (!finished.compareAndSet(false, true)) return
                    runCatching { player?.release() }
                    player = null
                    currentFile = null
                    file.delete()
                    if (continuation.isActive) continuation.resume(result)
                }
                val engine = MediaPlayer()
                player = engine
                currentFile = file
                engine.setOnCompletionListener { finish(Result.success(Unit)) }
                engine.setOnErrorListener { _, what, extra ->
                    finish(Result.failure(IllegalStateException("audio playback failed ($what/$extra)")))
                    true
                }
                engine.setDataSource(file.path)
                engine.prepare()
                engine.start()
                continuation.invokeOnCancellation {
                    runCatching { engine.stop() }
                    runCatching { engine.release() }
                    file.delete()
                    player = null
                    currentFile = null
                }
            }
        } catch (error: Exception) {
            file.delete()
            Result.failure(error)
        }
    }

    override fun stop() {
        runCatching { player?.stop() }
        runCatching { player?.release() }
        player = null
        currentFile?.delete()
        currentFile = null
    }
}
