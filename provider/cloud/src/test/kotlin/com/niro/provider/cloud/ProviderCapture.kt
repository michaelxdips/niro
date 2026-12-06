package com.niro.provider.cloud

import com.niro.core.contracts.StreamEvent
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Writes the captured request(s) of one protocol to `workspace/verification/provider_capture/`.
 *
 * The directory is outside the Gradle project: evidence must survive `clean` and must not be
 * committable. Every credential-shaped header value and the credential itself are replaced with
 * `[redacted]` before the file is written.
 */
internal object ProviderCapture {

    private val sensitiveHeaders = setOf(
        "authorization",
        "x-api-key",
        "x-goog-api-key",
        "api-key",
        "proxy-authorization",
    )

    fun record(
        protocol: String,
        adapter: String,
        server: RecordingHttpServer,
        events: List<StreamEvent>,
        secret: String,
        extra: Map<String, String> = emptyMap(),
    ): File {
        val generate = server.requests.firstOrNull { it.method == "POST" }
        val models = server.requests.firstOrNull { it.method == "GET" }
        val document = buildJsonObject {
            put("protocol", protocol)
            put("adapter", adapter)
            extra.forEach { (key, value) -> put(key, value) }
            if (generate != null) putJsonObject("generate") { addRecord(generate, secret) }
            if (models != null) putJsonObject("models") { addRecord(models, secret) }
            putJsonArray("stream_events") { events.forEach { add(it.toString()) } }
        }
        val file = File(directory(), "$protocol.json")
        file.absoluteFile.parentFile?.mkdirs()
        file.writeText(document.toString(), Charsets.UTF_8)
        return file
    }

    private fun kotlinx.serialization.json.JsonObjectBuilder.addRecord(
        record: RecordingHttpServer.RequestRecord,
        secret: String,
    ) {
        put("method", record.method)
        put("path", record.fullPath)
        putJsonObject("headers") {
            record.headers.toSortedMap().forEach { (name, value) ->
                put(name, if (name in sensitiveHeaders) "[redacted]" else redact(value, secret))
            }
        }
        val parsed = runCatching { Json.parseToJsonElement(record.body) }.getOrNull()
        if (parsed != null) {
            put("body", parsed)
        } else {
            put("body", redact(record.body, secret))
        }
    }

    private fun redact(text: String, secret: String): String =
        if (secret.isBlank()) text else text.replace(secret, "[redacted]")

    private fun directory(): File {
        System.getProperty("niro.provider.capture.dir")?.let { return File(it) }
        var cursor: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (true) {
            val current = cursor ?: break
            if (current.name == "workspace" && File(current, "verification").isDirectory) {
                return File(current, "verification/provider_capture")
            }
            cursor = current.parentFile
        }
        return File(System.getProperty("user.dir") ?: ".", "build/provider_capture")
    }
}
