package com.niro.chat.data.voice

import android.content.Context
import com.niro.chat.security.SecureCredentialStore
import com.niro.data.database.security.CredentialRead

/**
 * Validation for the optional cloud voice endpoints.
 *
 * Both paths send a credential, so the endpoint is restricted to https with a real host, no userinfo
 * and no query string: a pasted URL with a token in it must never become the request URL. Pure, so the
 * rule is testable without a device.
 */
object VoiceEndpoints {

    fun normalizeBase(raw: String): String? {
        val trimmed = raw.trim().trimEnd('/')
        if (trimmed.isEmpty()) return null
        val uri = runCatching { java.net.URI(trimmed) }.getOrNull() ?: return null
        if (uri.scheme?.equals("https", ignoreCase = true) != true) return null
        if (uri.host.isNullOrBlank()) return null
        if (uri.userInfo != null) return null
        if (uri.query != null || uri.fragment != null) return null
        return trimmed
    }

    fun join(base: String, path: String): String? {
        val normalized = normalizeBase(base) ?: return null
        return "$normalized/${path.trimStart('/')}"
    }
}

/** State of one optional BYOK path. [configured] is false until enable + endpoint + key all exist. */
data class CloudVoiceSettings(
    val enabled: Boolean,
    val endpoint: String,
    val model: String,
    val credentialPresent: Boolean,
    val credentialReadable: Boolean,
) {
    val endpointValid: Boolean get() = VoiceEndpoints.normalizeBase(endpoint) != null

    val configured: Boolean get() = enabled && endpointValid && model.isNotBlank() && credentialReadable

    /** True when the user asked for this path but it cannot be used, so the UI can say why. */
    val misconfigured: Boolean get() = enabled && !configured
}

data class CloudSpeechSettings(
    val enabled: Boolean,
    val endpoint: String,
    val model: String,
    val voice: String,
    val credentialPresent: Boolean,
    val credentialReadable: Boolean,
) {
    val endpointValid: Boolean get() = VoiceEndpoints.normalizeBase(endpoint) != null

    val configured: Boolean get() =
        enabled && endpointValid && model.isNotBlank() && voice.isNotBlank() && credentialReadable

    val misconfigured: Boolean get() = enabled && !configured
}

/**
 * Non-secret voice preferences plus the only permitted door to the secrets.
 *
 * Endpoints, model and voice names are ordinary preferences. API keys are written and read through
 * [SecureCredentialStore] and never touch this class's preference file; [whisperSecret] and
 * [ttsSecret] are the only readers, and a broken record reads as absent instead of degrading.
 */
class VoiceSettingsStore(context: Context) {

    private val preferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val credentials = SecureCredentialStore(context)

    fun whisper(): CloudVoiceSettings = CloudVoiceSettings(
        enabled = preferences.getBoolean(WHISPER_ENABLED, false),
        endpoint = preferences.getString(WHISPER_ENDPOINT, null) ?: DEFAULT_WHISPER_ENDPOINT,
        model = preferences.getString(WHISPER_MODEL, null) ?: DEFAULT_WHISPER_MODEL,
        credentialPresent = credentials.contains(WHISPER_CREDENTIAL),
        credentialReadable = credentials.read(WHISPER_CREDENTIAL) is CredentialRead.Readable,
    )

    fun tts(): CloudSpeechSettings = CloudSpeechSettings(
        enabled = preferences.getBoolean(TTS_ENABLED, false),
        endpoint = preferences.getString(TTS_ENDPOINT, null) ?: DEFAULT_TTS_ENDPOINT,
        model = preferences.getString(TTS_MODEL, null) ?: DEFAULT_TTS_MODEL,
        voice = preferences.getString(TTS_VOICE, null) ?: DEFAULT_TTS_VOICE,
        credentialPresent = credentials.contains(TTS_CREDENTIAL),
        credentialReadable = credentials.read(TTS_CREDENTIAL) is CredentialRead.Readable,
    )

    /** Only call this to authenticate immediately; the value is never persisted or logged by the app. */
    fun whisperSecret(): String? = (credentials.read(WHISPER_CREDENTIAL) as? CredentialRead.Readable)?.value

    fun ttsSecret(): String? = (credentials.read(TTS_CREDENTIAL) as? CredentialRead.Readable)?.value

    /** `null` removes the key. An empty string is treated as removal too, never as a stored secret. */
    fun setWhisperKey(secret: String?) {
        if (secret.isNullOrBlank()) credentials.remove(WHISPER_CREDENTIAL) else credentials.put(WHISPER_CREDENTIAL, secret)
    }

    fun setTtsKey(secret: String?) {
        if (secret.isNullOrBlank()) credentials.remove(TTS_CREDENTIAL) else credentials.put(TTS_CREDENTIAL, secret)
    }

    fun setWhisperEnabled(enabled: Boolean) = preferences.edit().putBoolean(WHISPER_ENABLED, enabled).apply()

    fun setWhisperEndpoint(endpoint: String) = preferences.edit().putString(WHISPER_ENDPOINT, endpoint.trim()).apply()

    fun setWhisperModel(model: String) = preferences.edit().putString(WHISPER_MODEL, model.trim()).apply()

    fun setTtsEnabled(enabled: Boolean) = preferences.edit().putBoolean(TTS_ENABLED, enabled).apply()

    fun setTtsEndpoint(endpoint: String) = preferences.edit().putString(TTS_ENDPOINT, endpoint.trim()).apply()

    fun setTtsModel(model: String) = preferences.edit().putString(TTS_MODEL, model.trim()).apply()

    fun setTtsVoice(voice: String) = preferences.edit().putString(TTS_VOICE, voice.trim()).apply()

    fun mode(): VoiceMode = when (preferences.getString(MODE, null)) {
        VoiceMode.WHISPER_BYOK.name -> VoiceMode.WHISPER_BYOK
        else -> VoiceMode.ON_DEVICE
    }

    fun setMode(mode: VoiceMode) = preferences.edit().putString(MODE, mode.name).apply()

    /** Capture uses Whisper only when the user chose it AND the path is fully configured. */
    fun whisperActive(): Boolean = mode() == VoiceMode.WHISPER_BYOK && whisper().configured

    fun cloudTtsActive(): Boolean = tts().configured

    companion object {
        const val WHISPER_CREDENTIAL: String = "voice.whisper.api_key"
        const val TTS_CREDENTIAL: String = "voice.tts.api_key"

        const val DEFAULT_WHISPER_ENDPOINT: String = "https://api.openai.com/v1"
        const val DEFAULT_WHISPER_MODEL: String = "whisper-1"
        const val DEFAULT_TTS_ENDPOINT: String = "https://api.openai.com/v1"
        const val DEFAULT_TTS_MODEL: String = "gpt-4o-mini-tts"
        const val DEFAULT_TTS_VOICE: String = "alloy"

        private const val PREFS_NAME = "niro_voice"
        private const val WHISPER_ENABLED = "whisper.enabled"
        private const val WHISPER_ENDPOINT = "whisper.endpoint"
        private const val WHISPER_MODEL = "whisper.model"
        private const val TTS_ENABLED = "tts.enabled"
        private const val TTS_ENDPOINT = "tts.endpoint"
        private const val TTS_MODEL = "tts.model"
        private const val TTS_VOICE = "tts.voice"
        private const val MODE = "mode"
    }
}
