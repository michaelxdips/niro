package com.niro.chat.data.rag

import java.io.File
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Embedder configuration. Deliberately has no key field: [credentialId] names a record in
 * `SecureCredentialStore`, and the key itself never reaches this type or its file.
 *
 * [enabled] starts false so a fresh install reports "no embedder configured" instead of silently
 * calling a default endpoint. [model] is part of the vector identity in the embedding table, changing
 * it makes old vectors ineligible rather than comparing against a different space.
 */
@Serializable
data class RagSettings(
    val enabled: Boolean = false,
    val endpoint: String = DEFAULT_ENDPOINT,
    val model: String = DEFAULT_MODEL,
    val credentialId: String = DEFAULT_CREDENTIAL_ID,
) {
    val isConfigured: Boolean get() = enabled && validationError(this) == null

    companion object {
        const val DEFAULT_ENDPOINT = "https://api.openai.com/v1/embeddings"
        const val DEFAULT_MODEL = "text-embedding-3-small"
        const val DEFAULT_CREDENTIAL_ID = "embeddings"
    }
}

/**
 * Why [settings] cannot be used, or `null` when it can.
 *
 * Plain `http` is refused for a remote host: the bearer token travels in a header on every call, and
 * an unencrypted hop would expose it. Loopback stays allowed so a self-hosted embedder on the same
 * device can be used without a TLS certificate.
 */
fun validationError(settings: RagSettings): String? {
    if (settings.endpoint.isBlank()) return "Endpoint is required"
    if (settings.model.isBlank()) return "Model id is required"
    if (settings.credentialId.isBlank()) return "Credential id is required"
    val uri = runCatching { URI(settings.endpoint.trim()) }.getOrNull()
        ?: return "Endpoint is not a valid URL"
    val scheme = uri.scheme?.lowercase()
    if (scheme != "http" && scheme != "https") return "Endpoint must be an http or https URL"
    val host = uri.host?.lowercase()
    if (host.isNullOrBlank()) return "Endpoint must name a host"
    val loopback = host == "localhost" || host == "127.0.0.1" || host == "::1" || host == "[::1]"
    if (scheme == "http" && !loopback) return "Plain http is only allowed for a loopback endpoint"
    return null
}

/**
 * Persists [RagSettings] as one JSON file.
 *
 * Reads fail closed: a missing or corrupt file loads the defaults, which means "not configured", and
 * the retrieval layer then labels its keyword-only answer. Writes are atomic (temp file plus rename)
 * so a crash mid-write cannot leave half a policy that parses as something unintended.
 */
class RagSettingsStore(
    private val file: File,
    private val json: Json = Json { prettyPrint = true; ignoreUnknownKeys = true; encodeDefaults = true },
) {

    fun load(): RagSettings {
        if (!file.exists()) return RagSettings()
        val raw = runCatching { file.readText() }.getOrNull() ?: return RagSettings()
        return runCatching { json.decodeFromString(RagSettings.serializer(), raw) }.getOrDefault(RagSettings())
    }

    /** Invalid input is refused while enabled, but it cannot prevent turning embeddings off. */
    @Synchronized
    fun save(settings: RagSettings): Boolean {
        if (settings.enabled && validationError(settings) != null) return false
        val part = File(file.parentFile, "${file.name}.part")
        return runCatching {
            file.parentFile?.mkdirs()
            part.writeText(json.encodeToString(RagSettings.serializer(), settings))
            Files.move(part.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            true
        }.getOrDefault(false)
    }

    @Synchronized
    fun clear(): Boolean {
        val part = File(file.parentFile, "${file.name}.part")
        part.delete()
        return !file.exists() || file.delete()
    }
}
