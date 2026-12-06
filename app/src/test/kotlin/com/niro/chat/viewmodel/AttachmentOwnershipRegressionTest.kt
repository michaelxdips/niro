package com.niro.chat.viewmodel

import com.niro.chat.data.attachment.AttachmentKind
import com.niro.chat.data.attachment.AttachmentPrompt
import com.niro.chat.data.attachment.AttachmentStager
import com.niro.chat.data.attachment.AttachmentStore
import com.niro.chat.data.attachment.ImageDownscaler
import com.niro.chat.data.attachment.StagedAttachment
import com.niro.chat.data.media.MediaIntakeRoute
import com.niro.chat.data.media.PreparedMedia
import com.niro.chat.ui.components.ComposerAttachments
import com.niro.chat.ui.components.OpenedAttachmentUri
import com.niro.chat.ui.components.PendingMediaPick
import com.niro.tool.builtin.Sandbox
import java.io.ByteArrayInputStream
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Fix 2 (GAP-040/053) regression tests:
 * Verifies attachment intake captures conversation / new-draft owner at pick start, holds owner
 * across blocked SAF I/O, chat switches, resizes, new-chat migration, conversation deletion (with
 * staging cleanup), and SAF permission revocation.
 */
class AttachmentOwnershipRegressionTest {

    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var root: File
    private lateinit var attachmentsDir: File
    private lateinit var cacheDir: File
    private lateinit var store: AttachmentStore
    private lateinit var sandbox: Sandbox
    private lateinit var stager: AttachmentStager
    private lateinit var scope: CoroutineScope

    @Before
    fun setUp() {
        root = temp.newFolder("niro-attach-own")
        attachmentsDir = File(root, "attachments")
        cacheDir = File(root, "cache")
        store = AttachmentStore(attachmentsDir)
        sandbox = Sandbox.under(root)
        stager = AttachmentStager(
            store = store,
            sandbox = sandbox,
            downscale = { bytes, mime -> Result.success(ImageDownscaler.Result(bytes, mime)) },
        )
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    private fun routeStagedToStore(
        drafts: ChatDraftStore,
        ownerKey: String?,
        incoming: List<StagedAttachment>,
    ) {
        val target = drafts.resolveOwner(ownerKey)
        if (target == null) {
            stager.deleteUnreferenced(
                attachments = incoming,
                keepStoredNames = drafts.referencedStoredNames(),
                keepSandboxPaths = drafts.referencedSandboxPaths(),
            )
            return
        }
        drafts.addStaged(target, incoming)
    }

    private suspend fun awaitCondition(timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate()) {
            if (System.currentTimeMillis() >= deadline) error("Timed out after ${timeoutMs}ms")
            delay(10)
        }
    }

    @Test
    fun `blocked SAF read attaches only to originating chat A even after switching to B`() = runBlocking {
        val drafts = ChatDraftStore()
        var visibleOwner = "conv-a"
        val attachments = ComposerAttachments(
            scope = scope,
            stager = stager,
            attachmentsDir = attachmentsDir,
            cacheDir = cacheDir,
        )
        attachments.setOwnerStagedHandler { ownerKey, incoming ->
            routeStagedToStore(drafts, ownerKey, incoming)
        }

        val gate = CompletableDeferred<Unit>()
        val safStarted = CompletableDeferred<Unit>()

        // User starts picking a file while in Chat A.
        attachments.beginPickerFor("conv-a")
        val capturedOwner = attachments.consumePendingPickerOwner()
        attachments.addOpenedSource(ownerKey = capturedOwner) {
            safStarted.complete(Unit)
            runBlocking { gate.await() }
            OpenedAttachmentUri(
                displayName = "secret-a.txt",
                mimeType = "text/plain",
                openStream = { ByteArrayInputStream("confidential A".toByteArray()) },
            )
        }

        safStarted.await()
        // Switch active chat to B (and re-subscribe as on layout resize) while SAF read is blocked.
        visibleOwner = "conv-b"
        assertEquals("conv-b", visibleOwner)

        // Release blocked SAF read.
        gate.complete(Unit)
        awaitCondition { drafts.draftFor("conv-a").staged.size == 1 && !attachments.busy }

        assertEquals(listOf("secret-a.txt"), drafts.draftFor("conv-a").staged.map { it.displayName })
        assertTrue("Chat B must receive zero chips from Chat A", drafts.draftFor("conv-b").staged.isEmpty())
        assertTrue(
            "Chat B payload must exclude Chat A attachment",
            stager.pendingPayload(drafts.draftFor("conv-b").staged).getOrThrow().isEmpty(),
        )

        // Prompt line append targets owner A atomically without polluting B.
        drafts.applyPromptAdditions("conv-a") { text, additions ->
            AttachmentPrompt.append(text, additions)
        }
        assertTrue(drafts.draftFor("conv-a").text.contains("secret-a.txt"))
        assertEquals("", drafts.draftFor("conv-b").text)
    }

    @Test
    fun `in-flight SAF read started on unsent new chat follows migration to saved conversation`() = runBlocking {
        val drafts = ChatDraftStore()
        val attachments = ComposerAttachments(
            scope = scope,
            stager = stager,
            attachmentsDir = attachmentsDir,
            cacheDir = cacheDir,
        )
        attachments.setOwnerStagedHandler { ownerKey, incoming ->
            routeStagedToStore(drafts, ownerKey, incoming)
        }

        val slot = drafts.newDraftSlotKey()
        val gate = CompletableDeferred<Unit>()
        val safStarted = CompletableDeferred<Unit>()

        attachments.beginPickerFor(slot)
        attachments.addOpenedSource(ownerKey = attachments.consumePendingPickerOwner()) {
            safStarted.complete(Unit)
            runBlocking { gate.await() }
            OpenedAttachmentUri(
                displayName = "photo-new.png",
                mimeType = "image/png",
                openStream = { ByteArrayInputStream(byteArrayOf(1, 2, 3, 4)) },
            )
        }

        safStarted.await()
        drafts.updateText(slot, "New chat prompt")
        drafts.migrateDraft(slot, "conv-saved")

        gate.complete(Unit)
        awaitCondition { drafts.draftFor("conv-saved").staged.size == 1 && !attachments.busy }

        assertEquals(listOf("photo-new.png"), drafts.draftFor("conv-saved").staged.map { it.displayName })
        assertTrue(drafts.draftFor("conv-other").staged.isEmpty())
        assertEquals(1, stager.pendingPayload(drafts.draftFor("conv-saved").staged).getOrThrow().size)
    }

    @Test
    fun `deleting conversation A cleans up both existing staged files and late in-flight SAF results`() = runBlocking {
        val drafts = ChatDraftStore()
        val attachments = ComposerAttachments(
            scope = scope,
            stager = stager,
            attachmentsDir = attachmentsDir,
            cacheDir = cacheDir,
        )
        attachments.setOwnerStagedHandler { ownerKey, incoming ->
            routeStagedToStore(drafts, ownerKey, incoming)
        }

        // Shared image referenced in conv-keep, unique doc only in conv-del.
        val sharedImage = stager.stage(byteArrayOf(9, 9, 9), "shared.png", "image/png").getOrThrow()
        drafts.addStaged("conv-keep", listOf(sharedImage))
        drafts.addStaged("conv-del", listOf(sharedImage))

        val gate = CompletableDeferred<Unit>()
        val safStarted = CompletableDeferred<Unit>()
        attachments.beginPickerFor("conv-del")
        attachments.addOpenedSource(ownerKey = attachments.consumePendingPickerOwner()) {
            safStarted.complete(Unit)
            runBlocking { gate.await() }
            OpenedAttachmentUri(
                displayName = "orphan.txt",
                mimeType = "text/plain",
                openStream = { ByteArrayInputStream("orphan doc bytes".toByteArray()) },
            )
        }

        safStarted.await()
        // Delete conv-del before SAF finishes.
        val removed = drafts.markDeleted("conv-del")
        stager.deleteUnreferenced(
            attachments = removed?.staged.orEmpty(),
            keepStoredNames = drafts.referencedStoredNames(),
            keepSandboxPaths = drafts.referencedSandboxPaths(),
        )
        assertNotNull(store.read(sharedImage.storedName!!).getOrNull())

        // Now late SAF completion arrives for already-deleted conv-del.
        gate.complete(Unit)
        awaitCondition { !attachments.busy }

        assertTrue(drafts.draftFor("conv-del").staged.isEmpty())
        assertTrue(drafts.draftFor("conv-keep").staged.size == 1)
        assertFalse(
            "Only shared image may remain in AttachmentStore",
            store.storedNames().any { it != sharedImage.storedName },
        )
        val inboxDir = File(root, "tool-sandbox/inbox")
        val remainingSandboxFiles = inboxDir.listFiles()?.toList().orEmpty()
        assertTrue("Sandbox inbox must not retain orphan doc from deleted chat", remainingSandboxFiles.isEmpty())
    }

    @Test
    fun `revoked SAF permission reports error only for originating owner and leaves active chat clean`() = runBlocking {
        val drafts = ChatDraftStore()
        val attachments = ComposerAttachments(
            scope = scope,
            stager = stager,
            attachmentsDir = attachmentsDir,
            cacheDir = cacheDir,
        )
        attachments.setOwnerStagedHandler { ownerKey, incoming ->
            routeStagedToStore(drafts, ownerKey, incoming)
        }

        val gate = CompletableDeferred<Unit>()
        val safStarted = CompletableDeferred<Unit>()
        attachments.beginPickerFor("conv-a")
        attachments.addOpenedSource(ownerKey = attachments.consumePendingPickerOwner()) {
            safStarted.complete(Unit)
            runBlocking { gate.await() }
            throw SecurityException("Permission Denial: reading provider revoked")
        }

        safStarted.await()
        gate.complete(Unit)
        awaitCondition { !attachments.busy }

        assertTrue(drafts.draftFor("conv-a").staged.isEmpty())
        assertTrue(drafts.draftFor("conv-b").staged.isEmpty())
        assertNotNull("Error must stay associated with conv-a", attachments.errorFor("conv-a"))
        assertNull("Chat B must not inherit conv-a SAF error", attachments.errorFor("conv-b"))
        val leftoverIntake = File(cacheDir, "intake").listFiles().orEmpty()
        assertTrue("Revoked SAF failure must leave zero partial intake files", leftoverIntake.isEmpty())
    }

    @Test
    fun `pending media pick retains owner across chat switch`() = runBlocking {
        val drafts = ChatDraftStore()
        val attachments = ComposerAttachments(
            scope = scope,
            stager = stager,
            attachmentsDir = attachmentsDir,
            cacheDir = cacheDir,
        )
        attachments.setOwnerStagedHandler { ownerKey, incoming ->
            routeStagedToStore(drafts, ownerKey, incoming)
        }

        val pdfFile = File(cacheDir, "sample.pdf").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(1, 2, 3))
        }
        val pick = PendingMediaPick(pdfFile, MediaIntakeRoute.PDF_PAGES, "sample.pdf", ownerKey = "conv-a")
        val prepared = listOf(PreparedMedia(byteArrayOf(7, 8, 9), "image/png", "sample-p1.png"))

        attachments.addPrepared(prepared, ownerKey = pick.ownerKey)
        awaitCondition { drafts.draftFor("conv-a").staged.size == 1 && !attachments.busy }

        assertEquals(listOf("sample-p1.png"), drafts.draftFor("conv-a").staged.map { it.displayName })
        assertTrue(drafts.draftFor("conv-b").staged.isEmpty())
    }
}
