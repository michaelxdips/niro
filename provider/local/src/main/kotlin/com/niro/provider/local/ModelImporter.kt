package com.niro.provider.local

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import java.io.File
import java.io.InputStream

/** The storage calls the importer needs, narrowed so the copy path runs on a plain JVM. */
interface ModelSource {
    /** Takes the read grant before any byte is read, so it survives a process restart. */
    fun takePersistableRead(uri: String)

    fun open(uri: String): InputStream
}

/** Import refusal. Every message names the file problem; none is a generic "failed". */
class ModelImportException(message: String) : Exception(message)

data class ImportedModel(val file: File, val sizeBytes: Long, val header: GgufHeader)

/**
 * Streams a picked document into app storage under a byte cap, then proves it is GGUF by parsing the
 * copied header. The destination is written as `<name>.part` and only renamed on success, so a failed
 * import never leaves a half model where the picker can see it.
 */
object ModelImporter {
    /** 8 GiB: above any phone-sized quantisation, below a silent disk-space surprise. */
    const val DEFAULT_MAX_BYTES: Long = 8L * 1024 * 1024 * 1024

    private const val MAGIC_BYTES = 4
    private const val COPY_BUFFER_BYTES = 64 * 1024

    fun import(
        source: ModelSource,
        uri: String,
        target: File,
        maxBytes: Long = DEFAULT_MAX_BYTES,
    ): ImportedModel {
        require(maxBytes > 0) { "maxBytes must be positive" }
        source.takePersistableRead(uri)

        val part = File(target.path + ".part")
        target.parentFile?.mkdirs()
        part.delete()

        try {
            val size = ggufBoundary { copyVerified(source.open(uri), part, maxBytes) }
            val header = ggufBoundary { GgufParser.parseFile(part) }
            if (target.exists() && !target.delete()) {
                throw ModelImportException("cannot replace existing model file ${target.name}")
            }
            if (!part.renameTo(target)) {
                throw ModelImportException("cannot move the imported file into ${target.parentFile?.name ?: "storage"}")
            }
            return ImportedModel(target, size, header)
        } catch (t: Throwable) {
            part.delete()
            throw t
        }
    }

    /** Copies the stream, counting every byte against [maxBytes], and returns the final size. */
    private fun copyVerified(input: InputStream, part: File, maxBytes: Long): Long = input.use { stream ->
        val magic = ByteArray(MAGIC_BYTES)
        var read = 0
        while (read < magic.size) {
            val count = stream.read(magic, read, magic.size - read)
            if (count < 0) break
            read += count
        }
        GgufParser.requireMagic(magic.copyOf(read))

        var total = 0L
        part.outputStream().buffered(COPY_BUFFER_BYTES).use { output ->
            output.write(magic, 0, magic.size)
            total = magic.size.toLong()
            val buffer = ByteArray(COPY_BUFFER_BYTES)
            while (true) {
                val count = stream.read(buffer)
                if (count < 0) break
                total += count
                if (total > maxBytes) {
                    throw ModelImportException("model file exceeds the import cap of $maxBytes bytes")
                }
                output.write(buffer, 0, count)
            }
            output.flush()
        }
        total
    }

    private inline fun <T> ggufBoundary(block: () -> T): T = try {
        block()
    } catch (e: GgufFormatException) {
        throw ModelImportException(e.message ?: "not a GGUF model")
    }
}

/** SAF entry point: persist the grant, then copy under the same cap as [ModelImporter.import]. */
class SafModelImporter(private val contentResolver: ContentResolver) {

    constructor(context: Context) : this(context.contentResolver)

    fun import(uri: Uri, modelsDir: File, maxBytes: Long = ModelImporter.DEFAULT_MAX_BYTES): ImportedModel {
        val name = "model-" + Integer.toHexString(uri.toString().hashCode()) + ".gguf"
        return ModelImporter.import(ContentResolverSource(contentResolver), uri.toString(), File(modelsDir, name), maxBytes)
    }
}

/** Opens a SAF document and takes the persistable read grant for it. */
class ContentResolverSource(private val resolver: ContentResolver) : ModelSource {

    override fun takePersistableRead(uri: String) {
        try {
            resolver.takePersistableUriPermission(Uri.parse(uri), Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (e: SecurityException) {
            throw ModelImportException("this file grant cannot be persisted: pick it again with OpenDocument")
        }
    }

    override fun open(uri: String): InputStream =
        resolver.openInputStream(Uri.parse(uri))
            ?: throw ModelImportException("cannot open $uri: the storage provider returned no stream")
}
