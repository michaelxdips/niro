package com.niro.chat.data.attachment

import com.niro.tool.builtin.Sandbox
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class Wave4MediaBudgetTest {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun storeStreamRejectsDeclaredOversizeZeroReadAndAbortsUndeclaredOverflow() {
        val root = File(folder.root, "attachments")
        val store = AttachmentStore(root = root, maxBytes = 1024L)

        val counting = CountingInputStream(ByteArray(2048) { 0x42 })
        val declaredRejected = store.storeStream(counting, "application/pdf", declaredSize = 2048L)
        assertTrue(declaredRejected.isFailure)
        assertEquals("Declared oversize must refuse before reading stream bytes", 0L, counting.bytesRead)
        assertTrue(store.storedNames().isEmpty())

        val undeclaredOverflow = ByteArrayInputStream(ByteArray(2048) { 0x41 })
        val overflowResult = store.storeStream(undeclaredOverflow, "application/pdf", declaredSize = null)
        assertTrue(overflowResult.isFailure)
        assertTrue("All .part leftovers must be removed on abort", root.listFiles().orEmpty().isEmpty())

        val validBytes = "%PDF-1.4\nhello streaming media".toByteArray(Charsets.UTF_8)
        val expected = store.store(validBytes, "application/pdf").getOrThrow()
        val root2 = File(folder.root, "attachments2")
        val store2 = AttachmentStore(root = root2, maxBytes = 1024L)
        val streamed = store2.storeStream(ByteArrayInputStream(validBytes), "application/pdf", declaredSize = validBytes.size.toLong()).getOrThrow()
        assertEquals(expected.sha256, streamed.sha256)
        assertEquals(expected.storedName, streamed.storedName)
        assertEquals(expected.byteSize, streamed.byteSize)
    }

    @Test
    fun encodeBase64StreamingMatchesStandardEncoderAcrossChunkBoundaries() {
        val store = AttachmentStore(root = File(folder.root, "b64"), maxBytes = 256L * 1024L)
        val sizes = listOf(48 * 1024, 48 * 1024 + 1, 48 * 1024 + 2, 105_003)
        sizes.forEachIndexed { idx, size ->
            val raw = ByteArray(size) { i -> ((i * 31 + idx) and 0xFF).toByte() }
            val stored = store.store(raw, "image/png").getOrThrow()
            val streamedB64 = store.encodeBase64Streaming(stored.storedName, maxBytes = 256L * 1024L).getOrThrow()
            val expectedB64 = Base64.getEncoder().encodeToString(raw)
            assertEquals("Base64 mismatch for size $size", expectedB64, streamedB64)
        }

        val small = store.store(ByteArray(128) { 7 }, "image/png").getOrThrow()
        assertTrue(store.encodeBase64Streaming(small.storedName, maxBytes = 64L).isFailure)
        assertTrue(store.encodeBase64Streaming("0".repeat(64) + ".png").isFailure)
    }

    @Test
    fun stageStreamEnforcesCapBeforeReadAndStagesPdfInStoreAndSandbox() {
        val store = AttachmentStore(root = File(folder.root, "att"), maxBytes = 4096L)
        val sandbox = Sandbox(File(folder.root, "sandbox"))
        val stager = AttachmentStager(store, sandbox)

        val oversized = CountingInputStream(ByteArray(8192) { 1 })
        val refused = stager.stageStream(
            input = oversized,
            fileName = "huge.pdf",
            declaredMime = "application/pdf",
            declaredSize = 8192L,
            maxBytes = 4096L,
        )
        assertTrue(refused.isFailure)
        assertEquals(0L, oversized.bytesRead)

        val pdfBytes = "%PDF-1.7 streamed doc".toByteArray(Charsets.UTF_8)
        val staged = stager.stageStream(
            input = ByteArrayInputStream(pdfBytes),
            fileName = "notes.pdf",
            declaredMime = "application/pdf",
            declaredSize = pdfBytes.size.toLong(),
            maxBytes = 4096L,
        ).getOrThrow()
        assertEquals(AttachmentKind.DOCUMENT, staged.kind)
        assertTrue(store.exists(staged.storedName!!))
        assertTrue(stager.findMissing(listOf(staged)).isEmpty())
    }

    @Test
    fun pendingPayloadEnforcesTurnMediaBudgetAndDetectsMissingFiles() {
        val storeRoot = File(folder.root, "att-budget")
        val store = AttachmentStore(root = storeRoot)
        val sandbox = Sandbox(File(folder.root, "sb-budget"))
        val stager = AttachmentStager(store, sandbox, downscale = { bytes, mime ->
            Result.success(ImageDownscaler.Result(bytes, mime))
        })

        val imgA = stager.stage(ByteArray(600) { 1 }, "a.png", "image/png").getOrThrow()
        val imgB = stager.stage(ByteArray(600) { 2 }, "b.png", "image/png").getOrThrow()

        // Over total turn cap.
        val overTotal = stager.pendingPayload(
            staged = listOf(imgA, imgB),
            budget = TurnMediaBudget(maxPerFileBytes = 1000L, maxTotalTurnBytes = 1000L, maxAttachmentsPerTurn = 5),
        )
        assertTrue(overTotal.isFailure)

        // Over attachment count cap.
        val overCount = stager.pendingPayload(
            staged = listOf(imgA, imgB),
            budget = TurnMediaBudget(maxPerFileBytes = 2000L, maxTotalTurnBytes = 2000L, maxAttachmentsPerTurn = 1),
        )
        assertTrue(overCount.isFailure)

        // Within budget succeeds cleanly.
        val ok = stager.pendingPayload(
            staged = listOf(imgA, imgB),
            budget = TurnMediaBudget(maxPerFileBytes = 1000L, maxTotalTurnBytes = 1500L, maxAttachmentsPerTurn = 5),
        ).getOrThrow()
        assertEquals(2, ok.size)

        // Externally deleted blob -> findMissing detects and pendingPayload fails clearly.
        assertTrue(store.delete(imgB.storedName!!))
        val missing = stager.findMissing(listOf(imgA, imgB))
        assertEquals(listOf(imgB), missing)
        assertTrue(stager.pendingPayload(listOf(imgA, imgB)).isFailure)
    }

    private class CountingInputStream(data: ByteArray) : InputStream() {
        private val inner = ByteArrayInputStream(data)
        var bytesRead: Long = 0L
            private set

        override fun read(): Int {
            val v = inner.read()
            if (v >= 0) bytesRead += 1
            return v
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = inner.read(b, off, len)
            if (n > 0) bytesRead += n
            return n
        }
    }
}
