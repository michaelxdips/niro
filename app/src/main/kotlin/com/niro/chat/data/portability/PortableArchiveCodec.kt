package com.niro.chat.data.portability

import java.nio.charset.StandardCharsets
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Reads and writes [PortableArchive] and owns the two hard limits of the format (directive §19).
 *
 * The bounds are checked from the *bytes on disk*, not from a counter the caller passes, because an
 * import that first allocates whatever the file claims is exactly the failure a hostile file aims at:
 * a 200 MB archive is refused before it is parsed, and a 60k-message archive is refused before any row
 * is written.
 *
 * Decoding is strict (`ignoreUnknownKeys = false`). A field this build does not know can only mean a
 * newer format, and [formatVersion] is the one field allowed to differ between versions, so an unknown
 * shape fails as "unsupported format" instead of being imported with the new fields silently dropped.
 */
object PortableArchiveCodec {

    /** The only format this build writes and reads. */
    const val FORMAT_VERSION: Int = 1

    /** Versions this build can import. A future version is refused, never guessed. */
    val KNOWN_FORMAT_VERSIONS: Set<Int> = setOf(FORMAT_VERSION)

    /** Import/export ceiling: 20 MiB of JSON. */
    const val MAX_ARCHIVE_BYTES: Long = 20L * 1024 * 1024

    /** Import/export ceiling on archived messages. */
    const val MAX_MESSAGES: Int = 50_000

    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = false
    }

    /**
     * Serializes the archive. Deterministic: the same rows produce the same bytes, because row order is
     * fixed by the export queries and no timestamp is invented here.
     */
    fun encode(archive: PortableArchive): String = json.encodeToString(PortableArchive.serializer(), archive)

    sealed interface DecodeResult {
        data class Decoded(val archive: PortableArchive) : DecodeResult

        data class Rejected(val rejection: ImportRejection) : DecodeResult
    }

    /**
     * Parses an archive from text, refusing anything oversized, unparseable, or from a format version
     * this build does not know. No rejection message quotes the input.
     */
    fun decode(text: String): DecodeResult {
        val bytes = text.toByteArray(StandardCharsets.UTF_8).size.toLong()
        if (bytes > MAX_ARCHIVE_BYTES) return DecodeResult.Rejected(ImportRejection.ArchiveTooLarge(bytes))

        val root = try {
            Json.parseToJsonElement(text)
        } catch (failure: SerializationException) {
            return DecodeResult.Rejected(ImportRejection.MalformedArchive(failure.javaClass.simpleName))
        } catch (failure: IllegalArgumentException) {
            // The decoder's message can quote archive payload; only the type is safe to keep.
            return DecodeResult.Rejected(ImportRejection.MalformedArchive(failure.javaClass.simpleName))
        }

        // Read formatVersion before the typed decode: a v2 archive may not share this shape at all, and
        // "unsupported format 2" is the honest answer, not "malformed".
        val version = (root as? JsonObject)?.get("formatVersion")
            ?.let { runCatching { it.jsonPrimitive.intOrNull }.getOrNull() }
            ?: return DecodeResult.Rejected(ImportRejection.MalformedArchive("missing formatVersion"))
        if (version !in KNOWN_FORMAT_VERSIONS) {
            return DecodeResult.Rejected(ImportRejection.UnknownFormatVersion(version))
        }

        val archive = try {
            json.decodeFromString(PortableArchive.serializer(), text)
        } catch (failure: SerializationException) {
            return DecodeResult.Rejected(ImportRejection.MalformedArchive(failure.javaClass.simpleName))
        } catch (failure: IllegalArgumentException) {
            return DecodeResult.Rejected(ImportRejection.MalformedArchive(failure.javaClass.simpleName))
        }
        return DecodeResult.Decoded(archive)
    }
}
