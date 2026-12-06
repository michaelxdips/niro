package com.niro.tool.builtin

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

sealed interface BinaryVerdict {
    data object Text : BinaryVerdict
    data class Binary(val reason: String) : BinaryVerdict
}

/**
 * Decides whether a byte array is text this reader can show the model.
 *
 * Three cheap, independent signals, because each one alone has a blind spot: a NUL byte catches most
 * binary formats, a control-byte ratio catches the ones without NULs, and strict UTF-8 validation
 * catches the rest. Sampling is deliberate: a 4 MB file must not be decoded just to be refused.
 */
internal object BinaryContent {

    const val SAMPLE_BYTES: Int = 8_192

    fun inspect(bytes: ByteArray, sampleBytes: Int = SAMPLE_BYTES): BinaryVerdict {
        if (bytes.isEmpty()) return BinaryVerdict.Text
        val truncated = bytes.size > sampleBytes
        val sample = if (truncated) bytes.copyOf(sampleBytes) else bytes

        if (sample.size >= 2) {
            val first = sample[0].toInt() and 0xff
            val second = sample[1].toInt() and 0xff
            if ((first == 0xfe && second == 0xff) || (first == 0xff && second == 0xfe)) {
                return BinaryVerdict.Binary("UTF-16 byte order mark; save it as UTF-8 first")
            }
        }

        val nul = sample.indexOf(0.toByte())
        if (nul >= 0) return BinaryVerdict.Binary("NUL byte at offset $nul")

        val controls = sample.count { byte ->
            val value = byte.toInt() and 0xff
            value < 0x20 && value != 0x09 && value != 0x0a && value != 0x0c && value != 0x0d
        }
        if (controls > sample.size / 20) {
            return BinaryVerdict.Binary("$controls control bytes in the first ${sample.size} bytes")
        }

        val candidate = if (truncated) trimIncompleteTail(sample) else sample
        if (!isUtf8(candidate)) return BinaryVerdict.Binary("not valid UTF-8")
        return BinaryVerdict.Text
    }

    private fun isUtf8(bytes: ByteArray): Boolean {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            decoder.decode(ByteBuffer.wrap(bytes))
            true
        } catch (e: CharacterCodingException) {
            false
        }
    }

    /** A sample can stop mid character; that is truncation, not a binary hint. */
    private fun trimIncompleteTail(bytes: ByteArray): ByteArray {
        var index = bytes.size - 1
        var continuation = 0
        while (index >= 0 && (bytes[index].toInt() and 0xc0) == 0x80 && continuation < 3) {
            index--
            continuation++
        }
        if (index < 0) return bytes
        val lead = bytes[index].toInt() and 0xff
        val needed = when {
            lead and 0x80 == 0 -> 1
            lead and 0xe0 == 0xc0 -> 2
            lead and 0xf0 == 0xe0 -> 3
            lead and 0xf8 == 0xf0 -> 4
            else -> 0
        }
        if (needed == 0) return bytes
        return if (bytes.size - index < needed) bytes.copyOf(index) else bytes
    }
}
