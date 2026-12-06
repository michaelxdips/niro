package com.niro.provider.local

import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.util.Locale

/**
 * One typed metadata value from a GGUF header. Integers are held in [Whole] (a `long` covers every
 * GGUF integer width), floats in [Decimal], so callers never need the wire type to read a value.
 */
sealed interface GgufValue {
    data class Text(val value: String) : GgufValue
    data class Whole(val value: Long) : GgufValue
    data class Decimal(val value: Double) : GgufValue
    data class Flag(val value: Boolean) : GgufValue
    data class Items(val values: List<GgufValue>) : GgufValue
}

/** Header facts a model picker needs, without touching tensor data. */
data class GgufHeader(
    val version: Int,
    val tensorCount: Long,
    val metadataCount: Long,
    val metadata: Map<String, GgufValue>,
) {
    /** `general.architecture`, e.g. `llama`. Null when the file omits it. */
    val architecture: String?
        get() = (metadata[ARCHITECTURE_KEY] as? GgufValue.Text)?.value

    /** `<architecture>.context_length`. Null when the field is absent or not a positive Int. */
    val contextLength: Int?
        get() {
            val arch = architecture ?: return null
            val declared = (metadata["$arch.context_length"] as? GgufValue.Whole)?.value ?: return null
            return declared.takeIf { it in 1..Int.MAX_VALUE.toLong() }?.toInt()
        }

    val name: String?
        get() = (metadata["general.name"] as? GgufValue.Text)?.value

    companion object {
        const val ARCHITECTURE_KEY: String = "general.architecture"
        const val MIN_VERSION: Long = 2
        const val MAX_VERSION: Long = 3
    }
}

/** Raised for any byte stream that is not a readable GGUF header. Messages name the offence. */
class GgufFormatException(message: String) : Exception(message)

/**
 * Pure-Kotlin GGUF header reader. It stops after the metadata block: tensor info and tensor data are
 * never touched, so parsing a multi-gigabyte model costs one buffered pass over the header only.
 */
object GgufParser {

    fun parseFile(file: File): GgufHeader = file.inputStream().use(::parse)

    fun parse(input: InputStream): GgufHeader {
        val cursor = Cursor(input)
        requireMagic(cursor.readPrefix(MAGIC_BYTES))

        val version = cursor.readUInt32()
        if (version < GgufHeader.MIN_VERSION || version > GgufHeader.MAX_VERSION) {
            throw GgufFormatException(
                "unsupported GGUF version $version: this build reads versions " +
                    "${GgufHeader.MIN_VERSION} and ${GgufHeader.MAX_VERSION}",
            )
        }

        val tensorCount = cursor.readCount("tensor count")
        val metadataCount = cursor.readCount("metadata entry count")
        if (metadataCount > MAX_METADATA_ENTRIES) {
            throw GgufFormatException(
                "GGUF declares $metadataCount metadata entries, above the $MAX_METADATA_ENTRIES entry limit",
            )
        }

        val metadata = LinkedHashMap<String, GgufValue>()
        repeat(metadataCount.toInt()) {
            val key = cursor.readString()
            if (metadata.put(key, readValue(cursor, depth = 0)) != null) {
                throw GgufFormatException("GGUF repeats metadata key '$key' at offset ${cursor.offset}")
            }
        }
        return GgufHeader(version.toInt(), tensorCount, metadataCount, metadata)
    }

    /** Magic check shared with the importer so the rejection message has exactly one source. */
    fun requireMagic(prefix: ByteArray) {
        if (prefix.size < MAGIC_BYTES) {
            throw GgufFormatException("not a GGUF model: file is shorter than the 4 byte magic")
        }
        if (!prefix.copyOf(MAGIC_BYTES).contentEquals(GGUF_MAGIC)) {
            throw GgufFormatException("not a GGUF model: expected magic GGUF, found ${hex(prefix)}")
        }
    }

    private fun hex(prefix: ByteArray): String =
        "0x" + prefix.take(MAGIC_BYTES).joinToString("") { String.format(Locale.ROOT, "%02X", it) }

    private fun readValue(cursor: Cursor, depth: Int): GgufValue {
        val type = cursor.readUInt32()
        return readTyped(cursor, type, depth)
    }

    private fun readTyped(cursor: Cursor, type: Long, depth: Int): GgufValue = when (type) {
        TYPE_UINT8 -> GgufValue.Whole(cursor.readUInt8().toLong())
        TYPE_INT8 -> GgufValue.Whole(cursor.readUInt8().toByte().toLong())
        TYPE_UINT16 -> GgufValue.Whole(cursor.readUInt16().toLong())
        TYPE_INT16 -> GgufValue.Whole(cursor.readUInt16().toShort().toLong())
        TYPE_UINT32 -> GgufValue.Whole(cursor.readUInt32())
        TYPE_INT32 -> GgufValue.Whole(cursor.readUInt32().toInt().toLong())
        TYPE_FLOAT32 -> GgufValue.Decimal(cursor.readFloat32().toDouble())
        TYPE_BOOL -> GgufValue.Flag(cursor.readUInt8() != 0)
        TYPE_STRING -> GgufValue.Text(cursor.readString())
        TYPE_ARRAY -> readArray(cursor, depth)
        TYPE_UINT64 -> GgufValue.Whole(cursor.readUInt64())
        TYPE_INT64 -> GgufValue.Whole(cursor.readUInt64())
        TYPE_FLOAT64 -> GgufValue.Decimal(cursor.readFloat64())
        else -> throw GgufFormatException("unknown GGUF metadata value type $type at offset ${cursor.offset}")
    }

    private fun readArray(cursor: Cursor, depth: Int): GgufValue {
        if (depth >= MAX_NESTING) {
            throw GgufFormatException(
                "GGUF metadata array nested deeper than $MAX_NESTING levels at offset ${cursor.offset}",
            )
        }
        val elementType = cursor.readUInt32()
        val count = cursor.readCount("array length")
        if (count > MAX_ARRAY_ITEMS) {
            throw GgufFormatException(
                "GGUF array of $count items at offset ${cursor.offset} exceeds the $MAX_ARRAY_ITEMS item limit",
            )
        }
        val values = ArrayList<GgufValue>(count.toInt().coerceAtMost(1024))
        repeat(count.toInt()) { values += readTyped(cursor, elementType, depth + 1) }
        return GgufValue.Items(values)
    }

    private class Cursor(input: InputStream) {
        private val stream = if (input.markSupported()) input else BufferedInputStream(input)
        var offset: Long = 0
            private set

        fun readUInt8(): Int {
            val byte = stream.read()
            if (byte < 0) throw truncated(1)
            offset += 1
            return byte
        }

        /** Reads up to [size] bytes, returning fewer only at end of stream. Used for the magic. */
        fun readPrefix(size: Int): ByteArray {
            val bytes = ByteArray(size)
            var read = 0
            while (read < size) {
                val count = stream.read(bytes, read, size - read)
                if (count < 0) break
                read += count
                offset += count
            }
            return bytes.copyOf(read)
        }

        fun readUInt16(): Int {
            val first = readUInt8()
            return first or (readUInt8() shl 8)
        }

        fun readUInt32(): Long {
            var value = 0L
            for (shift in 0 until 4) value = value or (readUInt8().toLong() shl (8 * shift))
            return value
        }

        fun readUInt64(): Long {
            var value = 0L
            for (shift in 0 until 8) value = value or (readUInt8().toLong() shl (8 * shift))
            return value
        }

        fun readFloat32(): Float = Float.fromBits(readUInt32().toInt())

        fun readFloat64(): Double = Double.fromBits(readUInt64())

        fun readCount(label: String): Long {
            val value = readUInt64()
            if (value < 0) {
                throw GgufFormatException(
                    "GGUF $label is out of range: ${java.lang.Long.toUnsignedString(value)}",
                )
            }
            return value
        }

        fun readString(): String {
            val length = readCount("string length")
            if (length > MAX_STRING_BYTES) {
                throw GgufFormatException(
                    "GGUF string of $length bytes at offset $offset exceeds the $MAX_STRING_BYTES byte limit",
                )
            }
            val bytes = ByteArray(length.toInt())
            readFully(bytes)
            return String(bytes, Charsets.UTF_8)
        }

        private fun readFully(target: ByteArray) {
            var read = 0
            while (read < target.size) {
                val count = stream.read(target, read, target.size - read)
                if (count < 0) throw truncated(target.size - read)
                read += count
                offset += count
            }
        }

        private fun truncated(needed: Int): GgufFormatException {
            if (offset + needed > MAX_HEADER_BYTES) {
                return GgufFormatException(
                    "GGUF header exceeds the $MAX_HEADER_BYTES byte parse limit at offset $offset",
                )
            }
            return GgufFormatException("truncated GGUF header: needed $needed more byte(s) at offset $offset")
        }
    }
}

private const val MAGIC_BYTES = 4
private val GGUF_MAGIC = "GGUF".toByteArray(Charsets.US_ASCII)
private const val MAX_METADATA_ENTRIES = 1_000_000L
private const val MAX_STRING_BYTES = 16L * 1024 * 1024
private const val MAX_ARRAY_ITEMS = 16_000_000L
private const val MAX_NESTING = 2
private const val MAX_HEADER_BYTES = 256L * 1024 * 1024

private const val TYPE_UINT8 = 0L
private const val TYPE_INT8 = 1L
private const val TYPE_UINT16 = 2L
private const val TYPE_INT16 = 3L
private const val TYPE_UINT32 = 4L
private const val TYPE_INT32 = 5L
private const val TYPE_FLOAT32 = 6L
private const val TYPE_BOOL = 7L
private const val TYPE_STRING = 8L
private const val TYPE_ARRAY = 9L
private const val TYPE_UINT64 = 10L
private const val TYPE_INT64 = 11L
private const val TYPE_FLOAT64 = 12L
