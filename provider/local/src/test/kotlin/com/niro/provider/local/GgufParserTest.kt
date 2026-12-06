package com.niro.provider.local

import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The parser is the only GGUF reader, so it is exercised against a byte fixture built in the test. */
class GgufParserTest {

    @Test
    fun `reads magic version tensor count and every metadata type`() {
        val bytes = ggufHeader(
            version = 3,
            tensorCount = 291,
            metadata = listOf(
                "general.architecture" to GgufMeta.Text("llama"),
                "llama.context_length" to GgufMeta.UInt32(4096),
                "llama.rope.freq_base" to GgufMeta.Decimal(10_000f),
                "general.use_parallel" to GgufMeta.Flag(true),
                "general.some_count" to GgufMeta.Whole(7),
                "tokenizer.ggml.tokens" to GgufMeta.Texts(listOf("<unk>", "<s>", "</s>")),
            ),
        )

        val header = GgufParser.parse(ByteArrayInputStream(bytes))

        assertEquals(3, header.version)
        assertEquals(291L, header.tensorCount)
        assertEquals(6L, header.metadataCount)
        assertEquals("llama", header.architecture)
        assertEquals(4096, header.contextLength)
        assertEquals(
            GgufValue.Items(listOf(GgufValue.Text("<unk>"), GgufValue.Text("<s>"), GgufValue.Text("</s>"))),
            header.metadata["tokenizer.ggml.tokens"],
        )
        assertEquals(GgufValue.Decimal(10_000.0), header.metadata["llama.rope.freq_base"])
        assertEquals(GgufValue.Flag(true), header.metadata["general.use_parallel"])
        assertEquals(GgufValue.Whole(7), header.metadata["general.some_count"])
    }

    @Test
    fun `reports no context length when the architecture key is missing`() {
        val header = GgufParser.parse(
            ByteArrayInputStream(ggufHeader(metadata = listOf("general.name" to GgufMeta.Text("tiny")))),
        )

        assertNull(header.architecture)
        assertNull(header.contextLength)
        assertEquals("tiny", header.name)
    }

    @Test
    fun `rejects a file that is not GGUF with a specific message`() {
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47) + ByteArray(16)

        val error = assertThrows(GgufFormatException::class.java) {
            GgufParser.parse(ByteArrayInputStream(png))
        }

        assertTrue(error.message!!.startsWith("not a GGUF model: expected magic GGUF, found 0x"))
        assertTrue(error.message!!.contains("0x89504E47"))    }

    @Test
    fun `rejects bytes shorter than the magic`() {
        val error = assertThrows(GgufFormatException::class.java) {
            GgufParser.parse(ByteArrayInputStream(byteArrayOf(0x47, 0x47)))
        }

        assertEquals("not a GGUF model: file is shorter than the 4 byte magic", error.message)
    }

    @Test
    fun `rejects a truncated header`() {
        val full = ggufHeader(metadata = listOf("general.name" to GgufMeta.Text("tiny")))

        val error = assertThrows(GgufFormatException::class.java) {
            GgufParser.parse(ByteArrayInputStream(full.copyOf(full.size - 2)))
        }

        assertTrue(error.message!!.startsWith("truncated GGUF header: needed "))
    }

    @Test
    fun `rejects a version this build cannot read`() {
        val bytes = ggufHeader(version = 1)

        val error = assertThrows(GgufFormatException::class.java) {
            GgufParser.parse(ByteArrayInputStream(bytes))
        }

        assertTrue(error.message!!.startsWith("unsupported GGUF version 1"))
    }
}
