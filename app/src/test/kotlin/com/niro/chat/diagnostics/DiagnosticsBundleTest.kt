package com.niro.chat.diagnostics

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticsBundleTest {

    private val facts = DiagnosticsFacts(
        generatedAtEpochMs = 1_790_000_000_000L,
        appVersionName = "0.2.0",
        appVersionCode = 2,
        androidSdk = 36,
        androidRelease = "17",
        deviceModel = "test device",
        databaseVersion = 7,
        providerIds = listOf("openai", "qwen"),
        toolNames = listOf("file_read", "web_fetch"),
        lanEnabled = true,
        lanPort = 8443,
        autoBackupEnabled = false,
    )

    @Test
    fun `the bundle carries states, never a credential value`() {
        val secret = "sk-live-should-never-appear"
        val probe = object : CredentialProbe {
            @Suppress("unused")
            val planted = secret

            override fun state(credentialId: String): CredentialState =
                if (credentialId == "openai") CredentialState.READABLE else CredentialState.ABSENT
        }
        val text = DiagnosticsCollector(probe, facts).collect(listOf("openai", "qwen", "lan:server-password"))
        assertFalse(text.contains(secret))
        assertFalse(text.contains("sk-live"))
        val root = Json.parseToJsonElement(text).jsonObject
        val credentials = root["credentials"]!!.jsonObject
        assertEquals("READABLE", credentials["openai"]!!.jsonPrimitive.content)
        assertEquals("ABSENT", credentials["qwen"]!!.jsonPrimitive.content)
        assertEquals("7", root["databaseVersion"]!!.jsonPrimitive.content)
        assertEquals("8443", root["lanPort"]!!.jsonPrimitive.content)
        assertTrue(text.contains("web_fetch"))
        assertFalse(text.contains("conversation"))
    }

    @Test
    fun `render is deterministic and parses as json`() {
        val first = DiagnosticsBundle.render(facts)
        val second = DiagnosticsBundle.render(facts)
        assertEquals(first, second)
        val root = Json.parseToJsonElement(first).jsonObject
        assertEquals("1", root["formatVersion"]!!.jsonPrimitive.content)
        assertEquals(2, root["providers"]!!.let { it as kotlinx.serialization.json.JsonArray }.size)
    }

    @Test
    fun `redaction removes planted secrets and ignores too short matches`() {
        val text = "key sk-secret-1234 and short a"
        val redacted = DiagnosticsBundle.redact(text, listOf("sk-secret-1234", "a"))
        assertFalse(redacted.contains("sk-secret-1234"))
        assertTrue(redacted.contains("[redacted]"))
        assertTrue(redacted.contains("short a"))
    }
}
