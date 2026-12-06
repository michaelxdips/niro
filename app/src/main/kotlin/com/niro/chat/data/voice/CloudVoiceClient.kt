package com.niro.chat.data.voice

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * BYOK Whisper transcription. Disabled until the host wires it and the user stores a key.
 *
 * The key is read from a supplier on every call and never held in a field, so rotating or removing it
 * takes effect on the next request. The URL is revalidated here as https, redirects are not followed,
 * and a non-2xx response is reported by status code only: an error body can echo the prompt.
 */
class WhisperTranscriber(
    private val endpoint: () -> String,
    private val model: () -> String,
    private val secret: () -> String?,
    private val language: () -> String? = { null },
) : AudioTranscriber {

    override fun transcribe(wav: ByteArray): Result<String> = runCatching {
        if (wav.isEmpty()) error("no audio was recorded")
        val url = VoiceEndpoints.join(endpoint(), "audio/transcriptions")
            ?: error("the Whisper endpoint must be an https URL")
        val token = secret() ?: error("no Whisper credential is configured")
        val boundary = "----niro${UUID.randomUUID()}"
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            instanceFollowRedirects = false
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = TRANSCRIBE_TIMEOUT_MS
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            setRequestProperty("Accept", "application/json")
        }
        try {
            connection.outputStream.use { out ->
                writeField(out, boundary, "model", model())
                language()?.takeIf { it.isNotBlank() }?.let { writeField(out, boundary, "language", it) }
                writeField(out, boundary, "response_format", "json")
                writeFile(out, boundary, "file", "audio.wav", "audio/wav", wav)
                out.write("--$boundary--\r\n".toByteArray(StandardCharsets.UTF_8))
            }
            val code = connection.responseCode
            if (code !in 200..299) {
                connection.errorStream?.close()
                error("the speech service answered HTTP $code")
            }
            val body = connection.inputStream.use { readLimited(it, MAX_TRANSCRIPTION_BYTES) }
                .toString(StandardCharsets.UTF_8)
            val contentType = connection.contentType.orEmpty()
            val text = if (contentType.startsWith("text/plain", ignoreCase = true)) {
                body.trim()
            } else {
                runCatching {
                    Json.parseToJsonElement(body).jsonObject["text"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                }.getOrElse { error("the speech service returned an unreadable response") }
            }
            if (text.isEmpty()) error("the speech service returned no text")
            text
        } finally {
            runCatching { connection.disconnect() }
        }
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 20_000
        const val TRANSCRIBE_TIMEOUT_MS = 120_000
        const val MAX_TRANSCRIPTION_BYTES = 256 * 1024
    }
}

/** BYOK text to speech. Returns encoded audio bytes; playback is [AudioClipPlayer]'s job. */
class CloudSpeechSynthesizer(
    private val endpoint: () -> String,
    private val model: () -> String,
    private val voice: () -> String,
    private val secret: () -> String?,
) {

    fun synthesize(text: String): Result<ByteArray> = runCatching {
        if (text.isBlank()) error("nothing to speak")
        val url = VoiceEndpoints.join(endpoint(), "audio/speech")
            ?: error("the speech endpoint must be an https URL")
        val token = secret() ?: error("no speech credential is configured")
        val body = buildJsonObject {
            put("model", model())
            put("input", text)
            put("voice", voice())
            put("response_format", "mp3")
        }.toString()

        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            instanceFollowRedirects = false
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = SYNTHESIZE_TIMEOUT_MS
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "audio/mpeg")
        }
        try {
            connection.outputStream.use { it.write(body.toByteArray(StandardCharsets.UTF_8)) }
            val code = connection.responseCode
            if (code !in 200..299) {
                connection.errorStream?.close()
                error("the speech service answered HTTP $code")
            }
            val audio = connection.inputStream.use { readLimited(it, MAX_AUDIO_BYTES) }
            if (audio.isEmpty()) error("the speech service returned no audio")
            audio
        } finally {
            runCatching { connection.disconnect() }
        }
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 20_000
        const val SYNTHESIZE_TIMEOUT_MS = 120_000
        const val MAX_AUDIO_BYTES = 20 * 1024 * 1024
    }
}

/** Composes the cloud synthesizer with a player, so the controller only sees [TextSpeaker]. */
class CloudTextSpeaker(
    private val synthesizer: CloudSpeechSynthesizer,
    private val player: AudioClipPlayer,
) : TextSpeaker {

    override val name: String = "cloud"

    override suspend fun speak(text: String): Result<Unit> =
        withContext(Dispatchers.IO) { synthesizer.synthesize(text) }.fold(
            onSuccess = { audio -> player.play(audio) },
            onFailure = { Result.failure(it) },
        )

    override fun stop() = player.stop()
}

private fun writeField(out: OutputStream, boundary: String, name: String, value: String) {
    out.write(
        (
            "--$boundary\r\n" +
                "Content-Disposition: form-data; name=\"$name\"\r\n" +
                "Content-Type: text/plain; charset=utf-8\r\n\r\n"
            ).toByteArray(StandardCharsets.UTF_8),
    )
    out.write(value.toByteArray(StandardCharsets.UTF_8))
    out.write("\r\n".toByteArray(StandardCharsets.UTF_8))
}

private fun writeFile(
    out: OutputStream,
    boundary: String,
    name: String,
    fileName: String,
    contentType: String,
    bytes: ByteArray,
) {
    out.write(
        (
            "--$boundary\r\n" +
                "Content-Disposition: form-data; name=\"$name\"; filename=\"$fileName\"\r\n" +
                "Content-Type: $contentType\r\n\r\n"
            ).toByteArray(StandardCharsets.UTF_8),
    )
    out.write(bytes)
    out.write("\r\n".toByteArray(StandardCharsets.UTF_8))
}

private fun readLimited(stream: InputStream, maxBytes: Int): ByteArray {
    val output = ByteArrayOutputStream()
    val chunk = ByteArray(16 * 1024)
    while (true) {
        val read = stream.read(chunk)
        if (read < 0) break
        if (output.size() + read > maxBytes) throw IOException("response is larger than $maxBytes bytes")
        output.write(chunk, 0, read)
    }
    return output.toByteArray()
}
