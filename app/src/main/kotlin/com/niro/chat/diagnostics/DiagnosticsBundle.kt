package com.niro.chat.diagnostics

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Whether a credential record exists and can be used. The value is never part of this enum. */
enum class CredentialState {
    ABSENT,
    READABLE,
    UNREADABLE,
}

/**
 * The facts a diagnostics bundle may contain.
 *
 * Every field is an enum, a count, a version, an identifier or a name from a fixed list. There is no
 * free-form String field for a conversation, a file path, a request body or a secret, so "no
 * credential in the bundle" is a property of the shape, not of a redaction pass that could be
 * forgotten.
 */
data class DiagnosticsFacts(
    val generatedAtEpochMs: Long,
    val appVersionName: String,
    val appVersionCode: Int,
    val androidSdk: Int,
    val androidRelease: String,
    val deviceModel: String,
    val databaseVersion: Int,
    val providerIds: List<String> = emptyList(),
    val credentialStates: Map<String, CredentialState> = emptyMap(),
    val toolNames: List<String> = emptyList(),
    val lanEnabled: Boolean = false,
    val lanPort: Int? = null,
    val autoBackupEnabled: Boolean = false,
)

/**
 * Renders the bundle as JSON on a stable key order.
 *
 * [redact] exists for the rare caller that wants to include a log line; the bundle itself never
 * passes a secret through, which the test asserts by planting a value in a fake probe.
 */
object DiagnosticsBundle {

    const val FORMAT_VERSION = 1

    fun render(facts: DiagnosticsFacts): String {
        val document: JsonObject = buildJsonObject {
            put("formatVersion", FORMAT_VERSION)
            put("generatedAtEpochMs", facts.generatedAtEpochMs)
            put("appVersionName", facts.appVersionName)
            put("appVersionCode", facts.appVersionCode)
            put("androidSdk", facts.androidSdk)
            put("androidRelease", facts.androidRelease)
            put("deviceModel", facts.deviceModel)
            put("databaseVersion", facts.databaseVersion)
            put("lanEnabled", facts.lanEnabled)
            facts.lanPort?.let { put("lanPort", it) }
            put("autoBackupEnabled", facts.autoBackupEnabled)
            put("providers", buildJsonArray { facts.providerIds.sorted().forEach { add(it.jsonString()) } })
            put("tools", buildJsonArray { facts.toolNames.sorted().forEach { add(it.jsonString()) } })
            put(
                "credentials",
                buildJsonObject {
                    facts.credentialStates.toSortedMap().forEach { (id, state) -> put(id, state.name) }
                },
            )
        }
        return Json { prettyPrint = true }.encodeToString(JsonObject.serializer(), document)
    }

    /**
     * Removes every supplied secret value from [text]. An empty or one-character "secret" is ignored
     * so a caller cannot pass a value that would match everything and call the result redacted.
     */
    fun redact(text: String, secretValues: List<String>): String {
        var result = text
        secretValues.filter { it.length >= 4 }.forEach { secret -> result = result.replace(secret, REDACTED) }
        return result
    }

    const val REDACTED = "[redacted]"

    private fun String.jsonString(): kotlinx.serialization.json.JsonElement =
        kotlinx.serialization.json.JsonPrimitive(this)
}
