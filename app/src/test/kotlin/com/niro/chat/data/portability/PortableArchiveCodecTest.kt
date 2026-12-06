package com.niro.chat.data.portability

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The archive format itself: it round-trips, it is bounded, it refuses what it cannot understand, and
 * it carries no credential and no device path (directive §19 + §22).
 */
class PortableArchiveCodecTest {

    @Test
    fun archiveRoundTripsThroughJsonWithoutLosingAField() {
        val archive = archive()
        val text = PortableArchiveCodec.encode(archive)
        val decoded = PortableArchiveCodec.decode(text)
        assertTrue("a produced archive must decode: $decoded", decoded is PortableArchiveCodec.DecodeResult.Decoded)
        assertEquals(archive, (decoded as PortableArchiveCodec.DecodeResult.Decoded).archive)
        // Byte-stable: encoding the decoded archive reproduces the document, so nothing is silently dropped.
        assertEquals(text, PortableArchiveCodec.encode(decoded.archive))
    }

    @Test
    fun aFutureFormatVersionIsRefusedBeforeItsShapeIsTrusted() {
        // Unlike this build's shape on purpose: a v2 archive may have renamed or removed fields, and the
        // honest answer is "unsupported format", not "malformed".
        val result = PortableArchiveCodec.decode("""{"formatVersion":2,"conversations":[]}""")
        val rejection = (result as PortableArchiveCodec.DecodeResult.Rejected).rejection
        assertTrue(rejection is ImportRejection.UnknownFormatVersion)
        assertEquals(2, (rejection as ImportRejection.UnknownFormatVersion).found)
        assertTrue(rejection.userMessage.contains("format 2"))
    }

    @Test
    fun anArchiveWithoutAVersionIsRefusedAsMalformed() {
        val result = PortableArchiveCodec.decode("""{"conversations":[]}""")
        val rejection = (result as PortableArchiveCodec.DecodeResult.Rejected).rejection
        assertTrue(rejection is ImportRejection.MalformedArchive)
    }

    @Test
    fun anArchiveOverTwentyMegabytesIsRefusedBeforeItIsParsed() {
        // Well-formed JSON, so only the size rule can refuse it: proof the bound is checked on bytes.
        val oversized = "{\"formatVersion\":1,\"padding\":\"" + "x".repeat(21 * 1024 * 1024) + "\"}"
        val result = PortableArchiveCodec.decode(oversized)
        val rejection = (result as PortableArchiveCodec.DecodeResult.Rejected).rejection
        assertTrue(rejection is ImportRejection.ArchiveTooLarge)
        assertTrue(rejection.userMessage.contains(PortableArchiveCodec.MAX_ARCHIVE_BYTES.toString()))
    }

    @Test
    fun malformedInputIsRefusedWithoutQuotingTheFile() {
        val result = PortableArchiveCodec.decode("this is not a Niro archive")
        val rejection = (result as PortableArchiveCodec.DecodeResult.Rejected).rejection
        assertTrue(rejection is ImportRejection.MalformedArchive)
        assertFalse("a rejection must not echo the input", rejection.userMessage.contains("this is not"))
    }

    @Test
    fun anArchiveWithMoreThanFiftyThousandMessagesIsRefused() {
        val messages = List(PortableArchiveCodec.MAX_MESSAGES + 1) { PortableFixtures.message("m$it") }
        val archive = archive(
            conversations = listOf(
                PortableFixtures.conversation("c1", messages = messages),
            ),
        )
        val plan = PortableImportRules.plan(archive, StoredIds.EMPTY, DuplicatePolicy.REFUSE)
        val rejection = (plan as ImportPlan.Rejected).rejection
        assertTrue(rejection is ImportRejection.TooManyMessages)
        assertEquals(PortableArchiveCodec.MAX_MESSAGES + 1, (rejection as ImportRejection.TooManyMessages).count)
    }

    @Test
    fun exportedJsonCarriesNoStoredCredentialAndNoDevicePath() {
        val text = PortableArchiveCodec.encode(archive())
        assertFalse("the stored key value must not be in the archive", text.contains(PortableFixtures.STORED_API_KEY))
        assertFalse(text.contains("sk-live"))

        // No credential-shaped member anywhere in the document.
        val keys = HashSet<String>()
        collectKeys(Json.parseToJsonElement(text), keys)
        val forbidden = listOf("apikey", "api_key", "key", "secret", "token", "password", "credential", "authorization", "bearer")
        keys.forEach { key ->
            val normalized = key.lowercase()
            forbidden.forEach { needle ->
                assertFalse("archive key '$key' looks like a credential", normalized.contains(needle))
            }
        }

        // No absolute paths or URIs: an archive restored on another phone cannot point at this one.
        listOf("/data/", "/sdcard", "content://", "file://", "cache/", "\\").forEach { needle ->
            assertFalse("archive must not contain the device path fragment '$needle'", text.contains(needle))
        }
    }

    private fun archive(conversations: List<PortableConversation> = PortableFixtures.conversations()) =
        PortableArchive(
            formatVersion = PortableArchiveCodec.FORMAT_VERSION,
            exportedAtEpochMs = PortableFixtures.EXPORTED_AT,
            appVersionName = PortableFixtures.APP_VERSION_NAME,
            appVersionCode = PortableFixtures.APP_VERSION_CODE,
            conversations = conversations,
        )

    private fun collectKeys(element: JsonElement, out: MutableSet<String>) {
        when (element) {
            is JsonObject -> element.forEach { (key, value) ->
                out += key
                collectKeys(value, out)
            }
            is JsonArray -> element.forEach { collectKeys(it, out) }
            else -> Unit
        }
    }
}
