package com.niro.chat.data.portability

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Redaction and format gate for portable export.
 *
 * The security claim is one sentence: a stored credential string cannot appear in any export format.
 * This test stores a provider key inside message text, reasoning, and a run error, exports all three
 * formats, and fails if the value survives anywhere. It also proves the redacted JSON is still a
 * valid archive, because a redaction that breaks the backup is not a fix.
 */
class PortableExportFormatTest {

    private fun archiveContainingSecrets(): PortableArchive = PortableArchive(
        formatVersion = PortableArchiveCodec.FORMAT_VERSION,
        exportedAtEpochMs = PortableFixtures.EXPORTED_AT,
        appVersionName = PortableFixtures.APP_VERSION_NAME,
        appVersionCode = PortableFixtures.APP_VERSION_CODE,
        conversations = listOf(
            PortableConversation(
                id = "c1",
                title = "Keys I pasted",
                createdAtEpochMs = 1_000,
                updatedAtEpochMs = 2_000,
                selectedBranchId = "main",
                messages = listOf(
                    PortableFixtures.message(
                        "m1",
                        branch = "main",
                        role = "USER",
                        content = "My key is ${PortableFixtures.STORED_API_KEY} and it should not leak",
                        createdAt = 1_000,
                    ),
                    PortableFixtures.message(
                        "m2",
                        parent = "m1",
                        branch = "main",
                        role = "ASSISTANT",
                        content = "Understood, I will not repeat it.",
                        reasoning = "The user supplied ${PortableFixtures.STORED_API_KEY} in the prompt.",
                        createdAt = 1_500,
                        runId = "r1",
                        finalizedAtEpochMs = 2_000,
                    ),
                ),
                runs = listOf(
                    PortableFixtures.run(
                        id = "r1",
                        userMessageId = "m1",
                        assistantMessageId = "m2",
                        state = "FAILED",
                        started = 1_000,
                        ended = 2_000,
                        errorCode = "auth_failed:${PortableFixtures.STORED_API_KEY}",
                    ),
                ),
            ),
        ),
    )

    @Test
    fun theStoredCredentialAppearsInNoExportFormat() {
        val archive = archiveContainingSecrets()
        PortableExportFormat.entries.forEach { format ->
            val text = PortableExportFormats.export(archive, format)
            assertFalse(
                "the stored credential survived the ${format.name} export",
                text.contains(PortableFixtures.STORED_API_KEY),
            )
            assertTrue(
                "the ${format.name} export does not say that something was redacted",
                text.contains(PortableRedaction.PLACEHOLDER),
            )
        }
    }

    @Test
    fun aKnownSecretWithoutAKeyShapeIsStillRemovedEverywhere() {
        val secret = "plain-shared-secret-value"
        val archive = PortableArchive(
            formatVersion = PortableArchiveCodec.FORMAT_VERSION,
            exportedAtEpochMs = 1_000,
            appVersionName = "0.2.0",
            appVersionCode = 2,
            conversations = listOf(
                PortableFixtures.conversation(
                    id = "c1",
                    messages = listOf(
                        PortableFixtures.message("m1", branch = "main", role = "USER", content = "token $secret here"),
                    ),
                    selectedBranchId = "main",
                ),
            ),
        )
        PortableExportFormat.entries.forEach { format ->
            val text = PortableExportFormats.export(archive, format, knownSecrets = setOf(secret))
            assertFalse("known secret survived ${format.name}", text.contains(secret))
        }
    }

    @Test
    fun redactedJsonIsStillAValidArchiveAndKeepsTheGraph() {
        val text = PortableExportFormats.export(archiveContainingSecrets(), PortableExportFormat.JSON)
        val decoded = PortableArchiveCodec.decode(text)
        assertTrue("redacted JSON was refused: $decoded", decoded is PortableArchiveCodec.DecodeResult.Decoded)
        val archive = (decoded as PortableArchiveCodec.DecodeResult.Decoded).archive
        assertEquals(1, archive.conversations.size)
        val conversation = archive.conversations.single()
        assertEquals("m2", conversation.messages.last().id)
        assertEquals("m1", conversation.messages.last().parentMessageId)
        assertEquals("r1", conversation.messages.last().runId)
        assertTrue(conversation.messages.first().content.contains(PortableRedaction.PLACEHOLDER))
        assertEquals("main", conversation.selectedBranchId)
    }

    @Test
    fun htmlEscapesMarkupFromMessageText() {
        val archive = PortableArchive(
            formatVersion = PortableArchiveCodec.FORMAT_VERSION,
            exportedAtEpochMs = 1_000,
            appVersionName = "0.2.0",
            appVersionCode = 2,
            conversations = listOf(
                PortableFixtures.conversation(
                    id = "c1",
                    messages = listOf(
                        PortableFixtures.message(
                            "m1",
                            branch = "main",
                            role = "USER",
                            content = "<script>alert('x')</script> & \"quoted\"",
                        ),
                    ),
                    selectedBranchId = "main",
                ),
            ),
        )
        val html = PortableExportFormats.export(archive, PortableExportFormat.HTML)
        assertFalse("raw script tag reached the HTML export", html.contains("<script>alert"))
        assertTrue(html.contains("&lt;script&gt;"))
        assertTrue(html.contains("&amp;"))
        assertTrue(html.contains("&quot;"))
    }

    @Test
    fun aMultilineTitleStaysOneMarkdownHeading() {
        val archive = PortableArchive(
            formatVersion = PortableArchiveCodec.FORMAT_VERSION,
            exportedAtEpochMs = 1_000,
            appVersionName = "0.2.0",
            appVersionCode = 2,
            conversations = listOf(
                PortableConversation(
                    id = "c1",
                    title = "line one\nline two",
                    createdAtEpochMs = 1_000,
                    updatedAtEpochMs = 2_000,
                    selectedBranchId = "main",
                    messages = listOf(
                        PortableFixtures.message("m1", branch = "main", role = "USER", content = "hello"),
                    ),
                    runs = emptyList(),
                ),
            ),
        )
        val markdown = PortableExportFormats.export(archive, PortableExportFormat.MARKDOWN)
        assertTrue(markdown.contains("## line one line two"))
        assertFalse(markdown.contains("## line one\nline two"))
    }

    @Test
    fun fileNamesAreStableAndCarryTheRightExtension() {
        assertEquals(
            "niro-export-20231114-221320.json",
            PortableExportFormats.fileName(PortableExportFormat.JSON, PortableFixtures.EXPORTED_AT),
        )
        assertEquals(
            "niro-export-20231114-221320.md",
            PortableExportFormats.fileName(PortableExportFormat.MARKDOWN, PortableFixtures.EXPORTED_AT),
        )
        assertEquals(
            "niro-export-20231114-221320.html",
            PortableExportFormats.fileName(PortableExportFormat.HTML, PortableFixtures.EXPORTED_AT),
        )
    }

    @Test
    fun jsonIsTheOnlyImportableFormat() {
        assertTrue(PortableExportFormat.JSON.importable)
        assertFalse(PortableExportFormat.MARKDOWN.importable)
        assertFalse(PortableExportFormat.HTML.importable)
    }

    @Test
    fun exportThroughTheTransferUsesTheSameRedaction() {
        val store = FakePortableStore(archiveContainingSecrets().conversations)
        val transfer = PortableTransfer(store, "0.2.0", 2) { PortableFixtures.EXPORTED_AT }
        kotlinx.coroutines.test.runTest {
            PortableExportFormat.entries.forEach { format ->
                val text = transfer.export(format)
                assertFalse("transfer export leaked the key in ${format.name}", text.contains(PortableFixtures.STORED_API_KEY))
            }
        }
    }
}
