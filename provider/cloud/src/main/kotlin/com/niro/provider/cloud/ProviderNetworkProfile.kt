package com.niro.provider.cloud

import java.net.InetSocketAddress
import java.net.Proxy
import java.util.Locale

/**
 * Per-provider proxy.
 *
 * A validated value object, not a free-form string: a host with a scheme, a path or a newline is
 * refused here, before it can reach a socket layer. `java.net.Proxy` is used because it is the type
 * OkHttp's builder accepts and it exists on every API level this app supports.
 */
data class ProviderProxy(
    val protocol: Protocol = Protocol.HTTP,
    val host: String = "",
    val port: Int = 8080,
) {
    enum class Protocol(val id: String, val javaType: Proxy.Type) {
        HTTP("http", Proxy.Type.HTTP),
        SOCKS("socks", Proxy.Type.SOCKS);
        ;

        companion object {
            fun fromId(id: String): Protocol? = entries.firstOrNull { it.id == id.lowercase(Locale.US) }
        }
    }

    fun validationError(): String? = when {
        host.isBlank() -> "Proxy host is empty."
        host.length > 253 -> "Proxy host is too long."
        host.any { it.isWhitespace() || it == '/' || it == '\\' || it == '@' || it == ':' } ->
            "Proxy host must be a host name or address without a scheme."
        port !in 1..65535 -> "Proxy port must be between 1 and 65535."
        else -> null
    }

    fun toJavaProxy(): Proxy? {
        if (validationError() != null) return null
        return Proxy(protocol.javaType, InetSocketAddress(host, port))
    }
}

/**
 * Transport-level overrides a provider may carry: a proxy and extra request headers.
 *
 * [extraHeaders] are already resolved values. They are never persisted here; the app stores a
 * reference per header and reads the value from the credential store only at request time.
 */
data class ProviderNetworkProfile(
    val proxy: ProviderProxy? = null,
    val extraHeaders: Map<String, String> = emptyMap(),
) {

    fun isEmpty(): Boolean = proxy == null && extraHeaders.isEmpty()

    /** Headers that must never be overridden by a user entry, or a request stops being what it is. */
    fun headersForWire(): Map<String, String> = extraHeaders.filter { (name, value) ->
        name.lowercase(Locale.US) !in RESERVED && HEADER_NAME.matches(name) && value.isNotEmpty() &&
            !value.contains('\r') && !value.contains('\n') && value.length <= MAX_HEADER_VALUE
    }

    companion object {
        val RESERVED = setOf(
            "host",
            "authorization",
            "cookie",
            "set-cookie",
            "content-length",
            "content-type",
            "connection",
            "transfer-encoding",
            "upgrade",
            "proxy-authorization",
            "proxy-connection",
            "te",
            "trailer",
        )
        val HEADER_NAME = Regex("^[A-Za-z0-9-]{1,64}$")
        const val MAX_HEADER_VALUE = 4_096
    }
}

/**
 * Applies a profile to a fully built request.
 *
 * Order matters: the provider's own headers are inserted first and the adapter's headers are applied
 * afterwards, so an extra header cannot replace `Authorization` or the content type, and a duplicate
 * is impossible because the map has one value per name.
 */
fun SseRequest.withNetworkProfile(profile: ProviderNetworkProfile): SseRequest {
    if (profile.isEmpty()) return this
    val merged = LinkedHashMap<String, String>()
    profile.headersForWire().forEach { (name, value) -> merged[name] = value }
    headers.forEach { (name, value) ->
        val existing = merged.keys.firstOrNull { it.equals(name, ignoreCase = true) }
        if (existing != null) merged.remove(existing)
        merged[name] = value
    }
    return copy(headers = merged)
}
