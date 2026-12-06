package com.niro.chat.data.network

import com.niro.chat.security.SecureCredentialStore
import com.niro.data.database.security.CredentialRead
import com.niro.provider.cloud.ProviderNetworkProfile
import com.niro.provider.cloud.ProviderProxy
import java.io.File
import java.util.Locale
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Proxy for one provider. No credentials here: a proxy with auth is not supported on purpose. */
@Serializable
data class ProxySpec(
    val protocol: String = "http",
    val host: String = "",
    val port: Int = 8080,
)

/**
 * A header stored by reference.
 *
 * [credentialId] is the key inside [SecureCredentialStore]; the value lives there and nowhere else.
 * This type is what is written to the settings file, which is why it has no value field to leak.
 */
@Serializable
data class HeaderReference(
    val name: String,
    val credentialId: String,
)

@Serializable
data class ProviderNetworkEntry(
    val proxy: ProxySpec? = null,
    val headers: List<HeaderReference> = emptyList(),
)

/** Minimal secret boundary: production is [SecureCredentialStore], tests use a map. */
interface SecretValueStore {
    fun put(id: String, value: String)
    fun read(id: String): String?
    fun remove(id: String)
}

class CredentialSecretValues(private val credentials: SecureCredentialStore) : SecretValueStore {
    override fun put(id: String, value: String) = credentials.put(id, value)
    override fun read(id: String): String? = (credentials.read(id) as? CredentialRead.Readable)?.value
    override fun remove(id: String) = credentials.remove(id)
}

/** The resolved profile plus what could not be resolved, so a missing secret is visible. */
data class ResolvedProviderNetwork(
    val profile: ProviderNetworkProfile,
    val missingSecrets: List<String> = emptyList(),
    val invalidProxy: String? = null,
)

/**
 * Per-provider proxy and custom headers.
 *
 * The screen only ever sees names and credential ids. Values enter through [addHeader] and go
 * straight into the secret store; [resolved] is the one function that reads them back, and it does so
 * only for the provider about to send a request. A missing or unreadable value is reported and the
 * header is left out, so a broken record can never be replaced by an empty string that looks valid.
 */
class ProviderNetworkStore(
    private val file: File,
    private val secrets: SecretValueStore,
    private val json: Json = Json { prettyPrint = true; ignoreUnknownKeys = true; encodeDefaults = true },
) {

    @Serializable
    private data class Document(
        val version: Int = 1,
        val entries: Map<String, ProviderNetworkEntry> = emptyMap(),
    )

    @Synchronized
    fun entry(providerId: String): ProviderNetworkEntry = read().entries[providerId] ?: ProviderNetworkEntry()

    /** Returns an error message, or null when the proxy was saved. */
    @Synchronized
    fun saveProxy(providerId: String, spec: ProxySpec?): String? {
        if (spec != null) {
            val protocol = ProviderProxy.Protocol.fromId(spec.protocol) ?: return "Unknown proxy type."
            val problem = ProviderProxy(protocol, spec.host.trim(), spec.port).validationError()
            if (problem != null) return problem
        }
        val document = read()
        val current = document.entries[providerId] ?: ProviderNetworkEntry()
        write(document.copy(entries = document.entries + (providerId to current.copy(proxy = spec))))
        return null
    }

    /**
     * Stores [value] in the secret store and only the reference here. Re-adding a name replaces the
     * old reference and removes its secret, so a rename cannot leave an orphan value on disk.
     */
    @Synchronized
    fun addHeader(providerId: String, name: String, value: String): String? {
        val trimmed = name.trim()
        if (!ProviderNetworkProfile.HEADER_NAME.matches(trimmed)) {
            return "Header name must use letters, digits and hyphens."
        }
        if (trimmed.lowercase(Locale.US) in ProviderNetworkProfile.RESERVED) {
            return "That header is reserved and cannot be overridden."
        }
        if (value.isEmpty() || value.length > ProviderNetworkProfile.MAX_HEADER_VALUE) {
            return "Header value must be between 1 and ${ProviderNetworkProfile.MAX_HEADER_VALUE} characters."
        }
        if (value.contains('\r') || value.contains('\n')) return "Header value must be one line."
        val document = read()
        val current = document.entries[providerId] ?: ProviderNetworkEntry()
        val replaced = current.headers.filter { it.name.equals(trimmed, ignoreCase = true) }
        replaced.forEach { secrets.remove(it.credentialId) }
        val credentialId = "provider-net:${UUID.randomUUID()}"
        secrets.put(credentialId, value)
        val headers = current.headers.filterNot { it.name.equals(trimmed, ignoreCase = true) } +
            HeaderReference(trimmed, credentialId)
        write(document.copy(entries = document.entries + (providerId to current.copy(headers = headers))))
        return null
    }

    @Synchronized
    fun removeHeader(providerId: String, credentialId: String) {
        val document = read()
        val current = document.entries[providerId] ?: return
        val target = current.headers.firstOrNull { it.credentialId == credentialId } ?: return
        secrets.remove(target.credentialId)
        write(
            document.copy(
                entries = document.entries + (
                    providerId to current.copy(headers = current.headers.filterNot { it.credentialId == credentialId })
                    ),
            ),
        )
    }

    /** Called when a provider is deleted, so its references and secret values do not outlive it. */
    @Synchronized
    fun forgetProvider(providerId: String) {
        val document = read()
        val current = document.entries[providerId] ?: return
        current.headers.forEach { secrets.remove(it.credentialId) }
        write(document.copy(entries = document.entries - providerId))
    }

    /** Reads the values for one request. Never returns a placeholder for a missing secret. */
    fun resolved(providerId: String): ResolvedProviderNetwork {
        val entry = entry(providerId)
        val invalidProxy = entry.proxy?.let { spec ->
            val protocol = ProviderProxy.Protocol.fromId(spec.protocol)
            if (protocol == null) {
                "Unknown proxy type."
            } else {
                ProviderProxy(protocol, spec.host, spec.port).validationError()
            }
        }
        val proxy = entry.proxy
            ?.takeIf { invalidProxy == null }
            ?.let { spec ->
                ProviderProxy(
                    protocol = ProviderProxy.Protocol.fromId(spec.protocol) ?: ProviderProxy.Protocol.HTTP,
                    host = spec.host,
                    port = spec.port,
                )
            }
        val headers = LinkedHashMap<String, String>()
        val missing = mutableListOf<String>()
        entry.headers.forEach { reference ->
            val value = secrets.read(reference.credentialId)
            if (value == null) missing += reference.name else headers[reference.name] = value
        }
        return ResolvedProviderNetwork(
            profile = ProviderNetworkProfile(proxy = proxy, extraHeaders = headers),
            missingSecrets = missing,
            invalidProxy = invalidProxy,
        )
    }

    private fun read(): Document {
        if (!file.exists()) return Document()
        val raw = runCatching { file.readText() }.getOrNull() ?: return Document()
        return runCatching { json.decodeFromString<Document>(raw) }.getOrElse { Document() }
    }

    private fun write(document: Document) {
        file.parentFile?.mkdirs()
        val part = File(file.parentFile, file.name + ".part")
        part.writeText(json.encodeToString(Document.serializer(), document))
        if (file.exists() && !file.delete()) {
            part.delete()
            return
        }
        part.renameTo(file)
    }
}
