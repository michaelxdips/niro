package com.niro.provider.local

import java.io.ByteArrayOutputStream

/** GGUF metadata value the fixture can write. Only the types the parser must handle. */
internal sealed interface GgufMeta {
    data class Text(val value: String) : GgufMeta
    data class UInt32(val value: Long) : GgufMeta
    data class Whole(val value: Long) : GgufMeta
    data class Decimal(val value: Float) : GgufMeta
    data class Flag(val value: Boolean) : GgufMeta
    data class Texts(val values: List<String>) : GgufMeta
}

/**
 * Builds a synthetic GGUF header: magic, version, tensor count, metadata block. No tensor info or
 * tensor data is written because the parser stops at the metadata block.
 */
internal fun ggufHeader(
    version: Int = 3,
    tensorCount: Long = 0,
    magic: ByteArray = "GGUF".toByteArray(Charsets.US_ASCII),
    metadata: List<Pair<String, GgufMeta>> = emptyList(),
): ByteArray {
    val out = ByteArrayOutputStream()
    out.write(magic)
    writeUInt32(out, version.toLong())
    writeUInt64(out, tensorCount)
    writeUInt64(out, metadata.size.toLong())
    metadata.forEach { (key, value) ->
        writeString(out, key)
        writeMeta(out, value)
    }
    return out.toByteArray()
}

private fun writeMeta(out: ByteArrayOutputStream, value: GgufMeta) {
    when (value) {
        is GgufMeta.UInt32 -> {
            writeUInt32(out, 4)
            writeUInt32(out, value.value)
        }

        is GgufMeta.Whole -> {
            writeUInt32(out, 10)
            writeUInt64(out, value.value)
        }

        is GgufMeta.Decimal -> {
            writeUInt32(out, 6)
            writeUInt32(out, value.value.toRawBits().toLong())
        }

        is GgufMeta.Flag -> {
            writeUInt32(out, 7)
            out.write(if (value.value) 1 else 0)
        }

        is GgufMeta.Text -> {
            writeUInt32(out, 8)
            writeString(out, value.value)
        }

        is GgufMeta.Texts -> {
            writeUInt32(out, 9)
            writeUInt32(out, 8)
            writeUInt64(out, value.values.size.toLong())
            value.values.forEach { writeString(out, it) }
        }
    }
}

private fun writeString(out: ByteArrayOutputStream, value: String) {
    val bytes = value.toByteArray(Charsets.UTF_8)
    writeUInt64(out, bytes.size.toLong())
    out.write(bytes)
}

private fun writeUInt32(out: ByteArrayOutputStream, value: Long) {
    for (shift in 0 until 4) out.write(((value shr (8 * shift)) and 0xFF).toInt())
}

private fun writeUInt64(out: ByteArrayOutputStream, value: Long) {
    for (shift in 0 until 8) out.write(((value shr (8 * shift)) and 0xFF).toInt())
}
