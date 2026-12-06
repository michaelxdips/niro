package com.niro.chat.data.attachment

import com.niro.data.database.AttachmentDao
import com.niro.data.database.AttachmentEntity
import com.niro.tool.builtin.Sandbox
import java.io.File
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The pipeline without Android: classification, staging, the prompt line, wire encoding and the
 * attachment-table rows. The image transform is injected so the test runs on the JVM.
 */
class AttachmentPipelineTest {

    @get:Rule
    val temporary = TemporaryFolder()

    private fun stager(identityImage: Boolean = false): Pair<AttachmentStager, AttachmentStore> {
        val store = AttachmentStore(File(temporary.root, "attachments"))
        val sandbox = Sandbox.under(temporary.root)
        val downscale: (ByteArray, String) -> Result<ImageDownscaler.Result> = { bytes, mime ->
            if (identityImage) Result.success(ImageDownscaler.Result(bytes, mime))
            else Result.failure(IllegalStateException("downscale must not run for a document"))
        }
        return AttachmentStager(store, sandbox, downscale) to store
    }

    @Test
    fun `classification trusts the extension over a generic declared type`() {
        assertEquals("text/plain", AttachmentTypes.classify("Main.kt", "application/octet-stream")!!.mimeType)
        assertEquals("application/pdf", AttachmentTypes.classify("report.PDF", null)!!.mimeType)
        assertEquals(AttachmentKind.IMAGE, AttachmentTypes.classify("photo.jpeg", null)!!.kind)
        assertEquals(AttachmentKind.DOCUMENT, AttachmentTypes.classify("sheet.xlsx", null)!!.kind)
        assertNull(AttachmentTypes.classify("mystery.bin", "application/octet-stream"))
    }

    @Test
    fun `image downscale never upscales and keeps the aspect ratio`() {
        assertEquals(1568 to 784, ImageDownscaler.scaledSize(3136, 1568))
        assertEquals(400 to 300, ImageDownscaler.scaledSize(400, 300))
        assertEquals(1568 to 1568, ImageDownscaler.scaledSize(4000, 4000))
    }

    @Test
    fun `a document is stored, staged into the sandbox inbox and named by one prompt line`() {
        val (stager, store) = stager()
        val staged = stager.stage("pdf bytes".toByteArray(), "Report.pdf", "application/pdf").getOrThrow()

        assertEquals(AttachmentKind.DOCUMENT, staged.kind)
        assertEquals("application/pdf", staged.mimeType)
        assertNotNull(staged.storedName)
        assertEquals("pdf bytes", String(store.read(staged.storedName!!).getOrThrow()))
        val path = staged.sandboxPath!!
        assertTrue(path.startsWith("inbox/"))
        assertTrue(path.endsWith("Report.pdf"))
        assertEquals("pdf bytes", File(temporary.root, "tool-sandbox/$path").readText())

        val line = AttachmentPrompt.line(staged)!!
        assertTrue(line.startsWith("Attachment: inbox/"))
        assertTrue(line.contains("pdf_extract_text"))
    }

    @Test
    fun `each document type names the tool that can read it`() {
        assertEquals("docx_read", AttachmentTypes.toolHint(AttachmentTypes.classify("a.docx", null)!!.mimeType))
        assertEquals("xlsx_read", AttachmentTypes.toolHint(AttachmentTypes.classify("a.xlsx", null)!!.mimeType))
        assertEquals("csv_read", AttachmentTypes.toolHint(AttachmentTypes.classify("a.csv", null)!!.mimeType))
        assertEquals("archive_unzip", AttachmentTypes.toolHint(AttachmentTypes.classify("a.zip", null)!!.mimeType))
        assertEquals("file_read", AttachmentTypes.toolHint(AttachmentTypes.classify("a.kt", null)!!.mimeType))
    }

    @Test
    fun `a zip is staged for archive_unzip but is not added to the media store`() {
        val (stager, store) = stager()
        val staged = stager.stage("PK".toByteArray(), "logs.zip", "application/zip").getOrThrow()

        assertNull(staged.storedName)
        assertTrue(staged.sandboxPath!!.endsWith("logs.zip"))
        assertEquals(emptyList<String>(), store.storedNames())
    }

    @Test
    fun `an image is storable and becomes a base64 pending payload for the turn`() {
        val (stager, _) = stager(identityImage = true)
        val bytes = "image bytes".toByteArray()
        val staged = stager.stage(bytes, "shot.png", "image/png").getOrThrow()

        assertNull(staged.sandboxPath)
        val pending = stager.pendingPayload(listOf(staged)).getOrThrow().single()
        assertEquals(staged.token, pending.token)
        assertEquals("image/png", pending.mimeType)
        assertEquals(Base64.getEncoder().encodeToString(bytes), pending.base64)
        assertEquals("shot.png", pending.displayName)
    }

    @Test
    fun `documents never enter the wire payload`() {
        val (stager, _) = stager()
        val document = stager.stage("pdf".toByteArray(), "a.pdf", "application/pdf").getOrThrow()

        assertEquals(emptyList<Any>(), stager.pendingPayload(listOf(document)).getOrThrow())
    }

    @Test
    fun `documents require a provider that can call tools`() {
        val (stager, _) = stager(identityImage = true)
        val document = stager.stage("pdf".toByteArray(), "Report.pdf", "application/pdf").getOrThrow()
        val image = stager.stage("img".toByteArray(), "shot.png", "image/png").getOrThrow()

        assertFalse(AttachmentPrompt.canSendDocuments(listOf(document), supportsTools = false))
        assertTrue(AttachmentPrompt.canSendDocuments(listOf(document), supportsTools = true))
        assertTrue(AttachmentPrompt.canSendDocuments(emptyList(), supportsTools = false))
        assertTrue(AttachmentPrompt.canSendDocuments(listOf(image), supportsTools = false))
        val restoredDraft = "Summarise this\n${AttachmentPrompt.line(document)}"
        assertFalse(AttachmentPrompt.canSendDocuments(emptyList(), supportsTools = false, text = restoredDraft))
        assertTrue(AttachmentPrompt.canSendDocuments(emptyList(), supportsTools = true, text = restoredDraft))
        assertTrue(AttachmentPrompt.canSendDocuments(emptyList(), supportsTools = false, text = "Attachment: an ordinary sentence"))
    }

    @Test
    fun `a non-image is excluded from the payload yet still named by its prompt line`() {
        val (stager, _) = stager(identityImage = true)
        val image = stager.stage("img".toByteArray(), "shot.png", "image/png").getOrThrow()
        val document = stager.stage("pdf".toByteArray(), "Report.pdf", "application/pdf").getOrThrow()

        val payload = stager.pendingPayload(listOf(image, document)).getOrThrow()

        assertEquals(listOf(image.token), payload.map { it.token })
        assertTrue(payload.none { it.mimeType == document.mimeType })
        val line = AttachmentPrompt.line(document)!!
        assertTrue(line.contains(document.sandboxPath!!))
        assertTrue(AttachmentPrompt.append("summarise this", listOf(image, document)).contains(line))
    }

    @Test
    fun `duplicate content keeps one row token and repeated staging is idempotent`() {
        val (stager, store) = stager()
        val first = stager.stage("same".toByteArray(), "a.txt", "text/plain").getOrThrow()
        val second = stager.stage("same".toByteArray(), "b.txt", "text/plain").getOrThrow()

        assertEquals(first.token, second.token)
        assertEquals(first.storedName, second.storedName)
        assertEquals(1, store.storedNames().size)
    }

    @Test
    fun `the prompt line is appended once and removed with its chip`() {
        val (stager, _) = stager()
        val first = stager.stage("one".toByteArray(), "one.pdf", "application/pdf").getOrThrow()
        val second = stager.stage("two".toByteArray(), "two.xlsx", null).getOrThrow()
        val appended = AttachmentPrompt.append("find the totals", listOf(first, second))

        assertEquals(2, appended.lines().count { it.startsWith("Attachment: ") })
        assertEquals(appended, AttachmentPrompt.append(appended, listOf(first, second)))
        assertTrue(AttachmentPrompt.removeLine(appended, AttachmentPrompt.line(first)!!).contains("find the totals"))
        assertTrue(AttachmentPrompt.removeLine(appended, AttachmentPrompt.line(first)!!).lines().none { it.trim() == AttachmentPrompt.line(first) })
    }

    @Test
    fun `admission writes one attachment row per stored file and leaves it unfinalized`() {
        val (stager, _) = stager(identityImage = true)
        val image = stager.stage("img".toByteArray(), "a.png", "image/png").getOrThrow()
        val document = stager.stage("doc".toByteArray(), "a.pdf", "application/pdf").getOrThrow()
        val dao = RecordingAttachmentDao()

        val written = runBlockingTest { AttachmentReferences(dao).persist("m1", listOf(image, document), 42L) }

        assertEquals(2, written)
        assertEquals(listOf("m1", "m1"), dao.inserts.map { it.messageId })
        assertEquals(listOf(42L, 42L), dao.inserts.map { it.createdAtEpochMs })
        assertTrue(dao.inserts.all { it.finalizedAtEpochMs == null })
        assertEquals(image.sha256, dao.inserts.first().sha256)
        assertEquals(document.sha256, dao.inserts.last().sha256)
    }

    private class RecordingAttachmentDao : AttachmentDao {
        data class Insert(
            val messageId: String,
            val token: String,
            val mimeType: String,
            val byteSize: Long,
            val sha256: String,
            val storedName: String,
            val createdAtEpochMs: Long,
            val finalizedAtEpochMs: Long?,
        )

        val inserts = mutableListOf<Insert>()

        override suspend fun insert(
            messageId: String,
            token: String,
            mimeType: String,
            byteSize: Long,
            sha256: String,
            storedName: String,
            createdAtEpochMs: Long,
            finalizedAtEpochMs: Long?,
        ) {
            inserts += Insert(messageId, token, mimeType, byteSize, sha256, storedName, createdAtEpochMs, finalizedAtEpochMs)
        }

        override suspend fun forMessage(messageId: String): List<AttachmentEntity> = emptyList()

        override suspend fun referencedStoredNames(): List<String> = inserts.map { it.storedName }

        override suspend fun referenceCount(storedName: String): Int = inserts.count { it.storedName == storedName }

        override suspend fun deleteForMessage(messageId: String): Int = 0

        override suspend fun markFinalized(messageId: String, finalizedAtEpochMs: Long): Int = 0
    }
}

/** Tiny bridge so the test does not need kotlinx-coroutines-test for one suspend call. */
private fun <T> runBlockingTest(block: suspend () -> T): T =
    kotlinx.coroutines.runBlocking { block() }
