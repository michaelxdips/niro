package com.niro.chat.data.portability

import android.content.ContentResolver
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Storage Access Framework boundary for portable transfer.
 *
 * This class is deliberately the only Android-aware part of the portability package: the codec, the
 * redaction, the formats and the frontier importers stay plain JVM code that the unit tests can
 * measure. Here there are exactly two operations, read and write, and the read is bounded *while
 * streaming* so a hostile 2 GB document is refused before it is materialised in memory.
 */
class PortableSafIo(private val resolver: ContentResolver) {

    /** Deterministic name offered to the picker; the user can still rename the document. */
    fun suggestedFileName(
        format: PortableExportFormat,
        epochMs: Long = System.currentTimeMillis(),
    ): String = PortableExportFormats.fileName(format, epochMs)

    /** Truncating write. Returns the platform's failure instead of a half-written success. */
    suspend fun write(uri: Uri, text: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val stream = resolver.openOutputStream(uri, "wt")
                ?: error("The document could not be opened for writing. Nothing was exported.")
            stream.use { output ->
                output.write(text.toByteArray(StandardCharsets.UTF_8))
                output.flush()
            }
        }
    }

    /** Bounded read: refuses at [maxBytes] instead of allocating whatever the document claims. */
    suspend fun read(
        uri: Uri,
        maxBytes: Long = PortableArchiveCodec.MAX_ARCHIVE_BYTES,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val stream = resolver.openInputStream(uri)
                ?: error("The document could not be opened for reading. Nothing was imported.")
            stream.use { input ->
                val bytes = ByteArrayOutputStream()
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > maxBytes) {
                        error("This file is larger than $maxBytes bytes. Nothing was imported.")
                    }
                    bytes.write(buffer, 0, read)
                }
                String(bytes.toByteArray(), StandardCharsets.UTF_8)
            }
        }
    }
}
